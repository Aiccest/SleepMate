package com.sleepmate.app

import android.content.Context

internal object BatteryAlarmPreferences {
    private const val PREFS = "sleepmate_battery_alarm"
    private const val LOW = "low_threshold"
    private const val HIGH = "high_threshold"
    private const val TEMPERATURE_THRESHOLD = "temperature_threshold_celsius"
    private const val TEMPERATURE_LATCHED = "temperature_latched"
    private const val MONITOR_ENABLED = "monitor_enabled"
    private const val LOW_LATCHED = "low_latched"
    private const val HIGH_LATCHED = "high_latched"
    private const val LOW_CRITICAL_LATCHED = "low_critical_latched"
    private const val HIGH_CRITICAL_LATCHED = "high_critical_latched"
    private const val SPEECH_ACTIVE = "speech_active"
    private const val SPEECH_PLAYING = "speech_playing"
    private const val SPEECH_MESSAGE = "speech_message"
    private const val SPEECH_KIND = "speech_kind"
    private const val SPEECH_DISMISSED_KIND = "speech_dismissed_kind"
    private const val SPEECH_DEFERRED_PREFIX = "speech_deferred_"
    private const val SPEECH_REPEAT_STAGE = "speech_repeat_stage"
    private const val SPEECH_REPEAT_COUNT = "speech_repeat_count"
    const val DEFAULT_LOW = 20
    const val DEFAULT_HIGH = 80
    const val DEFAULT_TEMPERATURE_THRESHOLD = 40

    private const val QUIET_ENABLED = "quiet_hours_enabled"
    private const val QUIET_START = "quiet_hours_start_minutes"
    private const val QUIET_END = "quiet_hours_end_minutes"

    fun isQuietHoursEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(QUIET_ENABLED, false)

