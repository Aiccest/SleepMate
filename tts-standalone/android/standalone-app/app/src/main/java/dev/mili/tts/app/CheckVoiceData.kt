package dev.mili.tts.app

import android.app.Activity
import android.os.Bundle
import android.speech.tts.TextToSpeech

/**
 * Reports the languages bundled in this APK to Android's TTS data checker.
 * Android compares these entries against the engine's ISO-639-3 language
 * and ISO-3166 alpha-3 country pair returned by onGetLanguage().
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
            arrayListOf("zho-CHN", "zho-TWN", "zho-HKG", "eng-USA", "eng-GBR")
        )
        putStringArrayListExtra(
            TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
            arrayListOf()
        )
    }
}
