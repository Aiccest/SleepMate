package dev.mili.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

data class MiliVoiceInfo(val id: String, val displayName: String, val builtIn: Boolean)

/**
 * Minimal Android AudioTrack host for the standalone Mili TTS runtime.
 *
 * Call [synthesize] from a worker thread: synthesis and blocking AudioTrack writes
 * run on the calling thread. Model files must be present in the supplied directory.
 */
class MiliTtsPlayer(modelDirectory: String) {
    companion object {
        // The pinned upstream runtime retains aligned model buffers for process lifetime.
        // Never create a second engine in this process, even after close() or failed init.
        private val processEngineClaimed = AtomicBoolean(false)
    }

    private var handle: Long
    private var track: AudioTrack? = null
    private var framesWritten = 0L
    private var activeSampleRate = 0
    private var closed = false
    @Volatile private var chunkConsumer: ((FloatArray, Int) -> Int)? = null

    init {
        System.loadLibrary("mili_tts_standalone")
        System.loadLibrary("mili_tts_jni")
        check(processEngineClaimed.compareAndSet(false, true)) {
            "Mili TTS supports one engine initialization attempt per process; restart the process to initialize again"
        }
        handle = nativeCreate(modelDirectory)
        check(handle != 0L) { "native Mili TTS engine creation returned a null handle" }
    }

    @Synchronized
    fun synthesize(
        text: String,
        voiceId: String,
        speed: Float = 0f,
        pitchShift: Float = 0f,
        seed: Int = 0
    ) {
        check(!closed) { "MiliTtsPlayer is closed" }
        require(text.isNotBlank()) { "text must not be blank" }
        require(voiceId.isNotBlank()) { "voiceId must not be blank" }
        try {
            nativeSynthesize(handle, text, voiceId, speed, pitchShift, seed)
        } finally {
            drainAndReleaseTrack()
        }
    }

    /** Synthesize into a caller-provided PCM sink, e.g. Android's system TTS callback. */
    @Synchronized
    fun synthesizeTo(
        text: String,
        voiceId: String,
        consumer: (FloatArray, Int) -> Int,
        speed: Float = 0f,
        pitchShift: Float = 0f,
        seed: Int = 0
    ) {
        check(!closed) { "MiliTtsPlayer is closed" }
        require(text.isNotBlank()) { "text must not be blank" }
        require(voiceId.isNotBlank()) { "voiceId must not be blank" }
        check(chunkConsumer == null) { "another PCM consumer is already active" }
        chunkConsumer = consumer
        try {
            nativeSynthesize(handle, text, voiceId, speed, pitchShift, seed)
        } finally {
            chunkConsumer = null
            drainAndReleaseTrack()
        }
    }

    /** Called synchronously by the native sentence-streaming callback. */
    @Suppress("unused")
    private fun onAudioChunk(samples: FloatArray, sampleRate: Int): Int {
        if (closed || samples.isEmpty() || sampleRate <= 0) return 1
        chunkConsumer?.let { sink -> return sink(samples, sampleRate) }
        if (samples.any { !it.isFinite() }) return 1
        if (activeSampleRate != 0 && activeSampleRate != sampleRate) return 1
        val output = track ?: createTrack(sampleRate).also {
            track = it
            activeSampleRate = sampleRate
        }
        var offset = 0
        while (offset < samples.size) {
            val written = output.write(
                samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING
            )
            if (written <= 0) return 1
            offset += written
            framesWritten += written.toLong()
        }
        return 0
    }

    private fun createTrack(sampleRate: Int): AudioTrack {
        framesWritten = 0L
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val minimum = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        check(minimum > 0) { "AudioTrack does not support ${sampleRate}Hz float mono PCM" }
        val output = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minimum, sampleRate / 2 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (output.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { output.release() }
            error("AudioTrack initialization failed for ${sampleRate}Hz float mono PCM")
        }
        try {
            output.play()
            return output
        } catch (error: Throwable) {
            runCatching { output.release() }
            throw error
        }
    }

    /** Wait until every accepted frame has left AudioTrack's playback buffer. */
    private fun drainAndReleaseTrack() {
        val output = track ?: run {
            framesWritten = 0L
            activeSampleRate = 0
            return
        }
        try {
            val expectedFrames = framesWritten
            val timeoutMs = maxOf(5_000L, expectedFrames * 1_000L / activeSampleRate + 5_000L)
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            // A single synthesis is far shorter than the ~49.7-hour 32-bit frame-counter
            // wrap interval at 24 kHz. Keep the signed counter simple and detect a
            // stalled/invalid track instead of pretending to unwrap a full counter.
            var lastHead = output.playbackHeadPosition
            var lastProgressAt = SystemClock.elapsedRealtime()
            while (output.playbackHeadPosition.toLong() < expectedFrames) {
                val now = SystemClock.elapsedRealtime()
                val head = output.playbackHeadPosition
                check(output.state == AudioTrack.STATE_INITIALIZED &&
                    output.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    "AudioTrack stopped before playback drained"
                }
                if (head != lastHead) {
                    lastHead = head
                    lastProgressAt = now
                } else {
                    check(now - lastProgressAt < 1_000L) {
                        "AudioTrack playback head stalled before drain completed"
                    }
                }
                check(now < deadline) { "Timed out waiting for AudioTrack playback to drain" }
                SystemClock.sleep(5)
            }
        } finally {
            try {
                runCatching { output.stop() }
                runCatching { output.release() }
            } finally {
                track = null
                framesWritten = 0L
                activeSampleRate = 0
            }
        }
    }

    /** Terminal native teardown. The process cannot initialize another engine afterward. */
    fun shutdownForProcessExit() {
        synchronized(this) {
            if (closed) return
            closed = true
            val output = track
            track = null
            framesWritten = 0L
            activeSampleRate = 0
            if (output != null) {
                runCatching { output.stop() }
                runCatching { output.release() }
            }
            val engineHandle = handle
            handle = 0L
            nativeDestroy(engineHandle)
        }
    }

    @Synchronized
    fun registerVoice(id: String, displayName: String, adapterPath: String) {
        check(!closed) { "MiliTtsPlayer is closed" }
        require(id.isNotBlank() && displayName.isNotBlank() && adapterPath.isNotBlank())
        nativeRegisterVoice(handle, id, displayName, adapterPath)
    }

    @Synchronized
    fun hasVoice(id: String): Boolean {
        check(!closed) { "MiliTtsPlayer is closed" }
        return nativeHasVoice(handle, id)
    }

    @Synchronized
    fun availableVoices(): List<MiliVoiceInfo> {
        check(!closed) { "MiliTtsPlayer is closed" }
        return nativeAvailableVoices(handle).map { row ->
            MiliVoiceInfo(row[0], row[1], row[2].toBoolean())
        }
    }

    private external fun nativeRegisterVoice(handle: Long, id: String, displayName: String, adapterPath: String)
    private external fun nativeHasVoice(handle: Long, id: String): Boolean
    private external fun nativeAvailableVoices(handle: Long): Array<Array<String>>
    private external fun nativeCreate(modelDirectory: String): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeSynthesize(
        handle: Long, text: String, voiceId: String,
        speed: Float, pitchShift: Float, seed: Int
    )
}
