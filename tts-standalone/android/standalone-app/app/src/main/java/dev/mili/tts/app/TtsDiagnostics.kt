package dev.mili.tts.app

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small persistent diagnostic buffer so system TTS failures can be inspected on-device. */
object TtsDiagnostics {
    private const val PREFS = "mili_tts_diagnostics"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 120
    private const val MAX_CHARS = 18000

    @Synchronized
    fun record(context: Context, message: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date())
        val old = prefs.getString(KEY_ENTRIES, "").orEmpty()
        val next = (old + if (old.isEmpty()) "" else "\n" + "[$stamp] $message")
        val bounded = next.lines().takeLast(MAX_ENTRIES).joinToString("\n").takeLast(MAX_CHARS)
        prefs.edit().putString(KEY_ENTRIES, bounded).apply()
    }

    fun read(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ENTRIES, "").orEmpty()

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_ENTRIES).apply()
    }
}
