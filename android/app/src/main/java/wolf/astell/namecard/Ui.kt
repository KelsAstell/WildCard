package wolf.astell.namecard

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import java.util.WeakHashMap

/**
 * 统一的配色、尺寸与常用控件工厂。
 * 默认亮色主题，夜间主题跟随系统 uiMode 切换；色板参考 deluxebot.wingmark.cn：
 * 亮色为浅灰底 + 白卡片 + 橙色强调，暗色为深灰底 + 青色强调。
 */
object Ui {
    var isNight: Boolean = false
        private set

    // 页面与容器
    var BG = 0xFFF0F2F5.toInt()
    var SURFACE = 0xFFFFFFFF.toInt()
    var SURFACE_ALT = 0xFFE8EAED.toInt()

    // 文字
    var TEXT = 0xFF111827.toInt()
    var TEXT_SECONDARY = 0xFF4B5563.toInt()
    var TEXT_MUTED = 0xFF9CA3AF.toInt()

    // 强调色（白天蓝色天使蓝 / 夜间绿色恶魔绿）
    var ACCENT = 0xFF265CA7.toInt()
    var ACCENT_DEEP = 0xFF1B427A.toInt()
    var ACCENT_SOFT = 0x1F265CA7
    var ACCENT_BORDER = 0x59265CA7
    var ON_ACCENT = 0xFFFFFFFF.toInt()

    // 边框与状态
    var BORDER = 0xFFD1D5DB.toInt()
    var BORDER_LIGHT = 0xFFE5E7EB.toInt()
    var DANGER = 0xFFDC2626.toInt()
    var DANGER_SOFT = 0x1FDC2626
    var DANGER_BORDER = 0x4DDC2626

    // 相机取景页的玻璃控件
    var GLASS = 0xCCFFFFFF.toInt()
    var GLASS_BORDER = 0x33111827
    var GLASS_TEXT = 0xFF111827.toInt()

    // 遮罩与提示
    var SCRIM = 0xB3000000.toInt()
    var OVERLAY_BG = 0xE6F0F2F5.toInt()
    var TOAST_BG = 0xCC000000.toInt()
    val TOAST_TEXT: Int = Color.WHITE
    val IMAGE_BADGE_BG: Int = 0xCC000000.toInt()

    /** 当前选择的昼夜主题（启动前由设置覆盖） */
    var themeMode: ThemeMode = ThemeMode.SYSTEM

    private var appliedThemeKey: String? = null

    private fun resolveNight(mode: ThemeMode, config: Configuration): Boolean {
        val systemNight = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return when (mode) {
            ThemeMode.SYSTEM -> systemNight
            ThemeMode.DEMON_GREEN -> true
            ThemeMode.ANGEL_BLUE, ThemeMode.PCD_GRAY -> false
        }
    }

    private fun themeKey(mode: ThemeMode, night: Boolean): String = mode.name + "|" + night

    /** 按主题模式与系统配置刷新色板；返回配色是否发生变化 */
    fun applyTheme(config: Configuration): Boolean {
        val night = resolveNight(themeMode, config)
        val key = themeKey(themeMode, night)
        val changed = appliedThemeKey != null && appliedThemeKey != key
        if (key != appliedThemeKey) {
            appliedThemeKey = key
            isNight = night
            when {
                night -> applyNightPalette()
                themeMode == ThemeMode.PCD_GRAY -> applyGrayPalette()
                else -> applyLightPalette()
            }
        }
        return changed
    }

    /** 若切换到指定主题模式，配色是否会实际变化（用于决定是否播放切换动画） */
    fun wouldThemeChange(config: Configuration, mode: ThemeMode): Boolean {
        val key = themeKey(mode, resolveNight(mode, config))
        return appliedThemeKey != null && appliedThemeKey != key
    }

