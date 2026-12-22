package wolf.astell.namecard

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Display
import android.view.Surface
import android.view.TextureView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 原生 Camera2 相机控制器：
 * - TextureView(PRIVATE) 预览流 + YUV_420_888 ImageReader 分析流
 * - 分析帧按显示方向旋正并缩放后回调（相机线程）
 * - 支持按需抓取全分辨率快照、手电筒补光
 */
class CameraController(
    private val context: Context,
    private val preview: TextureView,
    private val settings: AppSettings = AppSettings(),
) {
    interface Listener {
        /** 相机就绪：uprightWidth/uprightHeight 为预览帧在显示方向下的像素尺寸 */
        fun onCameraReady(uprightWidth: Int, uprightHeight: Int, torchSupported: Boolean)
        /** 设备方向变化导致分析帧/预览的 upright 尺寸变化 */
        fun onCameraGeometryChanged(uprightWidth: Int, uprightHeight: Int)
        fun onCameraError(message: String)
        /** 相机线程回调：upright 方向的检测像素（ARGB_8888） */
        fun onAnalysisFrame(pixels: IntArray, width: Int, height: Int)
        /** 相机线程回调：较低频的取景二维码识别帧（更高分辨率，ARGB_8888） */
        fun onQrFrame(pixels: IntArray, width: Int, height: Int) {}
    }

    var listener: Listener? = null

    /** 约每秒一次的实际预览帧率统计（相机线程回调；targetFps 为当前生效的目标帧率） */
    var previewFpsListener: ((Double, Int) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewSize: Size? = null
    private var supportsContinuousAf = false

    /** 把传感器缓冲旋转到 upright（显示方向）的角度：0/90/180/270 */
    @Volatile
    private var rotation = 0
    @Volatile
    private var sensorOrientation = 90
    private var torchSupported = false
    private var torchOn = false

    private var lastAnalysisAt = 0L
    private var lastQrAt = 0L
    private var fpsWindowStart = 0L
    private var fpsWindowFrames = 0
    @Volatile
    private var qrScanEnabled = false
    private var pendingSnapshot: ((Bitmap?) -> Unit)? = null
    private var started = false
    private var opened = false
    private var closed = false
    private var displayManager: DisplayManager? = null

    /** 窗口跟随设备旋转时，同步更新分析帧方向与预览变换 */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            rotation = ((sensorOrientation - displayRotationDegrees()) % 360 + 360) % 360
            mainHandler.post {
                if (closed) return@post
                applyPreviewTransform()
                notifyGeometry()
            }
        }
    }

    private val analysisIntervalMs = max(50L, 1000L / settings.fps.coerceIn(10, 120))
    private val qrIntervalMs = 750L
    private val analysisMax = when (settings.quality) {
        0 -> 360
        2 -> 560
        else -> 420
    }
    private val qrMax = when (settings.quality) {
        0 -> 720
        2 -> 1280
        else -> 960
    }
    private var fpsRange: android.util.Range<Int>? = null

    /** 是否在取景时周期性输出二维码识别帧（仅当已建档数据存在有效链接时开启） */
    fun setQrScanEnabled(enabled: Boolean) {
        qrScanEnabled = enabled
    }

    fun start() {
        if (started) return
        started = true
        val t = HandlerThread("shika-camera").also { it.start() }
        thread = t
        handler = Handler(t.looper)
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        displayManager = dm
        dm?.registerDisplayListener(displayListener, mainHandler)
        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                openCamera()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                applyPreviewTransform()
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        if (preview.isAvailable) openCamera()
    }

    fun stop() {
        closed = true
        pendingSnapshot = null
        listener = null
        previewFpsListener = null
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
        val h = handler
        if (h != null) {
            h.post {
                runCatching { session?.close() }
                runCatching { device?.close() }
                runCatching { reader?.close() }
                runCatching { previewSurface?.release() }
                session = null
                device = null
                reader = null
                previewSurface = null
            }
            thread?.quitSafely()
        }
        preview.surfaceTextureListener = null
    }

    private fun fail(message: String) {
        Log.w(TAG, "camera error: $message")
        mainHandler.post { listener?.onCameraError(message) }
    }

    private fun openCamera() {
        if (opened || closed) return
        opened = true
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ids = try {
            manager.cameraIdList
        } catch (e: Exception) {
            fail("无法访问摄像头：${e.message}")
            return
        }
        val id = settings.cameraId?.takeIf { it in ids } ?: ids.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_BACK
        } ?: ids.firstOrNull()
        if (id == null) {
            fail("没有找到可用的摄像头")
            return
        }
        val chars = try {
            manager.getCameraCharacteristics(id)
        } catch (e: Exception) {
            fail("无法读取摄像头参数：${e.message}")
            return
        }
        sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        torchSupported = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        supportsContinuousAf = afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val surfaceSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.toList().orEmpty()
        val targetW = settings.sizeWidth
        val targetH = settings.sizeHeight
        val pSize = pickSize(surfaceSizes, targetW, targetH)
        val aSize = pickSize(yuvSizes, targetW, targetH)
        previewSize = pSize
        fpsRange = pickFpsRange(chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES), settings.fps)
        rotation = ((sensorOrientation - displayRotationDegrees()) % 360 + 360) % 360

        val ir = ImageReader.newInstance(aSize.width, aSize.height, ImageFormat.YUV_420_888, 3)
        reader = ir
        ir.setOnImageAvailableListener({ r -> onFrame(r) }, handler)

        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (closed) {
                        camera.close()
                        return
                    }
                    device = camera
                    startSession(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    runCatching { camera.close() }
                    if (!closed) fail("摄像头连接已断开")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    runCatching { camera.close() }
                    if (!closed) fail("摄像头出错（$error）")
                }
            }, handler)
        } catch (e: Exception) {
            fail("无法开启摄像头：${e.message}")
        }
    }

    private fun startSession(camera: CameraDevice) {
        val pSize = previewSize
        val ir = reader
        val st = preview.surfaceTexture
        if (pSize == null || ir == null || st == null) {
            fail("预览画面未就绪")
            return
        }
        st.setDefaultBufferSize(pSize.width, pSize.height)
        val surface = Surface(st)
        previewSurface = surface
        mainHandler.post { applyPreviewTransform() }

        @Suppress("DEPRECATION")
        camera.createCaptureSession(
            listOf(surface, ir.surface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(captureSession: CameraCaptureSession) {
                    if (closed) return
                    session = captureSession
                    val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    builder.addTarget(surface)
                    builder.addTarget(ir.surface)
                    if (supportsContinuousAf) {
                        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                    }
                    if (torchOn && torchSupported) {
                        builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                    }
                    fpsRange?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
                    try {
                        captureSession.setRepeatingRequest(builder.build(), null, handler)
                    } catch (e: Exception) {
                        fail("无法启动预览：${e.message}")
                        return
                    }
                    val upW = if (rotation % 180 == 0) pSize.width else pSize.height
                    val upH = if (rotation % 180 == 0) pSize.height else pSize.width
                    mainHandler.post { listener?.onCameraReady(upW, upH, torchSupported) }
                }

                override fun onConfigureFailed(captureSession: CameraCaptureSession) {
                    fail("摄像头会话配置失败")
                }
            },
            handler,
        )
    }

    fun setTorch(on: Boolean): Boolean {
        if (!torchSupported) return false
        torchOn = on
        val h = handler ?: return false
        h.post {
            val d = device ?: return@post
            val s = session ?: return@post
            val pSurface = previewSurface ?: return@post
            val r = reader ?: return@post
            val builder = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(pSurface)
            builder.addTarget(r.surface)
            if (supportsContinuousAf) {
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            if (on) {
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
            }
            fpsRange?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            try {
                s.setRepeatingRequest(builder.build(), null, h)
            } catch (_: Exception) {
            }
        }
        return true
    }

    /** 请求下一帧全分辨率快照（upright 方向的 ARGB Bitmap），通过主线程回调 */
    fun requestSnapshot(callback: (Bitmap?) -> Unit) {
        if (device == null || reader == null) {
            mainHandler.post { callback(null) }
            return
        }
        pendingSnapshot = callback
    }

    // -----------------------------------------------------------------------
    // 帧处理
    // -----------------------------------------------------------------------

    private fun onFrame(r: ImageReader) {
        val image = try {
            r.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            // 帧率统计：按窗口内实际拿到的帧数估算，供画质预览判断是否掉帧
            if (fpsWindowStart == 0L) fpsWindowStart = now
            fpsWindowFrames++
            val fpsElapsed = now - fpsWindowStart
            if (fpsElapsed >= 1200L) {
                val actual = fpsWindowFrames * 1000.0 / fpsElapsed
                fpsWindowStart = now
                fpsWindowFrames = 0
                val target = fpsRange?.upper ?: settings.fps
                previewFpsListener?.invoke(actual, target)
            }
            // 取同一份旋转角，避免旋转中途切换导致的尺寸/映射不一致
            val rot = rotation
            val upW = if (rot % 180 == 0) image.width else image.height
            val upH = if (rot % 180 == 0) image.height else image.width

            val snap = pendingSnapshot
            if (snap != null) {
                pendingSnapshot = null
                val pixels = yuvToUpright(image, rot, upW, upH)
                val bmp = Bitmap.createBitmap(pixels, upW, upH, Bitmap.Config.ARGB_8888)
                lastAnalysisAt = now
                mainHandler.post { snap(bmp) }
                return
            }

            // 二维码识别帧：独立降频与更高分辨率，避免逐帧高频解析
            if (qrScanEnabled && now - lastQrAt >= qrIntervalMs) {
                lastQrAt = now
                val qrScale = min(1.0, qrMax / max(upW, upH).toDouble())
                val qw = max(32, (upW * qrScale).roundToInt())
                val qh = max(32, (upH * qrScale).roundToInt())
                val qrPixels = yuvToUpright(image, rot, qw, qh)
                listener?.onQrFrame(qrPixels, qw, qh)
                return
            }

            if (now - lastAnalysisAt < analysisIntervalMs) return
            lastAnalysisAt = now
            val scale = min(1.0, analysisMax / max(upW, upH).toDouble())
            val aw = max(32, (upW * scale).roundToInt())
            val ah = max(32, (upH * scale).roundToInt())
            val pixels = yuvToUpright(image, rot, aw, ah)
            listener?.onAnalysisFrame(pixels, aw, ah)
        } catch (e: Exception) {
            Log.w(TAG, "frame error", e)
        } finally {
            runCatching { image.close() }
        }
    }

    /** YUV_420_888 → 指定尺寸 upright ARGB 像素（最近邻采样 + 整数 YUV→RGB） */
    private fun yuvToUpright(image: Image, rotation: Int, dstW: Int, dstH: Int): IntArray {
        val srcW = image.width
        val srcH = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride

        val upW = if (rotation % 180 == 0) srcW else srcH
        val upH = if (rotation % 180 == 0) srcH else srcW
        val out = IntArray(dstW * dstH)
        val scaleX = upW.toDouble() / dstW
        val scaleY = upH.toDouble() / dstH

        var o = 0
        for (dy in 0 until dstH) {
            val uy = (dy + 0.5) * scaleY
            for (dx in 0 until dstW) {
                val ux = (dx + 0.5) * scaleX
                val sx: Double
                val sy: Double
                when (rotation) {
                    90 -> {
                        sx = uy
                        sy = srcH - ux
                    }
                    180 -> {
                        sx = srcW - ux
                        sy = srcH - uy
                    }
                    270 -> {
                        sx = srcW - uy
                        sy = ux
                    }
                    else -> {
                        sx = ux
                        sy = uy
                    }
                }
                val x = sx.toInt().coerceIn(0, srcW - 1)
                val y = sy.toInt().coerceIn(0, srcH - 1)
                val yv = yBuf.get(y * yRowStride + x * yPixStride).toInt() and 0xFF
                val uvx = x shr 1
                val uvy = y shr 1
                val uu = (uBuf.get(uvy * uRowStride + uvx * uPixStride).toInt() and 0xFF) - 128
                val vv = (vBuf.get(uvy * vRowStride + uvx * vPixStride).toInt() and 0xFF) - 128
                val r = (yv + ((359 * vv) shr 8)).coerceIn(0, 255)
                val g = (yv - ((88 * uu + 183 * vv) shr 8)).coerceIn(0, 255)
                val b = (yv + ((454 * uu) shr 8)).coerceIn(0, 255)
                out[o++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }

    // -----------------------------------------------------------------------
    // 预览显示变换（按显示方向旋转 + center-crop 铺满 TextureView）
    // -----------------------------------------------------------------------

    private fun applyPreviewTransform() {
        val p = previewSize ?: return
        val vw = preview.width.toFloat()
        val vh = preview.height.toFloat()
        if (vw <= 0f || vh <= 0f || !preview.isAvailable) return
        val bw = p.width.toFloat()
        val bh = p.height.toFloat()
        // TextureView 默认展示的预览缓冲已由相机按 SENSOR_ORIENTATION 旋正到“自然方向”（竖屏），
        // 且被拉伸铺满整个视图。这里在默认内容基础上再按 (-屏幕旋转) 旋到当前显示方向，
        // 并做保持比例的 center-crop。
        val naturalW = if (sensorOrientation % 180 == 0) bw else bh
        val naturalH = if (sensorOrientation % 180 == 0) bh else bw
        val k = ((360 - displayRotationDegrees()) % 360 + 360) % 360
        val rotW = if (k % 180 == 0) naturalW else naturalH
        val rotH = if (k % 180 == 0) naturalH else naturalW
        val s = max(vw / rotW, vh / rotH)

        // 视图坐标 → 默认拉伸下的自然方向坐标 → 顺时针旋转 k 后的坐标 → center-crop 映射回视图
        fun finalPoint(x: Float, y: Float): PointF {
            val nx = x * naturalW / vw
            val ny = y * naturalH / vh
            val rx: Float
            val ry: Float
            when (k) {
                90 -> {
                    rx = naturalH - ny
                    ry = nx
                }
                180 -> {
                    rx = naturalW - nx
                    ry = naturalH - ny
                }
                270 -> {
                    rx = ny
                    ry = naturalW - nx
                }
                else -> {
                    rx = nx
                    ry = ny
                }
            }
            return PointF((rx - rotW / 2f) * s + vw / 2f, (ry - rotH / 2f) * s + vh / 2f)
        }

        val f0 = finalPoint(0f, 0f)
        val f1 = finalPoint(vw, 0f)
        val f2 = finalPoint(0f, vh)
        val src = floatArrayOf(0f, 0f, vw, 0f, 0f, vh)
        val dst = floatArrayOf(f0.x, f0.y, f1.x, f1.y, f2.x, f2.y)
        val matrix = Matrix()
        if (matrix.setPolyToPoly(src, 0, dst, 0, 3)) {
            preview.setTransform(matrix)
        }
    }

    private fun displayRotationDegrees(): Int {
        val display = preview.display
        if (display != null) return display.rotation * 90
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        dm?.getDisplay(Display.DEFAULT_DISPLAY)?.let { return it.rotation * 90 }
        val activity = context as? Activity
        @Suppress("DEPRECATION")
        val rotation = activity?.windowManager?.defaultDisplay?.rotation ?: 0
        return rotation * 90
    }

    /** 通知上层当前 upright 方向分析帧尺寸（主线程调用） */
    private fun notifyGeometry() {
        val p = previewSize ?: return
        val upW = if (rotation % 180 == 0) p.width else p.height
        val upH = if (rotation % 180 == 0) p.height else p.width
        listener?.onCameraGeometryChanged(upW, upH)
    }

    private fun pickSize(sizes: List<Size>, targetW: Int, targetH: Int): Size {
        if (sizes.isEmpty()) return Size(targetW, targetH)
        // 优先完全匹配，其次按面积接近选择（保持 16:9 附近）
        sizes.firstOrNull { it.width == targetW && it.height == targetH }?.let { return it }
        sizes.firstOrNull { it.width == targetH && it.height == targetW }?.let { return it }
        return sizes.minByOrNull { abs(it.width - targetW) + abs(it.height - targetH) } ?: Size(targetW, targetH)
    }

    private fun pickFpsRange(ranges: Array<android.util.Range<Int>>?, target: Int): android.util.Range<Int>? {
        if (ranges == null || ranges.isEmpty()) return null
        val exact = ranges.filter { it.upper == target }.minByOrNull { it.upper - it.lower }
        if (exact != null) return exact
        return ranges.minByOrNull { abs(it.upper - target) * 2 + if (it.upper < target) 1 else 0 }
    }

    companion object {
        private const val TAG = "ShikaCamera"
    }
}
