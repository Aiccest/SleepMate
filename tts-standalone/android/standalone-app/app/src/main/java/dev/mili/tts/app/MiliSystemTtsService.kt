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

    /**
     * TextToSpeechService supplies ISO-3 language and country codes here
     * (for example zho/CHN and eng/USA), not the ISO-2 codes used by Locale tags.
     * Accept both forms because some vendor implementations pass ISO-2 values.
     */
    override fun onIsLanguageAvailable(lang: String, country: String, variant: String): Int {
        val language = lang.lowercase(Locale.ROOT)
        val region = country.uppercase(Locale.ROOT)
        val languageSupported = when (language) {
            "zh", "zho", "cmn" -> true
            "en", "eng" -> true
            else -> false
        }
        if (!languageSupported) return TextToSpeech.LANG_NOT_SUPPORTED

        if (region.isBlank()) return TextToSpeech.LANG_AVAILABLE

        val regionSupported = when (language) {
            "zh", "zho", "cmn" -> region in setOf("CN", "CHN", "TW", "TWN", "HK", "HKG")
            "en", "eng" -> region in setOf("US", "USA", "GB", "GBR")
            else -> false
        }
        return if (regionSupported) TextToSpeech.LANG_COUNTRY_AVAILABLE
        else TextToSpeech.LANG_AVAILABLE
    }

    override fun onLoadLanguage(lang: String, country: String, variant: String): Int {
        val availability = onIsLanguageAvailable(lang, country, variant)
        if (availability == TextToSpeech.LANG_NOT_SUPPORTED) return availability
        return try {
            engine()
            availability
        } catch (_: Throwable) {
            TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    // ISO-3 codes are required by the legacy TextToSpeechService contract.
    override fun onGetLanguage(): Array<String> = arrayOf("zho", "CHN", "")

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
        return if (lang.equals("en", true) || lang.equals("eng", true)) {
            "mili-suqing-en-US"
        } else {
            "mili-suqing-zh-CN"
        }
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
