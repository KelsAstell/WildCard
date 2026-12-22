package wolf.astell.namecard

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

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

    /** 按主题模式与系统配置刷新色板；返回配色是否发生变化 */
    fun applyTheme(config: Configuration): Boolean {
        val systemNight = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val night = when (themeMode) {
            ThemeMode.SYSTEM -> systemNight
            ThemeMode.DEMON_GREEN -> true
            ThemeMode.ANGEL_BLUE, ThemeMode.PCD_GRAY -> false
        }
        val key = themeMode.name + "|" + night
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

        SCRIM = 0xB3000000.toInt()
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

        SCRIM = 0xB3000000.toInt()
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
}
