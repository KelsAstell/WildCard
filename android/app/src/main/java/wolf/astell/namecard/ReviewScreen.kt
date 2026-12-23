package wolf.astell.namecard

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 结果确认页（含对比切换、旋转、调整四角子页） */
class ReviewScreen(
    private val hostContext: Context,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onReviewRotate()
        fun onReviewAdjustCorners(corners: List<PointF>)
        fun onReviewEditLink(index: Int, url: String)
        fun onReviewEnhanceStrength(strength: Float)
        fun onReviewRetake()
        fun onReviewNext()
        fun onReviewConfirm()
        fun onReviewBack()
        fun onReviewClose()
        fun onReviewNotify(message: String, isError: Boolean)
        fun onReviewAttachLinkMatch()
        fun onReviewManualQrPick(normX: Float, normY: Float)
        fun onReviewManualQrRegion(normLeft: Float, normTop: Float, normRight: Float, normBottom: Float)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var result: ScanResult? = null
    private var side: Side = Side.FRONT
    private var frontResult: ScanResult? = null
    private var saving = false
    private var viewMode = 1 // 0 原图 / 1 增强
    private var adjusting = false
    private var adjustConsumed = false
    private var editingIndex = -1
    private var similar: LinkMatch? = null
    private var similarDismissedKey: String? = null
    private var compareOverlay: View? = null
    private var preciseQrMode = false

    init {
        background = DoodleBackgroundDrawable(hostContext)
    }

    fun setData(newResult: ScanResult, newSide: Side, newFront: ScanResult?, initialAdjusting: Boolean, newSaving: Boolean) {
        if (newSide != side) {
            adjustConsumed = false
            editingIndex = -1
        }
        val hitCountChanged = newResult.qrHits.size != (result?.qrHits?.size ?: 0)
        if (hitCountChanged) preciseQrMode = false
        result = newResult
        side = newSide
        frontResult = newFront
        saving = newSaving
        if (initialAdjusting && !adjustConsumed) {
            adjusting = true
            adjustConsumed = true
        }
        rebuild()
    }

    /** 更新二维码链接重复检测结果；命中时展示警告与已建档名片信息 */
    fun setLinkMatch(match: LinkMatch?) {
        if (similar == null && match == null) return
        similar = match
        if (match == null) similarDismissedKey = null
        if (!adjusting) rebuild()
    }

    private fun dismissSimilar() {
        similar?.let { similarDismissedKey = it.key }
        val overlay = compareOverlay
        compareOverlay = null
        if (overlay != null && overlay.parent === this) {
            Ui.animateOverlayOut(overlay) { if (overlay.parent === this) removeView(overlay) }
        } else {
            rebuild()
        }
    }

    /** 设备方向变化时重建主视图，切换横/竖屏布局；调整四角子页自身可自适应，不打断拖动 */
    fun onOrientationChanged() {
        if (!adjusting) rebuild()
    }

    private fun rebuild() {
        compareOverlay = null
        removeAllViews()
        val r = result ?: return
        if (adjusting) {
            val adjustView = AdjustView(hostContext, object : AdjustView.Callbacks {
                override fun onAdjustCancel() {
                    adjusting = false
                    rebuild()
                }

                override fun onAdjustApply(corners: List<PointF>) {
                    if (!Vision.isConvexQuad(corners)) {
                        callbacks.onReviewNotify("四个角需要围成一个凸四边形，请再调整一下", true)
                        return
                    }
                    // 退出调整态；Activity 会用新四角重建结果后回调 setData 刷新主视图
                    adjusting = false
                    callbacks.onReviewAdjustCorners(corners)
                }
            })
            adjustView.setData(r.scene, r.corners, side)
            addView(adjustView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            return
        }
        addView(buildMain(r), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val match = similar
        if (match != null && similarDismissedKey != match.key) {
            val overlay = buildCompareOverlay(match)
            compareOverlay = overlay
            addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            Ui.animateOverlayIn(overlay)
        }
        val editIdx = editingIndex
        if (editIdx >= 0 && editIdx < r.qrHits.size) {
            val overlay = buildLinkEditOverlay(editIdx, r.qrHits[editIdx])
            addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            Ui.animateOverlayIn(overlay)
        }
    }

    private fun buildMain(r: ScanResult): View {
        val root = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 顶栏
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(10f), dp(18f), dp(4f))
        }
        val backBtn = Ui.iconButton(hostContext, if (side == Side.BACK) "←" else "✕").apply {
            setOnClickListener { if (side == Side.BACK) callbacks.onReviewBack() else callbacks.onReviewClose() }
        }
        header.addView(backBtn, LinearLayout.LayoutParams(dp(42f), dp(42f)))
        val steps = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), 0, 0, 0)
        }
        steps.addView(Ui.pill(hostContext, if (side == Side.FRONT) "1 正面 · 当前" else "✓ 正面", if (side == Side.FRONT) Ui.ON_ACCENT else Ui.TEXT_SECONDARY, if (side == Side.FRONT) Ui.ACCENT else Ui.SURFACE_ALT, 11.5f))
        steps.addView(Ui.tv(hostContext, "—", 12f, Ui.TEXT_MUTED, bold = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(6f)
            rightMargin = dp(6f)
        })
        steps.addView(Ui.pill(hostContext, if (side == Side.BACK) "2 背面 · 当前" else "2 背面", if (side == Side.BACK) Ui.ON_ACCENT else Ui.TEXT_MUTED, if (side == Side.BACK) Ui.ACCENT else Ui.SURFACE_ALT, 11.5f))
        header.addView(steps, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        // 主体：横屏为“左信息/操作列 + 右卡片预览”，竖屏改为“上预览 + 下信息/操作”
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val body = LinearLayout(hostContext).apply {
            orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            if (portrait) {
                setPadding(dp(16f), dp(4f), dp(16f), dp(10f))
            } else {
                setPadding(dp(18f), dp(6f), dp(18f), dp(14f))
            }
        }

        val left = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        left.addView(
            Ui.tv(hostContext, if (side == Side.FRONT) "正面已校正" else "背面已校正", 22f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        // 二维码链接重复警告
        val sim = similar
        if (sim != null) {
            val warn = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                background = Ui.rounded(Ui.DANGER_SOFT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.DANGER_BORDER)
                isClickable = true
                setOnClickListener {
                    similarDismissedKey = null
                    rebuild()
                }
            }
            warn.addView(Ui.tv(hostContext, "⚠", 13f, Ui.DANGER, bold = true))
            warn.addView(
                Ui.tv(hostContext, "二维码与已有名片重复", 12f, Ui.DANGER, bold = true),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(6f) },
            )
            warn.addView(Ui.tv(hostContext, "查看对比 ›", 11.5f, Ui.TEXT))
            left.addView(warn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) })
        }

        // 对比切换
        val toggleRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        val toggleOriginal = toggleChip("校正原图", viewMode == 0) { if (viewMode != 0) { viewMode = 0; rebuild() } }
        val toggleEnhanced = toggleChip("画质增强", viewMode == 1) { if (viewMode != 1) { viewMode = 1; rebuild() } }
        toggleRow.addView(toggleOriginal, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30f)).apply { rightMargin = dp(3f) })
        toggleRow.addView(toggleEnhanced, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30f)))
        left.addView(toggleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })

        // 增强强度滑块
        val strength = r.enhanceStrength.coerceIn(0f, 1f)
        val sliderRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2f), 0, 0)
        }
        sliderRow.addView(Ui.tv(hostContext, "增强强度", 11.5f, Ui.TEXT_SECONDARY))
        val strengthLabel = Ui.tv(
            hostContext,
            "${(strength * 100).roundToInt()}%",
            11.5f,
            Ui.ACCENT,
            bold = true,
        )
        val strengthBar = SeekBar(hostContext).apply {
            max = 100
            progress = (strength * 100).roundToInt().coerceIn(0, 100)
            progressTintList = ColorStateList.valueOf(Ui.ACCENT)
            thumbTintList = ColorStateList.valueOf(Ui.ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) strengthLabel.text = "$progress%"
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit

                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    val progress = seekBar?.progress ?: return
                    val value = progress / 100f
                    if (abs(value - strength) > 0.005f) callbacks.onReviewEnhanceStrength(value)
                }
            })
        }
        sliderRow.addView(
            strengthBar,
            LinearLayout.LayoutParams(0, dp(34f), 1f).apply {
                leftMargin = dp(8f)
                rightMargin = dp(2f)
            },
        )
        sliderRow.addView(strengthLabel)
        left.addView(
            sliderRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
            },
        )

        // 工具
        val tools = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8f), 0, 0)
        }
        tools.addView(Ui.button(hostContext, "↻  旋转 90°", Ui.BtnStyle.CHIP, 12.5f).apply {
            setOnClickListener { callbacks.onReviewRotate() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32f)).apply { bottomMargin = dp(5f) })
        tools.addView(Ui.button(hostContext, "⌗  调整四角", Ui.BtnStyle.CHIP, 12.5f).apply {
            setOnClickListener {
                adjusting = true
                rebuild()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32f)).apply { bottomMargin = dp(5f) })
        tools.addView(Ui.button(hostContext, "⌖  精确框选二维码", Ui.BtnStyle.CHIP, 12.5f).apply {
            if (preciseQrMode) {
                setTextColor(Ui.ACCENT)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                background = Ui.ripple(
                    Ui.rounded(Ui.ACCENT_SOFT, dp(13f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER),
                )
            }
            setOnClickListener {
                preciseQrMode = !preciseQrMode
                rebuild()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32f)).apply { bottomMargin = dp(5f) })
        tools.addView(Ui.button(hostContext, "↺  " + (if (side == Side.FRONT) "重新拍摄" else "重拍背面"), Ui.BtnStyle.CHIP, 12.5f).apply {
            setOnClickListener { callbacks.onReviewRetake() }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32f)))
        left.addView(tools)

        left.addView(View(hostContext), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val primary = Ui.button(
            hostContext,
            when {
                side == Side.FRONT -> "下一步 · 扫描背面  →"
                saving -> "正在建档…"
                else -> "✓  确认建档"
            },
            Ui.BtnStyle.PRIMARY,
            15.5f,
        ).apply {
            isEnabled = !saving
            alpha = if (saving) 0.6f else 1f
            setOnClickListener {
                if (side == Side.FRONT) callbacks.onReviewNext() else callbacks.onReviewConfirm()
            }
        }
        left.addView(primary, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48f)))

        // 预览舞台
        val stage = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
        }
        val base = if (viewMode == 1) r.enhanced else r.raw
        val display = Vision.rotateBitmap(base, r.rotation)
        val img = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(display)
        }
        stage.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val qrOverlay = QrBoxOverlay(hostContext).apply {
            setHits(r.qrHits, display.width, display.height)
            preciseMode = preciseQrMode
            onHitClick = { index ->
                editingIndex = index
                rebuild()
            }
            onManualPick = { sx, sy ->
                callbacks.onReviewManualQrPick(
                    sx / display.width.coerceAtLeast(1),
                    sy / display.height.coerceAtLeast(1),
                )
            }
            onRegionPick = { l, t, rr, b ->
                callbacks.onReviewManualQrRegion(
                    l / display.width.coerceAtLeast(1),
                    t / display.height.coerceAtLeast(1),
                    rr / display.width.coerceAtLeast(1),
                    b / display.height.coerceAtLeast(1),
                )
            }
        }
        stage.addView(qrOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        if (side == Side.BACK && frontResult != null) {
            val mini = FrameLayout(hostContext).apply {
                background = Ui.rounded(Ui.IMAGE_BADGE_BG, dp(10f).toFloat(), dp(1f).toFloat(), 0x33FFFFFF)
                setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            }
            val miniImg = ImageView(hostContext).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(Vision.rotateBitmap(frontResult!!.enhanced, frontResult!!.rotation))
                clipToOutline = true
                background = Ui.rounded(Ui.SURFACE_ALT, dp(7f).toFloat())
            }
            mini.addView(miniImg, FrameLayout.LayoutParams(dp(92f), dp(58f)))
            val tag = Ui.tv(hostContext, "正面", 9.5f, Color.WHITE, bold = true)
            mini.addView(tag, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = dp(2f)
            })
            stage.addView(mini, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                leftMargin = dp(10f)
                topMargin = dp(10f)
            })
        }
        if (portrait) {
            body.addView(stage, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.42f).apply {
                bottomMargin = dp(10f)
            })
            body.addView(left, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.58f))
        } else {
            body.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.42f))
            body.addView(stage, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.58f).apply {
                leftMargin = dp(10f)
            })
        }
        root.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    private fun toggleChip(text: String, active: Boolean, onClick: () -> Unit): TextView = TextView(hostContext).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
        includeFontPadding = false
        setPadding(dp(14f), 0, dp(14f), 0)
        setTextColor(if (active) Ui.ACCENT else Ui.TEXT_SECONDARY)
        if (active) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        background = if (active) Ui.rounded(Ui.SURFACE, dp(9f).toFloat(), dp(1f).toFloat(), Ui.BORDER) else Ui.rounded(0x00000000, dp(9f).toFloat())
        isClickable = true
        setOnClickListener { onClick() }
    }

    /** 二维码链接查看/编辑浮层 */
    private fun buildLinkEditOverlay(index: Int, hit: QrHit): View {
        val scrim = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.SCRIM)
            isClickable = true
            setOnClickListener { }
        }
        Ui.enableBackdropBlur(scrim)
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        val titleRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(Ui.tv(hostContext, "二维码链接", 17f, Ui.TEXT, bold = true))
        titleRow.addView(
            Ui.categoryPill(hostContext, hit.link.category, Ui.ACCENT, Ui.ACCENT_SOFT, 10.5f),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            },
        )
        card.addView(titleRow)

        card.addView(
            Ui.tv(hostContext, "网址", 11f, Ui.TEXT_MUTED, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
        val input = EditText(hostContext).apply {
            setText(hit.link.url)
            setSelection(text.length)
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT_MUTED)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSingleLine = false
            maxLines = 3
            gravity = Gravity.TOP or Gravity.START
            minHeight = dp(64f)
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        card.addView(
            input,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        val error = Ui.tv(hostContext, "", 11f, Ui.DANGER).apply { visibility = View.GONE }
        card.addView(
            error,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            },
        )

        var dismissDialog: () -> Unit = {}
        val submit = {
            val raw = input.text.toString().trim()
            val cleaned = QrLinks.cleanUrl(raw)
            if (cleaned == null) {
                error.text = "请输入有效的网址（http/https 或支持的 App 链接）"
                error.visibility = View.VISIBLE
            } else {
                dismissDialog()
                callbacks.onReviewEditLink(index, cleaned)
            }
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                submit()
                true
            } else false
        }

        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancelBtn = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply {
            setOnClickListener { dismissDialog() }
        }
        foot.addView(cancelBtn, LinearLayout.LayoutParams(dp(84f), dp(38f)))
        val saveBtn = Ui.button(hostContext, "保存修改", Ui.BtnStyle.PRIMARY, 13f).apply {
            setOnClickListener { submit() }
        }
        foot.addView(saveBtn, LinearLayout.LayoutParams(dp(108f), dp(38f)).apply { leftMargin = dp(8f) })
        card.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        dismissDialog = {
            hideKeyboard()
            editingIndex = -1
            Ui.animateOverlayOut(scrim) { if (scrim.parent === this) removeView(scrim) }
        }

        val cardW = min(dp(600f), resources.displayMetrics.widthPixels - dp(32f))
        scrim.addView(
            card,
            FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        input.requestFocus()
        input.postDelayed({
            try {
                val imm = hostContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Exception) {
            }
        }, 120)
        return scrim
    }

    private fun hideKeyboard() {
        try {
            val imm = hostContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val focus = findFocus()
            if (focus != null) imm.hideSoftInputFromWindow(focus.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    /** 二维码链接重复警告浮层：展示命中的已建档名片与链接 */
    private fun buildCompareOverlay(match: LinkMatch): View {
        val scrim = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.SCRIM)
            isClickable = true
            setOnClickListener { }
        }
        Ui.enableBackdropBlur(scrim)
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        val titleRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(Ui.tv(hostContext, "⚠", 17f, Ui.DANGER, bold = true))
        titleRow.addView(
            Ui.tv(hostContext, "二维码与已有名片重复", 17f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8f) },
        )
        titleRow.addView(Ui.pill(hostContext, "命中 ${match.sharedLinkCount} 个链接", Ui.DANGER, Ui.DANGER_SOFT, 10f))
        card.addView(titleRow)
        card.addView(
            Ui.tv(
                hostContext,
                "当前名片识别到的二维码与已建档名片相同。\n如果这是同一联系人的不同版本名片，保存时可归入同一联系人。",
                11.5f,
                Ui.TEXT_SECONDARY,
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
        )

        val body = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val existingLabel = buildString {
            append("已建档 · ")
            append(HomeScreen.formatCardTime(match.record.createdAt))
            if (match.record.name.isNotBlank()) {
                append(" · ")
                append(match.record.name)
            }
        }
        body.addView(
            buildCompareCol(existingLabel, decodeThumb(match.record.frontPath)),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val detailCol = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(2f), 0, 0)
        }
        detailCol.addView(Ui.tv(hostContext, "命中的二维码链接", 10.5f, Ui.ACCENT, bold = true))
        val linkRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        linkRow.addView(Ui.categoryPill(hostContext, match.matchedLink.category, Ui.ACCENT, Ui.ACCENT_SOFT, 10f))
        linkRow.addView(
            Ui.tv(hostContext, match.matchedLink.url, 11f, Ui.TEXT).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8f) },
        )
        detailCol.addView(
            linkRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
        )
        if (match.record.contactId.isNotBlank()) {
            detailCol.addView(
                Ui.tv(hostContext, "可点击下方按钮归入同一联系人", 10.5f, Ui.TEXT_MUTED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) },
            )
        }
        body.addView(detailCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) })

        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val attach = Ui.button(hostContext, "归为同一联系人", Ui.BtnStyle.SOFT, 12.5f).apply {
            setOnClickListener { callbacks.onReviewAttachLinkMatch() }
        }
        foot.addView(
            attach,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36f)).apply { rightMargin = dp(8f) },
        )
        val ok = Ui.button(hostContext, "知道了", Ui.BtnStyle.SOFT, 13f).apply {
            setOnClickListener { dismissSimilar() }
        }
        foot.addView(ok, LinearLayout.LayoutParams(dp(96f), dp(36f)))
        card.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })

        val cardW = min(dp(600f), resources.displayMetrics.widthPixels - dp(32f))
        scrim.addView(card, FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return scrim
    }

    private fun buildCompareCol(label: String, bmp: Bitmap?): View {
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        }
        if (bmp != null) {
            val img = ImageView(hostContext).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
            }
            frame.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(132f)))
        } else {
            frame.addView(
                Ui.tv(hostContext, "暂无图片", 11.5f, Ui.TEXT_MUTED).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(132f)),
            )
        }
        col.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        col.addView(
            Ui.tv(hostContext, label, 10.5f, Ui.TEXT_SECONDARY).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5f)
                leftMargin = dp(2f)
            },
        )
        return col
    }

    private fun decodeThumb(path: String?): Bitmap? {
        if (path == null) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val maxDim = max(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 420) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        }
    }
}

