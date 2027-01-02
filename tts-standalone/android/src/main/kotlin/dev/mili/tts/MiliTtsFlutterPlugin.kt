package dev.mili.tts

import android.os.Handler
import android.os.Looper
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

/** Flutter MethodChannel adapter; model loading and synthesis never run on the UI thread. */
class MiliTtsFlutterPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    companion object {
        // Native model buffers are process-scoped. A FlutterEngine detach is not
        // process teardown, so keep the player alive across engine recreation.
        private val processLock = Any()
        @Volatile private var processPlayer: MiliTtsPlayer? = null
        @Volatile private var processModelDirectory: String? = null
        @Volatile private var processDisposed = false
    }

    @Volatile private var worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var channel: MethodChannel? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        if (worker.isShutdown) worker = Executors.newSingleThreadExecutor()
        channel = MethodChannel(binding.binaryMessenger, "dev.mili.tts/methods").also {
            it.setMethodCallHandler(this)
        }
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "initialize" -> {
                val modelDirectory = call.argument<String>("modelDirectory")
                if (modelDirectory.isNullOrBlank()) {
                    result.error("invalid_argument", "modelDirectory is required", null)
                    return
                }
                worker.execute {
                    try {
                        synchronized(processLock) {
                            check(!processDisposed) {
                                "Mili TTS was disposed; restart the Android process before initializing again"
                            }
                            val existing = processPlayer
                            if (existing != null) {
                                check(processModelDirectory == modelDirectory) {
                                    "Mili TTS is already initialized with a different model directory"
                                }
                            } else {
                                processPlayer = MiliTtsPlayer(modelDirectory)
                                processModelDirectory = modelDirectory
                            }
                        }
                        replySuccess(result)
                    } catch (error: Throwable) {
                        replyError(result, "initialize_failed", error)
                    }
                }
            }

            "synthesize" -> {
                val text = call.argument<String>("text")
                val voiceId = call.argument<String>("voiceId")
                if (text.isNullOrBlank() || voiceId.isNullOrBlank()) {
                    result.error("invalid_argument", "text and voiceId are required", null)
                    return
                }
                val speed = call.argument<Number>("speed")?.toFloat() ?: 0f
                val pitch = call.argument<Number>("pitchShift")?.toFloat() ?: 0f
                val seed = call.argument<Number>("seed")?.toInt() ?: 0
                worker.execute {
                    try {
                        val engine = checkNotNull(processPlayer) { "Call initialize before synthesize" }
                        engine.synthesize(text, voiceId, speed, pitch, seed)
                        replySuccess(result)
                    } catch (error: Throwable) {
                        replyError(result, "synthesis_failed", error)
                    }
                }
            }

            "registerVoice" -> {
                val id = call.argument<String>("id")
                val displayName = call.argument<String>("displayName")
                val adapterPath = call.argument<String>("adapterPath")
                if (id.isNullOrBlank() || displayName.isNullOrBlank() || adapterPath.isNullOrBlank()) {
                    result.error("invalid_argument", "id, displayName and adapterPath are required", null)
                    return
                }
                worker.execute {
                    try {
                        checkNotNull(processPlayer) { "Call initialize before registerVoice" }
                            .registerVoice(id, displayName, adapterPath)
                        replySuccess(result)
                    } catch (error: Throwable) {
                        replyError(result, "register_voice_failed", error)
                    }
                }
            }

            "hasVoice" -> {
                val id = call.argument<String>("id")
                if (id.isNullOrBlank()) {
                    result.error("invalid_argument", "id is required", null)
                    return
                }
                worker.execute {
                    try {
                        val exists = checkNotNull(processPlayer) { "Call initialize before hasVoice" }
                            .hasVoice(id)
                        main.post { result.success(exists) }
                    } catch (error: Throwable) {
                        replyError(result, "voice_query_failed", error)
                    }
                }
            }

            "availableVoices" -> worker.execute {
                try {
                    val voices = checkNotNull(processPlayer) { "Call initialize before availableVoices" }
                        .availableVoices()
                    main.post {
                        result.success(voices.map { mapOf(
                            "id" to it.id,
                            "displayName" to it.displayName,
                            "builtIn" to it.builtIn
                        ) })
                    }
                } catch (error: Throwable) {
                    replyError(result, "voice_list_failed", error)
                }
            }

            "dispose" -> worker.execute {
                try {
                    synchronized(processLock) {
                        if (!processDisposed) {
                            processPlayer?.shutdownForProcessExit()
                            // Native model buffers and the one-init guard are process-scoped.
                            // Keep the terminal state visible; do not pretend re-init is possible.
                            processDisposed = true
                        }
                    }
                    replySuccess(result)
                } catch (error: Throwable) {
                    replyError(result, "dispose_failed", error)
                }
            }

            else -> result.notImplemented()
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        channel?.setMethodCallHandler(null)
        channel = null
        // A FlutterEngine can be detached and recreated while the Android process
        // remains alive. Do not destroy process-scoped native state here; queued
        // work is allowed to finish, and a newly attached plugin reuses the player.
        worker.shutdown()
    }

    private fun replySuccess(result: MethodChannel.Result) {
        main.post { result.success(null) }
    }

    private fun replyError(result: MethodChannel.Result, code: String, error: Throwable) {
        main.post { result.error(code, error.message ?: error.javaClass.simpleName, null) }
    }
}
