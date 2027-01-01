package dev.mili.tts.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech

/**
 * Returns the engine preview sentence. Mili's bundled model is bilingual,
 * so the sample deliberately exercises both Mandarin and English.
 */
class GetSampleText : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sample = "你好，欢迎使用 Mili TTS。Hello, welcome to Mili text to speech."
        val result = Intent().apply {
            putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, sample)
        }
        setResult(TextToSpeech.LANG_AVAILABLE, result)
        finish()
    }
}