/** 预览图二维码标注层：绘制识别框与类型标签，点击命中框触发编辑 */
private class QrBoxOverlay(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private var hits: List<QrHit> = emptyList()
    private var bitmapW = 0
    private var bitmapH = 0
    private var scale = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var pressedIndex = -1
    private var pendingPick: PointF? = null
    private var pendingRect: RectF? = null
    private var dragStart: PointF? = null
    private var dragCurrent: PointF? = null
    var preciseMode = false
    var onHitClick: ((Int) -> Unit)? = null
    var onManualPick: ((Float, Float) -> Unit)? = null
    var onRegionPick: ((Float, Float, Float, Float) -> Unit)? = null

    private val pendingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Ui.ACCENT
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }
    private val pendingFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Ui.ACCENT_SOFT
    }
    private val pendingRectF = RectF()
    private val dragRectF = RectF()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Ui.ACCENT_SOFT
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Ui.ACCENT
        strokeJoin = Paint.Join.ROUND
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Ui.ACCENT
    }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Ui.ON_ACCENT
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = Ui.sp(context, 10.5f)
    }
    private val box = RectF()
    private val labelRect = RectF()

    fun setHits(newHits: List<QrHit>, w: Int, h: Int) {
        hits = newHits
        bitmapW = w
        bitmapH = h
        pressedIndex = -1
        pendingPick = null
        pendingRect = null
        dragStart = null
        dragCurrent = null
        invalidate()
    }

    private fun computeFit() {
        if (bitmapW <= 0 || bitmapH <= 0 || width <= 0 || height <= 0) return
        scale = min(width.toFloat() / bitmapW, height.toFloat() / bitmapH)
        offsetX = (width - bitmapW * scale) / 2f
        offsetY = (height - bitmapH * scale) / 2f
    }

    private fun toView(src: RectF, out: RectF) {
        out.set(
            offsetX + src.left * scale,
            offsetY + src.top * scale,
            offsetX + src.right * scale,
            offsetY + src.bottom * scale,
        )
    }

    private fun insideImage(x: Float, y: Float): Boolean {
        val right = offsetX + bitmapW * scale
        val bottom = offsetY + bitmapH * scale
        return x >= offsetX && x <= right && y >= offsetY && y <= bottom
    }

    private fun toBitmapX(x: Float): Float = ((x - offsetX) / scale).coerceIn(0f, bitmapW.toFloat())
    private fun toBitmapY(y: Float): Float = ((y - offsetY) / scale).coerceIn(0f, bitmapH.toFloat())

    private fun drawSelectionRect(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        dragRectF.set(
            offsetX + l * scale,
            offsetY + t * scale,
            offsetX + r * scale,
            offsetY + b * scale,
        )
        canvas.drawRect(dragRectF, pendingFillPaint)
        pendingPaint.strokeWidth = 2f * density
        canvas.drawRect(dragRectF, pendingPaint)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (hits.isEmpty() && pendingPick == null && pendingRect == null && dragStart == null) return
        computeFit()
        if (scale <= 0f) return
        for ((i, hit) in hits.withIndex()) {
            toView(hit.rect, box)
            strokePaint.strokeWidth = (if (i == pressedIndex) 3.6f else 2.4f) * density
            canvas.drawRoundRect(box, 6f * density, 6f * density, fillPaint)
            canvas.drawRoundRect(box, 6f * density, 6f * density, strokePaint)

            val label = hit.link.category
            val padH = 6f * density
            val padV = 3f * density
            val labelH = labelTextPaint.textSize + padV * 2
            val iconSize = (labelTextPaint.textSize * 0.95f).toInt()
            val iconPad = 3f * density
            val icon = Ui.categoryIconDrawable(context, label, Ui.ON_ACCENT, iconSize)
            val labelW = labelTextPaint.measureText(label) + padH * 2 + (if (icon != null) iconSize + iconPad else 0f)
            var left = box.left
            var top = box.top - labelH - 2f * density
            if (top < offsetY) top = box.top + 2f * density
            left = left.coerceIn(0f, max(0f, width - labelW))
            top = top.coerceIn(0f, max(0f, height - labelH))
            labelRect.set(left, top, left + labelW, top + labelH)
            canvas.drawRoundRect(labelRect, labelH / 2f, labelH / 2f, labelBgPaint)
            var textX = labelRect.left + padH
            if (icon != null) {
                val iconLeft = textX.toInt()
                val iconTop = (labelRect.centerY() - iconSize / 2f).toInt()
                icon.setBounds(iconLeft, iconTop, iconLeft + iconSize, iconTop + iconSize)
                icon.draw(canvas)
                textX += iconSize + iconPad
            }
            val baseline = labelRect.centerY() - (labelTextPaint.descent() + labelTextPaint.ascent()) / 2f
            canvas.drawText(label, textX, baseline, labelTextPaint)
        }
        pendingPick?.let { p ->
            val vx = offsetX + p.x * scale
            val vy = offsetY + p.y * scale
            val r = 18f * density
            pendingPaint.strokeWidth = 2f * density
            canvas.drawCircle(vx, vy, r, pendingPaint)
            canvas.drawLine(vx - r - 4f * density, vy, vx - 6f * density, vy, pendingPaint)
            canvas.drawLine(vx + 6f * density, vy, vx + r + 4f * density, vy, pendingPaint)
            canvas.drawLine(vx, vy - r - 4f * density, vx, vy - 6f * density, pendingPaint)
            canvas.drawLine(vx, vy + 6f * density, vx, vy + r + 4f * density, pendingPaint)
        }
        pendingRect?.let { r -> drawSelectionRect(canvas, r.left, r.top, r.right, r.bottom) }
        val ds = dragStart
        val dc = dragCurrent
        if (pressedIndex == -2 && ds != null && dc != null) {
            dragRectF.set(
                min(ds.x, dc.x),
                min(ds.y, dc.y),
                max(ds.x, dc.x),
                max(ds.y, dc.y),
            )
            canvas.drawRect(dragRectF, pendingFillPaint)
            pendingPaint.strokeWidth = 2f * density
            canvas.drawRect(dragRectF, pendingPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        computeFit()
        if (scale <= 0f) return false
        val slop = 10f * density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!preciseMode) {
                    val idx = hitIndexAt(event.x, event.y, slop)
                    if (idx >= 0) {
                        pressedIndex = idx
                        parent?.requestDisallowInterceptTouchEvent(true)
                        invalidate()
                        return true
                    }
                }
                if (!insideImage(event.x, event.y)) return false
                pressedIndex = -2
                pendingPick = null
                pendingRect = null
                dragStart = PointF(event.x, event.y)
                dragCurrent = PointF(event.x, event.y)
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedIndex == -2) {
                    dragCurrent?.set(event.x, event.y)
                    invalidate()
                    return true
                }
                return pressedIndex != -1
            }
            MotionEvent.ACTION_UP -> {
                val idx = pressedIndex
                pressedIndex = -1
                if (idx == -2) {
                    val start = dragStart
                    val endX = event.x
                    val endY = event.y
                    dragStart = null
                    dragCurrent = null
                    if (start != null) {
                        val dx = abs(start.x - endX)
                        val dy = abs(start.y - endY)
                        if (preciseMode && (dx > 14f * density || dy > 14f * density)) {
                            val l = toBitmapX(min(start.x, endX))
                            val t = toBitmapY(min(start.y, endY))
                            val r = toBitmapX(max(start.x, endX))
                            val b = toBitmapY(max(start.y, endY))
                            pendingRect = RectF(l, t, r, b)
                            invalidate()
                            performClick()
                            onRegionPick?.invoke(l, t, r, b)
                        } else {
                            val sx = toBitmapX(endX)
                            val sy = toBitmapY(endY)
                            pendingPick = PointF(sx, sy)
                            invalidate()
                            performClick()
                            onManualPick?.invoke(sx, sy)
                        }
                    } else {
                        invalidate()
                    }
                    return true
                }
                invalidate()
                if (idx >= 0 && hitIndexAt(event.x, event.y, slop) == idx) {
                    performClick()
                    onHitClick?.invoke(idx)
                }
                return idx != -1
            }
            MotionEvent.ACTION_CANCEL -> {
                val had = pressedIndex != -1
                pressedIndex = -1
                dragStart = null
                dragCurrent = null
                invalidate()
                return had
            }
        }
        return super.onTouchEvent(event)
    }

    private fun hitIndexAt(x: Float, y: Float, slop: Float): Int {
        for ((i, hit) in hits.withIndex()) {
            toView(hit.rect, box)
            if (x >= box.left - slop && x <= box.right + slop && y >= box.top - slop && y <= box.bottom + slop) return i
        }
        return -1
    }
}

