package wolf.astell.namecard

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** 翻面提示页：正面已就绪，引导继续扫描背面 / 跳过背面直接建档 */
class PromptScreen(
    private val hostContext: Context,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onPromptBack()
        fun onPromptScanBack()
        fun onPromptSkip()
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var frontBitmap: Bitmap? = null
    private var saving = false
    private var flipAnimator: ValueAnimator? = null

    init {
        background = DoodleBackgroundDrawable(hostContext)
    }

    fun setData(front: ScanResult, saving: Boolean) {
        this.frontBitmap = Vision.rotateBitmap(front.enhanced, front.rotation)
        this.saving = saving
        rebuild()
    }

    override fun onDetachedFromWindow() {
        flipAnimator?.cancel()
        flipAnimator = null
        super.onDetachedFromWindow()
    }

    private fun rebuild() {
        flipAnimator?.cancel()
        flipAnimator = null
        removeAllViews()
        val busy = saving
        val root = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 顶栏
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(10f), dp(18f), dp(4f))
        }
        val back = Ui.iconButton(hostContext, "←").apply {
            isEnabled = !busy
            setOnClickListener { callbacks.onPromptBack() }
        }
        header.addView(back, LinearLayout.LayoutParams(dp(42f), dp(42f)))
        val steps = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), 0, 0, 0)
        }
        steps.addView(Ui.pill(hostContext, "✓ 正面", Ui.TEXT_SECONDARY, Ui.SURFACE_ALT, 11.5f))
        steps.addView(Ui.tv(hostContext, "—", 12f, Ui.TEXT_MUTED, bold = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(6f)
            rightMargin = dp(6f)
        })
        steps.addView(Ui.pill(hostContext, "2 背面 · 当前", Ui.ON_ACCENT, Ui.ACCENT, 11.5f))
        header.addView(steps, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        // 主体：横屏左右排布，竖屏上下排布
        val portrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val body = LinearLayout(hostContext).apply {
            orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            if (portrait) {
                setPadding(dp(20f), dp(6f), dp(20f), dp(8f))
            } else {
                setPadding(dp(20f), dp(4f), dp(20f), dp(10f))
            }
        }

        // 左：名片翻转提示动画（正面 ⇄ 背面，循环播放）
        val visual = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
        }
        val cardW = dp(160f)
        val cardH = dp(98f)
        val flipCard = FrameLayout(hostContext).apply {
            cameraDistance = 12000f * density
            clipChildren = false
        }
        val frontWrap = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE, dp(13f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
            elevation = Ui.dp(hostContext, 4f)
        }
        frontWrap.addView(ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(frontBitmap)
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val seal = Ui.tv(hostContext, "✓", 12f, Ui.ON_ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.rounded(Ui.ACCENT, dp(12f).toFloat())
        }
        frontWrap.addView(seal, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.END or Gravity.BOTTOM).apply {
            bottomMargin = dp(3f)
            rightMargin = dp(3f)
        })
        val backWrap = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Ui.rounded(Ui.SURFACE_ALT, dp(13f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER)
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            rotationY = 180f
            visibility = View.INVISIBLE
        }
        backWrap.addView(Ui.tv(hostContext, "▣", 24f, Ui.TEXT_MUTED).apply { gravity = Gravity.CENTER_HORIZONTAL })
        backWrap.addView(Ui.tv(hostContext, "名片背面", 14f, Ui.TEXT, bold = true).apply { gravity = Gravity.CENTER_HORIZONTAL })
        backWrap.addView(
            Ui.tv(hostContext, "等待扫描", 11f, Ui.TEXT_MUTED).apply { gravity = Gravity.CENTER_HORIZONTAL },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3f) },
        )
        flipCard.addView(frontWrap, FrameLayout.LayoutParams(cardW, cardH))
        flipCard.addView(backWrap, FrameLayout.LayoutParams(cardW, cardH))
        visual.addView(flipCard, LinearLayout.LayoutParams(cardW, cardH))

        // 翻转曲线：缓入缓出，带明显节奏变化而非匀速
        val flipEase = PathInterpolator(0.45f, 0f, 0.2f, 1f)
        val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 4200L
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { a ->
                val t = a.animatedFraction
                val angle = when {
                    t < 0.22f -> 180f * flipEase.getInterpolation(t / 0.22f)
                    t < 0.62f -> 180f
                    t < 0.84f -> 180f + 180f * flipEase.getInterpolation((t - 0.62f) / 0.22f)
                    else -> 360f
                }
                flipCard.rotationY = angle
                val showBack = angle > 90f && angle < 270f
                frontWrap.visibility = if (showBack) View.INVISIBLE else View.VISIBLE
                backWrap.visibility = if (showBack) View.VISIBLE else View.INVISIBLE
            }
        }
        flipAnimator = anim
        anim.start()
        if (portrait) {
            body.addView(visual, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            })
        } else {
            body.addView(visual, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.46f).apply {
                gravity = Gravity.CENTER_VERTICAL
            })
        }

        // 右：文案与操作
        val right = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            if (portrait) {
                setPadding(0, dp(8f), 0, 0)
            } else {
                setPadding(dp(14f), 0, 0, 0)
            }
        }
        right.addView(Ui.tv(hostContext, "正面已就绪，\n翻到另一面继续扫描。", 23f, Ui.TEXT, bold = true).apply {
            setLineSpacing(dp(4f).toFloat(), 1.0f)
        })
        val scanBack = Ui.button(hostContext, "继续扫描背面  →", Ui.BtnStyle.PRIMARY, 15.5f).apply {
            isEnabled = !busy
            alpha = if (busy) 0.6f else 1f
            setOnClickListener { callbacks.onPromptScanBack() }
        }
        right.addView(scanBack, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46f)).apply { topMargin = dp(14f) })
        val skip = Ui.button(hostContext, if (saving) "正在建档…" else "✓  跳过背面，直接建档", Ui.BtnStyle.SOFT, 13.5f).apply {
            isEnabled = !busy
            alpha = if (busy) 0.6f else 1f
            setOnClickListener { callbacks.onPromptSkip() }
        }
        right.addView(skip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40f)).apply { topMargin = dp(8f) })
        if (portrait) {
            body.addView(right, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        } else {
            body.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.54f))
        }
        root.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }
}
