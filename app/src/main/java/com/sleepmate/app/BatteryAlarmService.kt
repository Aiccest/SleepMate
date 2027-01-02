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
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.floor

/** Independent foreground service for battery threshold monitoring and spoken alerts. */
class BatteryAlarmService : Service() {
    private var receiverRegistered = false
    private var textToSpeech: TextToSpeech? = null
    private var ttsReady = false
    @Volatile private var destroyed = false
    @Volatile private var activeUtteranceId: String? = null
    private var utteranceSequence = 0L
    private val handler = Handler(Looper.getMainLooper())
    // Accessed on the main-thread handler alongside TTS callbacks.
    private val utteranceStartedAtMs = mutableMapOf<String, Long>()
    private val utteranceDiagnosticSnapshots = ConcurrentHashMap<String, String>()

    private fun logSpeechDiagnostic(message: String) {
        SleepMateLog.addExperiment(this, "语音慢放诊断：$message")
    }

    private fun buildBatterySpeechSnapshot(message: String): String {
        val rawLevel = batteryRawLevel ?: -1
        val rawScale = batteryRawScale
        val rawPercent = if (rawLevel >= 0) rawLevel * 100f / rawScale else -1f
        val config = BatteryAlarmPreferences.get(this)
        return "rawLevel=$rawLevel，rawScale=$rawScale，rawPercent=$rawPercent，" +
            "lowDisplayPercent=${batteryLowPercent ?: -1}，highDisplayPercent=${batteryHighPercent ?: -1}，" +
            "lowThreshold=${config.low}，highThreshold=${config.high}，plugged=$batteryPlugged，" +
            "speechKind=${BatteryAlarmPreferences.getSpeechKind(this)}，actualTtsText=[$message]"
    }

    private fun speechDiagnosticContext(
        engine: TextToSpeech? = textToSpeech,
        utteranceId: String? = null
    ): String =
        "页面快照=[${pagerDiagnosticSnapshot}]，serviceInstance=${System.identityHashCode(this)}，" +
            "ttsInstance=${engine?.let { System.identityHashCode(it) } ?: "null"}，" +
            "utteranceSnapshot=[${utteranceId?.let { utteranceDiagnosticSnapshots[it] } ?: "unavailable"}]"

