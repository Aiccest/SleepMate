package dev.mili.tts

import android.os.Handler
import android.os.Looper
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.concurrent.Executors

/** Flutter MethodChannel adapter; model loading and synthesis never run on the UI thread. */
class MiliTtsFlutterPlugin : FlutterPlugin, MethodChannel.MethodCallHandler {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var channel: MethodChannel? = null
    private var player: MiliTtsPlayer? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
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
                        check(player == null) {
                            "Mili TTS is already initialized; dispose ends this engine session and process restart is required before reinitializing"
                        }
                        player = MiliTtsPlayer(modelDirectory)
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
                        val engine = checkNotNull(player) { "Call initialize before synthesize" }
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
                        checkNotNull(player) { "Call initialize before registerVoice" }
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
                        val exists = checkNotNull(player) { "Call initialize before hasVoice" }
                            .hasVoice(id)
                        main.post { result.success(exists) }
                    } catch (error: Throwable) {
                        replyError(result, "voice_query_failed", error)
                    }
                }
            }

            "availableVoices" -> worker.execute {
                try {
                    val voices = checkNotNull(player) { "Call initialize before availableVoices" }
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
                    player?.shutdownForProcessExit()
                    player = null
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
        worker.execute {
            runCatching { player?.shutdownForProcessExit() }
            player = null
        }
        worker.shutdown()
    }

    private fun replySuccess(result: MethodChannel.Result) {
        main.post { result.success(null) }
    }

    private fun replyError(result: MethodChannel.Result, code: String, error: Throwable) {
        main.post { result.error(code, error.message ?: error.javaClass.simpleName, null) }
    }
}
