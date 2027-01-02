package dev.mili.tts.app

import androidx.activity.ComponentActivity
import android.net.Uri
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.ScrollView
import android.widget.TextView
import android.text.Editable
import android.text.TextWatcher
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
        window.setFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN, android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.navigationBarColor = Color.rgb(247, 249, 255)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        buildUi()
        refreshVoices()
    }

    private fun buildUi() {
        val page = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(224, 235, 255), Color.rgb(247, 249, 255), Color.WHITE)
            )
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(24))
        }
        page.addView(root)

        val fakeStatus = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        fakeStatus.addView(TextView(this).apply {
            text = "9:41"
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.rgb(10, 17, 32))
        }, LinearLayout.LayoutParams(0, dp(34), 1f))
        fakeStatus.addView(StatusGlyphsView(this), LinearLayout.LayoutParams(dp(82), dp(24)))
        root.addView(fakeStatus, match(dp(36)))

        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val waveform = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 0, dp(12), 0)
        }
        listOf(24, 42, 64, 48, 34, 20).forEachIndexed { index, height ->
            waveform.addView(TextView(this).apply {
                text = " "
                background = panel(Color.rgb(40, 125, 246), dp(8))
            }, LinearLayout.LayoutParams(dp(7), dp(height)).apply {
                marginStart = dp(2)
                marginEnd = dp(2)
            })
        }
        brand.addView(waveform, LinearLayout.LayoutParams(dp(64), dp(70)))
        val brandText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brandText.addView(TextView(this).apply {
            text = "Mili TTS"
            textSize = 30f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.rgb(22, 38, 72))
        })
        brandText.addView(TextView(this).apply {
            text = "高品质语音合成引擎"
            textSize = 16f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            setTextColor(Color.rgb(100, 116, 148))
        })
        brand.addView(brandText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val settings = GearIconView(this).apply {
            setOnClickListener { adapterPicker.launch(arrayOf("application/octet-stream", "*/*")) }
            contentDescription = "导入自定义音色"
        }
        brand.addView(settings, LinearLayout.LayoutParams(dp(54), dp(58)))
        root.addView(brand, match(dp(94)))

        voicePicker = Spinner(this).apply {
            setPadding(dp(10), dp(2), dp(10), dp(2))
            background = panel(Color.rgb(239, 243, 253), dp(16))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    val selectedVoice = voices.getOrNull(position) ?: return
                    getSharedPreferences("mili_tts_settings", MODE_PRIVATE).edit()
                        .putString("voice_id", selectedVoice).apply()
                    status.text = "当前音色：$selectedVoice"
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        root.addView(infoCard("♫", "音色选择", voicePicker), cardParams())
        val languageValue = TextView(this).apply {
            text = "中文（普通话）"
            textSize = 16f
            setTextColor(Color.rgb(100, 116, 148))
            gravity = Gravity.CENTER_VERTICAL
        }
        val languageCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = panel(Color.WHITE, dp(24))
        }
        languageCard.addView(TextView(this).apply {
            text = "◎"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = panel(Color.rgb(48,145,246), dp(32))
        }, LinearLayout.LayoutParams(dp(48),dp(48)))
        val languageLabels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14),0,0,0)
            addView(TextView(this@MainActivity).apply { text="语言"; textSize=20f; typeface=Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(22,38,72)) })
            addView(languageValue.apply { textSize=17f; setPadding(0,dp(2),0,0) })
        }
        languageCard.addView(languageLabels, LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f))
        languageCard.addView(TextView(this).apply { text="›"; textSize=38f; setTextColor(Color.rgb(87,101,132)) })
        root.addView(languageCard, cardParams())

        val textPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = panel(Color.WHITE, dp(22))
        }
        textPanel.addView(sectionTitle("▤  输入文本"))
        textInput = EditText(this).apply {
            hint = "请输入要朗读的文字..."
            minLines = 5
            maxLines = 9
            gravity = Gravity.TOP
            textSize = 17f
            setTextColor(Color.rgb(32, 48, 80))
            setHintTextColor(Color.rgb(132, 145, 174))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = panel(Color.rgb(232, 238, 251), dp(16))
            setText("")
        }
        textPanel.addView(textInput, match(dp(136)))
        val count = TextView(this).apply {
            text = "${textInput.text.length} / 500"
            textSize = 12f
            gravity = Gravity.END
            setTextColor(Color.rgb(111, 125, 154))
            setPadding(0, dp(4), dp(4), dp(8))
        }
        textPanel.addView(count, match(dp(24)))
        textInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, countChanged: Int) {
                count.text = "${s?.length ?: 0} / 500"
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        val examples = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf("你好，世界", "Hello, World!", "中英混合测试").forEach { sample ->
            val chip = TextView(this).apply {
                text = sample
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(36, 76, 143))
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = panel(Color.rgb(229, 238, 255), dp(24))
                setOnClickListener { textInput.setText(sample); textInput.setSelection(sample.length) }
            }
            examples.addView(chip, LinearLayout.LayoutParams(0, dp(42), 1f).apply {
                marginEnd = dp(5); marginStart = dp(5)
            })
        }
        textPanel.addView(examples)
        root.addView(textPanel, cardParams())

        speakButton = Button(this).apply {
            text = "▶   开始朗读"
            isAllCaps = false
            textSize = 18f
            setTextColor(Color.WHITE)
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(75, 145, 255), Color.rgb(30, 111, 246))
            ).apply { cornerRadius = dp(42).toFloat() }
            setOnClickListener { speak() }
        }
        root.addView(speakButton, match(dp(62)).apply { topMargin = dp(22) })

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val preview = Button(this).apply {
            text = "🎧  试听"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.rgb(35, 54, 91))
            background = GradientDrawable().apply {
                setColor(Color.rgb(246, 248, 255))
                setStroke(dp(2), Color.rgb(218, 226, 245))
                cornerRadius = dp(38).toFloat()
            }
            setOnClickListener {
                textInput.setText("你好，欢迎使用 Mili TTS。Hello, welcome.")
                textInput.setSelection(textInput.text.length)
                speak()
            }
        }
        val clear = Button(this).apply {
            text = "▱  清空"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.rgb(35, 54, 91))
            background = GradientDrawable().apply {
                setColor(Color.rgb(246, 248, 255))
                setStroke(dp(2), Color.rgb(218, 226, 245))
                cornerRadius = dp(28).toFloat()
            }
            setOnClickListener { textInput.text.clear(); status.text = "文本已清空。" }
        }
        actions.addView(preview, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) })
        actions.addView(clear, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        root.addView(actions, match(dp(58)).apply { topMargin = dp(8) })

        val tips = TextView(this).apply {
            text = "ⓘ   ✓  中英文混合文本，自动识别朗读\n     ✓  支持多种音色，随心选择\n     ✓  高品质语音，流畅自然"
            textSize = 13f
            setTextColor(Color.rgb(85, 105, 145))
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = panel(Color.rgb(232, 240, 255), dp(20))
        }
        root.addView(tips, match(ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(22) })
        root.addView(BottomWaveView(this), match(dp(76)))

        importButton = Button(this).apply {
            text = "导入自定义音色（FiLM）"
            isAllCaps = false
            setOnClickListener { adapterPicker.launch(arrayOf("application/octet-stream", "*/*")) }
        }
        importButton.visibility = android.view.View.GONE
        status = TextView(this).apply {
            text = "首次启动将从 APK 安装离线模型。"
            textSize = 12f
            setTextColor(Color.rgb(105, 119, 146))
            setPadding(dp(4), dp(8), dp(4), 0)
        }
        root.addView(status, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(page)
    }


    private inner class StatusGlyphsView(context: android.content.Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            p.color = Color.rgb(10, 17, 32)
            val h = height.toFloat()
            for (i in 0..3) {
                val bh = h * (0.28f + i * 0.15f)
                canvas.drawRoundRect(RectF(dp(3).toFloat() + i * dp(5), h * 0.82f - bh,
                    dp(6).toFloat() + i * dp(5), h * 0.82f), dp(1).toFloat(), dp(1).toFloat(), p)
            }
            p.style = Paint.Style.STROKE
            p.strokeWidth = dp(2).toFloat()
            val cx = dp(43).toFloat()
            val cy = h * 0.58f
            val wifi = Path()
            wifi.moveTo(cx - dp(9), cy - dp(2))
            wifi.quadTo(cx, cy - dp(11), cx + dp(9), cy - dp(2))
            wifi.moveTo(cx - dp(5), cy + dp(2))
            wifi.quadTo(cx, cy - dp(4), cx + dp(5), cy + dp(2))
            canvas.drawPath(wifi, p)
            p.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy + dp(6), dp(1).toFloat(), p)
            p.style = Paint.Style.STROKE
            val bx = dp(60).toFloat()
            val by = h * 0.25f
            canvas.drawRoundRect(RectF(bx, by, bx + dp(18), by + dp(12)), dp(2).toFloat(), dp(2).toFloat(), p)
            canvas.drawRect(bx + dp(18), by + dp(3), bx + dp(20), by + dp(9), p)
            p.style = Paint.Style.FILL
            canvas.drawRoundRect(RectF(bx + dp(2), by + dp(2), bx + dp(14), by + dp(10)), dp(1).toFloat(), dp(1).toFloat(), p)
        }
    }

    private inner class GearIconView(context: android.content.Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(22, 38, 72)
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = dp(11).toFloat()
            for (i in 0 until 8) {
                val a = Math.PI * i / 4.0
                canvas.drawLine(cx + kotlin.math.cos(a).toFloat() * radius,
                    cy + kotlin.math.sin(a).toFloat() * radius,
                    cx + kotlin.math.cos(a).toFloat() * (radius + dp(4)),
                    cy + kotlin.math.sin(a).toFloat() * (radius + dp(4)), p)
            }
            canvas.drawCircle(cx, cy, radius, p)
            canvas.drawCircle(cx, cy, dp(3).toFloat(), p)
        }
    }

    private inner class BottomWaveView(context: android.content.Context) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val back = Path()
            back.moveTo(0f, h * 0.42f)
            back.cubicTo(w * 0.24f, h * 0.05f, w * 0.52f, h * 0.92f, w, h * 0.28f)
            back.lineTo(w, h)
            back.lineTo(0f, h)
            back.close()
            p.color = Color.argb(105, 190, 214, 255)
            canvas.drawPath(back, p)
            val front = Path()
            front.moveTo(0f, h * 0.68f)
            front.cubicTo(w * 0.32f, h * 0.22f, w * 0.68f, h * 1.02f, w, h * 0.55f)
            front.lineTo(w, h)
            front.lineTo(0f, h)
            front.close()
            p.color = Color.argb(95, 220, 232, 255)
            canvas.drawPath(front, p)
        }
    }

    private fun infoCard(symbol: String, title: String, content: android.view.View): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = panel(Color.WHITE, dp(20))
        }
        card.addView(TextView(this).apply {
            text = symbol
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = panel(if (symbol == "♫") Color.rgb(145, 111, 247) else Color.rgb(48, 145, 246), dp(32))
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, 0, 0)
            addView(sectionTitle(title), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(content, LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(body, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return card
    }

    private fun cardParams() = match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(14)
    }

    private fun sectionTitle(value: String) = TextView(this).apply {
        text = value
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(39, 48, 68))
        setPadding(0, 0, 0, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun panel(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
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
                        available.map { "${it.displayName} · ${it.id}" }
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
            val adapterDir = File(filesDir, "mili-models/adapters/imported")
            var staging: File? = null
            var stagingName: File? = null
            var target: File? = null
            var nameFile: File? = null
            try {
                val player = MiliApplication.getOrCreatePlayer(this)
                val name = queryDisplayName(uri).substringBeforeLast('.').take(80).ifBlank { "custom-voice" }
                val id = "custom_" + name.lowercase().replace(Regex("[^a-z0-9_]+"), "_").trim('_')
                require(id.length > 7) { "文件名无法生成有效音色 ID" }
                require(!player.hasVoice(id)) { "该音色 ID 已存在，请重命名适配器文件后再导入" }
                check(adapterDir.mkdirs() || adapterDir.isDirectory) { "无法创建音色目录" }

                // Stage both files first so interrupted/failed copies never appear as
                // persisted adapters that the next process startup will try to restore.
                val suffix = System.nanoTime().toString()
                staging = File(adapterDir, ".$id.$suffix.tmp")
                stagingName = File(adapterDir, ".$id.$suffix.name.tmp")
                target = File(adapterDir, "$id.film.gguf")
                nameFile = File(adapterDir, "$id.display-name")
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "无法读取所选文件" }
                    staging!!.outputStream().buffered().use { output ->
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
                stagingName!!.writeText(name, Charsets.UTF_8)
                if (target!!.exists()) check(target!!.delete()) { "无法替换残留的适配器文件" }
                check(staging!!.renameTo(target!!)) { "无法保存适配器文件" }
                if (nameFile!!.exists() && !nameFile!!.delete()) {
                    target!!.delete()
                    error("无法替换音色名称文件")
                }
                if (!stagingName!!.renameTo(nameFile!!)) {
                    target!!.delete()
                    error("无法保存音色名称文件")
                }

                try {
                    player.registerVoice(id, name, target!!.absolutePath)
                } catch (error: Throwable) {
                    target!!.delete()
                    nameFile!!.delete()
                    throw error
                }
                runOnUiThread {
                    setBusy(false, "已导入音色：$name")
                    refreshVoices(id)
                }
            } catch (error: Throwable) {
                staging?.delete()
                stagingName?.delete()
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