/** 调整四角子页：图片占满视窗（悬浮标题与右侧操作列），四角圆点可拖动 */
class AdjustView(context: Context, private val callbacks: Callbacks) : FrameLayout(context) {

    interface Callbacks {
        fun onAdjustCancel()
        fun onAdjustApply(corners: List<PointF>)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private lateinit var imageView: AdjustImageView
    private lateinit var sideLabel: TextView

    init {
        background = DoodleBackgroundDrawable(context)
        // 图片铺满整屏，不再被顶部标题栏和底部按钮栏挤压
        imageView = AdjustImageView(context)
        addView(imageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 顶部悬浮：返回 + “调整四角” + 正反面标签，直接叠在图上方
        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), 0)
        }
        val back = Ui.iconButton(context, "←").apply { setOnClickListener { callbacks.onAdjustCancel() } }
        topRow.addView(back, LinearLayout.LayoutParams(dp(42f), dp(42f)))
        topRow.addView(
            Ui.tv(context, "调整四角", 13f, Ui.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
                background = Ui.rounded(Ui.SURFACE, dp(100f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10f) },
        )
        sideLabel = Ui.pill(context, "", Ui.TEXT_SECONDARY, Ui.SURFACE, 11f)
        topRow.addView(sideLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8f) })
        addView(topRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))

        // 右侧操作列：确认校正 / 取消
        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val apply = Ui.button(context, "✓\n确认\n校正", Ui.BtnStyle.PRIMARY, 13.5f).apply {
            maxLines = 4
            setPadding(dp(6f), dp(8f), dp(6f), dp(8f))
            setLineSpacing(dp(3f).toFloat(), 1.0f)
            setOnClickListener { callbacks.onAdjustApply(imageView.getCorners()) }
        }
        actions.addView(apply, LinearLayout.LayoutParams(dp(70f), dp(114f)))
        val cancel = Ui.button(context, "取消", Ui.BtnStyle.SOFT, 14f).apply {
            setOnClickListener { callbacks.onAdjustCancel() }
        }
        actions.addView(cancel, LinearLayout.LayoutParams(dp(70f), dp(48f)).apply { topMargin = dp(10f) })
        addView(
            actions,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                rightMargin = dp(12f)
            },
        )

        // 底部悬浮操作提示
        val tip = Ui.tv(context, "拖动圆点对齐名片四角", 11.5f, Ui.TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            background = Ui.rounded(Ui.SURFACE, dp(100f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
        }
        addView(tip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(14f)
        })
    }

    fun setData(scene: Bitmap, corners: List<PointF>, side: Side) {
        sideLabel.text = if (side == Side.FRONT) "正面" else "背面"
        imageView.setData(scene, corners)
    }

    /** 显示场景图，四角圆点可拖动 */
    private class AdjustImageView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private var bitmap: Bitmap? = null
        private val corners = ArrayList<PointF>()
        private var activeIndex = -1
        private var scale = 1f
        private var left = 0f
        private var top = 0f
        private var dragging = false

        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xA6000000.toInt()
        }
        private val polyFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Ui.ACCENT_SOFT
        }
        private val polyStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Ui.ACCENT
            strokeWidth = 2.5f * density
            strokeJoin = Paint.Join.ROUND
        }
        private val handleHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Ui.ACCENT_BORDER
        }
        private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Ui.ACCENT
            strokeWidth = 2.6f * density
        }
        private val path = Path()
        private val polyPath = Path()

        init {
            isClickable = true
            contentDescription = "拖动圆点对齐名片四角"
        }

        fun setData(scene: Bitmap, newCorners: List<PointF>) {
            bitmap = scene
            corners.clear()
            corners.addAll(newCorners.map { PointF(it.x, it.y) })
            activeIndex = -1
            invalidate()
        }

        fun getCorners(): List<PointF> = corners.map { PointF(it.x, it.y) }

        private fun computeFit() {
            val b = bitmap ?: return
            val vw = width.toFloat()
            val vh = height.toFloat()
            if (vw <= 0f || vh <= 0f) return
            scale = min(vw / b.width, vh / b.height)
            left = (vw - b.width * scale) / 2f
            top = (vh - b.height * scale) / 2f
        }

        private fun toView(p: PointF): PointF = PointF(left + p.x * scale, top + p.y * scale)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val b = bitmap ?: return
            computeFit()
            val dst = RectF(left, top, left + b.width * scale, top + b.height * scale)
            canvas.drawBitmap(b, null, dst, bitmapPaint)
            if (corners.size != 4) return

            // 多边形之外压暗
            polyPath.reset()
            corners.forEachIndexed { i, p ->
                val v = toView(p)
                if (i == 0) polyPath.moveTo(v.x, v.y) else polyPath.lineTo(v.x, v.y)
            }
            polyPath.close()
            path.reset()
            path.fillType = Path.FillType.EVEN_ODD
            path.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
            path.addPath(polyPath)
            canvas.drawPath(path, dimPaint)

            // 多边形高亮 + 描边
            canvas.drawPath(polyPath, polyFill)
            canvas.drawPath(polyPath, polyStroke)

            // 四角手柄
            for ((i, p) in corners.withIndex()) {
                val v = toView(p)
                val r = if (i == activeIndex || (dragging && i == activeIndex)) 1.15f else 1f
                canvas.drawCircle(v.x, v.y, 18f * density * r, handleHalo)
                canvas.drawCircle(v.x, v.y, 11f * density * r, handleFill)
                canvas.drawCircle(v.x, v.y, 11f * density * r, handleStroke)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val b = bitmap ?: return false
            computeFit()
            val touchPx = 30f * density
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    var best = -1
                    var bestDist = touchPx
                    for (i in corners.indices) {
                        val v = toView(corners[i])
                        val d = hypot((event.x - v.x).toDouble(), (event.y - v.y).toDouble()).toFloat()
                        if (d < bestDist) {
                            bestDist = d
                            best = i
                        }
                    }
                    if (best < 0) return false
                    activeIndex = best
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging || activeIndex < 0) return false
                    val sx = ((event.x - left) / scale).coerceIn(1f, b.width - 2f)
                    val sy = ((event.y - top) / scale).coerceIn(1f, b.height - 2f)
                    corners[activeIndex] = PointF(sx, sy)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return false
                    dragging = false
                    activeIndex = -1
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
