package com.sleepmate.app

import android.content.Context

internal object BatteryAlarmPreferences {
    private const val PREFS = "sleepmate_battery_alarm"
    private const val LOW = "low_threshold"
    private const val HIGH = "high_threshold"
    private const val LOW_LATCHED = "low_latched"
    private const val HIGH_LATCHED = "high_latched"
    private const val SPEECH_ACTIVE = "speech_active"
    private const val SPEECH_MESSAGE = "speech_message"
    const val DEFAULT_LOW = 20
    const val DEFAULT_HIGH = 80

    data class Config(val low: Int, val high: Int) {
        val enabled: Boolean get() = low > 0 || high > 0
    }

    fun get(context: Context): Config {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Config(
            p.getInt(LOW, DEFAULT_LOW).coerceIn(0, 100),
            p.getInt(HIGH, DEFAULT_HIGH).coerceIn(0, 100)
        )
    }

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

    fun isSpeechActive(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(SPEECH_ACTIVE, false)

    fun setSpeechActive(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(SPEECH_ACTIVE, value).commit()
    }

    fun getSpeechMessage(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(SPEECH_MESSAGE, "") ?: ""

    fun setSpeechMessage(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(SPEECH_MESSAGE, value).apply()
    }
}
