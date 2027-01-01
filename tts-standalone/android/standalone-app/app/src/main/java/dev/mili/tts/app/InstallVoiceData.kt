package dev.mili.tts.app

import android.app.Activity
import android.os.Bundle

/**
 * Mili ships its voice models inside the APK, so there is no separate voice
 * data package to install. This activity is the standard TTS install-data
 * endpoint and intentionally finishes without changing anything.
 */
class InstallVoiceData : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        finish()
    }
}
