package com.sleepmate.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale

/** Independent foreground monitor: muting speech does not stop battery monitoring. */
class BatteryAlarmService : Service() {
    private var receiverRegistered = false
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    private val handler = Handler(Looper.getMainLooper())

    private val repeatSpeech = Runnable { speakSavedMessage() }
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val batteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (level >= 0) evaluate(level * 100 / scale, plugged)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())
        val monitorEnabled = BatteryAlarmPreferences.get(this).enabled

        // Manual stop takes precedence over sticky battery evaluation and speech recovery.
        if (intent?.action == ACTION_STOP_SPEECH) {
            stopAlarmSpeech()
            if (!monitorEnabled) {
                stopSelf()
                return START_NOT_STICKY
            }
            ensureReceiverRegistered()
            return START_STICKY
        }

        if (!monitorEnabled) {
            stopAlarmSpeech()
            stopSelf()
            return START_NOT_STICKY
        }

        ensureReceiverRegistered()
        // Apply changed thresholds immediately using the current sticky battery snapshot.
        val currentBattery = registerReceiver(null, batteryFilter)
        if (currentBattery != null) batteryReceiver.onReceive(this, currentBattery)

        // Resume an in-progress announcement after service/process recreation.
        if (BatteryAlarmPreferences.isSpeechActive(this)) resumeAlarmSpeech()
        return START_STICKY
    }

    private fun ensureReceiverRegistered() {
        if (!receiverRegistered) {
            registerReceiver(batteryReceiver, batteryFilter)
            receiverRegistered = true
        }
    }

    private fun evaluate(level: Int, plugged: Boolean) {
        val config = BatteryAlarmPreferences.get(this)
        if (!config.enabled) {
            stopAlarmSpeech()
            stopSelf()
            return
        }

        var lowTriggered = false
        var highTriggered = false

        // Low threshold applies only while unplugged; clear its latch while charging.
        if (config.low > 0 && !plugged) {
            if (level > config.low) {
                if (BatteryAlarmPreferences.isLowLatched(this)) {
                    BatteryAlarmPreferences.setLowLatched(this, false)
                }
            } else if (!BatteryAlarmPreferences.isLowLatched(this)) {
                BatteryAlarmPreferences.setLowLatched(this, true)
                lowTriggered = true
                SleepMateLog.add(this, "电量达到低电量阈值：当前${level}% / 阈值${config.low}%")
            }
        } else if (BatteryAlarmPreferences.isLowLatched(this)) {
            BatteryAlarmPreferences.setLowLatched(this, false)
        }

        // High threshold applies only while connected to a charger; clear its latch when unplugged.
        if (config.high > 0 && plugged) {
            if (level < config.high) {
                if (BatteryAlarmPreferences.isHighLatched(this)) {
                    BatteryAlarmPreferences.setHighLatched(this, false)
                }
            } else if (!BatteryAlarmPreferences.isHighLatched(this)) {
                BatteryAlarmPreferences.setHighLatched(this, true)
                highTriggered = true
                SleepMateLog.add(this, "电量达到高电量阈值：当前${level}% / 阈值${config.high}%")
            }
        } else if (BatteryAlarmPreferences.isHighLatched(this)) {
            BatteryAlarmPreferences.setHighLatched(this, false)
        }

        if (lowTriggered || highTriggered) {
            val message = when {
                lowTriggered && highTriggered ->
                    "当前电量${level}%。电量同时达到低电量和高电量提醒条件，请检查电量报警阈值设置。"
                lowTriggered ->
                    "电量不足，当前电量${level}%，请及时充电。"
                else ->
                    "电量已达到${level}%，请拔掉充电器。"
            }
            startAlarmSpeech(message)
        }
    }

    private fun startAlarmSpeech(message: String) {
        BatteryAlarmPreferences.setSpeechMessage(this, message)
        BatteryAlarmPreferences.setSpeechActive(this, true)
        handler.removeCallbacks(repeatSpeech)
        ensureTextToSpeech()
        if (ttsReady) speakSavedMessage()
    }

    private fun resumeAlarmSpeech() {
        if (BatteryAlarmPreferences.getSpeechMessage(this).isBlank()) {
            val levelIntent = registerReceiver(null, batteryFilter)
            val level = levelIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = levelIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
            val plugged = levelIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (level >= 0) {
                val percent = level * 100 / scale
                val config = BatteryAlarmPreferences.get(this)
                val message = when {
                    config.low > 0 && !plugged && percent <= config.low -> "电量不足，当前电量${percent}%，请及时充电。"
                    config.high > 0 && plugged && percent >= config.high -> "电量已达到${percent}%，请拔掉充电器。"
                    else -> ""
                }
                if (message.isNotBlank()) BatteryAlarmPreferences.setSpeechMessage(this, message)
            }
        }
        ensureTextToSpeech()
        if (ttsReady) speakSavedMessage()
    }

    private fun ensureTextToSpeech() {
        if (textToSpeech != null) return
        try {
            textToSpeech = TextToSpeech(applicationContext) { status ->
                if (status != TextToSpeech.SUCCESS) {
                    Log.e(TAG, "TextToSpeech initialization failed: status=$status")
                    BatteryAlarmPreferences.setSpeechActive(this, false)
                    ttsReady = false
                    return@TextToSpeech
                }

                val engine = textToSpeech ?: return@TextToSpeech
                try {
                    engine.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    val systemLocale = Locale.getDefault()
                    if (engine.isLanguageAvailable(systemLocale) >= TextToSpeech.LANG_AVAILABLE) {
                        engine.setLanguage(systemLocale)
                    } else {
                        Log.w(TAG, "System language $systemLocale is unavailable in the installed TTS engine; keeping its default voice")
                    }
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit

                        override fun onDone(utteranceId: String?) {
                            handler.post {
                                if (BatteryAlarmPreferences.isSpeechActive(this@BatteryAlarmService)) {
                                    handler.removeCallbacks(repeatSpeech)
                                    handler.postDelayed(repeatSpeech, REPEAT_INTERVAL_MS)
                                }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            Log.e(TAG, "TextToSpeech playback failed")
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            Log.e(TAG, "TextToSpeech playback failed: error=$errorCode")
                        }
                    })
                    ttsReady = true
                    if (BatteryAlarmPreferences.isSpeechActive(this)) speakSavedMessage()
                } catch (error: Exception) {
                    Log.e(TAG, "Unable to configure TextToSpeech", error)
                    BatteryAlarmPreferences.setSpeechActive(this, false)
                    ttsReady = false
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "Unable to create TextToSpeech", error)
            BatteryAlarmPreferences.setSpeechActive(this, false)
        }
    }

    private fun speakSavedMessage() {
        if (!ttsReady || !BatteryAlarmPreferences.isSpeechActive(this)) return
        val message = BatteryAlarmPreferences.getSpeechMessage(this)
        if (message.isBlank()) return
        try {
            handler.removeCallbacks(repeatSpeech)
            val result = textToSpeech?.speak(
                message,
                TextToSpeech.QUEUE_FLUSH,
                null,
                UTTERANCE_ID
            ) ?: TextToSpeech.ERROR
            if (result == TextToSpeech.ERROR) {
                Log.e(TAG, "TextToSpeech rejected battery alarm utterance")
            }
        } catch (error: Exception) {
            Log.e(TAG, "Unable to speak battery alarm message", error)
        }
    }

    private fun stopAlarmSpeech() {
        BatteryAlarmPreferences.setSpeechActive(this, false)
        BatteryAlarmPreferences.setSpeechMessage(this, "")
        handler.removeCallbacks(repeatSpeech)
        val engine = textToSpeech
        textToSpeech = null
        ttsReady = false
        try { engine?.stop() } catch (_: Exception) {}
        try { engine?.shutdown() } catch (_: Exception) {}
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "电量监测", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val stopPending = PendingIntent.getService(
            this, 4103,
            Intent(this, BatteryAlarmService::class.java).setAction(ACTION_STOP_SPEECH),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openPending = PendingIntent.getActivity(
            this, 4104,
            Intent(this, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            ),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_low_battery)
            .setContentTitle("SleepMate 电量监测")
            .setContentText("正在独立监测电量；停止语音不会关闭监测")
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "停止当前语音", stopPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopAlarmSpeech()
        if (receiverRegistered) {
            try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "sleepmate_battery_monitor"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_STOP_SPEECH = "com.sleepmate.app.action.STOP_BATTERY_ALARM_SPEECH"
        private const val TAG = "SleepMate"
        private const val UTTERANCE_ID = "sleepmate_battery_alarm"
        private const val REPEAT_INTERVAL_MS = 4_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, BatteryAlarmService::class.java))
        }

        fun restoreIfEnabled(context: Context) {
            if (BatteryAlarmPreferences.get(context).enabled) start(context)
        }

        fun stopSound(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BatteryAlarmService::class.java).setAction(ACTION_STOP_SPEECH)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BatteryAlarmService::class.java))
        }
    }
}
