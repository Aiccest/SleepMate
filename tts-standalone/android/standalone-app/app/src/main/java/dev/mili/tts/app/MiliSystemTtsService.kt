package dev.mili.tts.app

import android.media.AudioFormat
import android.util.Log
import android.speech.tts.SynthesisRequest
import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import dev.mili.tts.MiliTtsPlayer
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android system TTS adapter for the bilingual Mili zh/en model.
 *
 * The upstream readBilingual frontend detects Mandarin/English segments from
 * the supplied text. Each registered FiLM adapter is trained for the same
 * bilingual trunk, so it is valid to expose that adapter in both locales.
 */
class MiliSystemTtsService : TextToSpeechService() {
    companion object { private const val TAG = "MiliSystemTts" }
    @Volatile private var player: MiliTtsPlayer? = null
    @Volatile private var cancelled = AtomicBoolean(false)
    @Volatile private var loadedLanguage = arrayOf("zho", "CHN", "")

    private fun engine(): MiliTtsPlayer {
        player?.let { return it }
        return MiliApplication.getOrCreatePlayer(this).also { player = it }
    }

    private fun normalizedLanguage(lang: String): String = when (lang.lowercase(Locale.ROOT)) {
        "zh", "zho", "cmn" -> "zh"
        "en", "eng" -> "en"
        else -> ""
    }

    private fun normalizedRegion(language: String, country: String): String {
        val region = country.uppercase(Locale.ROOT)
        return when {
            language == "zh" && region in setOf("CN", "CHN") -> "CN"
            language == "zh" && region in setOf("TW", "TWN") -> "TW"
            language == "zh" && region in setOf("HK", "HKG") -> "HK"
            language == "en" && region in setOf("US", "USA") -> "US"
            language == "en" && region in setOf("GB", "GBR") -> "GB"
            else -> ""
        }
    }

    override fun onIsLanguageAvailable(lang: String, country: String, variant: String): Int {
        val language = normalizedLanguage(lang)
        if (language.isEmpty()) return TextToSpeech.LANG_NOT_SUPPORTED
        if (country.isBlank()) return TextToSpeech.LANG_AVAILABLE
        val region = normalizedRegion(language, country)
        if (region.isNotEmpty()) return TextToSpeech.LANG_COUNTRY_AVAILABLE
        // The bilingual trunk can synthesize the language with its default locale,
        // but do not claim that an arbitrary requested region is specifically supported.
        return TextToSpeech.LANG_AVAILABLE
    }

    override fun onLoadLanguage(lang: String, country: String, variant: String): Int {
        val availability = onIsLanguageAvailable(lang, country, variant)
        if (availability == TextToSpeech.LANG_NOT_SUPPORTED) return availability
        return try {
            val language = normalizedLanguage(lang)
            val region = normalizedRegion(language, country)
            loadedLanguage = when (language) {
                "en" -> arrayOf("eng", if (region == "GB") "GBR" else "USA", variant)
                else -> arrayOf("zho", when (region) {
                    "TW" -> "TWN"
                    "HK" -> "HKG"
                    else -> "CHN"
                }, variant)
            }
            availability
        } catch (_: Throwable) {
            TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onGetLanguage(): Array<String> = loadedLanguage.copyOf()

    /**
     * Android queries voice metadata while building its settings UI. Do not initialize
     * the native model here: copying/loading the model can block the system TTS binder.
     * Keep this list in sync with the bundled adapter assets and persisted imports.
     */
    private fun availableVoiceMetadata(): List<Pair<String, String>> {
        val result = linkedMapOf(
            "suqing" to "Suqing",
            "linxi" to "Linxi",
            "luchuan" to "Luchuan"
        )
        val imported = File(applicationContext.filesDir, "mili-models/adapters/imported")
        imported.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".film.gguf") }
            ?.sortedBy { it.name }
            ?.forEach { adapter ->
                val id = adapter.name.removeSuffix(".film.gguf")
                val display = File(imported, "$id.display-name")
                    .takeIf { it.isFile }
                    ?.readText(Charsets.UTF_8)
                    ?.take(80)
                    ?.ifBlank { null }
                    ?: id.removePrefix("custom_").replace('_', ' ')
                result[id] = display
            }
        return result.entries.map { it.key to it.value }
    }