    private fun applyLightPalette() {
        BG = 0xFFF0F2F5.toInt()
        SURFACE = 0xFFFFFFFF.toInt()
        SURFACE_ALT = 0xFFE8EAED.toInt()

        TEXT = 0xFF111827.toInt()
        TEXT_SECONDARY = 0xFF4B5563.toInt()
        TEXT_MUTED = 0xFF9CA3AF.toInt()

        ACCENT = 0xFF265CA7.toInt()
        ACCENT_DEEP = 0xFF1B427A.toInt()
        ACCENT_SOFT = 0x1F265CA7
        ACCENT_BORDER = 0x59265CA7
        ON_ACCENT = 0xFFFFFFFF.toInt()

        BORDER = 0xFFD1D5DB.toInt()
        BORDER_LIGHT = 0xFFE5E7EB.toInt()
        DANGER = 0xFFDC2626.toInt()
        DANGER_SOFT = 0x1FDC2626
        DANGER_BORDER = 0x4DDC2626

        GLASS = 0xCCFFFFFF.toInt()
        GLASS_BORDER = 0x33111827
        GLASS_TEXT = 0xFF111827.toInt()

        SCRIM = 0x66F0F2F5.toInt()
        OVERLAY_BG = 0xE6F0F2F5.toInt()
        TOAST_BG = 0xCC000000.toInt()
    }

    private fun applyGrayPalette() {
        applyLightPalette()
        ACCENT = 0xFF7F8287.toInt()
        ACCENT_DEEP = 0xFF5F6266.toInt()
        ACCENT_SOFT = 0x1F7F8287
        ACCENT_BORDER = 0x4D7F8287
        ON_ACCENT = 0xFFFFFFFF.toInt()
    }

    private fun applyNightPalette() {
        BG = 0xFF121212.toInt()
        SURFACE = 0xFF1E1E1E.toInt()
        SURFACE_ALT = 0xFF2A2A2A.toInt()

        TEXT = 0xFFFFFFFF.toInt()
        TEXT_SECONDARY = 0xFFAAAAAA.toInt()
        TEXT_MUTED = 0xFF8A8A8A.toInt()

        ACCENT = 0xFF0FDC78.toInt()
        ACCENT_DEEP = 0xFF0A9E56.toInt()
        ACCENT_SOFT = 0x1F0FDC78
        ACCENT_BORDER = 0x4D0FDC78
        ON_ACCENT = 0xFF000000.toInt()

        BORDER = 0xFF3A3A3A.toInt()
        BORDER_LIGHT = 0xFF444444.toInt()
        DANGER = 0xFFE74C3C.toInt()
        DANGER_SOFT = 0x1FE74C3C
        DANGER_BORDER = 0x4DE74C3C

        GLASS = 0xB3121212.toInt()
        GLASS_BORDER = 0x33FFFFFF
        GLASS_TEXT = 0xFFFFFFFF.toInt()

        SCRIM = 0x99060A12.toInt()
        OVERLAY_BG = 0xE6121212.toInt()
        TOAST_BG = 0xCC000000.toInt()
    }

    fun dp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.density
    fun dpI(ctx: Context, v: Float): Int = dp(ctx, v).toInt()
    fun sp(ctx: Context, v: Float): Float = v * ctx.resources.displayMetrics.scaledDensity

    /** 扩列状态对应的（文字色，底色）；已扩列固定为绿色，不跟随主题强调色 */
    fun statusColors(status: String): Pair<Int, Int> = when (status) {
        CardStatus.EXPANDED -> if (isNight) 0xFF22C55E.toInt() to 0x1F22C55E else 0xFF16A34A.toInt() to 0x1F16A34A
        CardStatus.EXPIRED -> DANGER to DANGER_SOFT
        CardStatus.UNEXPANDED -> TEXT_SECONDARY to SURFACE_ALT
        else -> TEXT to SURFACE_ALT
    }

    fun rounded(color: Int, radius: Float, strokeWidth: Float = 0f, strokeColor: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.setColor(color)
        d.cornerRadius = radius
        if (strokeWidth > 0f) d.setStroke(strokeWidth.toInt(), strokeColor)
        return d
    }

