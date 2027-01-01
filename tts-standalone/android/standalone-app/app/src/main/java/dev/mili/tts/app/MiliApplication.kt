package dev.mili.tts.app

import android.app.Application
import android.content.Context
import dev.mili.tts.MiliTtsPlayer
import java.io.File

/**
 * The native runtime retains aligned model buffers for process lifetime.
 * Keep exactly one player for the application process; do not close it on Activity recreation.
 */
class MiliApplication : Application() {
    companion object {
        @Volatile private var player: MiliTtsPlayer? = null

        @Synchronized
        fun getOrCreatePlayer(context: Context): MiliTtsPlayer {
            player?.let { return it }
            val app = context.applicationContext
            val modelDir = File(app.filesDir, "mili-models")
            installModelsIfNeeded(app, modelDir)
            return MiliTtsPlayer(modelDir.absolutePath).also { player = it }
        }

        private fun installModelsIfNeeded(context: Context, destination: File) {
            val required = listOf(
                "trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf",
                "yomi/mili-yomi-zh-q4_1.gguf",
                "adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf",
                "adapters/mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf",
                "adapters/mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf"
            )
            if (required.all { File(destination, it).isFile && File(destination, it).length() > 0L }) return

            val staging = File(context.filesDir, "mili-models.installing")
            staging.deleteRecursively()
            check(staging.mkdirs()) { "Cannot create model staging directory" }
            try {
                required.forEach { relative ->
                    val target = File(staging, relative)
                    check(target.parentFile?.mkdirs() == true || target.parentFile?.isDirectory == true)
                    context.assets.open(relative).use { input ->
                        target.outputStream().buffered().use { output -> input.copyTo(output) }
                    }
                    check(target.isFile && target.length() > 0L) { "Model asset is empty: $relative" }
                }
                destination.deleteRecursively()
                check(staging.renameTo(destination)) { "Cannot install bundled model assets" }
            } catch (error: Throwable) {
                staging.deleteRecursively()
                throw error
            }
        }
    }
}
