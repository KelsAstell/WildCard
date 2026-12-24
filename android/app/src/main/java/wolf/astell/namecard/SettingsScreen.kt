package wolf.astell.namecard

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 设置页：画质预览、摄像头、画面大小、画质、帧率、昼夜主题 */
class SettingsScreen(
    private val hostContext: Context,
    initial: AppSettings,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onSettingsUpdate(settings: AppSettings)
        fun onSettingsThemeChange(settings: AppSettings, originX: Float, originY: Float)
        fun onSettingsRequestCamera(onReady: () -> Unit)
        fun onSettingsOpenHome()
        fun onSettingsOpenAllCards()
        fun onSettingsOpenContacts()
        fun onSettingsOpenTransfer()
        fun onSettingsOpenWebUi()
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var current = initial
    private lateinit var drawer: SideDrawer

    private var contentRoot: View? = null
    private var themeRevealAnimator: ValueAnimator? = null
    private var themeRevealBackdrop: View? = null
    private var scrollView: ScrollView? = null
    private var previewController: CameraController? = null
    private var previewTexture: TextureView? = null
    private var previewStatus: android.widget.TextView? = null
    private var previewWarning: android.widget.TextView? = null
    private var previewRunning = false
    private var previewError: String? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val mainHandler = Handler(Looper.getMainLooper())

    private val previewListener = object : CameraController.Listener {
        override fun onCameraReady(uprightWidth: Int, uprightHeight: Int, torchSupported: Boolean) {
            mainHandler.post {
                if (!previewRunning) return@post
                val w = min(uprightWidth, uprightHeight)
                val h = max(uprightWidth, uprightHeight)
                previewStatus?.text = "画面 ${w}×${h} · ${qualityLabel()} · 目标 ${current.fps} FPS · 统计中…"
            }
        }

        override fun onCameraGeometryChanged(uprightWidth: Int, uprightHeight: Int) = Unit

        override fun onCameraError(message: String) {
            mainHandler.post {
                if (!isAttachedToWindow) return@post
                previewRunning = false
                previewError = "预览失败：$message"
                releasePreview()
                rebuild()
            }
        }

        override fun onAnalysisFrame(pixels: IntArray, width: Int, height: Int) = Unit
    }

    private fun onPreviewFps(actualFps: Double, targetFps: Int) {
        mainHandler.post {
            if (!previewRunning) return@post
            val size = sizeLabel(current.sizeWidth, current.sizeHeight)
            val actual = String.format(Locale.US, "%.1f", actualFps)
            previewStatus?.text = "画面 $size · ${qualityLabel()} · 目标 $targetFps FPS · 实际 $actual FPS"
            val low = targetFps > 0 && actualFps < targetFps * 0.8
            previewWarning?.visibility = if (low) View.VISIBLE else View.GONE
        }
    }

    init {
        drawer = SideDrawer(
            this,
            hostContext,
            onOpenHome = { callbacks.onSettingsOpenHome() },
            onOpenAllCards = { callbacks.onSettingsOpenAllCards() },
            onOpenContacts = { callbacks.onSettingsOpenContacts() },
            onOpenTransfer = { callbacks.onSettingsOpenTransfer() },
            onOpenWebUi = { callbacks.onSettingsOpenWebUi() },
            onOpenSettings = {},
        )
        rebuild()
    }

    fun dismissDrawer(): Boolean = drawer.dismiss()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (drawer.onTouchEvent(ev)) return true
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            val loc = IntArray(2)
            getLocationInWindow(loc)
            lastTouchX = loc[0] + ev.x
            lastTouchY = loc[1] + ev.y
        }
        return super.dispatchTouchEvent(ev)
    }

    fun onOrientationChanged() {
        rebuild()
    }

    /** 宿主完成主题切换后按新色板重建当前设置页（保留滚动位置），给定原点时从该处展开新界面 */
    fun onThemeApplied(originX: Float? = null, originY: Float = 0f) {
        rebuild(originX, originY)
    }

    /** 宿主进入后台/锁屏：释放预览相机 */
    fun onHostPause() {
        if (previewController != null) {
            releasePreview()
        }
    }

    /** 宿主回到前台/解锁：恢复画质预览 */
    fun onHostResume() {
        if (previewRunning && previewController == null && isAttachedToWindow) {
            startPreviewController()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelThemeReveal()
        previewRunning = false
        releasePreview()
        mainHandler.removeCallbacksAndMessages(null)
    }

    private fun applyChange(transform: (AppSettings) -> AppSettings) {
        current = transform(current)
        callbacks.onSettingsUpdate(current)
        rebuild()
    }

    private fun releasePreview() {
        previewController?.stop()
        previewController = null
    }

    private fun startPreviewController() {
        val tv = previewTexture ?: return
        previewError = null
        val c = CameraController(hostContext, tv, current)
        c.listener = previewListener
        c.previewFpsListener = { actual, target -> onPreviewFps(actual, target) }
        previewController = c
        c.start()
    }

    private fun sizeLabel(w: Int, h: Int): String {
        val preset = CameraSettingsOptions.SIZES.firstOrNull { it.width == w && it.height == h }
        return if (preset != null) "${preset.label} · ${preset.width}×${preset.height}" else "$w×$h"
    }

    private fun qualityLabel(): String =
        CameraSettingsOptions.QUALITIES.getOrElse(current.quality) { "高清" }

    private fun statusText(): String {
        previewError?.let { return it }
        val size = sizeLabel(current.sizeWidth, current.sizeHeight)
        return when {
            previewRunning -> "画面 $size · ${qualityLabel()} · 目标 ${current.fps} FPS · 统计中…"
            else -> "画面 $size · ${qualityLabel()} · 目标 ${current.fps} FPS（未开启预览）"
        }
    }

    private data class CameraOption(val id: String?, val label: String)

    private data class OptionItem(
        val label: String,
        val selected: Boolean,
        val swatch: Int? = null,
        val hollowSwatch: Boolean = false,
        val onClick: () -> Unit,
    )

    /** 查询该摄像头普通预览会话支持的最高帧率（AE target FPS ranges 上限） */
    private fun maxSupportedFps(cameraId: String?): Int? {
        if (cameraId == null) return null
        return try {
            val manager = hostContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            manager.getCameraCharacteristics(cameraId)
                .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.maxOfOrNull { it.upper }
        } catch (_: Exception) {
            null
        }
    }

    private fun listCameras(): List<CameraOption> {
        val out = ArrayList<CameraOption>()
        try {
            val manager = hostContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var back = 0
            var front = 0
            var other = 0
            for (id in manager.cameraIdList) {
                val facing = try {
                    manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING)
                } catch (_: Exception) {
                    null
                }
                val label = when (facing) {
                    CameraCharacteristics.LENS_FACING_BACK -> {
                        back++
                        if (back > 1) "后置摄像头 $back" else "后置摄像头"
                    }
                    CameraCharacteristics.LENS_FACING_FRONT -> {
                        front++
                        if (front > 1) "前置摄像头 $front" else "前置摄像头"
                    }
                    else -> {
                        other++
                        if (other > 1) "外接摄像头 $other" else "外接摄像头"
                    }
                }
                out.add(CameraOption(id, label))
            }
        } catch (_: Exception) {
        }
        if (out.isEmpty()) out.add(CameraOption(null, "默认后置摄像头"))
        return out
    }

    private fun rebuild(revealX: Float? = null, revealY: Float = 0f) {
        val prevScrollY = scrollView?.scrollY ?: 0
        cancelThemeReveal()
        val prevRoot = contentRoot
        releasePreview()
        // 主题色可能在页内切换，重建时同步刷新涂鸦背景
        background = DoodleBackgroundDrawable(hostContext)
        scrollView = null
        previewTexture = null
        previewStatus = null
        previewWarning = null

        val root = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
        }

        // 顶栏（返回由系统返回手势/返回键处理）
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20f), dp(16f), dp(18f), dp(4f))
        }
        header.addView(
            Ui.tv(hostContext, "设置", 20f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        root.addView(header)

        val scroll = ScrollView(hostContext).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(6f), dp(18f), dp(24f))
        }

        // 画质预览
        list.addView(
            buildPreviewCard(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        // 摄像头
        val cameras = listCameras()
        val selectedCameraId = current.cameraId?.takeIf { id -> cameras.any { it.id == id } }
            ?: cameras.firstOrNull { it.label.startsWith("后置") }?.id
            ?: cameras.first().id
        list.addView(
            buildSection(
                "摄像头",
                null,
                cameras.map { opt ->
                    OptionItem(opt.label, selectedCameraId == opt.id) {
                        applyChange { it.copy(cameraId = opt.id) }
                    }
                },
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        // 画面大小
        list.addView(
            buildSection(
                "画面大小",
                null,
                CameraSettingsOptions.SIZES.map { preset ->
                    OptionItem("${preset.label} · ${preset.width}×${preset.height}", current.sizeWidth == preset.width && current.sizeHeight == preset.height) {
                        applyChange { it.copy(sizeWidth = preset.width, sizeHeight = preset.height) }
                    }
                },
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        // 画质
        list.addView(
            buildSection(
                "画质",
                null,
                CameraSettingsOptions.QUALITIES.mapIndexed { index, label ->
                    OptionItem(label, current.quality == index) {
                        applyChange { it.copy(quality = index) }
                    }
                },
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        // 帧率（按当前摄像头普通预览会话支持的上限过滤）
        val maxFps = maxSupportedFps(selectedCameraId)
        val fpsChoices = if (maxFps != null) {
            CameraSettingsOptions.FPS.filter { it <= maxFps }.ifEmpty { listOf(maxFps) }
        } else {
            CameraSettingsOptions.FPS
        }
        val effectiveFps = if (maxFps != null) minOf(current.fps, maxFps) else current.fps
        val fpsSubtitle = when {
            maxFps == null -> null
            current.fps > maxFps -> "当前将按 $maxFps FPS 生效"
            else -> "本机最高支持 $maxFps FPS"
        }
        list.addView(
            buildSection(
                "帧率",
                fpsSubtitle,
                fpsChoices.map { fps ->
                    OptionItem("$fps FPS", effectiveFps == fps) {
                        applyChange { it.copy(fps = fps) }
                    }
                },
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        // 昼夜主题
        val themeItems = ThemeMode.values().map { mode ->
            val label = if (mode == ThemeMode.SYSTEM) "跟随系统" else mode.label
            val swatch = when (mode) {
                ThemeMode.ANGEL_BLUE -> 0xFF265CA7.toInt()
                ThemeMode.DEMON_GREEN -> 0xFF0FDC78.toInt()
                ThemeMode.PCD_GRAY -> 0xFF7F8287.toInt()
                ThemeMode.SYSTEM -> 0x00000000
            }
            OptionItem(label, current.theme == mode, swatch, hollowSwatch = mode == ThemeMode.SYSTEM) {
                if (current.theme != mode) {
                    val next = current.copy(theme = mode)
                    current = next
                    callbacks.onSettingsThemeChange(next, lastTouchX, lastTouchY)
                }
            }
        }
        list.addView(
            buildSection("昼夜主题", null, themeItems),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        list.addView(
            buildSwitchSection(
                "屏幕方向",
                "跟随系统旋转方向",
                "关闭后锁定为竖屏",
                current.followSystemRotation,
            ) { checked ->
                // 仅更新开关与设置，由系统方向变化按需重建，避免重复重建导致画面抽动
                current = current.copy(followSystemRotation = checked)
                callbacks.onSettingsUpdate(current)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        list.addView(
            Ui.tv(hostContext, "修改后立即生效，下次进入扫描页将使用新的相机参数。", 11f, Ui.TEXT_MUTED).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(14f), 0, 0)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        scroll.addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        root.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        // 每个页面根节点自带一份涂鸦背景，主题切换时旧页面可作为展开动画的完整底层
        val frame = CircleRevealFrame(hostContext).apply {
            background = DoodleBackgroundDrawable(hostContext)
        }
        frame.addView(root, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentRoot = frame
        drawer.attach()
        scrollView = scroll
        if (prevScrollY > 0) {
            // 在首帧绘制前恢复滚动位置，避免重建后先从顶部闪一下再跳回
            scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    if (scrollView === scroll) scroll.scrollTo(0, prevScrollY)
                    return true
                }
            })
        }
        if (previewRunning) startPreviewController()
        if (prevRoot != null && prevRoot !== frame) {
            if (revealX != null) {
                startThemeReveal(prevRoot, frame, revealX, revealY)
            } else if (prevRoot.parent === this) {
                removeView(prevRoot)
            }
        }
    }

    /** 从点击位置圆形展开新主题界面，旧界面作为底层保留到展开完成 */
    private fun startThemeReveal(backdrop: View, frame: CircleRevealFrame, originX: Float, originY: Float) {
        val loc = IntArray(2)
        getLocationInWindow(loc)
        val metrics = hostContext.resources.displayMetrics
        val w = (if (width > 0) width else metrics.widthPixels).toFloat()
        val h = (if (height > 0) height else metrics.heightPixels).toFloat()
        val cx = (originX - loc[0]).coerceIn(0f, w)
        val cy = (originY - loc[1]).coerceIn(0f, h)
        frame.revealCenterX = cx
        frame.revealCenterY = cy
        frame.revealRadius = 0f
        frame.clipToCircle = true
        val maxRadius = maxOf(
            hypot(cx.toDouble(), cy.toDouble()),
            hypot((w - cx).toDouble(), cy.toDouble()),
            hypot(cx.toDouble(), (h - cy).toDouble()),
            hypot((w - cx).toDouble(), (h - cy).toDouble()),
        ).toFloat()
        val anim = ValueAnimator.ofFloat(0f, maxRadius)
        anim.duration = 360L
        anim.interpolator = DecelerateInterpolator()
        anim.addUpdateListener { frame.revealRadius = it.animatedValue as Float }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (themeRevealAnimator !== animation) return
                themeRevealAnimator = null
                frame.clipToCircle = false
                val old = themeRevealBackdrop
                themeRevealBackdrop = null
                if (old != null && old.parent === this@SettingsScreen) removeView(old)
            }
        })
        themeRevealAnimator = anim
        themeRevealBackdrop = backdrop
        anim.start()
    }

    private fun cancelThemeReveal() {
        val anim = themeRevealAnimator
        val backdrop = themeRevealBackdrop
        themeRevealAnimator = null
        themeRevealBackdrop = null
        anim?.cancel()
        (contentRoot as? CircleRevealFrame)?.clipToCircle = false
        if (backdrop != null && backdrop.parent === this) removeView(backdrop)
    }

    private fun buildPreviewCard(): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        val head = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), 0, dp(4f), dp(6f))
        }
        head.addView(
            Ui.tv(hostContext, "画质预览", 12.5f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val toggle = Ui.button(hostContext, if (previewRunning) "停止预览" else "开启预览", Ui.BtnStyle.CHIP, 11.5f).apply {
            setOnClickListener {
                if (previewRunning) {
                    previewRunning = false
                    previewError = null
                    rebuild()
                } else {
                    callbacks.onSettingsRequestCamera {
                        if (isAttachedToWindow && !previewRunning) {
                            previewRunning = true
                            previewError = null
                            rebuild()
                        }
                    }
                }
            }
        }
        head.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30f)))
        card.addView(head)

        val frame = FrameLayout(hostContext).apply {
            background = Ui.rounded(0xFF111827.toInt(), dp(10f).toFloat())
            clipToOutline = true
        }
        if (previewRunning) {
            val tv = TextureView(hostContext)
            previewTexture = tv
            frame.addView(tv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        } else {
            val message = previewError ?: "点击「开启预览」查看当前画质与流畅度"
            frame.addView(
                Ui.tv(hostContext, message, 11.5f, 0x99FFFFFF.toInt()).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
                },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        }
        card.addView(
            frame,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(132f)).apply { topMargin = dp(2f) },
        )

        val status = Ui.tv(hostContext, statusText(), 11f, Ui.TEXT_SECONDARY).apply {
            setPadding(dp(4f), dp(8f), dp(4f), 0)
        }
        previewStatus = status
        card.addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val warning = Ui.tv(hostContext, "⚠ 设备性能较低，建议调低画质", 11.5f, Ui.DANGER, bold = true).apply {
            setPadding(dp(4f), dp(4f), dp(4f), 0)
            visibility = View.GONE
        }
        previewWarning = warning
        card.addView(warning, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildSection(title: String, subtitle: String?, items: List<OptionItem>): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(12f), dp(12f), dp(12f), dp(10f))
        }
        val head = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f), 0, dp(4f), dp(6f))
        }
        head.addView(Ui.tv(hostContext, title, 12.5f, Ui.ACCENT, bold = true))
        if (subtitle != null) {
            head.addView(
                Ui.tv(hostContext, subtitle, 10.5f, Ui.TEXT_MUTED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dp(8f)
                },
            )
        }
        card.addView(head)

        for ((index, item) in items.withIndex()) {
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                isClickable = true
                if (item.selected) {
                    background = Ui.ripple(
                        Ui.rounded(Ui.ACCENT_SOFT, dp(11f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER),
                    )
                } else {
                    background = Ui.ripple(Ui.rounded(0x00000000, dp(11f).toFloat()))
                }
                setOnClickListener { item.onClick() }
            }
            if (item.swatch != null) {
                val dot = View(hostContext).apply {
                    background = if (item.hollowSwatch) {
                        Ui.rounded(item.swatch, dp(7f).toFloat(), dp(1.5f).toFloat(), Ui.TEXT_MUTED)
                    } else {
                        Ui.rounded(item.swatch, dp(7f).toFloat(), dp(1f).toFloat(), 0x33000000)
                    }
                }
                row.addView(dot, LinearLayout.LayoutParams(dp(14f), dp(14f)).apply { rightMargin = dp(10f) })
            }
            row.addView(
                Ui.tv(hostContext, item.label, 13.5f, if (item.selected) Ui.TEXT else Ui.TEXT_SECONDARY, bold = item.selected),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (item.selected) {
                row.addView(Ui.tv(hostContext, "✓", 14f, Ui.ACCENT, bold = true))
            }
            card.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    if (index > 0) topMargin = dp(4f)
                },
            )
        }
        return card
    }

    private fun buildSwitchSection(
        title: String,
        label: String,
        subtitle: String,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(12f), dp(12f), dp(12f), dp(10f))
        }
        card.addView(
            Ui.tv(hostContext, title, 12.5f, Ui.ACCENT, bold = true).apply {
                setPadding(dp(4f), 0, dp(4f), dp(6f))
            },
        )
        val row = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(8f), dp(8f))
            background = Ui.ripple(Ui.rounded(0x00000000, dp(11f).toFloat()))
        }
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.tv(hostContext, label, 13.5f, Ui.TEXT, bold = true))
        col.addView(
            Ui.tv(hostContext, subtitle, 10.5f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2f)
            },
        )
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val toggle = SquareSwitchView(hostContext, checked) { value -> onChange(value) }
        row.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return card
    }
}

/** 圆形展开容器：按半径裁剪自身与内容，用于主题切换时从点击处展开完整新界面 */
private class CircleRevealFrame(context: Context) : FrameLayout(context) {
    var revealCenterX = 0f
    var revealCenterY = 0f
    var revealRadius = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var clipToCircle = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val clipPath = Path()

    override fun draw(canvas: Canvas) {
        if (!clipToCircle) {
            super.draw(canvas)
            return
        }
        if (revealRadius <= 0f) return
        val save = canvas.save()
        clipPath.reset()
        clipPath.addCircle(revealCenterX, revealCenterY, revealRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        super.draw(canvas)
        canvas.restoreToCount(save)
    }
}
