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
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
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
    private lateinit var voiceOptions: LinearLayout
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
        window.statusBarColor = Color.rgb(218, 234, 255)
        window.navigationBarColor = Color.rgb(241, 246, 255)
        val page = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(218, 234, 255), Color.rgb(239, 244, 255), Color.rgb(247, 249, 255)))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(24))
        }
        page.addView(root)

        val brand = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        brand.addView(TextView(this).apply {
            text = "◖))"; textSize = 23f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(Color.rgb(48, 127, 245))
        }, LinearLayout.LayoutParams(dp(48), dp(52)))
        brand.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "Mili TTS"; textSize = 23f; typeface = Typeface.create("sans-serif-black", Typeface.NORMAL)
                setTextColor(Color.rgb(22, 38, 72))
            })
            addView(TextView(this@MainActivity).apply {
                text = "离线引擎"; textSize = 12f; setTextColor(Color.rgb(100, 116, 148))
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        brand.addView(TextView(this).apply {
            text = "⌁  离线引擎"; textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(43, 111, 219)); gravity = Gravity.CENTER
            setPadding(dp(13), dp(9), dp(13), dp(9))
            background = panel(Color.rgb(204, 225, 255), dp(24))
        })
        root.addView(brand, match(dp(58)))

        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(24), dp(4), dp(20))
        }
        hero.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "让文字自然地说出来。"; textSize = 27f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setTextColor(Color.rgb(24, 43, 82))
            })
            addView(TextView(this@MainActivity).apply {
                text = "中文 · English · 中英混读"; textSize = 16f
                setTextColor(Color.rgb(100, 116, 153)); setPadding(0, dp(10), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        hero.addView(TextView(this).apply {
            text = "🎙"; textSize = 76f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(67, 148, 250))
        }, LinearLayout.LayoutParams(dp(104), dp(132)))
        root.addView(hero, match(ViewGroup.LayoutParams.WRAP_CONTENT))

        val voiceCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(17), dp(18), dp(17), dp(15))
            background = panel(Color.WHITE, dp(23))
            elevation = dp(3).toFloat()
        }
        voiceCard.addView(sectionTitle("正在使用的音色"))
        voiceOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        voiceCard.addView(voiceOptions, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(voiceCard, cardParams())

        val textPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(17), dp(18), dp(17), dp(13))
            background = panel(Color.WHITE, dp(23)); elevation = dp(3).toFloat()
        }
        textPanel.addView(sectionTitle("输入要朗读的内容"))
        textInput = EditText(this).apply {
            hint = ""; setText("你好，欢迎使用 Mili TTS。Hello, welcome to Mili."); setSelection(text.length)
            minLines = 4; maxLines = 7; gravity = Gravity.TOP
            textSize = 16f; setTextColor(Color.rgb(27, 40, 70))
            setHintTextColor(Color.rgb(132, 145, 174)); setPadding(dp(14), dp(13), dp(14), dp(13))
            background = panel(Color.rgb(250, 251, 255), dp(16))
            filters = arrayOf(android.text.InputFilter.LengthFilter(500))
        }
        textPanel.addView(textInput, match(dp(142)).apply { topMargin = dp(12) })
        val count = TextView(this).apply {
            text = "${textInput.text.length} / 500"; textSize = 12f; gravity = Gravity.START
            setTextColor(Color.rgb(123, 134, 164)); setPadding(dp(12), dp(5), 0, 0)
        }
        textPanel.addView(count, match(dp(25)))
        textInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, countChanged: Int) { count.text = "${s?.length ?: 0} / 500" }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        root.addView(textPanel, cardParams())

        speakButton = Button(this).apply {
            text = "▶   开始朗读"; isAllCaps = false; textSize = 19f
            typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(65, 145, 255), Color.rgb(35, 108, 244))).apply { cornerRadius = dp(40).toFloat() }
            elevation = dp(4).toFloat()
            setOnClickListener { speak() }
        }
        root.addView(speakButton, match(dp(64)).apply { topMargin = dp(14) })

        val destinations = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val systemTts = secondaryAction("⚙", "系统语音引擎", "设置为 Android 默认 TTS") {
            try { startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS")) }
            catch (_: Exception) { status.text = "无法直接打开系统 TTS 设置，请在系统设置中搜索“文字转语音”。" }
        }
        importButton = secondaryAction("✿", "音色管理", "导入和管理自定义音色") { showVoiceManagement() }
        destinations.addView(systemTts, LinearLayout.LayoutParams(0, dp(88), 1f).apply { marginEnd = dp(7) })
        destinations.addView(importButton, LinearLayout.LayoutParams(0, dp(88), 1f).apply { marginStart = dp(7) })
        root.addView(destinations, match(dp(94)).apply { topMargin = dp(16) })

        root.addView(TextView(this).apply {
            text = "—   本地模型 · 离线合成 · 无需网络   —"
            textSize = 13f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(116, 128, 161)); setPadding(dp(8), dp(17), dp(8), dp(13))
        }, match(ViewGroup.LayoutParams.WRAP_CONTENT))
        status = TextView(this).apply {
            text = "正在准备离线引擎…"; textSize = 11f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(105, 119, 146)); setPadding(dp(4), dp(5), dp(4), 0)
        }
        root.addView(status, match(ViewGroup.LayoutParams.WRAP_CONTENT))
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
        if (!::voiceOptions.isInitialized) return
        voiceOptions.removeAllViews()
        val selectedName = voiceEntries.firstOrNull { it.first == selectedVoiceId }?.second
            ?: availableVoiceLabel(selectedVoiceId)
        val profile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(13), 0, dp(12))
        }
        profile.addView(TextView(this).apply {
            text = "👩🏻"; textSize = 48f; gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(207, 228, 255), Color.rgb(230, 240, 255))).apply { cornerRadius = dp(18).toFloat() }
        }, LinearLayout.LayoutParams(dp(80), dp(80)))
        profile.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(5), 0)
            addView(TextView(this@MainActivity).apply {
                text = "$selectedName · ${selectedVoiceId.replaceFirstChar { it.uppercase() }}"
                textSize = 19f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.rgb(28, 43, 78))
            })
            addView(TextView(this@MainActivity).apply {
                text = "普通话 / English"; textSize = 14f
                setTextColor(Color.rgb(89, 103, 137)); setPadding(0, dp(5), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        profile.addView(TextView(this).apply {
            text = "切换音色  ›"; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER; setTextColor(Color.rgb(38, 111, 232))
            setPadding(dp(13), dp(11), dp(13), dp(11))
            background = GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.rgb(64, 139, 255))
            }
            isClickable = true; isFocusable = true; setOnClickListener { showVoiceManagement() }
        })
        voiceOptions.addView(profile)
        val previews = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = panel(Color.rgb(231, 240, 255), dp(20))
        }
        previews.addView(TextView(this).apply {
            text = "♬"; textSize = 24f; setTextColor(Color.rgb(45, 125, 245))
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(42), dp(40)))
        previews.addView(TextView(this).apply {
            text = "试听其他音色："; textSize = 13f; setTextColor(Color.rgb(37, 57, 98))
        })
        voiceEntries.filter { it.first != selectedVoiceId && it.first in listOf("linxi", "luchuan") }
            .forEach { (id, name) ->
                previews.addView(TextView(this).apply {
                    text = name; textSize = 13f; gravity = Gravity.CENTER
                    setTextColor(Color.rgb(37, 57, 98)); setPadding(dp(4), 0, dp(5), 0)
                    isClickable = true; isFocusable = true
                    contentDescription = "试听$name"; setOnClickListener { previewVoice(id) }
                })
            }
        previews.addView(TextView(this).apply {
            text = "▶"; textSize = 18f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); background = panel(Color.rgb(43, 119, 239), dp(22))
        }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginStart = dp(5) })
        voiceOptions.addView(previews)
    }

    private fun previewVoice(voiceId: String) {
        setBusy(true, "正在试听${availableVoiceLabel(voiceId)}…")
        worker.execute {
            try {
                MiliApplication.getOrCreatePlayer(this).synthesize(
                    "你好，欢迎使用 Mili TTS。Hello, welcome to Mili.", voiceId
                )
                runOnUiThread { setBusy(false, "试听完成。当前音色仍为${availableVoiceLabel(selectedVoiceId)}。") }
            } catch (error: Throwable) {
                runOnUiThread { setBusy(false, "试听失败：${error.message ?: error.javaClass.simpleName}") }
            }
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
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(9), dp(10)); background = panel(Color.WHITE, dp(19))
            elevation = dp(2).toFloat()
            isClickable = true; isFocusable = true; setOnClickListener { action() }
            addView(TextView(this@MainActivity).apply {
                text = symbol; textSize = 25f; gravity = Gravity.CENTER
                setTextColor(Color.rgb(82, 143, 247))
            }, LinearLayout.LayoutParams(dp(34), dp(44)))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(7), 0, 0, 0)
                addView(TextView(this@MainActivity).apply {
                    text = title; textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.rgb(35, 48, 83))
                })
                addView(TextView(this@MainActivity).apply {
                    text = subtitle; textSize = 10f; setTextColor(Color.rgb(119, 132, 158))
                    setPadding(0, dp(4), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "›"; textSize = 24f; setTextColor(Color.rgb(140, 151, 181))
            })
        }

    private fun cardParams() = match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(14)
    }

    private fun sectionTitle(value: String) = TextView(this).apply {
        text = "▏  $value"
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
                    renderVoiceOptions()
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

    private fun setViewTreeEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) setViewTreeEnabled(view.getChildAt(index), enabled)
        }
    }

    private fun setBusy(busy: Boolean, message: String) {
        status.text = message
        if (managementPageVisible) managementStatus?.text = message
        speakButton.isEnabled = !busy
        importButton.isEnabled = !busy
        if (::voiceOptions.isInitialized) setViewTreeEnabled(voiceOptions, !busy)
    }

    override fun onDestroy() {
        super.onDestroy()
        // The player is process-scoped by design; only stop this Activity's executor.
        worker.shutdown()
    }
}
