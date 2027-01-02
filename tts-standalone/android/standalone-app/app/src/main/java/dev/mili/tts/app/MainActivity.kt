package dev.mili.tts.app

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputFilter
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.util.concurrent.Executors

/**
 * Home screen: compact hero headline, active voice card, expanded text input,
 * primary speak CTA, and slim system-engine / voice-management entries.
 */
class MainActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()

    private lateinit var textInput: EditText
    private lateinit var charCount: TextView
    private lateinit var voiceOptions: LinearLayout
    private lateinit var status: TextView
    private lateinit var speakButton: FrameLayout
    private lateinit var speakButtonLabel: TextView
    private lateinit var importButton: View
    private lateinit var pageRoot: ViewGroup

    private var selectedVoiceId: String = "suqing"
    private var voiceEntries: List<Pair<String, String>> = emptyList()
    private var voices = listOf("suqing", "linxi", "luchuan")
    private var managementPageVisible = false
    private var showHomeVoiceChoices = false
    private var voiceWheelPopup: PopupWindow? = null
    private var managementStatus: TextView? = null
    private lateinit var pageBackCallback: OnBackPressedCallback

    private val adapterPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importAdapter(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBars()
        buildHomeUi()
        pageBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (managementPageVisible) {
                    buildHomeUi()
                    refreshVoices(selectedVoiceId)
                } else if (showHomeVoiceChoices) {
                    voiceWheelPopup?.dismiss()
                    voiceWheelPopup = null
                    showHomeVoiceChoices = false
                    renderVoiceOptions()
                    isEnabled = false
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, pageBackCallback)
        refreshVoices()
    }

    // region Home UI (pixel-aligned to mock)

    private fun buildHomeUi() {
        managementPageVisible = false
        managementStatus = null
        if (::pageBackCallback.isInitialized) pageBackCallback.isEnabled = showHomeVoiceChoices

        val page = ScrollView(this).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(themeColor(Color.rgb(232, 242, 255), Color.rgb(18, 27, 43)), themeColor(Color.rgb(247, 250, 255), Color.rgb(13, 20, 33)))
            )
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(28))
        }
        pageRoot = root
        page.addView(root, match(ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(page)

        root.addView(buildBrandRow(), match(ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(buildHero(), match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6)
        })
        root.addView(buildVoiceCard(), cardParams().apply { topMargin = dp(6) })
        root.addView(buildTextCard(), cardParams().apply { topMargin = dp(14) })
        root.addView(buildSpeakButton(), match(dp(56)).apply { topMargin = dp(16) })
        root.addView(buildBottomActions(), match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(14)
        })

        status = TextView(this).apply {
            text = "正在准备离线引擎…"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(themeColor(Color.rgb(120, 138, 170), Color.rgb(145, 161, 185)))
            setPadding(dp(8), dp(14), dp(8), dp(4))
        }
        root.addView(status, match(ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(TextView(this).apply {
            text = "本地模型 · 离线合成 · 无需网络"
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(themeColor(Color.rgb(150, 168, 198), Color.rgb(119, 139, 169)))
            setPadding(0, dp(6), 0, 0)
        }, match(ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun buildBrandRow(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(4))

            addView(WaveformIconView(this@MainActivity), LinearLayout.LayoutParams(dp(28), dp(28)))

            addView(TextView(this@MainActivity).apply {
                text = "Mili TTS"
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(themeColor(Color.rgb(30, 64, 140), Color.rgb(190, 211, 245)))
                setPadding(dp(8), 0, dp(10), 0)
            })

            addView(TextView(this@MainActivity).apply {
                text = "离线引擎"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(themeColor(Color.rgb(55, 120, 230), Color.rgb(110, 165, 255)))
                setPadding(dp(12), dp(5), dp(12), dp(5))
                background = GradientDrawable().apply {
                    setColor(themeColor(Color.rgb(219, 234, 254), Color.rgb(34, 57, 91)))
                    cornerRadius = dp(20).toFloat()
                }
            })
        }

    private fun buildHero(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(10), dp(0), dp(8))

            addView(TextView(this@MainActivity).apply {
                text = heroTitleSpan()
                textSize = 25f
                maxLines = 1
                includeFontPadding = false
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }, match(ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(TextView(this@MainActivity).apply {
                text = "中文 · English · 中英混读"
                textSize = 14f
                setTextColor(themeColor(Color.rgb(110, 130, 168), Color.rgb(153, 170, 195)))
                setPadding(0, dp(10), 0, 0)
            })
        }

    private fun heroTitleSpan(): CharSequence {
        val full = "让文字自然地说出来。"
        val span = SpannableString(full)
        val accent = themeColor(Color.rgb(37, 99, 235), Color.rgb(96, 165, 250))
        span.setSpan(ForegroundColorSpan(themeColor(Color.rgb(32, 43, 58), Color.rgb(230, 237, 248))), 0, full.indexOf("自然地"), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        span.setSpan(ForegroundColorSpan(accent), full.indexOf("自然地"), full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return span
    }

    private fun buildVoiceCard(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = whiteCard(dp(6))
            elevation = dp(2).toFloat()

            addView(sectionTitle("正在使用的音色"))
            voiceOptions = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
            }
            addView(voiceOptions, match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            })
        }

    private fun buildTextCard(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
            background = whiteCard(dp(6))
            elevation = dp(2).toFloat()

            addView(sectionTitle("输入要朗读的内容"))

            textInput = EditText(this@MainActivity).apply {
                setText("你好，欢迎使用 Mili TTS。Hello, welcome to Mili.")
                setSelection(text.length)
                minLines = 4
                maxLines = 6
                gravity = Gravity.TOP or Gravity.START
                textSize = 15.5f
                setTextColor(themeColor(Color.rgb(35, 48, 78), Color.rgb(222, 231, 245)))
                setHintTextColor(themeColor(Color.rgb(150, 162, 188), Color.rgb(123, 141, 168)))
                setPadding(dp(14), dp(14), dp(14), dp(14))
                background = GradientDrawable().apply {
                    setColor(themeColor(Color.rgb(250, 251, 255), Color.rgb(22, 32, 49)))
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(1), themeColor(Color.rgb(236, 240, 248), Color.rgb(48, 62, 82)))
                }
                filters = arrayOf(InputFilter.LengthFilter(500))
                setLineSpacing(dp(2).toFloat(), 1.15f)
                isVerticalScrollBarEnabled = true
                scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                            view.parent?.requestDisallowInterceptTouchEvent(true)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            view.parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    false
                }
            }
            addView(textInput, match(dp(190)).apply { topMargin = dp(12) })

            charCount = TextView(this@MainActivity).apply {
                text = "${textInput.text.length} / 500"
                textSize = 12f
                setTextColor(themeColor(Color.rgb(150, 162, 188), Color.rgb(123, 141, 168)))
                setPadding(dp(4), dp(8), 0, 0)
            }
            addView(charCount, match(ViewGroup.LayoutParams.WRAP_CONTENT))

            textInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    charCount.text = "${s?.length ?: 0} / 500"
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }

    private fun buildSpeakButton(): FrameLayout {
        speakButtonLabel = TextView(this).apply {
            text = "▶  开始朗读"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        }
        speakButton = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(themeColor(Color.rgb(59, 140, 255), Color.rgb(37, 99, 235)), themeColor(Color.rgb(37, 99, 235), Color.rgb(96, 165, 250)))
            ).apply { cornerRadius = dp(28).toFloat() }
            elevation = dp(3).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener { speak() }
            addView(
                speakButtonLabel,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        return speakButton as FrameLayout
    }

    private fun buildBottomActions(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL

            val system = actionTile(
                title = "系统语音引擎",
                subtitle = "设置为 Android 默认 TTS"
            ) { openSystemTtsSettings() }

            importButton = actionTile(
                title = "音色管理",
                subtitle = "导入和管理自定义音色"
            ) { showVoiceManagement() }

            addView(system, LinearLayout.LayoutParams(0, dp(58), 1f).apply { marginEnd = dp(6) })
            addView(importButton, LinearLayout.LayoutParams(0, dp(58), 1f).apply { marginStart = dp(6) })
        }

    private fun actionTile(
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(8), dp(7))
            background = whiteCard(dp(6))
            elevation = dp(1).toFloat()
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }

            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(2), 0, 0, 0)
                addView(TextView(this@MainActivity).apply {
                    text = title
                    textSize = 12.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(themeColor(Color.rgb(30, 45, 80), Color.rgb(224, 233, 247)))
                })
                addView(TextView(this@MainActivity).apply {
                    text = subtitle
                    textSize = 10f
                    setTextColor(themeColor(Color.rgb(120, 138, 170), Color.rgb(145, 161, 185)))
                    setPadding(0, dp(3), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            addView(TextView(this@MainActivity).apply {
                text = "›"
                textSize = 20f
                setTextColor(themeColor(Color.rgb(160, 176, 200), Color.rgb(111, 130, 157)))
            })
        }

    private fun sectionTitle(label: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(View(this@MainActivity).apply {
                background = GradientDrawable().apply {
                    setColor(themeColor(Color.rgb(59, 130, 246), Color.rgb(96, 165, 250)))
                    cornerRadius = dp(2).toFloat()
                }
            }, LinearLayout.LayoutParams(dp(3), dp(14)))
            addView(TextView(this@MainActivity).apply {
                text = label
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(themeColor(Color.rgb(35, 50, 85), Color.rgb(218, 228, 244)))
                setPadding(dp(8), 0, 0, 0)
            })
        }

    // endregion

    // region Voice card content

    private fun renderVoiceOptions() {
        if (!::voiceOptions.isInitialized) return
        voiceOptions.removeAllViews()
        val selectedName = voiceEntries.firstOrNull { it.first == selectedVoiceId }?.second
            ?: availableVoiceLabel(selectedVoiceId)
        val latin = selectedVoiceId.replaceFirstChar { it.uppercase() }

        val profile = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        profile.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(8), 0)
            addView(TextView(this@MainActivity).apply {
                text = "$selectedName · $latin"
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(themeColor(Color.rgb(28, 40, 72), Color.rgb(229, 236, 248)))
            })
            addView(TextView(this@MainActivity).apply {
                text = "普通话 / English"
                textSize = 13f
                setTextColor(themeColor(Color.rgb(110, 126, 158), Color.rgb(151, 168, 192)))
                setPadding(0, dp(4), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val switchLabel = TextView(this).apply {
            text = "切换音色  ›"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(themeColor(Color.rgb(37, 99, 235), Color.rgb(96, 165, 250)))
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = GradientDrawable().apply {
                setColor(themeColor(Color.WHITE, Color.rgb(25, 36, 54)))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), themeColor(Color.rgb(147, 197, 253), Color.rgb(64, 113, 177)))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                showHomeVoiceChoices = true
                pageBackCallback.isEnabled = true
                showHomeVoiceWheel(this)
            }
        }
        profile.addView(switchLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        voiceOptions.addView(profile)
    }

    private fun showHomeVoiceWheel(anchor: View) {
        voiceWheelPopup?.dismiss()
        if (voiceEntries.isEmpty()) return

        val rowHeight = dp(42)
        val confirmHeight = dp(44)
        val initialIndex = voiceEntries.indexOfFirst { it.first == selectedVoiceId }
            .coerceAtLeast(0)
        var candidateIndex = initialIndex
        var rows: List<TextView> = emptyList()

        fun updateRows() {
            rows.forEachIndexed { index, row ->
                val isCenter = index == candidateIndex
                row.alpha = if (isCenter) 1f else 0.58f
                row.textSize = if (isCenter) 14f else 12f
                row.typeface = if (isCenter) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                row.background = if (isCenter) GradientDrawable().apply {
                    setColor(themeColor(Color.WHITE, Color.rgb(25, 36, 54)))
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(1), themeColor(Color.rgb(147, 197, 253), Color.rgb(64, 113, 177)))
                } else null
            }
        }

        lateinit var scrollView: ScrollView
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), rowHeight, dp(6), rowHeight)
        }
        rows = voiceEntries.mapIndexed { index, entry ->
            TextView(this).apply {
                text = entry.second
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(themeColor(Color.rgb(37, 99, 235), Color.rgb(96, 165, 250)))
                setPadding(dp(8), 0, dp(8), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    // Tapping an item moves it to the center; confirmation applies it.
                    scrollView?.smoothScrollTo(0, index * rowHeight)
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, rowHeight
                )
            }.also { list.addView(it) }
        }

        scrollView = object : ScrollView(this) {
            private var snapping = false
            override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
                super.onScrollChanged(l, t, oldl, oldt)
                candidateIndex = ((t + rowHeight / 2) / rowHeight)
                    .coerceIn(0, voiceEntries.lastIndex)
                updateRows()
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                val handled = super.onTouchEvent(event)
                if (event.actionMasked == MotionEvent.ACTION_UP ||
                    event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    postDelayed({
                        if (!snapping) {
                            snapping = true
                            smoothScrollTo(0, candidateIndex * rowHeight)
                            postDelayed({ snapping = false }, 220)
                        }
                    }, 80)
                }
                return handled
            }
        }.apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val confirm = TextView(this).apply {
            text = "确认使用：${voiceEntries[initialIndex].second}"
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(themeColor(Color.rgb(37, 99, 235), Color.rgb(59, 130, 246)))
                cornerRadius = dp(6).toFloat()
            }
            setOnClickListener {
                val chosen = voiceEntries[candidateIndex].first
                selectedVoiceId = chosen
                getSharedPreferences("mili_tts_settings", MODE_PRIVATE)
                    .edit().putString("voice_id", chosen).apply()
                showHomeVoiceChoices = false
                pageBackCallback.isEnabled = false
                voiceWheelPopup?.dismiss()
                voiceWheelPopup = null
                renderVoiceOptions()
            }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(4))
            background = GradientDrawable().apply {
                setColor(themeColor(Color.rgb(239, 246, 255), Color.rgb(20, 31, 49)))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), themeColor(Color.rgb(191, 219, 254), Color.rgb(55, 83, 121)))
            }
            addView(scrollView, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, rowHeight * 3
            ))
            addView(confirm, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, confirmHeight
            ).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            })
        }

        val popup = PopupWindow(
            content, anchor.width, rowHeight * 3 + confirmHeight + dp(4), true
        ).apply {
            isOutsideTouchable = true
            isTouchable = true
            elevation = dp(8).toFloat()
            setBackgroundDrawable(GradientDrawable().apply { setColor(Color.TRANSPARENT) })
            setOnDismissListener {
                if (showHomeVoiceChoices) {
                    showHomeVoiceChoices = false
                    pageBackCallback.isEnabled = false
                }
                voiceWheelPopup = null
            }
        }
        voiceWheelPopup = popup
        updateRows()
        scrollView.post { scrollView.scrollTo(0, initialIndex * rowHeight) }
        scrollView.viewTreeObserver.addOnScrollChangedListener {
            if (candidateIndex in voiceEntries.indices) {
                confirm.text = "确认使用：${voiceEntries[candidateIndex].second}"
            }
        }
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        popup.showAtLocation(
            anchor.rootView, Gravity.TOP or Gravity.START,
            location[0], location[1] - rowHeight
        )
    }

    private fun avatarEmoji(id: String): String = when (id) {
        "suqing", "linxi" -> "👩🏻"
        "luchuan" -> "👨🏻"
        else -> "🎙"
    }

    // endregion

    // region Voice management page

    private fun showVoiceManagement() {
        managementPageVisible = true
        showHomeVoiceChoices = false
        if (::pageBackCallback.isInitialized) pageBackCallback.isEnabled = true
        window.statusBarColor = themeColor(Color.rgb(232, 242, 255), Color.rgb(18, 27, 43))
        window.navigationBarColor = themeColor(Color.rgb(247, 250, 255), Color.rgb(13, 20, 33))

        val page = ScrollView(this).apply {
            isFillViewport = true
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(themeColor(Color.rgb(232, 242, 255), Color.rgb(18, 27, 43)), themeColor(Color.rgb(247, 250, 255), Color.rgb(13, 20, 33)))
            )
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }
        page.addView(root, match(ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(page)

        root.addView(TextView(this).apply {
            text = "音色管理"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(themeColor(Color.rgb(28, 40, 72), Color.rgb(229, 236, 248)))
            setPadding(dp(2), dp(8), 0, dp(8))
        })

        root.addView(TextView(this).apply {
            text = "选择当前朗读音色，或导入兼容的 FiLM 适配器。"
            textSize = 13f
            setTextColor(themeColor(Color.rgb(110, 126, 158), Color.rgb(151, 168, 192)))
            setPadding(0, dp(8), 0, dp(16))
        })

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = whiteCard(dp(6))
        }

        voiceEntries.forEachIndexed { index, (id, name) ->
            val selected = id == selectedVoiceId
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply {
                    setColor(if (selected) themeColor(Color.rgb(239, 246, 255), Color.rgb(27, 43, 65)) else themeColor(Color.WHITE, Color.rgb(25, 36, 54)))
                    cornerRadius = dp(6).toFloat()
                    setStroke(dp(1), if (selected) themeColor(Color.rgb(147, 197, 253), Color.rgb(64, 113, 177)) else themeColor(Color.rgb(236, 240, 248), Color.rgb(48, 62, 82)))
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectedVoiceId = id
                    getSharedPreferences("mili_tts_settings", MODE_PRIVATE)
                        .edit().putString("voice_id", id).apply()
                    showVoiceManagement()
                }
            }
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, 0)
                addView(TextView(this@MainActivity).apply {
                    text = "$name · ${id.replaceFirstChar { it.uppercase() }}"
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(themeColor(Color.rgb(28, 40, 72), Color.rgb(229, 236, 248)))
                })
                addView(TextView(this@MainActivity).apply {
                    text = if (id in listOf("suqing", "linxi", "luchuan")) "普通话 / English · 内置音色" else "普通话 / English · 已导入"
                    textSize = 12f
                    setTextColor(themeColor(Color.rgb(110, 126, 158), Color.rgb(151, 168, 192)))
                    setPadding(0, dp(2), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) {
                row.addView(TextView(this).apply {
                    text = "使用中"
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(themeColor(Color.rgb(37, 99, 235), Color.rgb(96, 165, 250)))
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    background = GradientDrawable().apply {
                        setColor(themeColor(Color.rgb(219, 234, 254), Color.rgb(34, 57, 91)))
                        cornerRadius = dp(5).toFloat()
                    }
                })
            }
            list.addView(row, match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) topMargin = dp(8)
            })
        }
        root.addView(list, match(ViewGroup.LayoutParams.WRAP_CONTENT))

        importButton = TextView(this).apply {
            text = "导入自定义音色 (.film.gguf)"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(themeColor(Color.rgb(37, 99, 235), Color.rgb(96, 165, 250)))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(themeColor(Color.rgb(239, 246, 255), Color.rgb(27, 43, 65)))
                cornerRadius = dp(6).toFloat()
                setStroke(dp(1), themeColor(Color.rgb(191, 219, 254), Color.rgb(55, 83, 121)))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener {
                adapterPicker.launch(arrayOf("application/octet-stream", "*/*"))
            }
        }
        root.addView(importButton, match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(16)
        })

        managementStatus = TextView(this).apply {
            text = status.text
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(themeColor(Color.rgb(120, 138, 170), Color.rgb(145, 161, 185)))
            setPadding(0, dp(16), 0, 0)
        }
        root.addView(managementStatus)
    }

    // endregion

    // region Actions

    private fun openSystemTtsSettings() {
        // Avoid showing setup guidance when Mili TTS is already the system default.
        val systemTts = TextToSpeech(this, null)
        val isDefaultEngine = try {
            systemTts.defaultEngine == packageName
        } finally {
            systemTts.shutdown()
        }
        if (isDefaultEngine) {
            setBusy(false, "Mili TTS 已是默认系统语音引擎。")
            return
        }
        val intents = listOf(
            Intent("com.android.settings.TTS_SETTINGS"),
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            try {
                startActivity(intent)
                setBusy(false, "请在系统设置中将 Mili TTS 选为默认引擎。")
                return
            } catch (_: Exception) {
            }
        }
        setBusy(false, "无法打开系统 TTS 设置，请在系统设置中手动选择。")
    }

    private fun previewVoice(voiceId: String) {
        setBusy(true, "正在试听${availableVoiceLabel(voiceId)}…")
        worker.execute {
            try {
                MiliApplication.getOrCreatePlayer(this).synthesize(
                    "你好，欢迎使用 Mili TTS。Hello, welcome to Mili.",
                    voiceId
                )
                runOnUiThread {
                    setBusy(false, "试听完成。当前音色仍为${availableVoiceLabel(selectedVoiceId)}。")
                }
            } catch (error: Throwable) {
                runOnUiThread {
                    setBusy(false, "试听失败：${error.message ?: error.javaClass.simpleName}")
                }
            }
        }
    }

    private fun speak() {
        val spokenText = textInput.text?.toString()?.trim().orEmpty()
        if (spokenText.isEmpty()) {
            setBusy(false, "请输入要朗读的内容。")
            return
        }
        val voice = selectedVoiceId
        setBusy(true, "正在生成语音…")
        worker.execute {
            try {
                MiliApplication.getOrCreatePlayer(this).synthesize(spokenText, voice)
                runOnUiThread { setBusy(false, "播放完成。") }
            } catch (error: Throwable) {
                runOnUiThread {
                    setBusy(false, "生成失败：${error.message ?: error.javaClass.simpleName}")
                }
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
                    if (!managementPageVisible) renderVoiceOptions()
                    val activeId = selectedVoiceId
                    setBusy(false, "")
                    if (managementPageVisible) showVoiceManagement()
                }
            } catch (error: Throwable) {
                runOnUiThread {
                    setBusy(
                        false,
                        "模型初始化失败：${error.message ?: error.javaClass.simpleName}。" +
                            "若此前初始化失败，请完全退出应用后重新启动。"
                    )
                }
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
                staging = File(adapterDir, "$id.film.gguf.partial")
                stagingName = File(adapterDir, "$id.display-name.partial")
                staging!!.delete()
                stagingName!!.delete()
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "无法读取适配器文件" }
                    staging!!.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count <= 0) break
                            total += count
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
                runOnUiThread {
                    setBusy(false, "导入失败：${error.message ?: error.javaClass.simpleName}")
                }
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

    private fun availableVoiceLabel(id: String): String = when (id) {
        "suqing" -> "苏晴"
        "linxi" -> "林溪"
        "luchuan" -> "陆川"
        else -> voiceEntries.firstOrNull { it.first == id }?.second ?: id
    }

    private fun setViewTreeEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                setViewTreeEnabled(view.getChildAt(index), enabled)
            }
        }
    }

    private fun setBusy(busy: Boolean, message: String) {
        if (::status.isInitialized) status.text = message
        if (managementPageVisible) managementStatus?.text = message
        if (::speakButton.isInitialized) {
            speakButton.isEnabled = !busy
            speakButton.alpha = if (busy) 0.55f else 1f
            if (::speakButtonLabel.isInitialized) {
                speakButtonLabel.text = if (busy) "生成中…" else "▶  开始朗读"
            }
        }
        if (::importButton.isInitialized) importButton.isEnabled = !busy
        if (::voiceOptions.isInitialized) setViewTreeEnabled(voiceOptions, !busy)
        if (::textInput.isInitialized) textInput.isEnabled = !busy
    }

    // endregion

    private val isDarkTheme: Boolean
        get() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun themeColor(light: Int, dark: Int): Int = if (isDarkTheme) dark else light

    private fun applySystemBars() {
        window.statusBarColor = themeColor(Color.rgb(232, 242, 255), Color.rgb(18, 27, 43))
        window.navigationBarColor = themeColor(Color.rgb(247, 250, 255), Color.rgb(13, 20, 33))
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (isDarkTheme) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    // region Drawing helpers

    private fun whiteCard(radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(themeColor(Color.WHITE, Color.rgb(25, 36, 54)))
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun match(height: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)

    private fun cardParams(): LinearLayout.LayoutParams =
        match(ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(14)
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    /** Brand waveform mark in the header. */
    private class WaveformIconView(context: android.content.Context) : View(context) {
        private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(219, 234, 254)
            style = Paint.Style.FILL
        }
        private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(37, 99, 210)
            style = Paint.Style.FILL
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val side = minOf(w, h)
            val left = (w - side) / 2f
            val top = (h - side) / 2f
            canvas.drawRoundRect(RectF(left, top, left + side, top + side), side * 0.30f, side * 0.30f, backgroundPaint)
            val barW = side * (6f / 108f)
            val gap = side * (7f / 108f)
            val heights = floatArrayOf(0.355f, 1.0f, 0.484f, 0.677f, 0.355f)
            val total = heights.size * barW + (heights.size - 1) * gap
            var x = left + (side - total) / 2f
            for (ratio in heights) {
                val barH = side * ratio
                val y = top + (side - barH) / 2f
                canvas.drawRoundRect(RectF(x, y, x + barW, y + barH), barW, barW, wavePaint)
                x += barW + gap
            }
        }
    }

    /** Soft mic illustration on the hero right side. */
    private class MicIllustrationView(context: android.content.Context) : View(context) {
        private val micPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w * 0.52f
            val cy = h * 0.42f

            // Soft orbit rings
            glowPaint.style = Paint.Style.STROKE
            glowPaint.strokeWidth = dpF(1.5f)
            glowPaint.color = Color.argb(40, 59, 130, 246)
            canvas.drawCircle(cx, cy, w * 0.38f, glowPaint)
            glowPaint.color = Color.argb(28, 59, 130, 246)
            canvas.drawCircle(cx, cy, w * 0.48f, glowPaint)

            // Mic capsule
            micPaint.style = Paint.Style.FILL
            micPaint.shader = LinearGradient(
                cx, cy - h * 0.22f, cx, cy + h * 0.18f,
                Color.rgb(96, 165, 250), micThemeColor(Color.rgb(37, 99, 235), Color.rgb(96, 165, 250)),
                Shader.TileMode.CLAMP
            )
            val capsule = RectF(cx - w * 0.13f, cy - h * 0.22f, cx + w * 0.13f, cy + h * 0.18f)
            canvas.drawRoundRect(capsule, w * 0.13f, w * 0.13f, micPaint)

            // Mic stand
            micPaint.shader = null
            micPaint.color = micThemeColor(Color.rgb(59, 130, 246), Color.rgb(96, 165, 250))
            micPaint.strokeWidth = dpF(3f)
            micPaint.style = Paint.Style.STROKE
            micPaint.strokeCap = Paint.Cap.ROUND
            path.reset()
            path.moveTo(cx - w * 0.16f, cy + h * 0.12f)
            path.quadTo(cx, cy + h * 0.28f, cx + w * 0.16f, cy + h * 0.12f)
            canvas.drawPath(path, micPaint)
            canvas.drawLine(cx, cy + h * 0.26f, cx, cy + h * 0.36f, micPaint)
            canvas.drawLine(cx - w * 0.1f, cy + h * 0.36f, cx + w * 0.1f, cy + h * 0.36f, micPaint)

            // Highlight
            micPaint.style = Paint.Style.FILL
            micPaint.color = Color.argb(90, 255, 255, 255)
            canvas.drawCircle(cx - w * 0.04f, cy - h * 0.1f, w * 0.035f, micPaint)
        }

        private fun micThemeColor(light: Int, dark: Int): Int {
            val isDark = (resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            return if (isDark) dark else light
        }

        private fun dpF(v: Float): Float = v * resources.displayMetrics.density
    }

    // endregion

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdown()
    }
}
