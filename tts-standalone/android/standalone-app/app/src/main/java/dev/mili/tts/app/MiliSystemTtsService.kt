package dev.mili.tts.app

import android.media.AudioFormat
import android.speech.tts.SynthesisRequest
import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import dev.mili.tts.MiliTtsPlayer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android system TTS engine adapter. The same process-scoped Mili runtime is shared
 * with the standalone UI; PCM is forwarded to the system synthesis callback.
 */
class MiliSystemTtsService : TextToSpeechService() {
    @Volatile private var player: MiliTtsPlayer? = null
    @Volatile private var cancelled = AtomicBoolean(false)

    private fun engine(): MiliTtsPlayer {
        player?.let { return it }
        return MiliApplication.getOrCreatePlayer(this).also { player = it }
    }

    override fun onIsLanguageAvailable(lang: String, country: String, variant: String): Int {
        if (lang.equals("zh", true) || lang.equals("cmn", true)) {
            return if (country.isBlank() || country.equals("CN", true) ||
                country.equals("TW", true) || country.equals("HK", true)) {
                TextToSpeech.LANG_COUNTRY_AVAILABLE
            } else TextToSpeech.LANG_AVAILABLE
        }
        if (lang.equals("en", true)) {
            return if (country.isBlank() || country.equals("US", true) ||
                country.equals("GB", true)) TextToSpeech.LANG_COUNTRY_AVAILABLE
            else TextToSpeech.LANG_AVAILABLE
        }
        return TextToSpeech.LANG_NOT_SUPPORTED
    }

    override fun onLoadLanguage(lang: String, country: String, variant: String): Int {
        return try {
            engine()
            onIsLanguageAvailable(lang, country, variant)
        } catch (_: Throwable) {
            TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onGetLanguage(): Array<String> = arrayOf("zh", "CN", "")

    override fun onGetVoices(): List<Voice> {
        val voices = runCatching { engine().availableVoices() }.getOrDefault(emptyList())
        return voices.flatMap { voice ->
            listOf(
                Voice("mili-${voice.id}-zh-CN", Locale.SIMPLIFIED_CHINESE,
                    Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, emptySet()),
                Voice("mili-${voice.id}-en-US", Locale.US,
                    Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, emptySet())
            )
        }
    }

    override fun onLoadVoice(voiceName: String): Int {
        val id = voiceName.removePrefix("mili-").removeSuffix("-zh-CN").removeSuffix("-en-US")
        return try {
            if (engine().hasVoice(id)) TextToSpeech.SUCCESS else TextToSpeech.ERROR
        } catch (_: Throwable) {
            TextToSpeech.ERROR
        }
    }

    override fun onGetDefaultVoiceNameFor(lang: String, country: String, variant: String): String {
        return if (lang.equals("en", true)) "mili-suqing-en-US" else "mili-suqing-zh-CN"
    }

    override fun onStop() {
        cancelled.set(true)
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        cancelled = AtomicBoolean(false)
        var started = false
        var sampleRate = 0
        try {
            val text = request.text.orEmpty()
            if (text.isBlank()) {
                callback.error()
                return
            }
            val requested = request.voiceName?.removePrefix("mili-")?.removeSuffix("-zh-CN")?.removeSuffix("-en-US")
            val voiceId = requested?.takeIf { id ->
                runCatching { engine().hasVoice(id) }.getOrDefault(false)
            } ?: "suqing"

            engine().synthesizeTo(text, voiceId, consumer = { samples, rate ->
                if (cancelled.get()) return@synthesizeTo 1
                if (rate <= 0 || samples.isEmpty()) return@synthesizeTo 1
                if (!started) {
                    sampleRate = rate
                    val result = callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1)
                    if (result != TextToSpeech.SUCCESS) return@synthesizeTo 1
                    started = true
                }
                if (rate != sampleRate) return@synthesizeTo 1

                val pcm16 = ByteArray(samples.size * 2)
                for (i in samples.indices) {
                    val value = samples[i].coerceIn(-1f, 1f)
                    val scaled = (value * if (value < 0f) 32768f else 32767f).toInt()
                    pcm16[i * 2] = (scaled and 0xff).toByte()
                    pcm16[i * 2 + 1] = ((scaled ushr 8) and 0xff).toByte()
                }
                callback.audioAvailable(pcm16, 0, pcm16.size)
            })
            if (cancelled.get()) callback.error()
            else if (started) callback.done()
            else callback.error()
        } catch (_: Throwable) {
            callback.error()
        }
    }
}
