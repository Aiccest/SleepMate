package dev.mili.tts.app

import android.app.Activity
import android.os.Bundle
import android.speech.tts.TextToSpeech

/**
 * Reports the languages bundled in this APK to Android's TTS data checker.
 * Android expects ISO-639-3 language codes here.
 */
class CheckVoiceData : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = intentResult()
        setResult(TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, result)
        finish()
    }

    private fun intentResult() = android.content.Intent().apply {
        putStringArrayListExtra(
            TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES,
            arrayListOf("zho", "eng")
        )
        putStringArrayListExtra(
            TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
            arrayListOf()
        )
    }
}