    override fun onGetVoices(): List<Voice> = buildList {
        val locales = listOf(
            "zh-CN" to Locale.SIMPLIFIED_CHINESE,
            "zh-TW" to Locale.TRADITIONAL_CHINESE,
            "zh-HK" to Locale.Builder().setLanguage("zh").setRegion("HK").build(),
            "en-US" to Locale.US,
            "en-GB" to Locale.UK
        )
        availableVoiceMetadata().forEach { (id, _) ->
            locales.forEach { (tag, locale) ->
                add(Voice(
                    voiceName(id, tag),
                    locale,
                    Voice.QUALITY_NORMAL,
                    Voice.LATENCY_NORMAL,
                    false,
                    emptySet()
                ))
            }
        }
    }

    private fun voiceName(id: String, locale: String) = "mili-$id-$locale"

    private fun parseVoiceName(name: String?): Pair<String, String>? {
        if (name.isNullOrBlank() || !name.startsWith("mili-")) return null
        val suffix = listOf("-zh-CN", "-zh-TW", "-zh-HK", "-en-US", "-en-GB")
            .firstOrNull(name::endsWith) ?: return null
        val id = name.removePrefix("mili-").removeSuffix(suffix)
        return id.takeIf { it.isNotBlank() }?.let { it to suffix }
    }

    /**
     * Voice names are engine-defined identifiers (for example, mili-suqing-zh-CN),
     * not BCP-47 language tags. Validate them against the lightweight metadata list
     * instead of TextToSpeechService's default locale-based implementation.
     */
    override fun onIsValidVoiceName(voiceName: String): Int {
        val parsed = parseVoiceName(voiceName) ?: return TextToSpeech.ERROR
        val availableIds = availableVoiceMetadata().map { it.first }.toSet()
        return if (parsed.first in availableIds) {
            TextToSpeech.SUCCESS
        } else {
            TextToSpeech.ERROR
        }
    }

    override fun onLoadVoice(voiceName: String): Int {
        // TextToSpeech.setLanguage() calls loadVoice() synchronously before enabling
        // language-dependent controls. Do not initialize/copy the native model here:
        // validate against the lightweight voice registry and defer native startup
        // until onSynthesizeText(). Synthesis still checks engine().hasVoice() before
        // invoking the native synthesizer, so stale or invalid adapters fail safely.
        val parsed = parseVoiceName(voiceName) ?: return TextToSpeech.ERROR
        val availableIds = availableVoiceMetadata().map { it.first }.toSet()
        return if (parsed.first in availableIds) {
            TextToSpeech.SUCCESS
        } else {
            TextToSpeech.ERROR
        }
    }

    override fun onGetDefaultVoiceNameFor(lang: String, country: String, variant: String): String {
        val language = normalizedLanguage(lang)
        val region = normalizedRegion(language, country)
        val locale = when (language) {
            "en" -> if (region == "GB") "en-GB" else "en-US"
            else -> when (region) {
                "TW" -> "zh-TW"
                "HK" -> "zh-HK"
                else -> "zh-CN"
            }
        }
        val prefs = getSharedPreferences("mili_tts_settings", MODE_PRIVATE)
        val preferred = prefs.getString("voice_id", "suqing") ?: "suqing"
        val available = availableVoiceMetadata().map { it.first }.toSet()
        val id = preferred.takeIf { it in available } ?: "suqing"
        return voiceName(id, locale)
    }