    fun ripple(bg: GradientDrawable, rippleColor: Int = if (isNight) 0x33FFFFFF else 0x1F000000): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(rippleColor), bg, null)

    fun tv(
        ctx: Context,
        text: String,
        sizeSp: Float,
        color: Int,
        bold: Boolean = false,
        letterSpacing: Float = 0f,
    ): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        if (bold) {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        if (letterSpacing != 0f) this.letterSpacing = letterSpacing
        includeFontPadding = false
    }

    enum class BtnStyle { PRIMARY, SOFT, DANGER, CHIP, QUIET_DANGER }

    fun button(ctx: Context, text: String, style: BtnStyle = BtnStyle.PRIMARY, sizeSp: Float = 15f): TextView {
        val padH = dpI(ctx, if (style == BtnStyle.CHIP) 12f else 20f)
        val padV = dpI(ctx, if (style == BtnStyle.CHIP) 4f else 6f)
        val view = TextView(ctx).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            includeFontPadding = false
            maxLines = 1
        }
        when (style) {
            BtnStyle.PRIMARY -> {
                view.setTextColor(ON_ACCENT)
                view.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                view.background = ripple(
                    rounded(ACCENT, dp(ctx, 14f), dp(ctx, 1f), ACCENT_DEEP),
                    if (isNight) 0x33000000 else 0x33FFFFFF,
                )
            }
            BtnStyle.SOFT -> {
                view.setTextColor(TEXT)
                view.background = ripple(rounded(SURFACE_ALT, dp(ctx, 14f), dp(ctx, 1f), BORDER))
            }
            BtnStyle.DANGER -> {
                view.setTextColor(Color.WHITE)
                view.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                view.background = ripple(rounded(DANGER, dp(ctx, 14f), dp(ctx, 1f), DANGER))
            }
            BtnStyle.CHIP -> {
                view.setTextColor(TEXT)
                view.background = ripple(rounded(SURFACE, dp(ctx, 13f), dp(ctx, 1f), BORDER))
            }
            BtnStyle.QUIET_DANGER -> {
                view.setTextColor(DANGER)
                view.background = ripple(rounded(DANGER_SOFT, dp(ctx, 13f), dp(ctx, 1f), DANGER_BORDER))
            }
        }
        return view
    }

    fun iconButton(ctx: Context, glyph: String): TextView = TextView(ctx).apply {
        text = glyph
        gravity = Gravity.CENTER
        setTextColor(GLASS_TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        includeFontPadding = false
        isClickable = true
        background = ripple(rounded(GLASS, dp(ctx, 22f), dp(ctx, 1f), GLASS_BORDER))
        layoutParams = android.widget.FrameLayout.LayoutParams(dpI(ctx, 44f), dpI(ctx, 44f))
    }

    fun pill(ctx: Context, text: String, textColor: Int, bgColor: Int, sizeSp: Float = 11f): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(dpI(ctx, 10f), dpI(ctx, 4f), dpI(ctx, 10f), dpI(ctx, 4f))
        background = rounded(bgColor, dp(ctx, 100f))
    }

    /** 联系信息类型对应的矢量图标资源，未知类型使用问号兜底 */
    fun categoryIcon(category: String): Int = when (category) {
        "哔哩哔哩" -> R.drawable.ic_cat_bilibili
        "微信" -> R.drawable.ic_cat_wechat
        "QQ音乐" -> R.drawable.ic_cat_qqmusic
        "腾讯文档" -> R.drawable.ic_cat_tencentdocs
        "QQ" -> R.drawable.ic_cat_qq
        "抖音" -> R.drawable.ic_cat_douyin
        "小红书" -> R.drawable.ic_cat_xiaohongshu
        "淘宝" -> R.drawable.ic_cat_taobao
        "京东" -> R.drawable.ic_cat_jd
        "微博" -> R.drawable.ic_cat_weibo
        "知乎" -> R.drawable.ic_cat_zhihu
        "网易云音乐" -> R.drawable.ic_cat_netease
        "支付宝" -> R.drawable.ic_cat_alipay
        "钉钉" -> R.drawable.ic_cat_dingtalk
        "领英" -> R.drawable.ic_cat_linkedin
        "GitHub" -> R.drawable.ic_cat_github
        else -> R.drawable.ic_cat_other
    }

    /** 取着色后的分类图标，bounds 已设为 sizePx × sizePx */
    fun categoryIconDrawable(ctx: Context, category: String, tint: Int, sizePx: Int): android.graphics.drawable.Drawable? {
        val d = ctx.getDrawable(categoryIcon(category))?.mutate() ?: return null
        d.setTint(tint)
        d.setBounds(0, 0, sizePx, sizePx)
        return d
    }

    /** 带分类图标的类型标签 */
    fun categoryPill(ctx: Context, category: String, textColor: Int, bgColor: Int, sizeSp: Float = 11f): TextView =
        pill(ctx, category, textColor, bgColor, sizeSp).apply {
            val iconSize = dpI(ctx, sizeSp + 2f)
            val icon = categoryIconDrawable(ctx, category, textColor, iconSize)
            if (icon != null) {
                setCompoundDrawables(icon, null, null, null)
                compoundDrawablePadding = dpI(ctx, 4f)
            }
        }

    private val blurCounts = WeakHashMap<View, Int>()

    /**
     * 浮层/弹窗背景模糊：挂载时给同级视图加 RenderEffect 模糊，卸载时恢复。
     * Android 12 以下不支持背景模糊，仅保留浅色柔和遮罩。
     */
    fun enableBackdropBlur(overlay: View, radiusDp: Float = 8f) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val listener = object : View.OnAttachStateChangeListener {
            private val blurred = ArrayList<View>()
            override fun onViewAttachedToWindow(v: View) {
                val parent = v.parent as? android.view.ViewGroup ?: return
                val radius = radiusDp * v.resources.displayMetrics.density
                for (i in 0 until parent.childCount) {
                    val child = parent.getChildAt(i)
                    if (child === v) continue
                    val prev = blurCounts[child] ?: 0
                    blurCounts[child] = prev + 1
                    if (prev == 0) {
                        child.setRenderEffect(
                            RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP),
                        )
                    }
                    blurred.add(child)
                }
            }

            override fun onViewDetachedFromWindow(v: View) {
                for (child in blurred) {
                    val prev = blurCounts[child] ?: 0
                    if (prev <= 1) {
                        blurCounts.remove(child)
                        child.setRenderEffect(null)
                    } else {
                        blurCounts[child] = prev - 1
                    }
                }
                blurred.clear()
            }
        }
        overlay.addOnAttachStateChangeListener(listener)
        if (overlay.isAttachedToWindow) listener.onViewAttachedToWindow(overlay)
    }

    /** 浮层/弹窗打开过渡：自动取第一个子视图作为过渡内容 */
    fun animateOverlayIn(root: View) {
        animateOverlayIn(root, (root as? android.view.ViewGroup)?.getChildAt(0))
    }

    /** 浮层/弹窗关闭过渡：自动取第一个子视图作为过渡内容 */
    fun animateOverlayOut(root: View, onEnd: () -> Unit) {
        animateOverlayOut(root, (root as? android.view.ViewGroup)?.getChildAt(0), onEnd)
    }

    /** 浮层/弹窗打开过渡：遮罩淡入，内容带张力回弹上浮 */
    fun animateOverlayIn(root: View, content: View?) {
        val c = content ?: root
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            root.alpha = 1f
            c.translationY = 0f
            c.scaleX = 1f
            c.scaleY = 1f
            return
        }
        root.animate().cancel()
        content?.animate()?.cancel()
        root.alpha = 0f
        root.animate()
            .alpha(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator(1.8f))
            .start()
        if (content != null) {
            val d = content.resources.displayMetrics.density
            content.translationY = 30f * d
            content.scaleX = 0.90f
            content.scaleY = 0.90f
            content.animate()
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(360L)
                .setInterpolator(OvershootInterpolator(1.15f))
                .start()
        }
    }

    /** 浮层/弹窗关闭过渡：遮罩淡出，内容加速下沉收起，结束后执行 onEnd */
    fun animateOverlayOut(root: View, content: View?, onEnd: () -> Unit) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            root.alpha = 0f
            onEnd()
            return
        }
        root.animate().cancel()
        content?.animate()?.cancel()
        root.animate()
            .alpha(0f)
            .setDuration(170L)
            .setInterpolator(AccelerateInterpolator(1.8f))
            .withEndAction(onEnd)
            .start()
        if (content != null) {
            val d = content.resources.displayMetrics.density
            content.animate()
                .translationY(18f * d)
                .scaleX(0.94f)
                .scaleY(0.94f)
                .setDuration(170L)
                .setInterpolator(AccelerateInterpolator(1.8f))
                .start()
        }
    }
}

