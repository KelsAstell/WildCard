package wolf.astell.namecard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * WhatsApp 聊天背景风格的线条涂鸦背景：雪糕、甜甜圈、巧克力三种线稿图标错落平铺，
 * 线条颜色与底色跟随当前昼夜主题。可传入圆角/描边参数用作浮层面板背景。
 */
class DoodleBackgroundDrawable(
    context: Context,
    private val baseColor: Int = Ui.BG,
    private val cornerRadiusPx: Float = 0f,
    private val borderWidthPx: Float = 0f,
    private val borderColor: Int = 0,
) : Drawable() {

    private val density = context.resources.displayMetrics.density
    private val cellSize = 90f * density
    private val iconSize = 42f * density
    private val lineColor = if (Ui.isNight) 0x1FFFFFFF else 0x1C1F2937

    private var drawableAlpha = 255

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = baseColor
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = lineColor
        // 图标在单位坐标中绘制后再缩放，线宽随图标尺寸等比变化
        strokeWidth = 0.045f
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = borderColor
        strokeWidth = borderWidthPx
    }

    private val icons: List<List<Path>> = listOf(buildPopsicle(), buildDonut(), buildChocolate())
    private val clipPath = Path()
    private val rectF = RectF()

    init {
        applyAlpha()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        applyAlpha()
        val radius = cornerRadiusPx.coerceAtMost(minOf(b.width(), b.height()) / 2f)

        val save = canvas.save()
        if (radius > 0f) {
            rectF.set(b)
            canvas.drawRoundRect(rectF, radius, radius, fillPaint)
            clipPath.reset()
            clipPath.addRoundRect(rectF, radius, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
        } else {
            canvas.drawRect(b, fillPaint)
            canvas.clipRect(b)
        }
        drawIcons(canvas, b)
        canvas.restoreToCount(save)

        if (borderWidthPx > 0f) {
            val inset = borderWidthPx / 2f
            rectF.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
            if (radius > 0f) {
                val inner = (radius - inset).coerceAtLeast(0f)
                canvas.drawRoundRect(rectF, inner, inner, borderPaint)
            } else {
                canvas.drawRect(rectF, borderPaint)
            }
        }
    }

    private fun applyAlpha() {
        fillPaint.alpha = Color.alpha(baseColor) * drawableAlpha / 255
        linePaint.alpha = Color.alpha(lineColor) * drawableAlpha / 255
        borderPaint.alpha = Color.alpha(borderColor) * drawableAlpha / 255
    }

    private fun drawIcons(canvas: Canvas, b: Rect) {
        val cols = ceil(b.width() / cellSize).toInt() + 1
        val rows = ceil(b.height() / cellSize).toInt() + 1
        val jitter = cellSize * 0.32f
        for (row in -1..rows) {
            for (col in -1..cols) {
                val seed = hash(col, row)
                val stagger = if ((row and 1) == 1) cellSize * 0.5f else 0f
                val cx = b.left + (col + 0.5f) * cellSize + stagger
                val cy = b.top + (row + 0.5f) * cellSize
                val jx = ((seed and 0xFF) / 255f - 0.5f) * jitter
                val jy = (((seed ushr 8) and 0xFF) / 255f - 0.5f) * jitter
                val icon = icons[((seed ushr 16) and 0x7FFFFFFF) % icons.size]
                val angle = (((seed ushr 20) and 0xFF) / 255f - 0.5f) * 66f
                val scale = 0.86f + (((seed ushr 4) and 0xFF) / 255f) * 0.28f
                val size = iconSize * scale

                val save = canvas.save()
                canvas.translate(cx + jx, cy + jy)
                canvas.rotate(angle)
                canvas.scale(size, size)
                for (path in icon) canvas.drawPath(path, linePaint)
                canvas.restoreToCount(save)
            }
        }
    }

    /** 稳定伪随机：同一网格位置始终使用同一种图标与角度，滚动/重建不闪烁 */
    private fun hash(col: Int, row: Int): Int {
        var h = col * 374761393 + row * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        return h xor (h ushr 16)
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        linePaint.colorFilter = colorFilter
        borderPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    // -----------------------------------------------------------------------
    // 线稿图标：坐标范围约 [-0.5, 0.5]，使用描边绘制
    // -----------------------------------------------------------------------

    /** 雪糕：圆顶雪糕体 + 棒子 + 顶部流心波浪线 */
    private fun buildPopsicle(): List<Path> {
        val body = Path().apply {
            moveTo(-0.28f, 0.16f)
            lineTo(-0.28f, -0.28f)
            cubicTo(-0.28f, -0.42f, -0.16f, -0.48f, 0f, -0.48f)
            cubicTo(0.16f, -0.48f, 0.28f, -0.42f, 0.28f, -0.28f)
            lineTo(0.28f, 0.16f)
            quadTo(0.28f, 0.20f, 0.24f, 0.20f)
            lineTo(-0.24f, 0.20f)
            quadTo(-0.28f, 0.20f, -0.28f, 0.16f)
            close()
        }
        val stick = Path().apply {
            moveTo(-0.065f, 0.20f)
            lineTo(-0.065f, 0.44f)
            quadTo(-0.065f, 0.49f, 0f, 0.49f)
            quadTo(0.065f, 0.49f, 0.065f, 0.44f)
            lineTo(0.065f, 0.20f)
        }
        val icing = Path().apply {
            moveTo(-0.27f, -0.13f)
            cubicTo(-0.20f, -0.03f, -0.13f, -0.21f, -0.05f, -0.11f)
            cubicTo(0.02f, -0.02f, 0.10f, -0.20f, 0.17f, -0.10f)
            cubicTo(0.21f, -0.04f, 0.25f, -0.09f, 0.27f, -0.13f)
        }
        return listOf(body, stick, icing)
    }

    /** 甜甜圈：外圈带咬痕 + 中心孔 + 波浪糖霜环 */
    private fun buildDonut(): List<Path> {
        val outer = Path()
        // 外圈在左下角（θ0 = 135°）留一个圆形咬痕豁口
        val bigR = 0.44f
        val biteR = 0.15f
        val biteDepth = 0.10f
        val dist = bigR + biteR - biteDepth
        val thetaDeg = 135f
        val theta = Math.toRadians(thetaDeg.toDouble())
        val bx = (dist * cos(theta)).toFloat()
        val by = (dist * sin(theta)).toFloat()
        // 咬痕圆与大圆两个交点相对大圆/咬痕圆的角度
        val delta = Math.toDegrees(
            kotlin.math.acos(((dist * dist + bigR * bigR - biteR * biteR) / (2f * dist * bigR)).toDouble()),
        ).toFloat()
        val beta = Math.toDegrees(
            kotlin.math.acos(((dist * dist + biteR * biteR - bigR * bigR) / (2f * dist * biteR)).toDouble()),
        ).toFloat()
        val bigRect = RectF(-bigR, -bigR, bigR, bigR)
        val biteRect = RectF(bx - biteR, by - biteR, bx + biteR, by + biteR)
        outer.arcTo(bigRect, thetaDeg + delta, 360f - 2f * delta, true)
        outer.arcTo(biteRect, thetaDeg + 180f + beta, -2f * beta, false)
        outer.close()

        val hole = Path().apply { addCircle(0f, 0f, 0.16f, Path.Direction.CW) }
        val icing = Path()
        val steps = 72
        val twoPi = (Math.PI * 2.0).toFloat()
        for (i in 0..steps) {
            val t = i.toFloat() / steps * twoPi
            val r = 0.30f + 0.024f * sin(t * 8f)
            val x = cos(t) * r
            val y = sin(t) * r
            if (i == 0) icing.moveTo(x, y) else icing.lineTo(x, y)
        }
        icing.close()
        return listOf(outer, hole, icing)
    }

    /** 巧克力：被咬掉一角的巧克力排块 + 2×3 分格线 */
    private fun buildChocolate(): List<Path> {
        val bar = Path().apply {
            moveTo(-0.38f, -0.28f)
            quadTo(-0.38f, -0.34f, -0.32f, -0.34f)
            lineTo(0.20f, -0.34f)
            // 右上角咬痕
            cubicTo(0.21f, -0.21f, 0.29f, -0.16f, 0.38f, -0.17f)
            lineTo(0.38f, 0.30f)
            quadTo(0.38f, 0.36f, 0.32f, 0.36f)
            lineTo(-0.32f, 0.36f)
            quadTo(-0.38f, 0.36f, -0.38f, 0.30f)
            close()
        }
        val grid = Path().apply {
            moveTo(-0.13f, -0.34f)
            lineTo(-0.13f, 0.36f)
            moveTo(0.12f, -0.34f)
            lineTo(0.12f, 0.36f)
            moveTo(-0.38f, 0.01f)
            lineTo(0.38f, 0.01f)
        }
        return listOf(bar, grid)
    }
}
