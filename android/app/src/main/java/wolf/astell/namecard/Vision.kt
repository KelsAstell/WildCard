package wolf.astell.namecard

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/** 候选四边形（几何评分 + 轮廓来源） */
internal data class RawQuad(
    val corners: List<PointF>,
    val score: Double,
    val insetPx: Double,
    val contour: List<PointF>? = null,
)

internal data class FittedEdge(var x: Double, var y: Double, val dx: Double, val dy: Double)

/**
 * 名片视觉处理：几何计算、候选四边形评分、轮廓直线拟合精修、透视拉正、画质增强。
 * 候选生成与像素级预处理在 CardDetector 中借助 OpenCV 完成，这里保留与 Web 版一致的几何逻辑。
 */
object Vision {
    const val CARD_RATIO = 85.6 / 53.98
    const val WARP_WIDTH = 1200
    const val WARP_HEIGHT = 756

    private const val BORDER_MARGIN = 2.0

    // -----------------------------------------------------------------------
    // 基础几何
    // -----------------------------------------------------------------------

    fun clamp(v: Double, lo: Double, hi: Double): Double = if (v < lo) lo else if (v > hi) hi else v

    fun dist(a: PointF, b: PointF): Double = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())

    fun dist2(a: PointF, b: PointF): Double {
        val dx = a.x - b.x
        val dy = a.y - b.y
        return (dx * dx + dy * dy).toDouble()
    }

    fun cross(o: PointF, a: PointF, b: PointF): Double =
        (a.x - o.x).toDouble() * (b.y - o.y).toDouble() - (a.y - o.y).toDouble() * (b.x - o.x).toDouble()

    fun polygonArea(quad: List<PointF>): Double {
        var sum = 0.0
        for (i in quad.indices) {
            val a = quad[i]
            val b = quad[(i + 1) % quad.size]
            sum += a.x.toDouble() * b.y - b.x.toDouble() * a.y
        }
        return abs(sum) / 2
    }

    fun isConvexQuad(corners: List<PointF>): Boolean {
        if (corners.size != 4) return false
        var sgn = 0.0
        for (i in 0 until 4) {
            val c = cross(corners[i], corners[(i + 1) % 4], corners[(i + 2) % 4])
            if (abs(c) < 1e-3) return false
            val s = sign(c)
            if (sgn == 0.0) sgn = s else if (s != sgn) return false
        }
        return polygonArea(corners) > 400
    }

    private fun vectorAngleDeg(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val la = hypot(ax, ay)
        val lb = hypot(bx, by)
        if (la < 1e-9 || lb < 1e-9) return 180.0
        return Math.toDegrees(acos(clamp((ax * bx + ay * by) / (la * lb), -1.0, 1.0)))
    }

    /**
     * 长方形/平行四边形先验评分（0..1）。
     * 名片实拍透视形变有限：对边应近似平行且等长、内角接近 90°。
     * 偏离越严重评分越低，用于压过轮廓噪声产生的畸形四边形。
     */
    internal fun rectangularity(points: List<PointF>): Double {
        if (points.size != 4) return 0.0
        val p = points
        val e0x = (p[1].x - p[0].x).toDouble()
        val e0y = (p[1].y - p[0].y).toDouble()
        val e1x = (p[2].x - p[1].x).toDouble()
        val e1y = (p[2].y - p[1].y).toDouble()
        val e2x = (p[3].x - p[2].x).toDouble()
        val e2y = (p[3].y - p[2].y).toDouble()
        val e3x = (p[0].x - p[3].x).toDouble()
        val e3y = (p[0].y - p[3].y).toDouble()
        val len0 = hypot(e0x, e0y)
        val len1 = hypot(e1x, e1y)
        val len2 = hypot(e2x, e2y)
        val len3 = hypot(e3x, e3y)
        if (min(min(len0, len1), min(len2, len3)) < 1e-6) return 0.0

        val skew = max(
            vectorAngleDeg(e0x, e0y, -e2x, -e2y),
            vectorAngleDeg(e1x, e1y, -e3x, -e3y),
        )
        val parallelTerm = exp(-(skew / 12.0).pow(2))

        val ratioH = max(len0, len2) / min(len0, len2)
        val ratioV = max(len1, len3) / min(len1, len3)
        val edgeDev = max(abs(ln(ratioH)), abs(ln(ratioV)))
        val edgeTerm = exp(-(edgeDev / 0.22).pow(2))

        var angleDev = 0.0
        for (i in 0 until 4) {
            val prev = p[(i + 3) % 4]
            val cur = p[i]
            val next = p[(i + 1) % 4]
            val angle = vectorAngleDeg(
                (prev.x - cur.x).toDouble(),
                (prev.y - cur.y).toDouble(),
                (next.x - cur.x).toDouble(),
                (next.y - cur.y).toDouble(),
            )
            angleDev = max(angleDev, abs(angle - 90.0))
        }
        val angleTerm = exp(-(angleDev / 24.0).pow(2))
        return parallelTerm * edgeTerm * angleTerm
    }

    /** 形状是否落在名片实拍的合理形变范围内 */
    internal fun isReasonableCardShape(points: List<PointF>): Boolean {
        if (points.size != 4) return false
        for (i in 0 until 4) {
            if (cross(points[i], points[(i + 1) % 4], points[(i + 2) % 4]) <= 0) return false
        }
        val p = points
        val e0x = (p[1].x - p[0].x).toDouble()
        val e0y = (p[1].y - p[0].y).toDouble()
        val e1x = (p[2].x - p[1].x).toDouble()
        val e1y = (p[2].y - p[1].y).toDouble()
        val e2x = (p[3].x - p[2].x).toDouble()
        val e2y = (p[3].y - p[2].y).toDouble()
        val e3x = (p[0].x - p[3].x).toDouble()
        val e3y = (p[0].y - p[3].y).toDouble()
        val len0 = hypot(e0x, e0y)
        val len1 = hypot(e1x, e1y)
        val len2 = hypot(e2x, e2y)
        val len3 = hypot(e3x, e3y)
        if (min(min(len0, len1), min(len2, len3)) < 1e-6) return false
        val skew = max(
            vectorAngleDeg(e0x, e0y, -e2x, -e2y),
            vectorAngleDeg(e1x, e1y, -e3x, -e3y),
        )
        if (skew > 24.0) return false
        if (max(len0, len2) / min(len0, len2) > 1.75) return false
        if (max(len1, len3) / min(len1, len3) > 1.75) return false
        for (i in 0 until 4) {
            val prev = p[(i + 3) % 4]
            val cur = p[i]
            val next = p[(i + 1) % 4]
            val angle = vectorAngleDeg(
                (prev.x - cur.x).toDouble(),
                (prev.y - cur.y).toDouble(),
                (next.x - cur.x).toDouble(),
                (next.y - cur.y).toDouble(),
            )
            if (angle < 52.0 || angle > 128.0) return false
        }
        return true
    }

    /** 按顺时针排序，并从左上角开始 */
    fun orderCorners(points: List<PointF>): List<PointF> {
        val cx = points.sumOf { it.x.toDouble() } / points.size
        val cy = points.sumOf { it.y.toDouble() } / points.size
        val sorted = points.sortedBy { atan2(it.y - cy, it.x - cx) }
        var start = 0
        var best = Double.POSITIVE_INFINITY
        for (i in sorted.indices) {
            val v = sorted[i].x.toDouble() + sorted[i].y
            if (v < best) {
                best = v
                start = i
            }
        }
        return List(4) { sorted[(start + it) % 4] }
    }

    /** 若卡片在画面中呈纵向，旋转角点映射，使校正结果默认为横向 */
    fun orientToLandscape(quad: List<PointF>): List<PointF> {
        val horizontal = (dist(quad[0], quad[1]) + dist(quad[2], quad[3])) / 2
        val vertical = (dist(quad[1], quad[2]) + dist(quad[3], quad[0])) / 2
        if (horizontal >= vertical * 0.96) return quad
        return listOf(quad[1], quad[2], quad[3], quad[0])
    }

    fun insetQuad(corners: List<PointF>, pixels: Double): List<PointF> {
        if (pixels <= 0) return corners
        val cx = (corners[0].x + corners[1].x + corners[2].x + corners[3].x) / 4f
        val cy = (corners[0].y + corners[1].y + corners[2].y + corners[3].y) / 4f
        fun shrink(p: PointF): PointF {
            val dx = cx - p.x
            val dy = cy - p.y
            val len = hypot(dx.toDouble(), dy.toDouble()).let { if (it == 0.0) 1.0 else it }
            return PointF(
                (p.x + (dx / len) * pixels).toFloat(),
                (p.y + (dy / len) * pixels).toFloat(),
            )
        }
        return listOf(shrink(corners[0]), shrink(corners[1]), shrink(corners[2]), shrink(corners[3]))
    }

    /** 生成取景框对应的默认四角（像素坐标，略微内缩） */
    fun centeredQuad(width: Float, height: Float, insetX: Double = 0.12, insetY: Double = 0.2): List<PointF> {
        val x0 = width * insetX
        val x1 = width * (1 - insetX)
        val y0 = height * insetY
        val y1 = height * (1 - insetY)
        if (width / height >= 1.15f) {
            val h = (x1 - x0) / CARD_RATIO
            val cy = (y0 + y1) / 2
            return listOf(
                PointF(x0.toFloat(), (cy - h / 2).toFloat()),
                PointF(x1.toFloat(), (cy - h / 2).toFloat()),
                PointF(x1.toFloat(), (cy + h / 2).toFloat()),
                PointF(x0.toFloat(), (cy + h / 2).toFloat()),
            )
        }
        val w = (y1 - y0) / CARD_RATIO
        val cx = (x0 + x1) / 2
        return listOf(
            PointF((cx - w / 2).toFloat(), y0.toFloat()),
            PointF((cx + w / 2).toFloat(), y0.toFloat()),
            PointF((cx + w / 2).toFloat(), y1.toFloat()),
            PointF((cx - w / 2).toFloat(), y1.toFloat()),
        )
    }

    /** 计算把 dst 四边形映射到 src 四边形的单应矩阵，返回 [h0..h7]，h8 固定为 1 */
    fun computeHomography(dst: List<PointF>, src: List<PointF>): DoubleArray {
        val n = 8
        val a = Array(n) { DoubleArray(n) }
        val b = DoubleArray(n)
        for (i in 0 until 4) {
            val x = dst[i].x.toDouble()
            val y = dst[i].y.toDouble()
            val u = src[i].x.toDouble()
            val v = src[i].y.toDouble()
            a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y)
            b[2 * i] = u
            a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y)
            b[2 * i + 1] = v
        }
        for (col in 0 until n) {
            var pivot = col
            for (r in col + 1 until n) {
                if (abs(a[r][col]) > abs(a[pivot][col])) pivot = r
            }
            if (abs(a[pivot][col]) < 1e-12) throw IllegalArgumentException("四边形退化，无法计算透视变换")
            if (pivot != col) {
                val ta = a[pivot]; a[pivot] = a[col]; a[col] = ta
                val tb = b[pivot]; b[pivot] = b[col]; b[col] = tb
            }
            val div = a[col][col]
            for (j in col until n) a[col][j] /= div
            b[col] /= div
            for (r in 0 until n) {
                if (r == col) continue
                val factor = a[r][col]
                if (factor == 0.0) continue
                for (j in col until n) a[r][j] -= factor * a[col][j]
                b[r] -= factor * b[col]
            }
        }
        return doubleArrayOf(b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], 1.0)
    }

    // -----------------------------------------------------------------------
    // 轮廓 / 多边形
    // -----------------------------------------------------------------------

    fun convexHull(points: List<PointF>): List<PointF> {
        if (points.size <= 3) return points
        val pts = points.sortedWith(compareBy({ it.x }, { it.y }))
        val unique = ArrayList<PointF>()
        for (p in pts) {
            val last = unique.lastOrNull()
            if (last == null || last.x != p.x || last.y != p.y) unique.add(p)
        }
        if (unique.size <= 3) return unique
        val lower = ArrayList<PointF>()
        for (p in unique) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0) lower.removeAt(lower.size - 1)
            lower.add(p)
        }
        val upper = ArrayList<PointF>()
        for (i in unique.indices.reversed()) {
            val p = unique[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0) upper.removeAt(upper.size - 1)
            upper.add(p)
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        return lower + upper
    }

    private fun perpDistance(p: PointF, a: PointF, b: PointF): Double {
        val len = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        if (len < 1e-9) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble())
        return abs((b.x - a.x).toDouble() * (p.y - a.y) - (b.y - a.y).toDouble() * (p.x - a.x)) / len
    }

    private fun rdp(points: List<PointF>, eps: Double): List<PointF> {
        if (points.size <= 2) return points
        val first = points.first()
        val last = points.last()
        var maxDist = -1.0
        var index = -1
        for (i in 1 until points.size - 1) {
            val d = perpDistance(points[i], first, last)
            if (d > maxDist) {
                maxDist = d
                index = i
            }
        }
        if (maxDist > eps && index > 0) {
            val left = rdp(points.subList(0, index + 1), eps)
            val right = rdp(points.subList(index, points.size), eps)
            return left.subList(0, left.size - 1) + right
        }
        return listOf(first, last)
    }

    private fun approxClosedPolygon(points: List<PointF>, eps: Double): List<PointF> {
        val n = points.size
        if (n <= 4) return points
        var far = 1
        var maxD = -1.0
        for (i in 1 until n) {
            val d = dist2(points[0], points[i])
            if (d > maxD) {
                maxD = d
                far = i
            }
        }
        val chainA = points.subList(0, far + 1)
        val chainB = points.subList(far, n) + listOf(points[0])
        val a = rdp(chainA, eps)
        val b = rdp(chainB, eps)
        return a + b.subList(1, b.size - 1)
    }

    /** 凸包顶点过多时，不断去掉最小三角形，直到剩下 4 个顶点 */
    private fun reduceHullToFour(hull: List<PointF>): List<PointF> {
        val pts = hull.toMutableList()
        while (pts.size > 4) {
            var minArea = Double.POSITIVE_INFINITY
            var minIndex = 0
            for (i in pts.indices) {
                val prev = pts[(i - 1 + pts.size) % pts.size]
                val next = pts[(i + 1) % pts.size]
                val area = abs(cross(prev, pts[i], next))
                if (area < minArea) {
                    minArea = area
                    minIndex = i
                }
            }
            pts.removeAt(minIndex)
        }
        return pts
    }

    fun contourToQuad(contour: List<PointF>): List<PointF>? {
        val hull = convexHull(contour)
        if (hull.size < 4) return null
        if (hull.size == 4) return hull
        var perimeter = 0.0
        for (i in hull.indices) perimeter += dist(hull[i], hull[(i + 1) % hull.size])
        val factors = doubleArrayOf(0.008, 0.012, 0.016, 0.02, 0.025, 0.032, 0.04, 0.05, 0.065, 0.08, 0.1)
        for (f in factors) {
            val approx = approxClosedPolygon(hull, f * perimeter)
            if (approx.size == 4) return approx
            if (approx.size < 4) break
        }
        return reduceHullToFour(hull)
    }

    // -----------------------------------------------------------------------
    // 候选四边形的评估与筛选
    // -----------------------------------------------------------------------

    /** 候选四边形四条边落在真实边缘图上的比例（0..1） */
    fun edgeCoverage(
        quad: List<PointF>,
        edges: ByteArray,
        width: Int,
        height: Int,
        tolerance: Int = 1,
    ): Double {
        var hit = 0
        var total = 0
        for (i in 0 until 4) {
            val a = quad[i]
            val b = quad[(i + 1) % 4]
            val samples = 18
            for (k in 0 until samples) {
                val t = 0.08 + (0.84 * k) / (samples - 1)
                val x = (a.x + (b.x - a.x) * t).roundToInt()
                val y = (a.y + (b.y - a.y) * t).roundToInt()
                total++
                var on = false
                var dy = -tolerance
                while (dy <= tolerance && !on) {
                    val yy = y + dy
                    if (yy in 0 until height) {
                        var dx = -tolerance
                        while (dx <= tolerance) {
                            val xx = x + dx
                            if (xx in 0 until width && edges[yy * width + xx].toInt() != 0) {
                                on = true
                                break
                            }
                            dx++
                        }
                    }
                    dy++
                }
                if (on) hit++
            }
        }
        return if (total == 0) 0.0 else hit.toDouble() / total
    }

    internal fun evaluateQuad(
        points: List<PointF>,
        width: Int,
        height: Int,
        hintPx: List<PointF>?,
        insetPx: Double,
        coverage: Double = 1.0,
    ): RawQuad? {
        if (points.size != 4) return null
        val ordered = orderCorners(points)
        if (!isReasonableCardShape(ordered)) return null
        for (i in 0 until 4) {
            val p = ordered[i]
            if (p.x < BORDER_MARGIN || p.y < BORDER_MARGIN ||
                p.x > width - 1 - BORDER_MARGIN || p.y > height - 1 - BORDER_MARGIN
            ) return null
        }

        // 凸性 / 内角
        var maxAngleDev = 0.0
        var areaCross = 0.0
        for (i in 0 until 4) {
            val prev = ordered[(i + 3) % 4]
            val cur = ordered[i]
            val next = ordered[(i + 1) % 4]
            val c = cross(prev, cur, next)
            if (c <= 0) return null
            areaCross += prev.x.toDouble() * cur.y - cur.x.toDouble() * prev.y
            val v1x = (prev.x - cur.x).toDouble()
            val v1y = (prev.y - cur.y).toDouble()
            val v2x = (next.x - cur.x).toDouble()
            val v2y = (next.y - cur.y).toDouble()
            val denom = (hypot(v1x, v1y) * hypot(v2x, v2y)).let { if (it == 0.0) 1.0 else it }
            val angle = acos(clamp((v1x * v2x + v1y * v2y) / denom, -1.0, 1.0)) * 180 / Math.PI
            if (angle < 52 || angle > 128) return null
            maxAngleDev = max(maxAngleDev, abs(angle - 90))
        }
        val area = abs(areaCross) / 2
        val areaRatio = area / (width.toDouble() * height)
        if (areaRatio < 0.022 || areaRatio > 0.93) return null

        // 边长和长宽比
        val s0 = dist(ordered[0], ordered[1])
        val s1 = dist(ordered[1], ordered[2])
        val s2 = dist(ordered[2], ordered[3])
        val s3 = dist(ordered[3], ordered[0])
        if (minOf(s0, s1, s2, s3) < min(width, height) * 0.12) return null
        val ratioH = max(s0, s2) / max(1e-6, min(s0, s2))
        val ratioV = max(s1, s3) / max(1e-6, min(s1, s3))
        if (ratioH > 1.75 || ratioV > 1.75) return null
        val hAvg = (s0 + s2) / 2
        val vAvg = (s1 + s3) / 2
        val aspect = max(hAvg, vAvg) / max(1e-6, min(hAvg, vAvg))
        if (aspect < 1.08 || aspect > 2.6) return null

        val cx = (ordered[0].x + ordered[1].x + ordered[2].x + ordered[3].x) / 4.0
        val cy = (ordered[0].y + ordered[1].y + ordered[2].y + ordered[3].y) / 4.0
        val nx = (cx - width / 2.0) / (width / 2.0)
        val ny = (cy - height / 2.0) / (height / 2.0)
        val radial = min(1.25, hypot(nx, ny) / 1.25)
        val centrality = 1 - 0.26 * radial

        val aspectFactor = exp(-((aspect - CARD_RATIO) / 0.86).pow(2))
        val angleFactor = 1 - clamp((maxAngleDev - 22) / 52, 0.0, 1.0) * 0.32
        // 长方形先验：实拍形变有限，明显歪斜/不等长的候选即使面积大也应降权
        val rectFactor = 0.15 + 0.85 * rectangularity(ordered)
        var score = areaRatio.pow(0.7) * aspectFactor * centrality * angleFactor * rectFactor
        score *= 0.45 + 0.85 * coverage

        if (hintPx != null) {
            val oriented = orientToLandscape(ordered)
            val hintDiag = hypot((hintPx[2].x - hintPx[0].x).toDouble(), (hintPx[2].y - hintPx[0].y).toDouble())
                .let { if (it == 0.0) 1.0 else it }
            var d = 0.0
            for (i in 0 until 4) d += dist(oriented[i], hintPx[i])
            d /= 4
            val fit = exp(-2.1 * d / hintDiag)
            score *= 0.72 + 0.6 * fit
        }

        return RawQuad(corners = orientToLandscape(ordered), score = score, insetPx = insetPx)
    }

    // -----------------------------------------------------------------------
    // 轮廓拟合精修（圆角名片外接直角）
    // -----------------------------------------------------------------------

    private fun segmentDistance(p: PointF, a: PointF, b: PointF): Double {
        val abx = (b.x - a.x).toDouble()
        val aby = (b.y - a.y).toDouble()
        val len2 = (abx * abx + aby * aby).let { if (it == 0.0) 1.0 else it }
        val t = clamp(((p.x - a.x) * abx + (p.y - a.y) * aby) / len2, 0.0, 1.0)
        return hypot(p.x - (a.x + abx * t), p.y - (a.y + aby * t))
    }

    /** 迭代剔除离群点的直线拟合（PCA）：圆角弧段、文字等偏离点会被逐步剔除 */
    private fun robustFitLine(points: List<PointF>, ux: Double, uy: Double, expectedLen: Double): FittedEdge? {
        var pts = points.toList()
        var line: FittedEdge? = null
        for (iter in 0 until 4) {
            if (pts.size < 8) return null
            var mx = 0.0
            var my = 0.0
            for (p in pts) {
                mx += p.x
                my += p.y
            }
            mx /= pts.size
            my /= pts.size
            var sxx = 0.0
            var sxy = 0.0
            var syy = 0.0
            for (p in pts) {
                val dx = p.x - mx
                val dy = p.y - my
                sxx += dx * dx
                sxy += dx * dy
                syy += dy * dy
            }
            val theta = 0.5 * atan2(2 * sxy, sxx - syy)
            var dx = cos(theta)
            var dy = sin(theta)
            if (dx * ux + dy * uy < 0) {
                dx = -dx
                dy = -dy
            }
            val kept = ArrayList<PointF>()
            for (p in pts) {
                val rx = p.x - mx
                val ry = p.y - my
                if (abs(rx * dy - ry * dx) <= 1.6) kept.add(p)
            }
            line = FittedEdge(mx, my, dx, dy)
            if (kept.size == pts.size) {
                pts = kept
                break
            }
            if (kept.size < 8) return null
            pts = kept
        }
        if (line == null) return null
        if (line.dx * ux + line.dy * uy < 0.96) return null
        var minT = Double.POSITIVE_INFINITY
        var maxT = Double.NEGATIVE_INFINITY
        for (p in pts) {
            val t = (p.x - line.x) * line.dx + (p.y - line.y) * line.dy
            if (t < minT) minT = t
            if (t > maxT) maxT = t
        }
        if (maxT - minT < expectedLen * 0.5) return null
        return line
    }

    /** 把轮廓点按最近边分配并拟合直线，再沿外法线扣掉轮廓相对真实边缘的外扩量 */
    private fun fitEdgeLinesFromContour(corners: List<PointF>, contour: List<PointF>, insetPx: Double): Array<FittedEdge?> {
        val lengths = DoubleArray(4) { dist(corners[it], corners[(it + 1) % 4]) }
        val minLen = max(1.0, lengths.min())
        val corridor = minLen * 0.22
        val buckets = Array(4) { ArrayList<PointF>() }
        for (p in contour) {
            var bestIdx = -1
            var bestDist = corridor
            for (i in 0 until 4) {
                val d = segmentDistance(p, corners[i], corners[(i + 1) % 4])
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }
            if (bestIdx >= 0) buckets[bestIdx].add(p)
        }
        var orient = 0.0
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            orient += a.x.toDouble() * b.y - b.x.toDouble() * a.y
        }
        val lines = arrayOfNulls<FittedEdge>(4)
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val len = lengths[i]
            val ux = (b.x - a.x) / len
            val uy = (b.y - a.y) / len
            val line = robustFitLine(buckets[i], ux, uy, len)
            if (line == null) {
                lines[i] = null
                continue
            }
            if (insetPx > 0) {
                val outX = if (orient > 0) uy else -uy
                val outY = if (orient > 0) -ux else ux
                line.x -= outX * insetPx
                line.y -= outY * insetPx
            }
            lines[i] = line
        }
        return lines
    }

    private fun intersectEdgeLines(l1: FittedEdge, l2: FittedEdge): PointF? {
        val det = l1.dx * l2.dy - l1.dy * l2.dx
        // 相邻边夹角过小（<30°）时交点会飞很远，直接放弃该交点
        if (abs(det) < 0.5) return null
        val rx = l2.x - l1.x
        val ry = l2.y - l1.y
        val s = (rx * l2.dy - ry * l2.dx) / det
        return PointF((l1.x + l1.dx * s).toFloat(), (l1.y + l1.dy * s).toFloat())
    }

    /** 用四条拟合直线求交重构四角，单角偏移过大或形状失真时放弃 */
    internal fun refineQuadFromLines(
        corners: List<PointF>,
        lines: Array<FittedEdge?>,
        minLenFactor: Double = 0.24,
        areaLow: Double = 0.86,
        areaHigh: Double = 1.3,
    ): List<PointF>? {
        if (lines.count { it != null } < 3) return null
        var minLen = Double.POSITIVE_INFINITY
        for (i in 0 until 4) minLen = min(minLen, dist(corners[i], corners[(i + 1) % 4]))

        val refined = ArrayList<PointF>(4)
        for (i in 0 until 4) {
            val l1 = lines[(i + 3) % 4]
            val l2 = lines[i]
            val hit = if (l1 != null && l2 != null) intersectEdgeLines(l1, l2) else null
            if (hit == null || dist(hit, corners[i]) > minLen * minLenFactor) {
                refined.add(PointF(corners[i].x, corners[i].y))
            } else {
                refined.add(hit)
            }
        }
        if (!isReasonableCardShape(refined)) return null
        // 精修只能让四角更接近真实长方形外接角，不允许把形状修歪
        if (rectangularity(refined) < rectangularity(corners) * 0.88) return null
        val areaBefore = polygonArea(corners)
        val areaAfter = polygonArea(refined)
        if (areaAfter < areaBefore * areaLow || areaAfter > areaBefore * areaHigh) return null
        return refined
    }

    /** 用候选轮廓点拟合四条边的直线并重新求交，得到名片外接四角 */
    internal fun refineQuadWithContour(corners: List<PointF>, contour: List<PointF>, insetPx: Double): List<PointF>? {
        val lines = fitEdgeLinesFromContour(corners, contour, insetPx)
        return refineQuadFromLines(corners, lines, 0.24, 0.86, 1.3)
    }

    // -----------------------------------------------------------------------
    // 位图与画布工具
    // -----------------------------------------------------------------------

    fun scaleToMaxDim(source: Bitmap, maxDim: Int): Bitmap {
        val maxSide = max(source.width, source.height)
        if (maxSide <= maxDim) return source
        val scale = maxDim.toDouble() / maxSide
        val w = max(1, (source.width * scale).roundToInt())
        val h = max(1, (source.height * scale).roundToInt())
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    fun rotateBitmap(source: Bitmap, degrees: Int): Bitmap {
        val deg = ((degrees % 360) + 360) % 360
        if (deg == 0) return source
        val matrix = Matrix()
        matrix.postRotate(deg.toFloat())
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /** 把原图中 quad 区域拉正为 1200×756 的标准名片画布 */
    fun warpCard(source: Bitmap, corners: List<PointF>): Bitmap {
        val outW = WARP_WIDTH
        val outH = WARP_HEIGHT
        val srcMat = Mat()
        Utils.bitmapToMat(source, srcMat)
        // 单应矩阵：把输出矩形映射回原图（与 Web 版一致的 8x8 求解）
        val rectPoints = listOf(
            PointF(0f, 0f),
            PointF(outW.toFloat(), 0f),
            PointF(outW.toFloat(), outH.toFloat()),
            PointF(0f, outH.toFloat()),
        )
        val h = computeHomography(rectPoints, corners)
        val hMat = Mat(3, 3, org.opencv.core.CvType.CV_64FC1)
        hMat.put(0, 0, h[0], h[1], h[2], h[3], h[4], h[5], h[6], h[7], h[8])
        val outMat = Mat()
        Imgproc.warpPerspective(
            srcMat,
            outMat,
            hMat,
            Size(outW.toDouble(), outH.toDouble()),
            Imgproc.INTER_LINEAR or Imgproc.WARP_INVERSE_MAP,
            Core.BORDER_REPLICATE,
            org.opencv.core.Scalar(0.0, 0.0, 0.0, 255.0),
        )
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(outMat, out)
        srcMat.release()
        outMat.release()
        hMat.release()
        return out
    }

    /**
     * 名片画质增强：整体均衡白平衡与曝光，并尽量保持原有色彩关系
     * 1. 只用低饱和亮部估计偏色做白平衡，避免彩色名片被灰世界算法去色
     * 2. 按亮度分位点拉伸黑白场，并用自适应伽马提亮偏暗画面
     * 3. 色调映射只作用于亮度再等比缩放 RGB，避免逐通道处理造成偏色
     * @param strength 增强强度 0..1，0 表示保持原图
     */
    fun enhanceCard(source: Bitmap, strength: Float = 1f): Bitmap {
        val width = source.width
        val height = source.height
        val n = width * height
        val input = IntArray(n)
        source.getPixels(input, 0, width, 0, 0, width, height)
        val amount = clamp(strength.toDouble(), 0.0, 1.0)

        val hist = IntArray(256)
        var sumY = 0.0
        var neutralR = 0.0
        var neutralG = 0.0
        var neutralB = 0.0
        var count = 0
        var neutralCount = 0
        val stride = max(1, n / 80000)
        var i = 0
        while (i < n) {
            val px = input[i]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val y = luminance(r, g, b)
            sumY += y
            hist[clamp(y, 0.0, 255.0).roundToInt()]++
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            if (maxC - minC <= 32 && y >= 48.0 && y <= 245.0) {
                neutralR += r
                neutralG += g
                neutralB += b
                neutralCount++
            }
            count++
            i += stride
        }
        val avgY = sumY / count

        // 1. 白平衡：仅在存在足够中性色像素时校正，避免整张彩色名片偏色
        var gainR = 1.0
        var gainG = 1.0
        var gainB = 1.0
        if (neutralCount >= max(8, count / 30)) {
            val nr = neutralR / neutralCount
            val ng = neutralG / neutralCount
            val nb = neutralB / neutralCount
            val gray = (nr + ng + nb) / 3.0
            val wbStrength = 0.85
            gainR = clamp(1.0 + (gray / max(1.0, nr) - 1.0) * wbStrength, 0.86, 1.16)
            gainG = clamp(1.0 + (gray / max(1.0, ng) - 1.0) * wbStrength, 0.86, 1.16)
            gainB = clamp(1.0 + (gray / max(1.0, nb) - 1.0) * wbStrength, 0.86, 1.16)
        }

        // 2. 亮度：按亮度分位点拉伸黑白场，并用自适应伽马把整体亮度拉向目标值
        val lo = histogramPercentile(hist, count, 0.005).toDouble()
        val hi = histogramPercentile(hist, count, 0.995).toDouble()
        val span = max(48.0, hi - lo)
        val scale = min(2.2, 242.0 / span)
        val black = 4.0
        val stretchedAvg = clamp((avgY - lo) * scale + black, 12.0, 248.0)
        val targetY = 162.0
        val gamma = clamp(ln(targetY / 255.0) / ln(stretchedAvg / 255.0), 0.66, 1.10)

        val tone = IntArray(256)
        for (v in 0 until 256) {
            val level = clamp((v - lo) * scale + black, 0.0, 255.0)
            val t = level / 255.0
            val bright = t.pow(gamma)
            // 轻微 S 曲线增加层次，不改变整体亮度目标
            val smooth = bright * bright * (3.0 - 2.0 * bright)
            val contrasted = bright + (smooth - bright) * 0.16
            tone[v] = clamp(contrasted * 255.0, 0.0, 255.0).roundToInt()
        }

        val out = IntArray(n)
        for (j in 0 until n) {
            val px = input[j]
            val r0 = (px shr 16) and 0xFF
            val g0 = (px shr 8) and 0xFF
            val b0 = px and 0xFF
            val r1 = r0 * gainR
            val g1 = g0 * gainG
            val b1 = b0 * gainB
            val y1 = luminance(r1, g1, b1)
            val y2 = tone[clamp(y1, 0.0, 255.0).roundToInt()].toDouble()
            val f = if (y1 > 0.5) y2 / y1 else 1.0
            val r2 = clamp(r1 * f, 0.0, 255.0)
            val g2 = clamp(g1 * f, 0.0, 255.0)
            val b2 = clamp(b1 * f, 0.0, 255.0)
            val r = clamp(r0 + (r2 - r0) * amount, 0.0, 255.0).roundToInt()
            val g = clamp(g0 + (g2 - g0) * amount, 0.0, 255.0).roundToInt()
            val b = clamp(b0 + (b2 - b0) * amount, 0.0, 255.0).roundToInt()
            out[j] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun luminance(r: Int, g: Int, b: Int): Double = 0.299 * r + 0.587 * g + 0.114 * b

    private fun luminance(r: Double, g: Double, b: Double): Double = 0.299 * r + 0.587 * g + 0.114 * b

    private fun histogramPercentile(hist: IntArray, total: Int, ratio: Double): Int {
        val target = total * ratio
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc >= target) return i
        }
        return hist.size - 1
    }

}
