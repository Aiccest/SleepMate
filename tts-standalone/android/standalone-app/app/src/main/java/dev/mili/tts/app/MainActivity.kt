package dev.mili.tts.app

import androidx.activity.ComponentActivity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.ScrollView
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var textInput: EditText
    private lateinit var voicePicker: Spinner
    private lateinit var status: TextView
    private lateinit var speakButton: Button
    private lateinit var importButton: Button
    private var voices = listOf("suqing", "linxi", "luchuan")

    private val adapterPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importAdapter(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        refreshVoices()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        root.addView(TextView(this).apply {
            text = "Mili TTS"
            textSize = 28f
        }, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(TextView(this).apply {
            text = "离线中文 · English · 中英混合语音"
            textSize = 14f
        }, match(ViewGroup.LayoutParams.WRAP_CONTENT))


        root.addView(label("支持语言"), match(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(TextView(this).apply {
            text = "中文（普通话） · English\n中英混合文本由双语前端自动识别"
            textSize = 14f
        }, match(ViewGroup.LayoutParams.WRAP_CONTENT))

        voicePicker = Spinner(this).apply {
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    val selectedVoice = voices.getOrNull(position) ?: return
                    getSharedPreferences("mili_tts_settings", MODE_PRIVATE).edit()
                        .putString("voice_id", selectedVoice)
                        .apply()
                    status.text = "系统默认音色已设为：$selectedVoice"
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        root.addView(label("音色"), match(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(voicePicker, match(ViewGroup.LayoutParams.WRAP_CONTENT))

        textInput = EditText(this).apply {
            hint = "输入要朗读的文字…"
            minLines = 5
            maxLines = 12
            gravity = Gravity.TOP
            setText("你好，欢迎使用 Mili TTS。Hello, welcome.")
        }
        root.addView(label("文本"), match(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(textInput, ViewGroup.LayoutParams.MATCH_PARENT.let {
            LinearLayout.LayoutParams(it, 0, 1f)
        })

        speakButton = Button(this).apply {
            text = "生成并播放"
            setOnClickListener { speak() }
        }
        root.addView(speakButton, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        importButton = Button(this).apply {
            text = "导入兼容 FiLM 音色"
            setOnClickListener { adapterPicker.launch(arrayOf("application/octet-stream", "*/*")) }
        }
        root.addView(importButton, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(Button(this).apply {
            text = "系统 TTS 诊断 / 查看日志"
            setOnClickListener { showDiagnostics() }
        }, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        status = TextView(this).apply {
            text = "首次启动将从 APK 安装离线模型。"
            textSize = 13f
        }
        root.addView(status, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
    }

    private fun showDiagnostics() {
        val content = TtsDiagnostics.read(this).ifBlank {
            "目前还没有系统 TTS 试听记录。\n\n请先清空（如有旧记录），然后打开手机系统的「文字转语音输出」设置，选择 Mili TTS 并点击试听，再回到这里查看。"
        }
        val textView = TextView(this).apply {
            text = content
            textSize = 13f
            setTextIsSelectable(true)
            setPadding(24, 16, 24, 16)
        }
        val scroll = ScrollView(this).apply { addView(textView) }
        AlertDialog.Builder(this)
            .setTitle("系统 TTS 诊断记录")
            .setView(scroll)
            .setPositiveButton("复制全部") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Mili TTS diagnostics", TtsDiagnostics.read(this)))
            }
            .setNeutralButton("清空记录") { _, _ ->
                TtsDiagnostics.clear(this)
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun label(value: String) = TextView(this).apply {
        text = value
        textSize = 16f
        setPadding(0, 18, 0, 6)
    }

    private fun match(height: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, height
    )

    private fun speak() {
        val spokenText = textInput.text.toString()
        if (spokenText.isBlank()) {
            status.text = "请先输入要朗读的文本。"
            return
        }
        val voice = voices.getOrNull(voicePicker.selectedItemPosition) ?: "suqing"
        getSharedPreferences("mili_tts_settings", MODE_PRIVATE).edit()
            .putString("voice_id", voice)
            .apply()
        setBusy(true, "正在加载双语模型并生成语音…")
        worker.execute {
            try {
                MiliApplication.getOrCreatePlayer(this).synthesize(spokenText, voice)
                runOnUiThread { setBusy(false, "播放完成。") }
            } catch (error: Throwable) {
                runOnUiThread { setBusy(false, "生成失败：${error.message ?: error.javaClass.simpleName}") }
            }
        }
    }

    private fun refreshVoices(selectId: String? = null) {
        setBusy(true, "正在准备离线音色…")
        worker.execute {
            try {
                val available = MiliApplication.getOrCreatePlayer(this).availableVoices()
                val ids = available.map { it.id }
                runOnUiThread {
                    voices = ids
                    voicePicker.adapter = ArrayAdapter(
                        this, android.R.layout.simple_spinner_dropdown_item,
                        available.map { "${it.displayName} (${it.id})" }
                    )
                    val preferredId = selectId
                        ?: getSharedPreferences("mili_tts_settings", MODE_PRIVATE)
                            .getString("voice_id", "suqing")
                    val index = ids.indexOf(preferredId)
                    if (index >= 0) {
                        voicePicker.setSelection(index)
                    } else if (ids.isNotEmpty()) {
                        voicePicker.setSelection(0)
                    }
                    val activeId = ids.getOrNull(voicePicker.selectedItemPosition) ?: "未知"
                    setBusy(false, "离线引擎就绪 · 系统默认音色：$activeId · ${available.size} 个音色")
                }
            } catch (error: Throwable) {
                runOnUiThread { setBusy(false, "模型初始化失败：${error.message ?: error.javaClass.simpleName}。若此前初始化失败，请完全退出应用后重新启动。") }
            }
        }
    }

    private fun importAdapter(uri: Uri) {
        setBusy(true, "正在导入音色适配器…")
        worker.execute {
            try {
                val player = MiliApplication.getOrCreatePlayer(this)
                val name = queryDisplayName(uri).substringBeforeLast('.').take(80).ifBlank { "custom-voice" }
                val id = "custom_" + name.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
                require(id.length > 7) { "文件名无法生成有效音色 ID" }
                require(!player.hasVoice(id)) { "该音色 ID 已存在，请重命名适配器文件后再导入" }
                val adapterDir = File(filesDir, "mili-models/adapters/imported").apply { mkdirs() }
                val target = File(adapterDir, "$id.film.gguf")
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "无法读取所选文件" }
                    target.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 64L * 1024L * 1024L) { "适配器文件超过 64 MiB 限制" }
                            output.write(buffer, 0, count)
                        }
                        require(total > 0L) { "适配器文件为空" }
                    }
                }
                File(adapterDir, "$id.display-name").writeText(name, Charsets.UTF_8)
                try {
                    player.registerVoice(id, name, target.absolutePath)
                } catch (error: Throwable) {
                    target.delete()
                    File(adapterDir, "$id.display-name").delete()
                    throw error
                }
                runOnUiThread {
                    setBusy(false, "已导入音色：$name")
                    refreshVoices(id)
                }
            } catch (error: Throwable) {
                runOnUiThread { setBusy(false, "导入失败：${error.message ?: error.javaClass.simpleName}") }
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index)
                }
            }
        return "custom-voice.film.gguf"
    }

    private fun setBusy(busy: Boolean, message: String) {
        status.text = message
        speakButton.isEnabled = !busy
        importButton.isEnabled = !busy
        voicePicker.isEnabled = !busy
    }

    override fun onDestroy() {
        super.onDestroy()
        // The player is process-scoped by design; only stop this Activity's executor.
        worker.shutdown()
    }
}