    override fun onStop() {
        cancelled.set(true)
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val requestInfo = "收到系统试听请求：textLength=${request.text?.length ?: 0}, language=${request.language}, country=${request.country}, rate=${request.speechRate}, pitch=${request.pitch}, voice=${request.voiceName}"
        Log.i(TAG, requestInfo)
        cancelled = AtomicBoolean(false)
        var started = false
        var streamFailed = false
        var sampleRate = 0
        var chunkCount = 0
        var totalPcmBytes = 0L
        try {
            val text = request.text.orEmpty()
            if (text.isBlank()) {
                callback.error()
                return
            }

            val requestedVoice = parseVoiceName(request.voiceName)
            // Some OEM engines omit SynthesisRequest.language when a Voice was selected.
            // Prefer the explicit voice locale, then the request locale, then loaded language.
            val voiceLanguage = when {
                requestedVoice?.second?.startsWith("-en-") == true -> "en"
                requestedVoice?.second?.startsWith("-zh-") == true -> "zh"
                else -> ""
            }
            val language = voiceLanguage.ifEmpty {
                normalizedLanguage(request.language.orEmpty()).ifEmpty {
                    normalizedLanguage(loadedLanguage[0])
                }
            }
            if (language.isEmpty()) {
                callback.error()
                return
            }

            val voiceId = requestedVoice?.first ?: getSharedPreferences(
                "mili_tts_settings", MODE_PRIVATE
            ).getString("voice_id", "suqing") ?: "suqing"
            if (!engine().hasVoice(voiceId)) {
                Log.e(TAG, "Requested voice is not registered: $voiceId")
                callback.error()
                return
            }

            // Android's neutral rate/pitch is 100. Mili accepts 1.0 as the
            // neutral speed override and a zero pitch shift.
            val speechRate = request.speechRate.coerceIn(1, 400)
            val pitch = request.pitch.coerceIn(1, 400)
            val speed = speechRate / 100f
            val pitchShift = (pitch - 100) / 100f

            engine().synthesizeTo(
                text,
                voiceId,
                consumer = { samples, rate ->
                    if (cancelled.get()) {
                        streamFailed = true
                        return@synthesizeTo 1
                    }
                    if (rate <= 0 || samples.isEmpty()) {
                        streamFailed = true
                        return@synthesizeTo 1
                    }
                    if (!started) {
                        sampleRate = rate
                        Log.i(TAG, "Starting PCM output: sampleRate=$rate, voice=$voiceId, language=$language")
                        val result = callback.start(rate, AudioFormat.ENCODING_PCM_16BIT, 1)
                        if (result != TextToSpeech.SUCCESS) {
                            Log.e(TAG, "SynthesisCallback.start failed: $result")
                            streamFailed = true
                            return@synthesizeTo 1
                        }
                        started = true
                    }
                    if (rate != sampleRate) {
                        streamFailed = true
                        return@synthesizeTo 1
                    }

                    val pcm16 = ByteArray(samples.size * 2)
                    for (i in samples.indices) {
                        val value = samples[i].coerceIn(-1f, 1f)
                        val scaled = (value * if (value < 0f) 32768f else 32767f).toInt()
                        pcm16[i * 2] = (scaled and 0xff).toByte()
                        pcm16[i * 2 + 1] = ((scaled ushr 8) and 0xff).toByte()
                    }
                    // Android's SynthesisCallback rejects buffers larger than its
                    // advertised maximum (commonly 8 KiB). Native synthesis may emit
                    // a much larger PCM block, so forward it in bounded, 16-bit-aligned slices.
                    val advertisedMax = callback.maxBufferSize.coerceAtLeast(2)
                    val maxChunkBytes = minOf(advertisedMax, 8192).let { it - (it % 2) }
                    var offset = 0
                    while (offset < pcm16.size) {
                        if (cancelled.get()) {
                            streamFailed = true
                            return@synthesizeTo 1
                        }
                        val length = minOf(maxChunkBytes, pcm16.size - offset)
                        val audioResult = callback.audioAvailable(pcm16, offset, length)
                        if (audioResult != TextToSpeech.SUCCESS) {
                            Log.e(TAG, "SynthesisCallback.audioAvailable failed: $audioResult, offset=$offset, bytes=$length, totalBytes=${pcm16.size}, maxBuffer=$advertisedMax")
                            streamFailed = true
                            return@synthesizeTo 1
                        }
                        offset += length
                        chunkCount += 1
                        totalPcmBytes += length
                    }
                    0
                },
                speed = speed,
                pitchShift = pitchShift
            )
            if (cancelled.get() || streamFailed) {
                Log.e(TAG, "Synthesis ended unsuccessfully: cancelled=${cancelled.get()}, streamFailed=$streamFailed")
                callback.error()
            } else if (started) {
                Log.i(TAG, "Synthesis completed successfully: sampleRate=$sampleRate")
                callback.done()
            } else {
                Log.e(TAG, "Synthesis produced no audio chunks")
                callback.error()
            }
        } catch (error: Throwable) {
            Log.e(TAG, "Synthesis failed with exception", error)
            runCatching { callback.error() }
        }
    }
}
