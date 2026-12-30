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
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Independent foreground monitor: stopping alarm audio does not stop battery monitoring. */
class BatteryAlarmService : Service() {
    private var player: MediaPlayer? = null
    private var receiverRegistered = false

    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val batteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level >= 0) evaluate(level * 100 / scale)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification())

        val monitorEnabled = BatteryAlarmPreferences.get(this).enabled

        // A stop request must be handled before sticky-battery evaluation or
        // persisted sound restoration, otherwise it can briefly restart audio.
        if (intent?.action == ACTION_STOP_SOUND) {
            stopAlarmSound()
            if (!monitorEnabled) {
                stopSelf()
                return START_NOT_STICKY
            }
            if (!receiverRegistered) {
                registerReceiver(batteryReceiver, batteryFilter)
                receiverRegistered = true
            }
            return START_STICKY
        }

        if (!monitorEnabled) {
            stopAlarmSound()
            stopSelf()
            return START_NOT_STICKY
        }

        if (!receiverRegistered) {
            registerReceiver(batteryReceiver, batteryFilter)
            receiverRegistered = true
        }

        // Re-read the sticky battery snapshot on every start. This applies a
        // changed threshold immediately instead of waiting for another battery event.
        val currentBattery = registerReceiver(null, batteryFilter)
        if (currentBattery != null) batteryReceiver.onReceive(this, currentBattery)

        // If Android recreated the service after process death, resume an alarm
        // that was active before the process disappeared. The threshold latches
        // prevent the sticky snapshot from creating a duplicate alarm.
        if (BatteryAlarmPreferences.isSoundActive(this)) startAlarmSound()
        return START_STICKY
    }

    private fun evaluate(level: Int) {
        val config = BatteryAlarmPreferences.get(this)
        if (!config.enabled) {
            stopAlarmSound()
            stopSelf()
            return
        }

        var triggered = false
        if (config.low > 0) {
            if (level > config.low) {
                if (BatteryAlarmPreferences.isLowLatched(this)) {
                    BatteryAlarmPreferences.setLowLatched(this, false)
                }
            } else if (!BatteryAlarmPreferences.isLowLatched(this)) {
                BatteryAlarmPreferences.setLowLatched(this, true)
                triggered = true
                SleepMateLog.add(this, "电量达到低电量阈值：当前${level}% / 阈值${config.low}%")
            }
        }

        if (config.high > 0) {
            if (level < config.high) {
                if (BatteryAlarmPreferences.isHighLatched(this)) {
                    BatteryAlarmPreferences.setHighLatched(this, false)
                }
            } else if (!BatteryAlarmPreferences.isHighLatched(this)) {
                BatteryAlarmPreferences.setHighLatched(this, true)
                triggered = true
                SleepMateLog.add(this, "电量达到高电量阈值：当前${level}% / 阈值${config.high}%")
            }
        }

        if (triggered) startAlarmSound()
    }

    private fun startAlarmSound() {
        if (player?.isPlaying == true) return

        // Release a stale/non-playing player before replacing it.
        player?.let { oldPlayer ->
            try { oldPlayer.release() } catch (_: Exception) {}
            player = null
        }

        var newPlayer: MediaPlayer? = null
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            if (uri == null) {
                BatteryAlarmPreferences.setSoundActive(this, false)
                return
            }

            val createdPlayer = MediaPlayer()
            newPlayer = createdPlayer
            player = createdPlayer
            createdPlayer.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            createdPlayer.setDataSource(this, uri)
            createdPlayer.isLooping = true
            createdPlayer.setOnErrorListener { mp, what, extra ->
                Log.e(TAG, "Battery alarm MediaPlayer error what=$what extra=$extra")
                if (player === mp) player = null
                BatteryAlarmPreferences.setSoundActive(this, false)
                try { mp.release() } catch (_: Exception) {}
                true
            }
            createdPlayer.prepare()
            createdPlayer.start()
            BatteryAlarmPreferences.setSoundActive(this, true)
        } catch (error: Exception) {
            Log.e(TAG, "Unable to start battery alarm sound", error)
            if (player === newPlayer) player = null
            try { newPlayer?.release() } catch (_: Exception) {}
            BatteryAlarmPreferences.setSoundActive(this, false)
        }
    }

    private fun stopAlarmSound() {
        BatteryAlarmPreferences.setSoundActive(this, false)
        val currentPlayer = player
        player = null
        try { currentPlayer?.stop() } catch (_: Exception) {}
        try { currentPlayer?.release() } catch (_: Exception) {}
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
            Intent(this, BatteryAlarmService::class.java).setAction(ACTION_STOP_SOUND),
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
            .setContentText("正在独立监测电量；停止声音不会关闭监测")
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_media_pause, "停止当前声音", stopPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopAlarmSound()
        if (receiverRegistered) {
            try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "sleepmate_battery_monitor"
        private const val NOTIFICATION_ID = 4102
        private const val ACTION_STOP_SOUND = "com.sleepmate.app.action.STOP_BATTERY_ALARM_SOUND"
        private const val TAG = "SleepMate"

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, BatteryAlarmService::class.java))
        }

        fun restoreIfEnabled(context: Context) {
            if (BatteryAlarmPreferences.get(context).enabled) start(context)
        }

        fun stopSound(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BatteryAlarmService::class.java).setAction(ACTION_STOP_SOUND)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BatteryAlarmService::class.java))
        }
    }
}
