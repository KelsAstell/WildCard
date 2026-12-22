package wolf.astell.namecard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/** 扫描取景叠层：压暗取景框外区域、取景角标、提示文字、检测到的名片四边形 */
class ScannerOverlayView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density

    private var guide = RectF()
    private var cover = RectF()
    private var viewW = 0f
    private var viewH = 0f

    var found: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var quad: List<PointF>? = null
        set(value) {
            field = value
            invalidate()
        }

    /** 取景二维码重复提示文字，非空时在取景框上方/内部显示警告胶囊 */
    var warning: String? = null
        set(value) {
            if (field != value) {
                field = value
                if (value == null) {
                    pressingWarning = false
                    warningPressed = false
                }
                invalidate()
            }
        }

    /** 点击重复警告胶囊（查看已建档的重复名片） */
    var onWarningClick: (() -> Unit)? = null

    private val warningRect = RectF()
    private var pressingWarning = false
    private var warningPressed = false

    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val warnBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val warnBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()

    fun updateGeometry(guideRect: RectF, coverRect: RectF, w: Int, h: Int) {
        guide = RectF(guideRect)
        cover = RectF(coverRect)
        viewW = w.toFloat()
        viewH = h.toFloat()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (viewW <= 0f || viewH <= 0f || guide.width() <= 0f) return

        // 1. 取景框外压暗
        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        path.addRect(0f, 0f, viewW, viewH, Path.Direction.CW)
        path.addRect(guide, Path.Direction.CW)
        dimPaint.color = if (found) 0x2905090C else 0x4D05090C
        canvas.drawPath(path, dimPaint)

        // 2. 取景角标
        bracketPaint.color = if (found) Ui.ACCENT else Color.WHITE
        bracketPaint.strokeWidth = 3.2f * density
        val len = 22f * density
        val g = guide
        drawBracket(canvas, g.left, g.top, len, 1f, 1f)
        drawBracket(canvas, g.right, g.top, len, -1f, 1f)
        drawBracket(canvas, g.right, g.bottom, len, -1f, -1f)
        drawBracket(canvas, g.left, g.bottom, len, 1f, -1f)

        // 3. 识别到的四边形
        val q = quad
        if (q != null && q.size == 4) {
            val pts = q.map { PointF(cover.left + it.x * cover.width(), cover.top + it.y * cover.height()) }
            path.reset()
            pts.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y) }
            path.close()
            // 填充
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Ui.ACCENT_SOFT }
            canvas.drawPath(path, fill)
            // 双层描边模拟发光
            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
                color = Ui.ACCENT_BORDER
                strokeWidth = 7f * density
            }
            canvas.drawPath(path, glow)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeJoin = Paint.Join.ROUND
                color = Ui.ACCENT
                strokeWidth = 2.4f * density
            }
            canvas.drawPath(path, stroke)
            // 四角圆点
            val dotOuter = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT_BORDER; style = Paint.Style.FILL }
            val dotInner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
            val dotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Ui.ACCENT
                style = Paint.Style.STROKE
                strokeWidth = 2.2f * density
            }
            for (p in pts) {
                canvas.drawCircle(p.x, p.y, 7.5f * density, dotOuter)
                canvas.drawCircle(p.x, p.y, 4.2f * density, dotInner)
                canvas.drawCircle(p.x, p.y, 4.2f * density, dotStroke)
            }
        }

        // 4. 状态提示（框下方）
        drawStatusPill(canvas)

        // 5. 二维码重复警告
        drawWarning(canvas)
    }

    private fun drawWarning(canvas: Canvas) {
        val msg = warning ?: return
        textPaint.textSize = Ui.sp(context, 12.5f)
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.color = Ui.DANGER
        textPaint.textAlign = Paint.Align.LEFT
        val maxTextW = min(viewW - 32f * density, max(guide.width(), 280f * density)) - 40f * density
        var text = msg
        if (textPaint.measureText(text) > maxTextW) {
            while (text.length > 1 && textPaint.measureText(text + "…") > maxTextW) {
                text = text.substring(0, text.length - 1)
            }
            text += "…"
        }
        val tw = textPaint.measureText(text)
        val padH = 14f * density
        val padV = 8f * density
        val w = tw + padH * 2
        val h = textPaint.textSize + padV * 2
        val cx = guide.centerX()
        var top = guide.top - h - 12f * density
        if (top < 58f * density) top = guide.top + 12f * density
        val rect = RectF(cx - w / 2, top, cx + w / 2, top + h)
        warningRect.set(rect)
        warnBgPaint.color = Ui.SURFACE
        warnBorderPaint.color = if (warningPressed) Ui.DANGER else Ui.DANGER_BORDER
        warnBorderPaint.strokeWidth = (if (warningPressed) 2.2f else 1.5f) * density
        canvas.drawRoundRect(rect, h / 2, h / 2, warnBgPaint)
        canvas.drawRoundRect(rect, h / 2, h / 2, warnBorderPaint)
        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(text, rect.left + padH, baseline, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (warning == null) return super.onTouchEvent(event)
        val slop = 10f * density
        fun inside(x: Float, y: Float): Boolean =
            x >= warningRect.left - slop && x <= warningRect.right + slop &&
                y >= warningRect.top - slop && y <= warningRect.bottom + slop
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (warningRect.isEmpty || !inside(event.x, event.y)) return super.onTouchEvent(event)
                pressingWarning = true
                warningPressed = true
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pressingWarning) return super.onTouchEvent(event)
                val insideNow = inside(event.x, event.y)
                if (insideNow != warningPressed) {
                    warningPressed = insideNow
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!pressingWarning) return super.onTouchEvent(event)
                val hit = warningPressed && inside(event.x, event.y)
                pressingWarning = false
                warningPressed = false
                invalidate()
                if (hit) {
                    performClick()
                    onWarningClick?.invoke()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!pressingWarning) return super.onTouchEvent(event)
                pressingWarning = false
                warningPressed = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun drawBracket(canvas: Canvas, x: Float, y: Float, len: Float, sx: Float, sy: Float) {
        canvas.drawLine(x, y, x + len * sx, y, bracketPaint)
        canvas.drawLine(x, y, x, y + len * sy, bracketPaint)
    }

    private fun drawStatusPill(canvas: Canvas) {
        val text = if (found) "四角已锁定，点击快门拍摄" else "正在自动寻找名片边缘…"
        textPaint.textSize = Ui.sp(context, 12f)
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        val tw = textPaint.measureText(text)
        val dotR = 3.5f * density
        val dotGap = 7f * density
        val padH = 14f * density
        val padV = 7f * density
        val contentW = dotR * 2 + dotGap + tw
        val pillW = contentW + padH * 2
        val pillH = textPaint.textSize + padV * 2
        val cx = guide.centerX()
        // 取景框放大后底部可能贴近屏幕边缘，状态胶囊自动上移避免被裁掉
        val top = min(guide.bottom + 14f * density, viewH - pillH - 12f * density)
        val rect = RectF(cx - pillW / 2, top, cx + pillW / 2, top + pillH)
        pillPaint.color = Ui.GLASS
        canvas.drawRoundRect(rect, pillH / 2, pillH / 2, pillPaint)
        dotPaint.color = if (found) Ui.ACCENT else 0xFFFFC857.toInt()
        val dotX = rect.left + padH + dotR
        canvas.drawCircle(dotX, rect.centerY(), dotR, dotPaint)
        textPaint.color = Ui.GLASS_TEXT
        val baseline = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2
        canvas.drawText(text, dotX + dotR + dotGap, baseline, textPaint.also { it.textAlign = Paint.Align.LEFT })
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
}
