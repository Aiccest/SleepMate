package dev.mili.tts.app

import android.app.Application
import android.content.Context
import dev.mili.tts.MiliTtsPlayer
import android.util.Log
import java.io.File

/**
 * The native runtime retains aligned model buffers for process lifetime.
 * Keep exactly one player for the application process; do not close it on Activity recreation.
 */
class MiliApplication : Application() {
    companion object {
        @Volatile private var player: MiliTtsPlayer? = null

        private const val TAG = "MiliApplication"

        @Synchronized
        fun getOrCreatePlayer(context: Context): MiliTtsPlayer {
            player?.let { return it }
            val app = context.applicationContext
            val modelDir = File(app.filesDir, "mili-models")
            installModelsIfNeeded(app, modelDir)
            val instance = MiliTtsPlayer(modelDir.absolutePath)
            restoreImportedVoices(instance, modelDir)
            player = instance
            return instance
        }

        private fun recoverImportedVoiceFiles(imported: File) {
            if (!imported.isDirectory) return
            val files = imported.listFiles()?.toList().orEmpty()

            // A marker means the adapter/name pair was not fully committed.
            files.filter { it.isFile && it.name.endsWith(".importing") }.forEach { marker ->
                val id = marker.name.removeSuffix(".importing")
                val adapter = File(imported, "$id.film.gguf")
                val displayName = File(imported, "$id.display-name")
                val adapterBackup = File(imported, "$id.film.gguf.backup")
                val nameBackup = File(imported, "$id.display-name.backup")
                // New markers record whether each target existed before import.
                // Legacy/unknown markers are handled conservatively: restore a backup
                // when present, otherwise preserve the target rather than risk data loss.
                val markerState = marker.readLines(Charsets.UTF_8)
                    .mapNotNull { line ->
                        val parts = line.split("=", limit = 2)
                        if (parts.size == 2) parts[0] to parts[1].toBooleanStrictOrNull() else null
                    }.toMap()
                val adapterExisted = markerState["adapterExisted"]
                val nameExisted = markerState["nameExisted"]

                if (adapterBackup.exists()) {
                    check(!adapter.exists() || adapter.delete()) {
                        "Cannot replace incomplete imported adapter: ${adapter.name}"
                    }
                    check(adapterBackup.renameTo(adapter)) {
                        "Cannot restore imported adapter backup: ${adapterBackup.name}"
                    }
                } else if (adapterExisted == false) {
                    check(!adapter.exists() || adapter.delete()) {
                        "Cannot remove incomplete imported adapter: ${adapter.name}"
                    }
                }

                if (nameBackup.exists()) {
                    check(!displayName.exists() || displayName.delete()) {
                        "Cannot replace incomplete imported voice name: ${displayName.name}"
                    }
                    check(nameBackup.renameTo(displayName)) {
                        "Cannot restore imported voice name backup: ${nameBackup.name}"
                    }
                } else if (nameExisted == false) {
                    check(!displayName.exists() || displayName.delete()) {
                        "Cannot remove incomplete imported voice name: ${displayName.name}"
                    }
                }
                check(marker.delete()) { "Cannot clear imported voice recovery marker: ${marker.name}" }
            }

            imported.listFiles()?.forEach { file ->
                when {
                    file.name.endsWith(".film.gguf.backup") -> {
                        val target = File(imported, file.name.removeSuffix(".backup"))
                        if (target.exists()) file.delete() else file.renameTo(target)
                    }
                    file.name.endsWith(".display-name.backup") -> {
                        val target = File(imported, file.name.removeSuffix(".backup"))
                        if (target.exists()) file.delete() else file.renameTo(target)
                    }
                    file.name.endsWith(".partial") -> file.delete()
                }
            }
        }

        private fun restoreImportedVoices(player: MiliTtsPlayer, modelDir: File) {
            val imported = File(modelDir, "adapters/imported")
            recoverImportedVoiceFiles(imported)
            imported.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".film.gguf") }
                ?.sortedBy { it.name }
                ?.forEach { adapter ->
                    val id = adapter.name.removeSuffix(".film.gguf")
                    val nameFile = File(imported, "$id.display-name")
                    try {
                        val displayName = nameFile.takeIf { it.isFile }
                            ?.readText(Charsets.UTF_8)
                            ?.take(80)
                            ?.ifBlank { null }
                            ?: id.removePrefix("custom_").replace('_', ' ')
                        player.registerVoice(id, displayName, adapter.absolutePath)
                    } catch (error: Exception) {
                        // Keep the user's file: a transient I/O/native failure is not proof of corruption.
                        Log.w(TAG, "Could not restore imported voice $id; keeping files for retry", error)
                    }
                }
        }

        private fun installModelsIfNeeded(context: Context, destination: File) {
            val backup = File(context.filesDir, "mili-models.backup")
            val staging = File(context.filesDir, "mili-models.installing")
            val required = listOf(
                "trunk/mili-tts-zh-en-v0.3.0-trunk-pn1p0-q8_0.gguf",
                "yomi/mili-yomi-zh-q4_1.gguf",
                "adapters/mili-tts-zh-en-v0.3.0-suqing-pn1p0-q8_0.film.gguf",
                "adapters/mili-tts-zh-en-v0.3.0-linxi-pn1p0-q8_0.film.gguf",
                "adapters/mili-tts-zh-en-v0.3.0-luchuan-pn1p0-q8_0.film.gguf"
            )

            // Recover an interrupted replacement before deciding whether installation is needed.
            if (!destination.exists() && backup.exists()) {
                check(backup.renameTo(destination)) { "Cannot recover previous model installation" }
            } else if (destination.exists() && backup.exists()) {
                backup.deleteRecursively()
            }
            staging.deleteRecursively()
            if (required.all { File(destination, it).isFile && File(destination, it).length() > 0L }) return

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
                val existingImports = File(destination, "adapters/imported")
                if (existingImports.isDirectory) {
                    existingImports.copyRecursively(File(staging, "adapters/imported"), overwrite = true)
                }

                // Keep the previous complete directory until the new one is in place.
                if (destination.exists()) {
                    check(destination.renameTo(backup)) { "Cannot back up existing model installation" }
                }
                try {
                    check(staging.renameTo(destination)) { "Cannot install bundled model assets" }
                } catch (installError: Throwable) {
                    if (!destination.exists() && backup.exists() && !backup.renameTo(destination)) {
                        installError.addSuppressed(IllegalStateException("Could not restore model backup at ${backup.absolutePath}"))
                    }
                    throw installError
                }
                backup.deleteRecursively()
            } catch (error: Throwable) {
                staging.deleteRecursively()
                if (!destination.exists() && backup.exists()) {
                    check(backup.renameTo(destination)) { "Installation failed and previous models could not be restored" }
                }
                throw error
            }
        }
    }
}
