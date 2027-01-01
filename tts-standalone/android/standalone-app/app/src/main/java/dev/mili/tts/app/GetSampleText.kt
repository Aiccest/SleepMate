package dev.mili.tts.app

import android.app.Activity
import android.os.Bundle
import android.speech.tts.TextToSpeech

/** Supplies a language-appropriate sample for Android's system TTS preview. */
class GetSampleText : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val language = intent.getStringExtra(TextToSpeech.Engine.EXTRA_LANGUAGE).orEmpty()
        val sample = when (language.lowercase()) {
            "eng", "en" -> "Have you ever noticed how quiet the city feels after summer rain?"
            "zho", "cmn", "zh" -> "我们的太阳系有八大行星：水星、金星、地球。"
            else -> ""
        }
        val result = if (sample.isEmpty()) TextToSpeech.LANG_NOT_SUPPORTED
            else TextToSpeech.LANG_AVAILABLE
        val data = android.content.Intent().apply {
            if (sample.isNotEmpty()) putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, sample)
        }
        setResult(result, data)
        finish()
    }
}
