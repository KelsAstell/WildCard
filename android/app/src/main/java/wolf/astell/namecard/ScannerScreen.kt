package wolf.astell.namecard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 扫描取景页：相机预览 + 自动四角识别 + 快门拍摄 + 相册导入 + 补光
 */
class ScannerScreen(
    private val hostContext: Context,
    private val side: Side,
    private val linkIndex: QrLinkIndex,
    private val settings: AppSettings,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onScannerClose()
        fun onScannerResult(result: ScanResult, needsAdjust: Boolean)
        fun onScannerNotify(message: String, isError: Boolean)
        fun onScannerPickImage()
        fun onScannerOpenCard(card: CardRecord)
        /** 相机启动完成或失败，宿主可收起入场遮罩 */
        fun onScannerRevealReady()
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private lateinit var preview: TextureView
    private lateinit var overlay: ScannerOverlayView
    private lateinit var fallback: FrameLayout
    private lateinit var processing: FrameLayout
    private lateinit var processingTitle: TextView
    private lateinit var shutter: ShutterButton
    private lateinit var rightGlyph: ImageView
    private lateinit var rightLabel: TextView
    private lateinit var rightTool: LinearLayout

    private val mainHandler = Handler(Looper.getMainLooper())
    private val detectorExecutor = Executors.newSingleThreadExecutor()
    private val qrExecutor = Executors.newSingleThreadExecutor()
    private var controller: CameraController? = null
    private var attached = false

    @Volatile
    private var detectBusy = false

    @Volatile
    private var qrBusy = false

    @Volatile
    private var activeQuadNorm: List<PointF>? = null

    private var dupCard: CardRecord? = null

    private val dupHide = Runnable {
        dupCard = null
        overlay.warning = null
    }

    @Volatile
    private var hintNorm: List<PointF>? = null
    @Volatile
    private var uprightW = 0
    @Volatile
    private var uprightH = 0
    private var guideRect = RectF()
    private var coverRect = RectF()

    private var cameraReady = false
    private var torchSupported = false
    private var torchOn = false
    private var busy = false
    private var lastFoundAt = 0L
    private var hostResumed = true
    private var retryCount = 0
    private var retryRunnable: Runnable? = null

    private val foundClear = Runnable {
        if (SystemClock.elapsedRealtime() - lastFoundAt > 520) {
            overlay.quad = null
            activeQuadNorm = null
            overlay.found = false
            shutter.active = false
        }
    }

    /** 相邻帧四角小幅抖动时做指数平滑；卡片明显移动时直接跟随新结果 */
    private fun stabilizeQuad(prev: List<PointF>, next: List<PointF>): List<PointF> {
        if (prev.size != 4 || next.size != 4) return next
        var move = 0.0
        for (i in 0 until 4) {
            move += hypot((prev[i].x - next[i].x).toDouble(), (prev[i].y - next[i].y).toDouble())
        }
        move /= 4
        if (move > 0.05) return next
        val alpha = 0.45f
        return List(4) {
            PointF(
                prev[it].x + (next[it].x - prev[it].x) * alpha,
                prev[it].y + (next[it].y - prev[it].y) * alpha,
            )
        }
    }

    init {
        setBackgroundColor(Ui.BG)
        buildUi()
        showFallbackStarting()
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                updateGeometry()
                if (attached && hostResumed && controller == null && retryRunnable == null) startCamera()
            }
        }
    }

    // -----------------------------------------------------------------------
    // UI
    // -----------------------------------------------------------------------

    private fun buildUi() {
        preview = TextureView(hostContext)
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        overlay = ScannerOverlayView(hostContext)
        overlay.onWarningClick = {
            dupCard?.let { callbacks.onScannerOpenCard(it) }
        }
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 顶栏
        val topBar = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), 0)
        }
        val closeBtn = Ui.iconButton(hostContext, "✕").apply {
            setOnClickListener { callbacks.onScannerClose() }
        }
        topBar.addView(closeBtn, LinearLayout.LayoutParams(dp(44f), dp(44f)))

        val centerCol = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val title = Ui.tv(
            hostContext,
            if (side == Side.FRONT) "扫描名片正面" else "扫描名片背面",
            15f,
            Ui.GLASS_TEXT,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            background = Ui.rounded(Ui.GLASS, dp(100f).toFloat(), dp(1f).toFloat(), Ui.GLASS_BORDER)
        }
        centerCol.addView(title, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        topBar.addView(centerCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val spacer = View(hostContext)
        topBar.addView(spacer, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // 底栏：相册、补光在左，快门放在右手边
        val bottomBar = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(28f), 0, dp(24f), dp(16f))
        }
        val leftTool = toolButton(R.drawable.ic_gallery, "相册") { handlePick() }
        bottomBar.addView(leftTool, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        rightTool = toolButton(R.drawable.ic_flashlight, "补光") { handleRightTool() }
        rightGlyph = rightTool.getChildAt(0) as ImageView
        rightLabel = rightTool.getChildAt(1) as TextView
        bottomBar.addView(rightTool, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(14f)
        })

        bottomBar.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))

        shutter = ShutterButton(hostContext) { handleShutter() }
        bottomBar.addView(shutter, LinearLayout.LayoutParams(dp(82f), dp(82f)).apply {
            rightMargin = dp(6f)
        })
        addView(bottomBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // 启动/错误兜底页
        fallback = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.BG)
            visibility = View.VISIBLE
        }
        addView(fallback, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 处理中遮罩
        processing = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.OVERLAY_BG)
            visibility = View.GONE
            isClickable = true
        }
        val pCol = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val progress = ProgressBar(hostContext).apply {
            indeterminateTintList = ColorStateList.valueOf(Ui.ACCENT)
        }
        pCol.addView(progress, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        processingTitle = Ui.tv(hostContext, "正在拍摄并识别名片…", 17f, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(16f), 0, 0)
        }
        pCol.addView(processingTitle)
        processing.addView(pCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(processing, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun toolButton(iconRes: Int, label: String, onClick: () -> Unit): LinearLayout {
        val col = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(56f)
            isClickable = true
            setOnClickListener { onClick() }
        }
        val p = dp(12f)
        val glyphView = ImageView(hostContext).apply {
            setImageResource(iconRes)
            setColorFilter(Ui.GLASS_TEXT)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(dp(48f), dp(48f))
            background = Ui.rounded(Ui.GLASS, dp(24f).toFloat(), dp(1f).toFloat(), Ui.GLASS_BORDER)
        }
        col.addView(glyphView)
        val labelView = Ui.tv(hostContext, label, 11f, Ui.GLASS_TEXT).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            background = Ui.rounded(Ui.GLASS, dp(100f).toFloat())
        }
        col.addView(labelView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
            gravity = Gravity.CENTER_HORIZONTAL
        })
        return col
    }

    private fun showFallbackStarting(
        title: String = "正在唤醒摄像头…",
        subtitle: String = "首次使用请在系统弹窗中允许访问摄像头",
    ) {
        fallback.removeAllViews()
        fallback.visibility = View.VISIBLE
        val closeBtn = Ui.iconButton(hostContext, "✕").apply { setOnClickListener { callbacks.onScannerClose() } }
        fallback.addView(closeBtn, LayoutParams(dp(44f), dp(44f), Gravity.START or Gravity.TOP).apply {
            topMargin = dp(12f)
            leftMargin = dp(14f)
        })
        val col = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24f), 0, dp(24f), 0)
        }
        val progress = ProgressBar(hostContext).apply {
            indeterminateTintList = ColorStateList.valueOf(Ui.ACCENT)
        }
        col.addView(progress, LinearLayout.LayoutParams(dp(42f), dp(42f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        col.addView(Ui.tv(hostContext, title, 20f, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(16f), 0, dp(8f))
        })
        col.addView(Ui.tv(hostContext, subtitle, 13f, Ui.TEXT_SECONDARY).apply {
            gravity = Gravity.CENTER
        })
        fallback.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun hideFallback() {
        fallback.visibility = View.GONE
    }

    private fun setProcessing(on: Boolean, title: String = "") {
        busy = on
        if (on) clearQrDuplicate()
        processing.visibility = if (on) View.VISIBLE else View.GONE
        if (on) processingTitle.text = title
    }

    private fun updateRightTool() {
        if (torchSupported) {
            rightTool.visibility = View.VISIBLE
            val on = torchOn
            rightGlyph.setImageResource(R.drawable.ic_flashlight)
            rightGlyph.setColorFilter(if (on) Ui.ON_ACCENT else Ui.GLASS_TEXT)
            rightLabel.text = if (on) "补光已开" else "补光"
            rightGlyph.background = Ui.rounded(
                if (on) Ui.ACCENT else Ui.GLASS,
                dp(24f).toFloat(),
                dp(1f).toFloat(),
                if (on) Ui.ACCENT_DEEP else Ui.GLASS_BORDER,
            )
        } else {
            rightTool.visibility = View.GONE
        }
    }

    // -----------------------------------------------------------------------
    // 相机生命周期
    // -----------------------------------------------------------------------

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        startCamera()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        attached = false
        hostResumed = false
        cancelRetry()
        controller?.stop()
        controller = null
        mainHandler.removeCallbacksAndMessages(null)
        detectorExecutor.shutdownNow()
        qrExecutor.shutdownNow()
    }

    /** 宿主进入后台/锁屏：主动释放相机，避免相机服务报错 */
    fun onHostPause() {
        hostResumed = false
        cancelRetry()
        controller?.stop()
        controller = null
        cameraReady = false
        overlay.quad = null
        activeQuadNorm = null
        overlay.found = false
        shutter.active = false
    }

    /** 宿主回到前台/解锁：自动重新打开相机 */
    fun onHostResume() {
        if (!attached) return
        hostResumed = true
        if (controller == null && retryRunnable == null) {
            retryCount = 0
            startTries = 0
            startCamera()
        }
    }

    private var startTries = 0

    private fun cancelRetry() {
        retryRunnable?.let { mainHandler.removeCallbacks(it) }
        retryRunnable = null
    }

    private fun scheduleCameraRetry() {
        if (!attached || !hostResumed) return
        cancelRetry()
        controller?.stop()
        controller = null
        cameraReady = false
        retryCount++
        showFallbackStarting("摄像头正在恢复…", "无需操作，正在自动重新连接摄像头")
        val delay = when {
            retryCount <= 2 -> 600L
            retryCount <= 5 -> 1200L
            else -> 2500L
        }
        val r = Runnable {
            retryRunnable = null
            if (attached && hostResumed && controller == null) startCamera()
        }
        retryRunnable = r
        mainHandler.postDelayed(r, delay)
    }

    private fun startCamera() {
        if (controller != null || !attached || !hostResumed) return
        // 只需等待界面完成一次布局；相机旋转由显示方向计算，不依赖横屏布局
        if ((width == 0 || height == 0) && startTries < 30) {
            startTries++
            postDelayed({ if (attached && hostResumed && controller == null && retryRunnable == null) startCamera() }, 120)
            return
        }
        startTries = 0
        cameraReady = false
        if (retryCount > 0) {
            showFallbackStarting("摄像头正在恢复…", "正在重新连接摄像头，请稍候")
        } else {
            showFallbackStarting()
        }
        val c = CameraController(hostContext, preview, settings)
        c.listener = object : CameraController.Listener {
            override fun onCameraReady(uprightWidth: Int, uprightHeight: Int, torchSupported: Boolean) {
                if (!attached) return
                uprightW = uprightWidth
                uprightH = uprightHeight
                this@ScannerScreen.torchSupported = torchSupported
                cameraReady = true
                retryCount = 0
                cancelRetry()
                updateRightTool()
                updateGeometry()
                hideFallback()
                callbacks.onScannerRevealReady()
            }

            override fun onCameraGeometryChanged(uprightWidth: Int, uprightHeight: Int) {
                if (!attached) return
                uprightW = uprightWidth
                uprightH = uprightHeight
                updateGeometry()
            }

            override fun onCameraError(message: String) {
                if (!attached) return
                cameraReady = false
                clearQrDuplicate()
                // 切后台、锁屏后相机服务可能返回 error 3，自动重试恢复而无需用户返回重启
                scheduleCameraRetry()
                callbacks.onScannerRevealReady()
            }

            override fun onAnalysisFrame(pixels: IntArray, width: Int, height: Int) {
                handleFrame(pixels, width, height)
            }

            override fun onQrFrame(pixels: IntArray, width: Int, height: Int) {
                handleQrFrame(pixels, width, height)
            }
        }
        c.setQrScanEnabled(!linkIndex.isEmpty())
        controller = c
        c.start()
    }

    fun stopCamera() {
        cancelRetry()
        controller?.stop()
        controller = null
    }

    // -----------------------------------------------------------------------
    // 几何与实时检测
    // -----------------------------------------------------------------------

    private fun updateGeometry() {
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f || uprightW <= 0 || uprightH <= 0) return
        val aspect = Vision.CARD_RATIO.toFloat()
        val gh: Float
        val cy: Float
        if (vw > vh) {
            // 横屏：取景框尽量占满画面，仅避让顶部标题与底部左右两侧的相册/快门按钮
            val top = 60f * density
            val bottomMargin = 10f * density
            val availableH = (vh - top - bottomMargin).coerceAtLeast(120f * density)
            val sideReserve = 156f * density
            val maxHByWidth = ((vw - 2f * sideReserve).coerceAtLeast(120f * density)) / aspect
            gh = min(availableH, maxHByWidth)
            cy = top + availableH / 2f
        } else {
            // 竖屏：留出顶栏、底栏与状态提示胶囊的空间
            val topInset = 56f * density
            val bottomInset = 92f * density
            val avail = vh - topInset - bottomInset
            gh = min(avail - 42f * density, vw * 0.86f / aspect).coerceAtLeast(120f * density)
            cy = topInset + avail / 2f - 10f * density
        }
        val gw = gh * aspect
        guideRect = RectF((vw - gw) / 2f, cy - gh / 2f, (vw + gw) / 2f, cy + gh / 2f)
        val s = max(vw / uprightW, vh / uprightH)
        val dw = uprightW * s
        val dh = uprightH * s
        coverRect = RectF((vw - dw) / 2f, (vh - dh) / 2f, (vw + dw) / 2f, (vh + dh) / 2f)
        overlay.updateGeometry(guideRect, coverRect, width, height)
        val c = coverRect
        hintNorm = listOf(
            PointF((guideRect.left - c.left) / c.width(), (guideRect.top - c.top) / c.height()),
            PointF((guideRect.right - c.left) / c.width(), (guideRect.top - c.top) / c.height()),
            PointF((guideRect.right - c.left) / c.width(), (guideRect.bottom - c.top) / c.height()),
            PointF((guideRect.left - c.left) / c.width(), (guideRect.bottom - c.top) / c.height()),
        )
    }

    private fun handleFrame(pixels: IntArray, width: Int, height: Int) {
        if (!attached || busy || detectBusy || !cameraReady) return
        detectBusy = true
        val hint = hintNorm
        try {
            detectorExecutor.execute {
                var norm: List<PointF>? = null
                try {
                    val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                    val corners = OpenCvCardDetector.detect(bmp, max(width, height), hint)
                    bmp.recycle()
                    norm = corners?.map { PointF(it.x / width, it.y / height) }
                } catch (e: Exception) {
                    Log.w(TAG, "detect error", e)
                }
                detectBusy = false
                if (!attached) return@execute
                mainHandler.post { applyDetection(norm) }
            }
        } catch (_: Exception) {
            detectBusy = false
        }
    }

    private fun applyDetection(norm: List<PointF>?) {
        if (!attached) return
        if (norm != null) {
            lastFoundAt = SystemClock.elapsedRealtime()
            val stabilized = activeQuadNorm?.let { stabilizeQuad(it, norm) } ?: norm
            activeQuadNorm = stabilized
            overlay.quad = stabilized
            if (!overlay.found) {
                overlay.found = true
                shutter.active = true
            }
            mainHandler.removeCallbacks(foundClear)
            mainHandler.postDelayed(foundClear, 560)
        } else if (overlay.quad != null && SystemClock.elapsedRealtime() - lastFoundAt >= 500) {
            overlay.quad = null
            activeQuadNorm = null
            overlay.found = false
            shutter.active = false
        }
    }

    // -----------------------------------------------------------------------
    // 取景二维码重复检测
    // -----------------------------------------------------------------------

    private data class QrDuplicate(val card: CardRecord, val canonicalUrl: String)

    private fun handleQrFrame(pixels: IntArray, width: Int, height: Int) {
        if (!attached || busy || qrBusy || !cameraReady || linkIndex.isEmpty()) return
        qrBusy = true
        val quad = activeQuadNorm
        try {
            qrExecutor.execute {
                var duplicate: QrDuplicate? = null
                var scene: Bitmap? = null
                var prepared: Bitmap? = null
                try {
                    val sceneBmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                    scene = sceneBmp
                    val prepBmp = prepareQrBitmap(sceneBmp, quad)
                    prepared = prepBmp
                    val texts = QrLinks.decodeLive(prepBmp)
                    for (raw in texts) {
                        val cleaned = QrLinks.cleanUrl(raw) ?: continue
                        val key = QrLinkIndex.linkKey(cleaned)
                        val card = linkIndex.findCardByKey(key) ?: continue
                        duplicate = QrDuplicate(card, key)
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "live qr error", e)
                } finally {
                    if (prepared != null && prepared !== scene) runCatching { prepared.recycle() }
                    runCatching { scene?.recycle() }
                }
                qrBusy = false
                val hit = duplicate ?: return@execute
                if (!attached) return@execute
                mainHandler.post { applyQrDuplicate(hit) }
            }
        } catch (_: Exception) {
            qrBusy = false
        }
    }

    /** 若有已锁定的名片四角，优先在拉正后的名片图上解码，提升二维码清晰度与成功率 */
    private fun prepareQrBitmap(scene: Bitmap, quadNorm: List<PointF>?): Bitmap {
        if (quadNorm != null && quadNorm.size == 4) {
            try {
                val corners = quadNorm.map { PointF(it.x * scene.width, it.y * scene.height) }
                if (Vision.isConvexQuad(corners)) {
                    return Vision.warpCard(scene, corners)
                }
            } catch (e: Exception) {
                Log.w(TAG, "warp qr frame failed", e)
            }
        }
        return scene
    }

    private fun applyQrDuplicate(match: QrDuplicate) {
        if (!attached || busy) return
        val name = match.card.name.ifBlank { "未命名名片" }
        dupCard = match.card
        overlay.warning = "⚠ 二维码与已建档「$name」重复"
        mainHandler.removeCallbacks(dupHide)
        mainHandler.postDelayed(dupHide, 2200)
    }

    private fun clearQrDuplicate() {
        mainHandler.removeCallbacks(dupHide)
        dupCard = null
        if (::overlay.isInitialized) overlay.warning = null
    }

    // -----------------------------------------------------------------------
    // 交互
    // -----------------------------------------------------------------------

    private fun handlePick() {
        if (busy) return
        callbacks.onScannerPickImage()
    }

    private fun handleRightTool() {
        if (busy) return
        if (!torchSupported) {
            callbacks.onScannerNotify("当前设备不支持补光", true)
            return
        }
        val next = !torchOn
        if (controller?.setTorch(next) == true) {
            torchOn = next
            updateRightTool()
        } else {
            callbacks.onScannerNotify("当前设备不支持补光", true)
        }
    }

    private fun handleShutter() {
        if (busy || !cameraReady) return
        setProcessing(true, "正在拍摄并识别名片…")
        val hint = hintNorm
        controller?.requestSnapshot { bmp ->
            if (bmp == null) {
                setProcessing(false)
                callbacks.onScannerNotify("拍摄失败，请再试一次", true)
                return@requestSnapshot
            }
            processScene(bmp, hint)
        }
    }

    /** 相册选图后由 Activity 调用（主线程） */
    fun processPickedImage(bitmap: Bitmap) {
        if (busy) return
        setProcessing(true, "正在读取照片…")
        try {
            detectorExecutor.execute {
                try {
                    val scene = Vision.scaleToMaxDim(bitmap, 2200)
                    val corners = try {
                        OpenCvCardDetector.detect(scene, 640, null)
                    } catch (e: Exception) {
                        null
                    }
                    val result = deliverResult(scene, corners, null)
                    mainHandler.post {
                        setProcessing(false)
                        callbacks.onScannerResult(result.first, result.second)
                    }
                } catch (e: Exception) {
                    mainHandler.post {
                        setProcessing(false)
                        callbacks.onScannerNotify("图片读取失败，请重试", true)
                    }
                }
            }
        } catch (_: Exception) {
            setProcessing(false)
        }
    }

    private fun processScene(scene: Bitmap, hintNorm: List<PointF>?) {
        try {
            detectorExecutor.execute {
                val corners = try {
                    OpenCvCardDetector.detect(scene, 640, hintNorm)
                } catch (e: Exception) {
                    null
                }
                val result = deliverResult(scene, corners, hintNorm)
                mainHandler.post {
                    setProcessing(false)
                    callbacks.onScannerResult(result.first, result.second)
                }
            }
        } catch (_: Exception) {
            setProcessing(false)
        }
    }

    private fun deliverResult(scene: Bitmap, corners: List<PointF>?, hintNorm: List<PointF>?): Pair<ScanResult, Boolean> {
        val strength = settings.enhanceStrength
        if (corners != null) {
            return buildScanResult(scene, corners, side, strength) to false
        }
        val ratio = scene.width.toFloat() / scene.height
        if (abs(ratio - Vision.CARD_RATIO.toFloat()) < 0.06f) {
            return buildScanResult(scene, fullQuad(scene.width.toFloat(), scene.height.toFloat()), side, strength) to false
        }
        val hintPx = hintNorm?.map { PointF(it.x * scene.width, it.y * scene.height) }
        val c = hintPx ?: Vision.centeredQuad(scene.width.toFloat(), scene.height.toFloat())
        return buildScanResult(scene, c, side, strength) to true
    }

    /** 快门按钮：同心圆，识别到名片时高亮 */
    private class ShutterButton(context: Context, private val onTap: () -> Unit) : View(context) {
        var active: Boolean = false
            set(value) {
                if (field != value) {
                    field = value
                    invalidate()
                }
            }
        private val density = resources.displayMetrics.density
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 3.5f * density
        }
        private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (Ui.isNight) 0x66000000 else 0x66FFFFFF
            strokeWidth = 2f * density
        }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private var pressed = false

        init {
            isClickable = true
            contentDescription = "拍摄名片"
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val r = min(width, height) / 2f - 4f * density
            canvas.drawCircle(cx, cy, r, ringPaint)
            val cr = r * 0.72f * (if (pressed) 0.92f else 1f)
            corePaint.color = if (active) Ui.ACCENT else if (Ui.isNight) 0xFFFFF9F2.toInt() else Color.WHITE
            canvas.drawCircle(cx, cy, cr, corePaint)
            if (active) {
                canvas.drawCircle(cx, cy, cr * 0.78f, innerRingPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = true
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    pressed = false
                    invalidate()
                    performClick()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressed = false
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            onTap()
            return true
        }
    }

    companion object {
        private const val TAG = "ShikaScanner"
    }
}