    private var wasInQuietHours = false
    private var hasReceivedStartCommand = false
    @Volatile private var batteryTemperatureTenthsC: Int? = null
    @Volatile private var batteryRawLevel: Int? = null
    @Volatile private var batteryRawScale: Int = 100
    @Volatile private var batteryLowPercent: Int? = null
    @Volatile private var batteryHighPercent: Int? = null
    @Volatile private var batteryPlugged: Boolean = false
    private val quietHoursPoll = object : Runnable {
        override fun run() {
            if (destroyed) return
            refreshQuietHoursState()
            handler.postDelayed(this, QUIET_HOURS_POLL_MS)
        }
    }
    private val repeatSpeech = Runnable { speakSavedMessage() }
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val batteryReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            batteryRawLevel = level.takeIf { it >= 0 }
            batteryRawScale = scale
            val (lowPercent, highPercent) = calculateBatteryPercentages(level, scale)
            batteryLowPercent = lowPercent.takeIf { it >= 0 }
            batteryHighPercent = highPercent.takeIf { it >= 0 }
            batteryPlugged = plugged
            batteryTemperatureTenthsC = if (intent.hasExtra(BatteryManager.EXTRA_TEMPERATURE)) {
                intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    .takeUnless { it == Int.MIN_VALUE }
            } else {
                null
            }
            ProtectionNotificationPublisher.publishBattery(this@BatteryAlarmService, batteryTemperatureTenthsC)
            evaluate(lowPercent, highPercent, plugged, batteryTemperatureTenthsC)
        }
    }

    override fun onCreate() {
        super.onCreate()
        BatteryAlarmPreferences.setSpeechPlaying(this, false)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val isFirstStartCommand = !hasReceivedStartCommand
        hasReceivedStartCommand = true
        if (intent?.action == ACTION_STOP_CURRENT_ANNOUNCEMENT &&
            BatteryAlarmPreferences.isSpeechPlaying(this)
        ) {
            val dismissedKind = BatteryAlarmPreferences.getSpeechKind(this)
            stopAlarmSpeech()
            if (dismissedKind != BatteryAlarmPreferences.SpeechKind.UNKNOWN) {
                BatteryAlarmPreferences.setSpeechDismissed(this, dismissedKind, true)
            }
            SleepMateLog.add(this, "用户停止本次电池语音提醒；当前告警条件保持锁定")
        }
        val monitorEnabled = BatteryAlarmPreferences.get(this).enabled
        if (!monitorEnabled) {
            stopAlarmSpeech()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        startForeground(
            ProtectionNotificationPublisher.BATTERY_NOTIFICATION_ID,
            ProtectionNotificationPublisher.buildBatteryOnly(this, batteryTemperatureTenthsC)
        )
        ensureReceiverRegistered()
        wasInQuietHours = isCurrentlyQuiet()
        handler.removeCallbacks(quietHoursPoll)
        handler.postDelayed(quietHoursPoll, QUIET_HOURS_POLL_MS)
        // Apply changed thresholds immediately using the current sticky battery snapshot.
        val currentBattery = registerReceiver(null, batteryFilter)
        if (currentBattery != null) batteryReceiver.onReceive(this, currentBattery)

        // A newly created service treats a persisted announcement as a fresh round.
        if (isCurrentlyQuiet()) stopAlarmSpeech()
        else if (BatteryAlarmPreferences.isSpeechActive(this)) {
            if (isFirstStartCommand) BatteryAlarmPreferences.resetSpeechRepeatProgress(this)
            resumeAlarmSpeech()
        }
        return START_STICKY
    }

    private fun ensureReceiverRegistered() {
        if (!receiverRegistered) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(batteryReceiver, batteryFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(batteryReceiver, batteryFilter)
            }
            receiverRegistered = true
        }
    }

    private fun evaluate(lowLevel: Int, highLevel: Int, plugged: Boolean, temperatureTenthsC: Int?) {
        val config = BatteryAlarmPreferences.get(this)
        if (!config.enabled) {
            stopAlarmSpeech()
            stopSelf()
            return
        }

        val lowConditionMet = lowLevel >= 0 && config.low > 0 && !plugged && lowLevel <= config.low
        val highConditionMet = highLevel >= 0 && config.high > 0 && plugged && highLevel >= config.high
        val lowCriticalConditionMet = lowLevel >= 0 && !plugged && lowLevel <= 10
        val highCriticalConditionMet = highLevel >= 0 && plugged && highLevel >= 100
        val temperatureThreshold = BatteryAlarmPreferences.getTemperatureThreshold(this)
        val temperatureConditionMet = temperatureTenthsC != null && temperatureTenthsC >= temperatureThreshold * 10

        if (lowLevel >= 0 && highLevel >= 0) {
            // Low threshold applies only while unplugged; clear its latch while charging.
            if (config.low > 0 && !plugged) {
                if (lowLevel > config.low) {
                    if (BatteryAlarmPreferences.isLowLatched(this)) {
                        BatteryAlarmPreferences.setLowLatched(this, false)
                        BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.LOW, false)
                    }
                } else if (!BatteryAlarmPreferences.isLowLatched(this)) {
                    BatteryAlarmPreferences.setLowLatched(this, true)
                    BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.LOW, false)
                    SleepMateLog.add(this, "电量达到低电量阈值：当前${lowLevel}% / 阈值${config.low}%")
                }
            } else if (BatteryAlarmPreferences.isLowLatched(this)) {
                BatteryAlarmPreferences.setLowLatched(this, false)
                BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.LOW, false)
            }

            // High threshold applies only while connected to a charger; clear its latch while unplugged.
            if (config.high > 0 && plugged) {
                if (highLevel < config.high) {
                    if (BatteryAlarmPreferences.isHighLatched(this)) {
                        BatteryAlarmPreferences.setHighLatched(this, false)
                        BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HIGH, false)
                    }
                } else if (!BatteryAlarmPreferences.isHighLatched(this)) {
                    BatteryAlarmPreferences.setHighLatched(this, true)
                    BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HIGH, false)
                    SleepMateLog.add(this, "电量达到高电量阈值：当前${highLevel}% / 阈值${config.high}%")
                }
            } else if (BatteryAlarmPreferences.isHighLatched(this)) {
                BatteryAlarmPreferences.setHighLatched(this, false)
                BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HIGH, false)
            }
        }

        // Fixed 10% and 100% alerts have independent latches, unaffected by user thresholds.
        if (lowLevel >= 0) {
            if (!lowCriticalConditionMet) {
                BatteryAlarmPreferences.setLowCriticalLatched(this, false)
                BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL, false)
            } else if (!BatteryAlarmPreferences.isLowCriticalLatched(this)) {
                BatteryAlarmPreferences.setLowCriticalLatched(this, true)
                    BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL, false)
                SleepMateLog.add(this, "电量达到固定低电量提醒点：当前${lowLevel}% / 触发点10%")
            }
        }
        if (highLevel >= 0) {
            if (!highCriticalConditionMet) {
                BatteryAlarmPreferences.setHighCriticalLatched(this, false)
                BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL, false)
            } else if (!BatteryAlarmPreferences.isHighCriticalLatched(this)) {
                BatteryAlarmPreferences.setHighCriticalLatched(this, true)
                    BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL, false)
                SleepMateLog.add(this, "电量达到固定高电量提醒点：当前${highLevel}% / 触发点100%")
            }
        }

        // A missing temperature reading does not clear the latch; a valid cool reading does.
        if (temperatureTenthsC != null) {
            if (!temperatureConditionMet) {
                BatteryAlarmPreferences.setTemperatureLatched(this, false)
                BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HOT, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HOT, false)
            } else if (!BatteryAlarmPreferences.isTemperatureLatched(this)) {
                BatteryAlarmPreferences.setTemperatureLatched(this, true)
                    BatteryAlarmPreferences.setSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HOT, false)
                    BatteryAlarmPreferences.setSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HOT, false)
                val currentTemperature = temperatureTenthsC / 10.0
                SleepMateLog.add(this, "电池温度达到高温警告阈值：当前${"%.1f".format(Locale.ROOT, currentTemperature)}°C / 阈值${temperatureThreshold}°C")
            }
        }

        // Stop a repeating announcement as soon as its own condition is no longer true.
        // Keep a manually muted alarm muted; a new threshold crossing can still start a new one.
        if (BatteryAlarmPreferences.isSpeechActive(this)) {
            val currentAlarmStillValid = when (BatteryAlarmPreferences.getSpeechKind(this)) {
                BatteryAlarmPreferences.SpeechKind.LOW -> lowConditionMet
                BatteryAlarmPreferences.SpeechKind.HIGH -> highConditionMet
                BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL -> lowCriticalConditionMet
                BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL -> highCriticalConditionMet
                BatteryAlarmPreferences.SpeechKind.HOT -> temperatureTenthsC == null || temperatureConditionMet
                BatteryAlarmPreferences.SpeechKind.UNKNOWN -> false
            }
            if (!currentAlarmStillValid) {
                stopAlarmSpeech()
            } else if (lowLevel >= 0 && highLevel >= 0) {
                refreshActiveBatteryAlarmMessage(lowLevel, highLevel, plugged, config)
            }
        }

        if (isCurrentlyQuiet()) {
            stopAlarmSpeech()
            return
        }

        val lowPending = lowConditionMet && BatteryAlarmPreferences.isLowLatched(this) &&
            !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW) &&
            !BatteryAlarmPreferences.isSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.LOW)
        val highPending = highConditionMet && BatteryAlarmPreferences.isHighLatched(this) &&
            !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH) &&
            !BatteryAlarmPreferences.isSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HIGH)
        val lowCriticalPending = lowCriticalConditionMet && BatteryAlarmPreferences.isLowCriticalLatched(this) &&
            !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL) &&
            !BatteryAlarmPreferences.isSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL)
        val highCriticalPending = highCriticalConditionMet && BatteryAlarmPreferences.isHighCriticalLatched(this) &&
            !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL) &&
            !BatteryAlarmPreferences.isSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL)
        val temperaturePending = temperatureConditionMet && BatteryAlarmPreferences.isTemperatureLatched(this) &&
            !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HOT) &&
            !BatteryAlarmPreferences.isSpeechDeferred(this, BatteryAlarmPreferences.SpeechKind.HOT)

        if (!BatteryAlarmPreferences.isSpeechActive(this) &&
            (temperaturePending || lowPending || highPending || lowCriticalPending || highCriticalPending)) {
            val kind = when {
                lowCriticalPending -> BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL
                highCriticalPending -> BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL
                temperaturePending -> BatteryAlarmPreferences.SpeechKind.HOT
                lowPending -> BatteryAlarmPreferences.SpeechKind.LOW
                else -> BatteryAlarmPreferences.SpeechKind.HIGH
            }
            val message = when (kind) {
                BatteryAlarmPreferences.SpeechKind.HOT -> {
                    val currentTemperature = (temperatureTenthsC ?: 0) / 10.0
                    "电池温度已达到${"%.1f".format(Locale.ROOT, currentTemperature)}摄氏度，请停止高负载使用并让设备降温。"
                }
                BatteryAlarmPreferences.SpeechKind.LOW -> "电量不足，当前电量${lowLevel}%，请及时充电。"
                BatteryAlarmPreferences.SpeechKind.HIGH -> "电量已达到${highLevel}%，请拔掉充电器。"
                BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL -> "电量严重不足，当前电量${lowLevel}%，请及时充电。"
                BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL -> "电池已充满，当前电量${highLevel}%，请拔掉充电器。"
                BatteryAlarmPreferences.SpeechKind.UNKNOWN -> return
            }
            startAlarmSpeech(kind, message)
        }
    }

    private fun hasPendingOtherAlarm(
        currentKind: BatteryAlarmPreferences.SpeechKind,
        lowLevel: Int,
        highLevel: Int,
        plugged: Boolean,
        temperatureTenthsC: Int?
    ): Boolean {
        val config = BatteryAlarmPreferences.get(this)
        val temperatureThreshold = BatteryAlarmPreferences.getTemperatureThreshold(this)
        val pending = listOf(
            BatteryAlarmPreferences.SpeechKind.LOW to
                (currentKind != BatteryAlarmPreferences.SpeechKind.LOW && config.low > 0 &&
                    !plugged && lowLevel <= config.low && BatteryAlarmPreferences.isLowLatched(this)),
            BatteryAlarmPreferences.SpeechKind.HIGH to
                (currentKind != BatteryAlarmPreferences.SpeechKind.HIGH && config.high > 0 &&
                    plugged && highLevel >= config.high && BatteryAlarmPreferences.isHighLatched(this)),
            BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL to
                (currentKind != BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL && !plugged &&
                    lowLevel <= 10 && BatteryAlarmPreferences.isLowCriticalLatched(this)),
            BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL to
                (currentKind != BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL && plugged &&
                    highLevel >= 100 && BatteryAlarmPreferences.isHighCriticalLatched(this)),
            BatteryAlarmPreferences.SpeechKind.HOT to
                (currentKind != BatteryAlarmPreferences.SpeechKind.HOT && temperatureTenthsC != null &&
                    temperatureTenthsC >= temperatureThreshold * 10 &&
                    BatteryAlarmPreferences.isTemperatureLatched(this))
        )
        return pending.any { (kind, conditionMet) ->
            conditionMet &&
                !BatteryAlarmPreferences.isSpeechDismissed(this, kind) &&
                !BatteryAlarmPreferences.isSpeechDeferred(this, kind)
        }
    }

    private fun refreshActiveBatteryAlarmMessage(
        lowLevel: Int,
        highLevel: Int,
        plugged: Boolean,
        config: BatteryAlarmPreferences.Config
    ) {
        if (!BatteryAlarmPreferences.isSpeechActive(this)) return
        val message = when (BatteryAlarmPreferences.getSpeechKind(this)) {
            BatteryAlarmPreferences.SpeechKind.LOW -> {
                if (config.low <= 0 || plugged || lowLevel < 0 || lowLevel > config.low) return
                if (lowLevel == config.low) "电量不足，当前电量${lowLevel}%，请及时充电。"
                else "电量不足，请及时充电。"
            }
            BatteryAlarmPreferences.SpeechKind.HIGH -> {
                if (config.high <= 0 || !plugged || highLevel < config.high) return
                if (highLevel == config.high) "电量已达到${highLevel}%，请拔掉充电器。"
                else "电量过高，请拔掉充电器。"
            }
            BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL -> {
                if (plugged || lowLevel < 0 || lowLevel > 10) return
                "电量严重不足，当前电量${lowLevel}%，请及时充电。"
            }
            BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL -> {
                if (!plugged || highLevel < 100) return
                "电池已充满，当前电量${highLevel}%，请拔掉充电器。"
            }
            else -> return
        }
        val previousMessage = BatteryAlarmPreferences.getSpeechMessage(this)
        val rawLevel = batteryRawLevel ?: -1
        val rawPercent = if (rawLevel >= 0) rawLevel * 100f / batteryRawScale else -1f
        SleepMateLog.addExperiment(
            this,
            "低电量/高电量播报文案刷新：rawLevel=$rawLevel, rawScale=$batteryRawScale, " +
                "rawPercent=$rawPercent, lowLevel=$lowLevel, highLevel=$highLevel, " +
                "lowThreshold=${config.low}, highThreshold=${config.high}, " +
                "speechKind=${BatteryAlarmPreferences.getSpeechKind(this)}, " +
                "previousMessage=[$previousMessage], nextMessage=[$message]"
        )
        if (previousMessage != message) {
            BatteryAlarmPreferences.setSpeechMessage(this, message)
        }
    }

    /**
     * Keep the ff6860a asymmetric percentage boundaries as the single source of truth:
     * low-battery checks round upward; high-battery checks round downward.
     */
    private fun calculateBatteryPercentages(level: Int, scale: Int): Pair<Int, Int> {
        if (level < 0) return -1 to -1
        val rawPercent = level * 100f / scale.coerceAtLeast(1)
        return ceil(rawPercent).toInt() to floor(rawPercent).toInt()
    }

    private fun isCurrentlyQuiet(): Boolean {
        val now = Calendar.getInstance()
        return BatteryAlarmPreferences.isInQuietHours(this,
            now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE))
    }

    private fun refreshQuietHoursState() {
        val quietNow = isCurrentlyQuiet()
        if (quietNow) {
            if (!wasInQuietHours) {
                stopAlarmSpeech()
                SleepMateLog.add(this, "进入免打扰时段，暂停电量语音提醒")
            }
        } else if (wasInQuietHours) {
            val snapshot = registerReceiver(null, batteryFilter)
            val level = snapshot?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = snapshot?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
            val plugged = snapshot?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (level >= 0 && !BatteryAlarmPreferences.isSpeechActive(this)) {
                val (lowPercent, highPercent) = calculateBatteryPercentages(level, scale)
                val config = BatteryAlarmPreferences.get(this)
                val pending = when {
                    lowPercent <= 10 && !plugged && BatteryAlarmPreferences.isLowCriticalLatched(this) &&
                        !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL) ->
                        BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL to "电量严重不足，当前电量${lowPercent}%，请及时充电。"
                    highPercent >= 100 && plugged && BatteryAlarmPreferences.isHighCriticalLatched(this) &&
                        !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL) ->
                        BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL to "电池已充满，当前电量${highPercent}%，请拔掉充电器。"
                    config.low > 0 && !plugged && lowPercent <= config.low &&
                        BatteryAlarmPreferences.isLowLatched(this) &&
                        !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.LOW) ->
                        BatteryAlarmPreferences.SpeechKind.LOW to "电量不足，当前电量${lowPercent}%，请及时充电。"
                    snapshot?.hasExtra(BatteryManager.EXTRA_TEMPERATURE) == true &&
                        (snapshot.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)) != Int.MIN_VALUE &&
                        snapshot.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) >=
                            BatteryAlarmPreferences.getTemperatureThreshold(this) * 10 &&
                        BatteryAlarmPreferences.isTemperatureLatched(this) &&
                        !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HOT) -> {
                        val temperature = snapshot.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
                        BatteryAlarmPreferences.SpeechKind.HOT to
                            "电池温度已达到${"%.1f".format(Locale.ROOT, temperature)}摄氏度，请停止高负载使用并让设备降温。"
                    }
                    config.high > 0 && plugged && highPercent >= config.high &&
                        BatteryAlarmPreferences.isHighLatched(this) &&
                        !BatteryAlarmPreferences.isSpeechDismissed(this, BatteryAlarmPreferences.SpeechKind.HIGH) ->
                        BatteryAlarmPreferences.SpeechKind.HIGH to "电量已达到${highPercent}%，请拔掉充电器。"
                    else -> null
                }
                if (pending != null) {
                    SleepMateLog.add(this, "退出免打扰时段，恢复尚未解除的电量提醒")
                    startAlarmSpeech(pending.first, pending.second)
                }
            }
        }
        wasInQuietHours = quietNow
    }

    private fun startAlarmSpeech(kind: BatteryAlarmPreferences.SpeechKind, message: String) {
        if (isCurrentlyQuiet()) {
            stopAlarmSpeech()
            return
        }
        BatteryAlarmPreferences.setSpeechDeferred(this, kind, false)
        BatteryAlarmPreferences.setSpeechKind(this, kind)
        BatteryAlarmPreferences.setSpeechMessage(this, message)
        BatteryAlarmPreferences.setSpeechActive(this, true)
        BatteryAlarmPreferences.setSpeechPlaying(this, false)
        BatteryAlarmPreferences.resetSpeechRepeatProgress(this)
        ProtectionNotificationPublisher.publishBattery(this, batteryTemperatureTenthsC)
        handler.removeCallbacks(repeatSpeech)
        ensureTextToSpeech()
        if (ttsReady) speakSavedMessage()
    }

    private fun resumeAlarmSpeech() {
        if (isCurrentlyQuiet()) {
            stopAlarmSpeech()
            return
        }
        if (BatteryAlarmPreferences.getSpeechMessage(this).isBlank()) {
            val levelIntent = registerReceiver(null, batteryFilter)
            val level = levelIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = levelIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
            val plugged = levelIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            if (level >= 0) {
                val (lowPercent, highPercent) = calculateBatteryPercentages(level, scale)
                val config = BatteryAlarmPreferences.get(this)
                val saved = when {
                    lowPercent <= 10 && !plugged && BatteryAlarmPreferences.isLowCriticalLatched(this) ->
                        BatteryAlarmPreferences.SpeechKind.LOW_CRITICAL to "电量严重不足，当前电量${lowPercent}%，请及时充电。"
                    highPercent >= 100 && plugged && BatteryAlarmPreferences.isHighCriticalLatched(this) ->
                        BatteryAlarmPreferences.SpeechKind.HIGH_CRITICAL to "电池已充满，当前电量${highPercent}%，请拔掉充电器。"
                    config.low > 0 && !plugged && lowPercent <= config.low -> BatteryAlarmPreferences.SpeechKind.LOW to "电量不足，当前电量${lowPercent}%，请及时充电。"
                    levelIntent?.hasExtra(BatteryManager.EXTRA_TEMPERATURE) == true &&
                        (levelIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)) != Int.MIN_VALUE &&
                        levelIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) >=
                            BatteryAlarmPreferences.getTemperatureThreshold(this) * 10 &&
                        BatteryAlarmPreferences.isTemperatureLatched(this) -> {
                        val temperature = levelIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
                        BatteryAlarmPreferences.SpeechKind.HOT to
                            "电池温度已达到${"%.1f".format(Locale.ROOT, temperature)}摄氏度，请停止高负载使用并让设备降温。"
                    }
                    config.high > 0 && plugged && highPercent >= config.high -> BatteryAlarmPreferences.SpeechKind.HIGH to "电量已达到${highPercent}%，请拔掉充电器。"
                    else -> null
                }
                if (saved != null) {
                    BatteryAlarmPreferences.setSpeechKind(this, saved.first)
                    BatteryAlarmPreferences.setSpeechMessage(this, saved.second)
                }
            }
        }
        ensureTextToSpeech()
        if (ttsReady) speakSavedMessage()
    }

    private fun ensureTextToSpeech() {
        if (destroyed || textToSpeech != null) return
        logSpeechDiagnostic("开始创建TTS引擎；serviceInstance=${System.identityHashCode(this)}")
        try {
            lateinit var createdEngine: TextToSpeech
            createdEngine = TextToSpeech(applicationContext) { status ->
                // Defer handling until the constructor has returned and textToSpeech is assigned.
                handler.post {
                if (destroyed || textToSpeech !== createdEngine) {
                    try { createdEngine.shutdown() } catch (_: Exception) {}
                    return@post
                }
                if (status != TextToSpeech.SUCCESS) {
                    logSpeechDiagnostic("TTS初始化失败；status=$status")
                    Log.e(TAG, "TextToSpeech initialization failed: status=$status")
                    ttsReady = false
                    BatteryAlarmPreferences.setSpeechActive(this, false)
                    textToSpeech = null
                    try { createdEngine.shutdown() } catch (_: Exception) {}
                    return@post
                }
                try {
                    logSpeechDiagnostic("TTS初始化成功；defaultEngine=${createdEngine.defaultEngine}")
                    Log.i(TAG, "TTS initialization succeeded; defaultEngine=" + createdEngine.defaultEngine)
                    createdEngine.setAudioAttributes(
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                    )
                    logSpeechDiagnostic("已设置AudioAttributes：usage=USAGE_MEDIA，contentType=CONTENT_TYPE_SPEECH")
                    val systemLocale = Locale.getDefault()
                    val languageAvailability = createdEngine.isLanguageAvailable(systemLocale)
                    val languageResult = if (languageAvailability >= TextToSpeech.LANG_AVAILABLE) {
                        createdEngine.setLanguage(systemLocale)
                    } else {
                        Log.w(TAG, "System language " + systemLocale + " is unavailable; keeping engine default voice")
                        TextToSpeech.LANG_NOT_SUPPORTED
                    }
                    val rateResult = createdEngine.setSpeechRate(SPEECH_RATE)
                    val pitchResult = createdEngine.setPitch(SPEECH_PITCH)
                    val selectedVoice = createdEngine.voice
                    logSpeechDiagnostic(
                        "TTS配置：systemLocale=$systemLocale，languageAvailability=$languageAvailability，" +
                            "setLanguageResult=$languageResult，setSpeechRateResult=$rateResult，" +
                            "requestedRate=$SPEECH_RATE，setPitchResult=$pitchResult，" +
                            "voice=${selectedVoice?.name}，voiceLocale=${selectedVoice?.locale}，" +
                            "voiceQuality=${selectedVoice?.quality}，voiceLatency=${selectedVoice?.latency}，" +
                            "networkRequired=${selectedVoice?.isNetworkConnectionRequired}"
                    )
                    Log.i(
                        TAG,
                        "TTS configuration: systemLocale=" + systemLocale +
                            ", languageAvailability=" + languageAvailability +
                            ", setLanguageResult=" + languageResult +
                            ", setSpeechRateResult=" + rateResult +
                            ", requestedRate=" + SPEECH_RATE +
                            ", setPitchResult=" + pitchResult +
                            ", voice=" + selectedVoice?.name +
                            ", voiceLocale=" + selectedVoice?.locale +
                            ", voiceQuality=" + selectedVoice?.quality +
                            ", voiceLatency=" + selectedVoice?.latency +
                            ", networkRequired=" + selectedVoice?.isNetworkConnectionRequired
                    )
                    if (rateResult == TextToSpeech.ERROR || pitchResult == TextToSpeech.ERROR) {
                        Log.w(TAG, "TTS engine rejected the fixed speech rate or pitch")
                    }
                    createdEngine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            handler.post {
                                if (!destroyed && textToSpeech === createdEngine &&
                                    utteranceId == activeUtteranceId &&
                                    BatteryAlarmPreferences.isSpeechActive(this@BatteryAlarmService)) {
                                    val startedAt = SystemClock.elapsedRealtime()
                                    utteranceId?.let { id ->
                                        utteranceStartedAtMs[id] = startedAt
                                        logSpeechDiagnostic(
                                            "onStart；utteranceId=$id，elapsedRealtimeMs=$startedAt，" +
                                                speechDiagnosticContext(createdEngine, utteranceId)
                                        )
                                    }
                                    BatteryAlarmPreferences.setSpeechPlaying(this@BatteryAlarmService, true)
                                    ProtectionNotificationPublisher.publishBattery(
                                        this@BatteryAlarmService,
                                        batteryTemperatureTenthsC
                                    )
                                }
                            }
                        }
                        override fun onDone(utteranceId: String?) {
                            handler.post {
                                if (!destroyed && textToSpeech === createdEngine &&
                                    utteranceId == activeUtteranceId &&
                                    BatteryAlarmPreferences.isSpeechActive(this@BatteryAlarmService)) {
                                    val finishedAt = SystemClock.elapsedRealtime()
                                    val startedAt = utteranceId?.let { utteranceStartedAtMs.remove(it) }
                                    logSpeechDiagnostic(
                                        "onDone；utteranceId=$utteranceId，durationMs=${startedAt?.let { finishedAt - it } ?: -1L}，" +
                                            "finishElapsedRealtimeMs=$finishedAt，" +
                                                speechDiagnosticContext(createdEngine, utteranceId)
                                    )
                                    utteranceId?.let { utteranceDiagnosticSnapshots.remove(it) }
                                    BatteryAlarmPreferences.setSpeechPlaying(this@BatteryAlarmService, false)
                                    activeUtteranceId = null
                                    val lowLevel = batteryLowPercent
                                    val highLevel = batteryHighPercent
                                    if (lowLevel != null && highLevel != null) {
                                        refreshActiveBatteryAlarmMessage(
                                            lowLevel, highLevel, batteryPlugged,
                                            BatteryAlarmPreferences.get(this@BatteryAlarmService)
                                        )
                                    }
                                    handler.removeCallbacks(repeatSpeech)
                                    val nextRepeatDelay = BatteryAlarmPreferences.nextSpeechRepeatDelayMs(
                                        this@BatteryAlarmService
                                    )
                                    val completedKind = BatteryAlarmPreferences.getSpeechKind(this@BatteryAlarmService)
                                    val latestLow = batteryLowPercent
                                    val latestHigh = batteryHighPercent
                                    val anotherAlarmPending = latestLow != null && latestHigh != null &&
                                        hasPendingOtherAlarm(
                                            completedKind, latestLow, latestHigh, batteryPlugged,
                                            batteryTemperatureTenthsC
                                        )
                                    if (anotherAlarmPending) {
                                        // Yield after this utterance so a newly-triggered alarm is not
                                        // held behind the current alarm's long repeat schedule.
                                        BatteryAlarmPreferences.setSpeechDeferred(this@BatteryAlarmService, completedKind, true)
                                        BatteryAlarmPreferences.setSpeechActive(this@BatteryAlarmService, false)
                                        BatteryAlarmPreferences.setSpeechPlaying(this@BatteryAlarmService, false)
                                        BatteryAlarmPreferences.setSpeechMessage(this@BatteryAlarmService, "")
                                        BatteryAlarmPreferences.resetSpeechRepeatProgress(this@BatteryAlarmService)
                                        SleepMateLog.add(this@BatteryAlarmService, "检测到其他待播警报，当前警报让出播报队列")
                                        if (latestLow != null && latestHigh != null) {
                                            evaluate(latestLow, latestHigh, batteryPlugged, batteryTemperatureTenthsC)
                                        }
                                    } else if (nextRepeatDelay != null) {
                                        handler.postDelayed(repeatSpeech, nextRepeatDelay)
                                    } else {
                                        BatteryAlarmPreferences.setSpeechDismissed(this@BatteryAlarmService, completedKind, true)
                                        BatteryAlarmPreferences.setSpeechActive(this@BatteryAlarmService, false)
                                        BatteryAlarmPreferences.setSpeechPlaying(this@BatteryAlarmService, false)
                                        BatteryAlarmPreferences.clearDeferredSpeechKinds(this@BatteryAlarmService)
                                        ProtectionNotificationPublisher.publishBattery(
                                            this@BatteryAlarmService,
                                            batteryTemperatureTenthsC
                                        )
                                        SleepMateLog.add(this@BatteryAlarmService, "本轮电量语音提醒已完成，停止自动重复播报")
                                        if (latestLow != null && latestHigh != null) {
                                            evaluate(latestLow, latestHigh, batteryPlugged, batteryTemperatureTenthsC)
                                        }
                                    }
                                    ProtectionNotificationPublisher.publishBattery(
                                        this@BatteryAlarmService,
                                        batteryTemperatureTenthsC
                                    )
                                }
                            }
                        }
                        private fun finishFailedUtterance(utteranceId: String?, detail: String) {
                            logSpeechDiagnostic(
                "播报失败；utteranceId=$utteranceId，detail=$detail，" +
                    speechDiagnosticContext(createdEngine, utteranceId)
            )
            utteranceDiagnosticSnapshots.remove(utteranceId)
                            utteranceId?.let { utteranceStartedAtMs.remove(it) }
                            Log.e(TAG, detail)
                            handler.post {
                                if (!destroyed && textToSpeech === createdEngine &&
                                    utteranceId == activeUtteranceId) {
                                    activeUtteranceId = null
                                    BatteryAlarmPreferences.setSpeechPlaying(this@BatteryAlarmService, false)
                                    handler.removeCallbacks(repeatSpeech)
                                    BatteryAlarmPreferences.setSpeechActive(this@BatteryAlarmService, false)
                                    ProtectionNotificationPublisher.publishBattery(
                                        this@BatteryAlarmService,
                                        batteryTemperatureTenthsC
                                    )
                                }
                            }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            finishFailedUtterance(utteranceId, "TextToSpeech playback failed")
                        }
                        override fun onError(utteranceId: String?, errorCode: Int) {
                            finishFailedUtterance(utteranceId, "TextToSpeech playback failed: error=$errorCode")
                        }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            logSpeechDiagnostic(
                                "onStop；utteranceId=$utteranceId，interrupted=$interrupted，" +
                                    speechDiagnosticContext(createdEngine)
                            )
                            utteranceId?.let { utteranceStartedAtMs.remove(it) }
                            if (!interrupted) {
                                finishFailedUtterance(utteranceId, "TextToSpeech playback stopped unexpectedly")
                            } else {
                                handler.post {
                                    if (utteranceId == activeUtteranceId) {
                                        BatteryAlarmPreferences.setSpeechPlaying(this@BatteryAlarmService, false)
                                        ProtectionNotificationPublisher.publishBattery(
                                            this@BatteryAlarmService,
                                            batteryTemperatureTenthsC
                                        )
                                    }
                                }
                            }
                        }
                    })
                    ttsReady = true
                    if (BatteryAlarmPreferences.isSpeechActive(this)) speakSavedMessage()
                } catch (error: Exception) {
                    Log.e(TAG, "Unable to configure TextToSpeech", error)
                    ttsReady = false
                    BatteryAlarmPreferences.setSpeechActive(this, false)
                    textToSpeech = null
                    try { createdEngine.shutdown() } catch (_: Exception) {}
                }
                }
            }
            textToSpeech = createdEngine
        } catch (error: Exception) {
            Log.e(TAG, "Unable to create TextToSpeech", error)
            ttsReady = false
            BatteryAlarmPreferences.setSpeechActive(this, false)
            textToSpeech = null
        }
    }

    private fun speakSavedMessage() {
        if (!ttsReady || !BatteryAlarmPreferences.isSpeechActive(this)) return
        val message = BatteryAlarmPreferences.getSpeechMessage(this)
        if (message.isBlank()) return
        try {
            handler.removeCallbacks(repeatSpeech)
            val utteranceId = "$UTTERANCE_ID-${++utteranceSequence}"
            activeUtteranceId = utteranceId
            val utteranceSnapshot = buildBatterySpeechSnapshot(message)
            utteranceDiagnosticSnapshots[utteranceId] = utteranceSnapshot
            logSpeechDiagnostic(
                "调用speak；utteranceId=$utteranceId，messageLength=${message.length}，" +
                    "requestedRate=$SPEECH_RATE，speechActive=${BatteryAlarmPreferences.isSpeechActive(this)}，" +
                    "actualTtsText=[$message]，batterySnapshot=[$utteranceSnapshot]，" +
                    speechDiagnosticContext(utteranceId = utteranceId)
            )
            val result = textToSpeech?.speak(
                message,
                TextToSpeech.QUEUE_FLUSH,
                null,
                utteranceId
            ) ?: TextToSpeech.ERROR
            logSpeechDiagnostic("speak返回；utteranceId=$utteranceId，result=$result（SUCCESS=${TextToSpeech.SUCCESS}，ERROR=${TextToSpeech.ERROR}）")
            if (result == TextToSpeech.ERROR && activeUtteranceId == utteranceId) {
                activeUtteranceId = null
            }
            if (result == TextToSpeech.ERROR) {
                Log.e(TAG, "TextToSpeech rejected battery alarm utterance")
                handler.removeCallbacks(repeatSpeech)
                BatteryAlarmPreferences.setSpeechPlaying(this, false)
                BatteryAlarmPreferences.setSpeechActive(this, false)
            }
        } catch (error: Exception) {
            Log.e(TAG, "Unable to speak battery alarm message", error)
            if (activeUtteranceId != null) {
                activeUtteranceId = null
                BatteryAlarmPreferences.setSpeechPlaying(this, false)
                handler.removeCallbacks(repeatSpeech)
                BatteryAlarmPreferences.setSpeechActive(this, false)
            }
        }
    }

    private fun stopAlarmSpeech() {
        BatteryAlarmPreferences.setSpeechPlaying(this, false)
        BatteryAlarmPreferences.setSpeechActive(this, false)
        BatteryAlarmPreferences.setSpeechMessage(this, "")
        handler.removeCallbacks(repeatSpeech)
        BatteryAlarmPreferences.resetSpeechRepeatProgress(this)
        activeUtteranceId = null
        try { textToSpeech?.stop() } catch (_: Exception) {}
        if (BatteryAlarmPreferences.get(this).enabled) {
            ProtectionNotificationPublisher.publishBattery(this, batteryTemperatureTenthsC)
        }
    }

    private fun createChannel() {
        ProtectionNotificationPublisher.createChannel(
            this,
            CHANNEL_ID,
            "SleepMate 电量监测"
        )
    }


    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        logSpeechDiagnostic("BatteryAlarmService onDestroy；activeUtteranceId=$activeUtteranceId，ttsReady=$ttsReady")
        destroyed = true
        handler.removeCallbacks(quietHoursPoll)
        stopAlarmSpeech()
        try { textToSpeech?.shutdown() } catch (_: Exception) {}
        textToSpeech = null
        ttsReady = false
        if (receiverRegistered) {
            try { unregisterReceiver(batteryReceiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_DETACH)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(false)
        }
        ProtectionNotificationPublisher.cancelBattery(this)
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "sleepmate_battery_monitor"

        @Volatile
        private var pagerDiagnosticSnapshot: String =
            "page=unknown，screen=unknown，isScrollInProgress=unknown，targetPage=unknown"

        fun updatePagerDiagnosticSnapshot(
            page: Int,
            screen: String,
            isScrollInProgress: Boolean,
            targetPage: Int
        ) {
            val pageName = if (page == 0) "电池监测页" else if (page == 1) "首页" else "unknown"
            val targetPageName = if (targetPage == 0) "电池监测页" else if (targetPage == 1) "首页" else "unknown"
            pagerDiagnosticSnapshot =
                "page=$page($pageName)，screen=$screen，isScrollInProgress=$isScrollInProgress，" +
                    "targetPage=$targetPage($targetPageName)"
        }
        const val ACTION_STOP_CURRENT_ANNOUNCEMENT =
            "com.sleepmate.app.action.STOP_CURRENT_BATTERY_ANNOUNCEMENT"
        private const val ACTION_RECONCILE_STATE =
            "com.sleepmate.app.action.RECONCILE_BATTERY_MONITOR_STATE"
        private const val TAG = "SleepMate"
        private const val UTTERANCE_ID = "sleepmate_battery_alarm"
        private const val SPEECH_RATE = 1.1f
        private const val SPEECH_PITCH = 1.0f
        private const val QUIET_HOURS_POLL_MS = 60_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, BatteryAlarmService::class.java))
        }

        fun restoreIfEnabled(context: Context) {
            if (BatteryAlarmPreferences.get(context).enabled) start(context)
        }

        fun stopCurrentAnnouncement(context: Context) {
            if (!BatteryAlarmPreferences.isSpeechPlaying(context)) return
            val intent = Intent(context, BatteryAlarmService::class.java).apply {
                action = ACTION_STOP_CURRENT_ANNOUNCEMENT
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** Re-evaluate the latest saved thresholds against the current battery snapshot. */
        fun refreshThresholds(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, BatteryAlarmService::class.java)
            )
        }

        fun stop(context: Context) {
            // Route disable requests through the same ordered start-command queue as enables.
            // onStartCommand() checks the persisted monitorEnabled value and stops only
            // for this startId, so an older disable cannot cancel a newer enable.
            val intent = Intent(context, BatteryAlarmService::class.java).apply {
                action = ACTION_RECONCILE_STATE
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