/** 大号方形开关：滑块与凹槽等高，开启/关闭时带滑动过渡 */
class SquareSwitchView(
    context: Context,
    initialChecked: Boolean,
    private val onChange: (Boolean) -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dpf(v: Float): Float = v * density

    var checked: Boolean = initialChecked
        set(value) {
            if (field == value) return
            field = value
            updateDesc()
            animateTo(if (value) 1f else 0f)
        }

    private var fraction = if (initialChecked) 1f else 0f
    private var animator: android.animation.ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dpf(1.2f)
    }
    private val trackRect = RectF()
    private val thumbRect = RectF()

    init {
        isClickable = true
        isFocusable = true
        updateDesc()
        setOnClickListener {
            checked = !checked
            onChange(checked)
        }
    }

    /** 外部校验失败时静默回退，不触发回调 */
    fun setCheckedSilently(value: Boolean) {
        if (checked == value) return
        checked = value
        updateDesc()
        animator?.cancel()
        fraction = if (value) 1f else 0f
        invalidate()
    }

    private fun updateDesc() {
        contentDescription = if (checked) "已开启" else "已关闭"
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            fraction = target
            invalidate()
            return
        }
        animator = android.animation.ValueAnimator.ofFloat(fraction, target).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                fraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = dpf(72f).toInt() + paddingLeft + paddingRight
        val h = dpf(36f).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val radius = dpf(8f)
        trackRect.set(0f, 0f, w, h)
        trackPaint.color = blendColor(Ui.SURFACE_ALT, Ui.ACCENT, fraction)
        canvas.drawRoundRect(trackRect, radius, radius, trackPaint)
        borderPaint.color = blendColor(Ui.BORDER, Ui.ACCENT_DEEP, fraction)
        trackRect.inset(dpf(0.6f), dpf(0.6f))
        canvas.drawRoundRect(trackRect, radius, radius, borderPaint)

        // 方形滑块与凹槽等高，开启时滑到右侧
        val thumbSize = h
        val left = fraction * (w - thumbSize)
        thumbRect.set(left + dpf(1f), dpf(1f), left + thumbSize - dpf(1f), h - dpf(1f))
        thumbPaint.color = blendColor(Ui.TEXT_MUTED, Ui.ON_ACCENT, fraction)
        canvas.drawRoundRect(thumbRect, radius - dpf(1f), radius - dpf(1f), thumbPaint)
    }

    private fun blendColor(from: Int, to: Int, t: Float): Int {
        val p = t.coerceIn(0f, 1f)
        val a = Color.alpha(from) + ((Color.alpha(to) - Color.alpha(from)) * p).toInt()
        val r = Color.red(from) + ((Color.red(to) - Color.red(from)) * p).toInt()
        val g = Color.green(from) + ((Color.green(to) - Color.green(from)) * p).toInt()
        val b = Color.blue(from) + ((Color.blue(to) - Color.blue(from)) * p).toInt()
        return Color.argb(a, r, g, b)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }
}
