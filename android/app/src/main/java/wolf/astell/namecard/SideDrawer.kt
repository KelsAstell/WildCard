package wolf.astell.namecard

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * 可复用的左侧抽屉菜单：在页面任意位置右滑打开，包含首页、所有名片、设置入口。
 * 宿主页面需要：把 [attach] 放在根布局内容之后，并在 dispatchTouchEvent 中调用 [onTouchEvent]。
 */
class SideDrawer(
    private val host: FrameLayout,
    private val context: Context,
    private val onOpenHome: () -> Unit,
    private val onOpenAllCards: () -> Unit,
    private val onOpenContacts: () -> Unit,
    private val onOpenTransfer: () -> Unit,
    private val onOpenWebUi: () -> Unit,
    private val onOpenSettings: () -> Unit,
) {
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private val panelWidth = dp(276f).toFloat()

    private val scrim: View
    private val panel: View
    private var open = false
    private var tracking = false
    private var gestureActive = false
    private var downX = 0f
    private var downY = 0f
    private var closeDownX = 0f
    private var closeDownY = 0f

    init {
        scrim = View(context).apply {
            setBackgroundColor(0x99000000.toInt())
            visibility = View.GONE
            alpha = 0f
            isClickable = true
            setOnClickListener { close() }
        }
        panel = buildPanel()
    }

    /** 把遮罩与面板挂到宿主最上层；宿主重建视图后需重新调用 */
    fun attach() {
        if (open) closeImmediate()
        (scrim.parent as? android.view.ViewGroup)?.removeView(scrim)
        (panel.parent as? android.view.ViewGroup)?.removeView(panel)
        host.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        host.addView(panel, FrameLayout.LayoutParams(panelWidth.toInt(), FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START))
    }

    fun dismiss(): Boolean {
        if (!open) return false
        close()
        return true
    }

    /** @return true 表示事件被抽屉手势消费，宿主不应继续分发 */
    fun onTouchEvent(ev: MotionEvent): Boolean {
        if (gestureActive) {
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                gestureActive = false
            }
            return true
        }
        if (open) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    closeDownX = ev.x
                    closeDownY = ev.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.x - closeDownX
                    val dy = ev.y - closeDownY
                    if (dx < -dp(48f) && abs(dx) > abs(dy) * 1.2f) {
                        close()
                        return true
                    }
                }
            }
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (tracking) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (dx > dp(48f) && dx > abs(dy) * 1.2f) {
                        tracking = false
                        gestureActive = true
                        open()
                        return true
                    } else if (abs(dy) > dp(24f) && abs(dy) > abs(dx) * 1.2f) {
                        tracking = false
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return false
    }

    private fun open() {
        if (open) return
        open = true
        tracking = false
        scrim.visibility = View.VISIBLE
        scrim.animate().alpha(1f).setDuration(180).start()
        panel.visibility = View.VISIBLE
        panel.animate().translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
    }

    private fun close() {
        if (!open) return
        open = false
        scrim.animate().alpha(0f).setDuration(160).withEndAction {
            if (!open) scrim.visibility = View.GONE
        }.start()
        panel.animate().translationX(-panelWidth).setDuration(200).withEndAction {
            if (!open) panel.visibility = View.GONE
        }.start()
    }

    private fun closeImmediate() {
        open = false
        scrim.animate().cancel()
        panel.animate().cancel()
        scrim.alpha = 0f
        scrim.visibility = View.GONE
        panel.translationX = -panelWidth
        panel.visibility = View.GONE
    }

    private fun buildPanel(): View {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(22f), dp(18f), dp(18f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                setColor(Ui.SURFACE)
                cornerRadii = floatArrayOf(0f, 0f, dp(24f).toFloat(), dp(24f).toFloat(), dp(24f).toFloat(), dp(24f).toFloat(), 0f, 0f)
                setStroke(dp(1f), Ui.BORDER)
            }
            elevation = Ui.dp(context, 10f)
            visibility = View.GONE
            translationX = -panelWidth
            isClickable = true
        }
        // 头部品牌
        val brand = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandLogo = ImageView(context).apply {
            setImageResource(R.drawable.app_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "WildCard"
        }
        brand.addView(brandLogo, LinearLayout.LayoutParams(dp(42f), dp(42f)))
        val brandCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        brandCol.addView(Ui.tv(context, "WildCard", 17f, Ui.TEXT, bold = true))
        brandCol.addView(
            Ui.tv(context, "斯宝名片 by 大以巴狼艾斯", 10.5f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
            },
        )
        brand.addView(brandCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10f) })
        panel.addView(brand, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        panel.addView(
            View(context).apply { setBackgroundColor(Ui.BORDER_LIGHT) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                topMargin = dp(16f)
                bottomMargin = dp(12f)
            },
        )

        panel.addView(
            buildRow("⌂", "首页", "名片统计与最近名片") {
                close()
                onOpenHome()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        panel.addView(
            buildRow("▤", "所有名片", "搜索与高级筛选") {
                close()
                onOpenAllCards()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        panel.addView(
            buildRow("◉", "联系人", "汇总联系信息与时间线") {
                close()
                onOpenContacts()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        panel.addView(
            buildRow("⇅", "导入/导出", "备份与恢复联系人数据") {
                close()
                onOpenTransfer()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        panel.addView(
            buildRow("▣", "WebUI", "局域网网页访问与接口") {
                close()
                onOpenWebUi()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        panel.addView(
            buildRow("⚙", "设置", "相机、画质与主题") {
                close()
                onOpenSettings()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )

        panel.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
        panel.addView(
            Ui.tv(context, "v${appVersionName()}", 10.5f, Ui.TEXT_MUTED).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            },
        )

        return panel
    }

    private fun buildRow(icon: String, label: String, subtitle: String, onClick: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(12f), dp(10f), dp(12f))
            background = Ui.ripple(Ui.rounded(0x00000000, dp(14f).toFloat()))
            isClickable = true
            setOnClickListener { onClick() }
        }
        val iconBox = TextView(context).apply {
            text = icon
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Ui.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = Ui.rounded(Ui.ACCENT_SOFT, dp(10f).toFloat())
        }
        row.addView(iconBox, LinearLayout.LayoutParams(dp(38f), dp(38f)))
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.tv(context, label, 14.5f, Ui.TEXT, bold = true))
        col.addView(
            Ui.tv(context, subtitle, 10.5f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
            },
        )
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12f) })
        row.addView(Ui.tv(context, "›", 17f, Ui.TEXT_MUTED))
        return row
    }

    @Suppress("DEPRECATION")
    private fun appVersionName(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
    } catch (_: Exception) {
        "1.0"
    }
}
