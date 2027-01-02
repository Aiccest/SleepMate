package dev.mili.tts.app

import androidx.activity.ComponentActivity
import android.net.Uri
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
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
import android.widget.ScrollView
import android.widget.Spinner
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
    private var selectedVoiceId: String = "suqing"
    private var voiceEntries: List<Pair<String, String>> = emptyList()
    private lateinit var status: TextView
    private lateinit var speakButton: Button
    private lateinit var importButton: View
    private var managementPageVisible = false
    private var managementStatus: TextView? = null
    private var voices = listOf("suqing", "linxi", "luchuan")

    private val adapterPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importAdapter(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the native status bar visible and blend it into the page header.
        window.statusBarColor = Color.rgb(224, 235, 255)
        window.navigationBarColor = Color.rgb(247, 249, 255)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        buildUi()
        refreshVoices()
    }

    private fun buildUi() {
        managementPageVisible = false
        managementStatus = null
        val page = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(224, 235, 255), Color.rgb(247, 249, 255), Color.WHITE))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }
        page.addView(root)

        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        brand.addView(TextView(this).apply {
            text = "M"; textSize = 27f; typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
            gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = panel(Color.rgb(43,119,239), dp(17))
        }, LinearLayout.LayoutParams(dp(54), dp(54)))
        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
            addView(TextView(this@MainActivity).apply { text = "Mili TTS"; textSize = 23f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(22,38,72)) })
            addView(TextView(this@MainActivity).apply { text = "独立离线语音引擎"; textSize = 13f; setTextColor(Color.rgb(100,116,148)) })
        }
        brand.addView(brandText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        brand.addView(TextView(this).apply {
            text = "● 离线可用"; textSize = 12f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(26,132,91)); setPadding(dp(11),dp(8),dp(11),dp(8))
            background = panel(Color.rgb(225,247,238), dp(24))
        })
        root.addView(brand, match(dp(66)))

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(22),dp(22),dp(22),dp(22))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(45,119,239),Color.rgb(91,157,250))).apply { cornerRadius = dp(26).toFloat() }
        }
        hero.addView(TextView(this).apply {
            text = "让文字，自然地说出来"; textSize = 25f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); setTextColor(Color.WHITE)
        })
        hero.addView(TextView(this).apply {
            text = "中文 · English · 中英混读"; textSize = 15f
            setTextColor(Color.rgb(232,241,255)); setPadding(0,dp(9),0,0)
        })
        hero.addView(TextView(this).apply {
            text = "本地神经网络合成，无需联网"; textSize = 12f
            setTextColor(Color.rgb(232,241,255)); setPadding(0,dp(15),0,0)
        })
        root.addView(hero, match(ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) })

        val voiceCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18),dp(16),dp(18),dp(16))
            background = panel(Color.WHITE, dp(22))
        }
        voiceCard.addView(sectionTitle("选择朗读音色"))
        voiceCard.addView(TextView(this).apply {
            text = "切换内置音色，或导入兼容的 FiLM 音色适配器"; textSize = 12f
            setTextColor(Color.rgb(112,127,157)); setPadding(0,dp(5),0,dp(10))
        })
        voicePicker = Spinner(this).apply {
            setPadding(dp(10),dp(4),dp(10),dp(4)); background = panel(Color.rgb(239,243,253),dp(14))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    val selectedVoice = voices.getOrNull(position) ?: return
                    selectedVoiceId = selectedVoice
                    getSharedPreferences("mili_tts_settings", MODE_PRIVATE).edit().putString("voice_id", selectedVoice).apply()
                    status.text = "当前音色：${availableVoiceLabel(selectedVoice)}"
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        voiceCard.addView(voicePicker, match(dp(52)))
        root.addView(voiceCard, cardParams())

        val textPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18),dp(17),dp(18),dp(16))
            background = panel(Color.WHITE,dp(22))
        }
        val textHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(sectionTitle("输入要朗读的内容"),LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f))
            addView(TextView(this@MainActivity).apply { text = "最多 500 字"; textSize = 11f; setTextColor(Color.rgb(125,139,166)) })
        }
        textPanel.addView(textHeader)
        textInput = EditText(this).apply {
            hint = "请输入中文、English，或中英混合文本…"; minLines = 5; maxLines = 8
            gravity = Gravity.TOP; textSize = 16f; setTextColor(Color.rgb(32,48,80))
            setHintTextColor(Color.rgb(132,145,174)); setPadding(dp(13),dp(13),dp(13),dp(13))
            background = panel(Color.rgb(243,246,252),dp(15))
            filters = arrayOf(android.text.InputFilter.LengthFilter(500))
        }
        textPanel.addView(textInput,match(dp(142)).apply { topMargin = dp(13) })
        val count = TextView(this).apply {
            text = "0 / 500"; textSize = 11f; gravity = Gravity.END
            setTextColor(Color.rgb(111,125,154)); setPadding(0,dp(5),dp(3),dp(8))
        }
        textPanel.addView(count,match(dp(23)))
        textInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, countChanged: Int) { count.text = "${s?.length ?: 0} / 500" }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        val examples = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        listOf("你好，世界","Hello!","中英混读").forEach { sample ->
            examples.addView(TextView(this).apply {
                text = sample; textSize = 12f; gravity = Gravity.CENTER
                setTextColor(Color.rgb(36,76,143)); setPadding(dp(8),dp(9),dp(8),dp(9))
                background = panel(Color.rgb(229,238,255),dp(20))
                setOnClickListener { textInput.setText(sample); textInput.setSelection(sample.length) }
            },LinearLayout.LayoutParams(0,dp(40),1f).apply { marginEnd=dp(4); marginStart=dp(4) })
        }
        textPanel.addView(examples)
        root.addView(textPanel,cardParams())

        speakButton = Button(this).apply {
            text = "▶   开始朗读"; isAllCaps = false; textSize = 17f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(75,145,255),Color.rgb(30,111,246))).apply { cornerRadius = dp(36).toFloat() }
            setOnClickListener { speak() }
        }
        root.addView(speakButton,match(dp(58)).apply { topMargin=dp(16) })

        val destinations = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val systemTts = secondaryAction("▤","系统语音引擎","前往 Android TTS 设置") {
            try { startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS")) }
            catch (_: Exception) { status.text = "无法直接打开系统 TTS 设置，请在系统设置中搜索“文字转语音”。" }
        }
        importButton = secondaryAction("＋","音色管理","管理内置与导入音色") { showVoiceManagement() }
        destinations.addView(systemTts,LinearLayout.LayoutParams(0,dp(94),1f).apply { marginEnd=dp(6) })
        destinations.addView(importButton,LinearLayout.LayoutParams(0,dp(94),1f).apply { marginStart=dp(6) })
        root.addView(destinations, match(dp(100)).apply { topMargin = dp(14) })

        root.addView(TextView(this).apply {
            text = "✓  完全离线合成     ✓  中英双语混读\n✓  多种内置音色     ✓  支持扩展音色"
            textSize = 12f; setTextColor(Color.rgb(82,105,145))
            setPadding(dp(16),dp(15),dp(16),dp(15)); background = panel(Color.rgb(235,242,255),dp(18))
        },match(ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin=dp(16) })

        status = TextView(this).apply {
            text = "正在准备离线引擎…"; textSize = 12f
            setTextColor(Color.rgb(105,119,146)); setPadding(dp(4),dp(13),dp(4),0)
        }
        root.addView(status,match(ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(page)
    }

    private fun showVoiceManagement() {
        managementPageVisible = true
        val page = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(224, 235, 255), Color.rgb(247, 249, 255), Color.WHITE))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(28))
        }
        page.addView(root)

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 32f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(45, 119, 239)); background = panel(Color.WHITE, dp(16))
            setOnClickListener { buildUi(); refreshVoices(selectedVoiceId) }
        }, LinearLayout.LayoutParams(dp(46), dp(46)))
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
            addView(TextView(this@MainActivity).apply {
                text = "音色管理"; textSize = 23f; typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(22, 38, 72))
            })
            addView(TextView(this@MainActivity).apply {
                text = "管理内置音色与导入的 FiLM 音色"; textSize = 12f
                setTextColor(Color.rgb(100, 116, 148))
            })
        })
        root.addView(header, match(dp(54)))

        val intro = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(17), dp(18), dp(17))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(45, 119, 239), Color.rgb(91, 157, 250))).apply { cornerRadius = dp(22).toFloat() }
            addView(TextView(this@MainActivity).apply {
                text = "找到适合你的声音"; textSize = 20f
                typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            })
            addView(TextView(this@MainActivity).apply {
                text = "选择音色即可设为首页朗读音色。导入的兼容 FiLM 适配器也会显示在这里。"
                textSize = 12f; setTextColor(Color.rgb(232, 241, 255)); setPadding(0, dp(7), 0, 0)
            })
        }
        root.addView(intro, cardParams())
        root.addView(sectionTitle("我的音色"), match(dp(32)).apply { topMargin = dp(22) })

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(15), dp(14), dp(15), dp(14))
            background = panel(Color.WHITE, dp(22))
        }
        voiceEntries.forEachIndexed { index, (id, name) ->
            val selected = id == selectedVoiceId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(13), dp(14), dp(13))
                background = GradientDrawable().apply {
                    setColor(if (selected) Color.rgb(235, 243, 255) else Color.rgb(248, 250, 254))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), if (selected) Color.rgb(91, 145, 239) else Color.rgb(235, 239, 247))
                }
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = name; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                        setTextColor(Color.rgb(35, 54, 91))
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = when (id) {
                            "suqing" -> "温柔自然 · 适合日常聆听"
                            "linxi" -> "清晰柔和 · 适合长篇朗读"
                            "luchuan" -> "沉稳自然 · 适合资讯与文章"
                            else -> "自定义音色 · FiLM 适配器"
                        }
                        textSize = 11f; setTextColor(Color.rgb(112, 127, 157))
                        setPadding(0, dp(3), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(TextView(this@MainActivity).apply {
                    text = if (selected) "当前使用" else "设为当前"
                    textSize = 11f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(45, 119, 239)); setPadding(dp(9), dp(7), dp(9), dp(7))
                    background = panel(if (selected) Color.rgb(215, 231, 255) else Color.rgb(235, 242, 255), dp(14))
                })
                isClickable = true; isFocusable = true
                setOnClickListener {
                    selectedVoiceId = id
                    getSharedPreferences("mili_tts_settings", MODE_PRIVATE).edit().putString("voice_id", id).apply()
                    buildUi()
                    refreshVoices(id)
                }
            }
            list.addView(row, match(ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (index > 0) topMargin = dp(8) })
        }
        root.addView(list, cardParams())

        importButton = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(15), dp(16), dp(15)); background = panel(Color.rgb(235, 242, 255), dp(18))
            isClickable = true; isFocusable = true
            addView(TextView(this@MainActivity).apply {
                text = "+"; textSize = 27f; gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(45, 119, 239))
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = "添加音色"; textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(35, 54, 91))
                })
                addView(TextView(this@MainActivity).apply {
                    text = "导入兼容的 FiLM 音色适配器"; textSize = 11f
                    setTextColor(Color.rgb(112, 127, 157)); setPadding(0, dp(3), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "›"; textSize = 25f; setTextColor(Color.rgb(91, 132, 205))
            })
            setOnClickListener { adapterPicker.launch(arrayOf("application/octet-stream", "*/*")) }
        }
        root.addView(importButton, cardParams())
        root.addView(TextView(this).apply {
            text = "仅支持兼容的 FiLM GGUF 适配器。导入后会保存在本机，并可在首页选择使用。"
            textSize = 11f; setTextColor(Color.rgb(112, 127, 157)); setPadding(dp(4), dp(12), dp(4), 0)
        }, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        managementStatus = TextView(this).apply {
            text = "已加载 ${voiceEntries.size} 个音色"
            textSize = 12f; setTextColor(Color.rgb(105, 119, 146)); setPadding(dp(4), dp(12), dp(4), 0)
        }
        root.addView(managementStatus, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(page)
    }

    private fun renderVoiceOptions() {
        voiceOptions.removeAllViews()
        voiceEntries.forEachIndexed { index, (id, displayName) ->
            val selected = id == selectedVoiceId
            val option = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = GradientDrawable().apply {
                    setColor(if (selected) Color.rgb(235, 243, 255) else Color.rgb(248, 250, 254))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), if (selected) Color.rgb(91, 145, 239) else Color.rgb(235, 239, 247))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectedVoiceId = id
                    getSharedPreferences("mili_tts_settings", MODE_PRIVATE).edit().putString("voice_id", id).apply()
                    renderVoiceOptions()
                    status.text = "当前音色：$displayName"
                }
            }
            val description = when (id) {
                "suqing" -> "温柔自然 · 适合日常聆听"
                "linxi" -> "清晰柔和 · 适合长篇朗读"
                "luchuan" -> "沉稳自然 · 适合资讯与文章"
                else -> "自定义音色 · FiLM 适配器"
            }
            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = displayName
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(35, 54, 91))
                })
                addView(TextView(this@MainActivity).apply {
                    text = description
                    textSize = 11f
                    setTextColor(Color.rgb(112, 127, 157))
                    setPadding(0, dp(3), 0, 0)
                })
            }
            option.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            option.addView(TextView(this).apply {
                text = if (selected) "✓" else ""
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(45, 119, 239))
                background = if (selected) panel(Color.rgb(215, 231, 255), dp(18)) else null
            }, LinearLayout.LayoutParams(dp(28), dp(28)))
            voiceOptions.addView(option, match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) topMargin = dp(8)
            })
        }
    }

    private fun availableVoiceLabel(id: String): String = when (id) {
        "suqing" -> "苏晴"
        "linxi" -> "林溪"
        "luchuan" -> "陆川"
        else -> id
    }

    private fun secondaryAction(symbol: String, title: String, subtitle: String, action: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(8),dp(8),dp(8),dp(8)); background = panel(Color.WHITE,dp(18))
            isClickable = true; isFocusable = true; setOnClickListener { action() }
            addView(TextView(this@MainActivity).apply {
                text=symbol; textSize=21f; gravity=Gravity.CENTER; setTextColor(Color.rgb(45,119,239))
            })
            addView(TextView(this@MainActivity).apply {
                text=title; textSize=14f; typeface=Typeface.DEFAULT_BOLD
                setTextColor(Color.rgb(35,54,91)); gravity=Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text=subtitle; textSize=10f; setTextColor(Color.rgb(119,132,158)); gravity=Gravity.CENTER
            })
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
        val voice = selectedVoiceId.takeIf { it in voices } ?: voices.firstOrNull() ?: "suqing"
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
                    voiceEntries = available.map { it.id to it.displayName }
                    val preferredId = selectId
                        ?: getSharedPreferences("mili_tts_settings", MODE_PRIVATE)
                            .getString("voice_id", "suqing")
                    selectedVoiceId = preferredId?.takeIf { it in ids } ?: ids.firstOrNull() ?: "suqing"
                    voicePicker.adapter = ArrayAdapter(
                        this, android.R.layout.simple_spinner_dropdown_item,
                        available.map { "${it.displayName} · ${it.id}" }
                    )
                    val selectedIndex = ids.indexOf(selectedVoiceId)
                    if (selectedIndex >= 0) voicePicker.setSelection(selectedIndex)
                    val activeId = selectedVoiceId
                    setBusy(false, "离线引擎就绪 · 系统默认音色：$activeId · ${available.size} 个音色")
                    if (managementPageVisible) showVoiceManagement()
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
                target = File(adapterDir, "$id.film.gguf")
                nameFile = File(adapterDir, "$id.display-name")
                // A file can remain on disk even when a previous restore failed.
                // Never treat hasVoice(false) as permission to overwrite user data.
                require(!target!!.exists()) { "同名适配器文件已存在，请先备份或重命名后再导入" }

                // Stage both files first so interrupted/failed copies never appear as
                // persisted adapters that the next process startup will try to restore.
                val suffix = System.nanoTime().toString()
                staging = File(adapterDir, ".$id.$suffix.tmp")
                stagingName = File(adapterDir, ".$id.$suffix.name.tmp")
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
        if (managementPageVisible) managementStatus?.text = message
        speakButton.isEnabled = !busy
        importButton.isEnabled = !busy
        if (::voicePicker.isInitialized) voicePicker.isEnabled = !busy
    }

    override fun onDestroy() {
        super.onDestroy()
        // The player is process-scoped by design; only stop this Activity's executor.
        worker.shutdown()
    }
}