    fun getQuietStartMinutes(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(QUIET_START, 1320).coerceIn(0, 1439)

    fun getQuietEndMinutes(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(QUIET_END, 420).coerceIn(0, 1439)

    fun setQuietHours(context: Context, enabled: Boolean, startMinutes: Int, endMinutes: Int): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(QUIET_ENABLED, enabled)
            .putInt(QUIET_START, startMinutes.coerceIn(0, 1439))
            .putInt(QUIET_END, endMinutes.coerceIn(0, 1439))
            .commit()

    fun isInQuietHours(context: Context, nowMinutes: Int): Boolean {
        if (!isQuietHoursEnabled(context)) return false
        val start = getQuietStartMinutes(context)
        val end = getQuietEndMinutes(context)
        if (start == end) return true
        return if (start < end) nowMinutes >= start && nowMinutes < end
        else nowMinutes >= start || nowMinutes < end
    }

    enum class SpeechKind { LOW, HIGH, LOW_CRITICAL, HIGH_CRITICAL, HOT, UNKNOWN }

    data class Config(val low: Int, val high: Int, val monitorEnabled: Boolean) {
        val enabled: Boolean get() = monitorEnabled
    }

    fun get(context: Context): Config {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Preserve the prior behavior for existing installs that already saved thresholds;
        // fresh installs require the user to explicitly enable battery monitoring.
        val legacyEnabled = p.contains(LOW) || p.contains(HIGH)
        // Persist the migrated value once so saving thresholds while the new switch is off
        // cannot accidentally re-enable monitoring on the next read.
        if (!p.contains(MONITOR_ENABLED)) {
            p.edit().putBoolean(MONITOR_ENABLED, legacyEnabled).commit()
        }
        return Config(
            p.getInt(LOW, DEFAULT_LOW).coerceIn(0, 100),
            p.getInt(HIGH, DEFAULT_HIGH).coerceIn(0, 100),
            p.getBoolean(MONITOR_ENABLED, false)
        )
    }

    fun setMonitorEnabled(context: Context, enabled: Boolean): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(MONITOR_ENABLED, enabled).commit()

    fun save(context: Context, low: Int, high: Int): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val oldLow = p.getInt(LOW, DEFAULT_LOW)
        val oldHigh = p.getInt(HIGH, DEFAULT_HIGH)
        val newLow = low.coerceIn(0, 100)
        val newHigh = high.coerceIn(0, 100)
        val ok = try {
            p.edit().putInt(LOW, newLow).putInt(HIGH, newHigh).commit()
        } catch (_: Exception) {
            false
        }

        if (!ok) {
            try {
                p.edit().putInt(LOW, oldLow).putInt(HIGH, oldHigh).commit()
            } catch (_: Exception) {
                // Keep the original persistence failure result.
            }
        } else {
            // Reset only the direction whose threshold changed. The other
            // direction's latch must survive unrelated settings edits.
            if (oldLow != newLow) setLowLatched(context, false)
            if (oldHigh != newHigh) setHighLatched(context, false)
        }
        return ok
    }


    fun getTemperatureThreshold(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(TEMPERATURE_THRESHOLD, DEFAULT_TEMPERATURE_THRESHOLD).coerceIn(30, 50)

    fun setTemperatureThreshold(context: Context, value: Int): Boolean {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val oldValue = getTemperatureThreshold(context)
        val newValue = value.coerceIn(30, 50)
        val saved = preferences.edit().putInt(TEMPERATURE_THRESHOLD, newValue).commit()
        if (saved && oldValue != newValue) setTemperatureLatched(context, false)
        return saved
    }

    fun isTemperatureLatched(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(TEMPERATURE_LATCHED, false)

    fun setTemperatureLatched(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(TEMPERATURE_LATCHED, value).apply()
    }

    fun isLowLatched(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(LOW_LATCHED, false)

    fun isHighLatched(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(HIGH_LATCHED, false)

    fun setLowLatched(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(LOW_LATCHED, value).apply()
    }

    fun setHighLatched(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(HIGH_LATCHED, value).apply()
    }

    fun isLowCriticalLatched(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(LOW_CRITICAL_LATCHED, false)

    fun setLowCriticalLatched(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(LOW_CRITICAL_LATCHED, value).apply()
    }

    fun isHighCriticalLatched(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(HIGH_CRITICAL_LATCHED, false)

    fun setHighCriticalLatched(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(HIGH_CRITICAL_LATCHED, value).apply()
    }

    fun isSpeechActive(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SPEECH_ACTIVE, false)

    fun setSpeechActive(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(SPEECH_ACTIVE, value).commit()
    }

    fun isSpeechPlaying(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SPEECH_PLAYING, false)

    fun setSpeechPlaying(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(SPEECH_PLAYING, value).commit()
    }

    fun getSpeechMessage(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SPEECH_MESSAGE, "") ?: ""

    fun getSpeechKind(context: Context): SpeechKind {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stored = p.getString(SPEECH_KIND, null)
        if (stored != null) return runCatching { SpeechKind.valueOf(stored) }.getOrDefault(SpeechKind.UNKNOWN)
        val legacy = p.getString(SPEECH_MESSAGE, "").orEmpty()
        val migrated = when {
            legacy.startsWith("电量不足") -> SpeechKind.LOW
            legacy.startsWith("电量已达到") -> SpeechKind.HIGH
            else -> SpeechKind.UNKNOWN
        }
        p.edit().putString(SPEECH_KIND, migrated.name).apply()
        return migrated
    }

    fun setSpeechKind(context: Context, value: SpeechKind) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SPEECH_KIND, value.name).apply()
    }

    fun getDismissedSpeechKind(context: Context): SpeechKind {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(SPEECH_DISMISSED_KIND, SpeechKind.UNKNOWN.name)
        return runCatching { SpeechKind.valueOf(stored ?: SpeechKind.UNKNOWN.name) }
            .getOrDefault(SpeechKind.UNKNOWN)
    }


    private const val SPEECH_DISMISSED_MIGRATED = "speech_dismissed_per_kind_migrated"

    @Synchronized
    private fun migrateDismissedSpeechKinds(context: Context) {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (preferences.getBoolean(SPEECH_DISMISSED_MIGRATED, false)) return
        val legacy = runCatching {
            SpeechKind.valueOf(preferences.getString(SPEECH_DISMISSED_KIND, SpeechKind.UNKNOWN.name)
                ?: SpeechKind.UNKNOWN.name)
        }.getOrDefault(SpeechKind.UNKNOWN)
        val editor = preferences.edit()
        SpeechKind.values().filter { it != SpeechKind.UNKNOWN }.forEach { kind ->
            editor.putBoolean("speech_dismissed_${kind.name.lowercase()}", legacy == kind)
        }
        editor.putBoolean(SPEECH_DISMISSED_MIGRATED, true).apply()
    }

    fun isSpeechDismissed(context: Context, kind: SpeechKind): Boolean {
        if (kind == SpeechKind.UNKNOWN) return false
        migrateDismissedSpeechKinds(context)
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("speech_dismissed_${kind.name.lowercase()}", false)
    }

    fun isSpeechDeferred(context: Context, kind: SpeechKind): Boolean {
        if (kind == SpeechKind.UNKNOWN) return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("$SPEECH_DEFERRED_PREFIX${kind.name.lowercase()}", false)
    }

    fun setSpeechDeferred(context: Context, kind: SpeechKind, deferred: Boolean) {
        if (kind == SpeechKind.UNKNOWN) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("$SPEECH_DEFERRED_PREFIX${kind.name.lowercase()}", deferred).apply()
    }

    fun clearDeferredSpeechKinds(context: Context) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        SpeechKind.values().filter { it != SpeechKind.UNKNOWN }.forEach { kind ->
            editor.putBoolean("$SPEECH_DEFERRED_PREFIX${kind.name.lowercase()}", false)
        }
        editor.apply()
    }

    fun setSpeechDismissed(context: Context, kind: SpeechKind, dismissed: Boolean) {
        if (kind == SpeechKind.UNKNOWN) return
        migrateDismissedSpeechKinds(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("speech_dismissed_${kind.name.lowercase()}", dismissed).apply()
    }

    fun setDismissedSpeechKind(context: Context, value: SpeechKind) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SPEECH_DISMISSED_KIND, value.name).apply()
    }

    fun setSpeechMessage(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SPEECH_MESSAGE, value).apply()
    }

    fun resetSpeechRepeatProgress(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(SPEECH_REPEAT_STAGE, 0)
            // The first utterance is played immediately when a round starts.
            // Count it as the first of the three plays in the initial stage.
            .putInt(SPEECH_REPEAT_COUNT, 1)
            .apply()
    }

    fun nextSpeechRepeatDelayMs(context: Context): Long? {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val delays = longArrayOf(4_000L, 8_000L, 15_000L, 30_000L, 60_000L, 120_000L)
        val stage = preferences.getInt(SPEECH_REPEAT_STAGE, 0)
        if (stage !in delays.indices) return null
        // Count includes the utterance that has just finished. The immediate
        // first utterance is initialized as count=1 when a round starts.
        val count = preferences.getInt(SPEECH_REPEAT_COUNT, 1).coerceIn(1, 3)
        if (count < 3) {
            preferences.edit().putInt(SPEECH_REPEAT_COUNT, count + 1).apply()
            return delays[stage]
        }
        if (stage == delays.lastIndex) {
            // The third playback in the final two-minute stage has finished.
            preferences.edit()
                .putInt(SPEECH_REPEAT_STAGE, delays.size)
                .putInt(SPEECH_REPEAT_COUNT, 0)
                .apply()
            return null
        }
        val nextStage = stage + 1
        preferences.edit()
            .putInt(SPEECH_REPEAT_STAGE, nextStage)
            // The next utterance, scheduled after the next stage's interval,
            // will be the first of that stage's three total plays.
            .putInt(SPEECH_REPEAT_COUNT, 1)
            .apply()
        return delays[nextStage]
    }
}
