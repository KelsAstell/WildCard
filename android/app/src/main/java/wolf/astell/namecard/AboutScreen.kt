package wolf.astell.namecard

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 关于页：开发者联系方式、项目仓库与系统信息 */
class AboutScreen(
    private val hostContext: Context,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onAboutBack()
        fun onAboutOpenLink(url: String, appUrl: String? = null)
    }

    private data class InfoRow(val label: String, val value: String, val url: String? = null, val appUrl: String? = null)

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    init {
        background = DoodleBackgroundDrawable(hostContext)
        build()
    }

    private fun build() {
        val scroll = ScrollView(hostContext).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
        }
        val content = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(10f), dp(18f), dp(48f))
        }

        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val back = Ui.iconButton(hostContext, "←").apply {
            setOnClickListener { callbacks.onAboutBack() }
        }
        header.addView(back, LinearLayout.LayoutParams(dp(42f), dp(42f)))
        header.addView(
            Ui.tv(hostContext, "关于", 22f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            },
        )
        content.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        content.addView(
            buildInfoCard(
                "✦",
                "开发者",
                listOf(
                    InfoRow("开发者", "大以巴狼艾斯"),
                    InfoRow(
                        "QQ",
                        "435570123",
                        "https://qm.qq.com/q/ejvsMWUCmQ",
                        "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=435570123&card_type=person&source=qrcode",
                    ),
                    InfoRow("哔哩哔哩", "大以巴狼艾斯", "https://space.bilibili.com/65394319"),
                    InfoRow("GitHub", "@KelsAstell", "https://github.com/KelsAstell"),
                    InfoRow("项目仓库", "KelsAstell/WildCard", "https://github.com/KelsAstell/WildCard"),
                    InfoRow("爱发电", "点击前往", "https://ifdian.net/a/xxsrk"),
                ),
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(18f)
            },
        )

        val metrics = resources.displayMetrics
        content.addView(
            buildInfoCard(
                "◎",
                "系统信息",
                listOf(
                    InfoRow("Android 版本", "${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）"),
                    InfoRow("设备型号", "${Build.MANUFACTURER} ${Build.MODEL}"),
                    InfoRow("屏幕分辨率", "${metrics.widthPixels} × ${metrics.heightPixels}"),
                    InfoRow("屏幕密度", "${metrics.densityDpi} dpi"),
                    InfoRow("相机", if (hasFeature(PackageManager.FEATURE_CAMERA_ANY)) "可用" else "不可用"),
                    InfoRow("自动对焦", if (hasFeature(PackageManager.FEATURE_CAMERA_AUTOFOCUS)) "支持" else "不支持"),
                    InfoRow("闪光灯", if (hasFeature(PackageManager.FEATURE_CAMERA_FLASH)) "支持" else "不支持"),
                    InfoRow("识别引擎", "OpenCV 4.12.0"),
                    InfoRow("二维码", "ZXing 3.5.3"),
                    InfoRow("版本", appVersionName()),
                ),
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            },
        )

        scroll.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        content.alpha = 0f
        content.translationY = dp(16f).toFloat()
        content.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun buildInfoCard(icon: String, title: String, rows: List<InfoRow>): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(18f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(14f), dp(14f), dp(12f), dp(8f))
        }
        val head = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(hostContext).apply {
            text = icon
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Ui.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = Ui.rounded(Ui.ACCENT_SOFT, dp(8f).toFloat())
        }
        head.addView(badge, LinearLayout.LayoutParams(dp(26f), dp(26f)))
        head.addView(
            Ui.tv(hostContext, title, 12.5f, Ui.ACCENT, bold = true, letterSpacing = 0.04f),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            },
        )
        card.addView(head)
        card.addView(
            View(hostContext).apply { setBackgroundColor(Ui.BORDER_LIGHT) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                topMargin = dp(10f)
                bottomMargin = dp(2f)
            },
        )
        rows.forEachIndexed { index, row ->
            val rowView = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4f), dp(11f), dp(4f), dp(11f))
                if (row.url != null) {
                    isClickable = true
                    background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
                    setOnClickListener { callbacks.onAboutOpenLink(row.url, row.appUrl) }
                }
            }
            rowView.addView(Ui.tv(hostContext, row.label, 12.5f, Ui.TEXT_SECONDARY))
            rowView.addView(
                Ui.tv(hostContext, row.value, 12.5f, if (row.url != null) Ui.ACCENT else Ui.TEXT, bold = row.url != null).apply {
                    gravity = Gravity.END
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12f) },
            )
            if (row.url != null) {
                rowView.addView(
                    Ui.tv(hostContext, "›", 15f, Ui.TEXT_MUTED),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = dp(4f)
                    },
                )
            }
            card.addView(rowView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (index != rows.lastIndex) {
                card.addView(
                    View(hostContext).apply { setBackgroundColor(Ui.BORDER_LIGHT) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                        leftMargin = dp(4f)
                        rightMargin = dp(4f)
                    },
                )
            }
        }
        return card
    }

    private fun hasFeature(name: String): Boolean = hostContext.packageManager.hasSystemFeature(name)

    @Suppress("DEPRECATION")
    private fun appVersionName(): String = try {
        hostContext.packageManager.getPackageInfo(hostContext.packageName, 0).versionName ?: "1.0"
    } catch (_: Exception) {
        "1.0"
    }
}
