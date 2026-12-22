package wolf.astell.namecard

import android.graphics.Bitmap
import android.graphics.PointF
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 基于 OpenCV 的经典 CV 四角检测：
 * 1. 彩色/灰度 Canny（自适应阈值 + 低对比度软阈值兜底）→ 膨胀 → findContours → 凸包多边形逼近
 * 2. Otsu 双极性分割 → 外轮廓 / 最小外接矩形（minAreaRect）候选
 * 3. 复用 Vision 的几何评分（面积、长宽比、角度、中心度、边缘贴合度、取景提示）
 * 4. 轮廓点稳健 PCA 拟合四边直线求交精修（圆角外接直角）+ LSD 线段拟合精修兜底
 */
object OpenCvCardDetector {

    private var lsdBroken = false

    /**
     * @param bitmap 原图
     * @param maxDim 检测时缩放到的最大边
     * @param hint 归一化取景提示框（0..1，左上、右上、右下、左下）
     * @return 原图坐标系下的四角（已做横向朝向校正），未检测到时返回 null
     */
    fun detect(bitmap: Bitmap, maxDim: Int = 480, hint: List<PointF>? = null): List<PointF>? {
        val srcW = bitmap.width
        val srcH = bitmap.height
        if (srcW < 32 || srcH < 32) return null
        val scale = min(1.0, maxDim.toDouble() / max(srcW, srcH))
        val detW = max(32, (srcW * scale).roundToInt())
        val detH = max(32, (srcH * scale).roundToInt())
        val det = if (detW == srcW && detH == srcH) bitmap else Bitmap.createScaledBitmap(bitmap, detW, detH, true)
        val rgba = Mat()
        try {
            Utils.bitmapToMat(det, rgba)
            val detected = detectInMat(rgba, detW, detH, hint) ?: return null
            val sx = srcW.toDouble() / detW
            val sy = srcH.toDouble() / detH
            return detected.map {
                PointF(
                    Vision.clamp(it.x * sx, 0.0, srcW - 1.0).toFloat(),
                    Vision.clamp(it.y * sy, 0.0, srcH - 1.0).toFloat(),
                )
            }
        } finally {
            rgba.release()
            if (det !== bitmap) det.recycle()
        }
    }

    private fun detectInMat(rgba: Mat, width: Int, height: Int, hint: List<PointF>?): List<PointF>? {
        val hintPx = hint?.map { PointF((it.x * width).toFloat(), (it.y * height).toFloat()) }

        // 先整体模糊，保留色度边界（深色名片放在深色桌面上时靠单通道梯度区分）
        val blurRgba = Mat()
        Imgproc.GaussianBlur(rgba, blurRgba, Size(5.0, 5.0), 0.0)
        val gray = Mat()
        Imgproc.cvtColor(blurRgba, gray, Imgproc.COLOR_RGBA2GRAY)

        // 自适应 Canny 阈值：由 Otsu 亮度阈值推算，兼顾高/低对比场景
        val otsuMat = Mat()
        val otsu = Imgproc.threshold(gray, otsuMat, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
        otsuMat.release()

        val edges = colorCanny(blurRgba, otsu, width, height, soft = false)

        var best: RawQuad? = null
        for (radius in intArrayOf(1, 2)) {
            best = pickBest(best, cannyCandidates(edges, width, height, radius, hintPx))
            if (best != null && best.score >= 0.075) break
        }

        // 低对比度兜底：固定软阈值彩色 Canny（低对比边缘在自动阈值下可能缺失）
        if (best == null || best.score < 0.1) {
            val softEdges = colorCanny(blurRgba, otsu, width, height, soft = true)
            for (radius in intArrayOf(1, 2)) {
                best = pickBest(best, cannyCandidates(softEdges, width, height, radius, hintPx))
                if (best != null && best.score >= 0.075) break
            }
        }

        // Otsu 分割兜底（含 minAreaRect 候选）
        if (best == null || best.score < 0.06) {
            best = pickBest(best, otsuCandidates(gray, edges, width, height, hintPx))
        }

        if (best == null) {
            gray.release()
            blurRgba.release()
            return null
        }

        // 精修：先用候选轮廓点拟合四边直线求交，再用 LSD 线段精修
        var result: List<PointF>
        val contour = best.contour
        if (contour != null && contour.size >= 24) {
            val refined = Vision.refineQuadWithContour(best.corners, contour, best.insetPx)
            result = refined ?: Vision.insetQuad(best.corners, best.insetPx)
        } else {
            result = Vision.insetQuad(best.corners, best.insetPx)
        }

        val lsdRefined = refineWithLsd(gray, result, width, height)
        if (lsdRefined != null) result = lsdRefined

        gray.release()
        blurRgba.release()
        return result
    }

    /** 彩色 Canny：分别对 R/G/B 通道做 Canny 后取并集（任一通道有强梯度即保留边缘） */
    private fun colorCanny(blurRgba: Mat, otsu: Double, width: Int, height: Int, soft: Boolean): ByteArray {
        val n = width * height
        val out = ByteArray(n)
        val high = if (soft) 26.0 else Vision.clamp(otsu * 0.55, 20.0, 100.0)
        val low = if (soft) 10.0 else Vision.clamp(high * 0.45, 8.0, 50.0)
        val ch = Mat()
        val e = Mat()
        val buf = ByteArray(n)
        for (c in 0..2) {
            org.opencv.core.Core.extractChannel(blurRgba, ch, c)
            Imgproc.Canny(ch, e, low, high, 3, true)
            e.get(0, 0, buf)
            for (i in 0 until n) if (buf[i].toInt() != 0) out[i] = 1
        }
        ch.release()
        e.release()
        return out
    }

    private fun pickBest(current: RawQuad?, list: List<RawQuad>): RawQuad? {
        var best = current
        for (item in list) {
            if (best == null || item.score > best.score) best = item
        }
        return best
    }

    // -----------------------------------------------------------------------
    // Canny 边缘轮廓候选
    // -----------------------------------------------------------------------

    private fun cannyCandidates(
        edges: ByteArray,
        width: Int,
        height: Int,
        radius: Int,
        hintPx: List<PointF>?,
    ): List<RawQuad> {
        val edgeMat = Mat(height, width, org.opencv.core.CvType.CV_8UC1)
        val buf = ByteArray(width * height)
        for (i in buf.indices) if (edges[i].toInt() != 0) buf[i] = 255.toByte()
        edgeMat.put(0, 0, buf)

        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
        val dilated = Mat()
        Imgproc.dilate(edgeMat, dilated, kernel, Point(-1.0, -1.0), radius)
        edgeMat.release()

        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(dilated, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_NONE)
        hierarchy.release()

        val total = width * height
        val minSide = min(width, height)
        data class Item(val pts: List<PointF>, val area: Double, val bw: Int, val bh: Int)

        val items = ArrayList<Item>()
        for (c in contours) {
            val pts = toPointList(c)
            c.release()
            if (pts.size < 16) continue
            var minX = Int.MAX_VALUE
            var minY = Int.MAX_VALUE
            var maxX = Int.MIN_VALUE
            var maxY = Int.MIN_VALUE
            for (p in pts) {
                val x = p.x.toInt()
                val y = p.y.toInt()
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            if (max(bw, bh) < minSide * 0.14) continue
            if (bw.toLong() * bh.toLong() < total * 0.02) continue
            items.add(Item(pts, bw.toDouble() * bh, bw, bh))
        }
        dilated.release()

        items.sortByDescending { it.area }
        val results = ArrayList<RawQuad>()
        for (item in items.take(48)) {
            val quad = Vision.contourToQuad(item.pts)
            if (quad != null) {
                val coverage = Vision.edgeCoverage(quad, edges, width, height, radius + 1)
                if (coverage >= 0.3) {
                    val candidate = Vision.evaluateQuad(quad, width, height, hintPx, radius * 0.9 + 0.35, coverage)
                    if (candidate != null) results.add(candidate.copy(contour = item.pts))
                }
            }
            // 最小外接矩形候选：轮廓受插画/阴影干扰时，矩形先验更稳定
            val rectQuad = minAreaRectQuad(item.pts) ?: continue
            val rectCoverage = Vision.edgeCoverage(rectQuad, edges, width, height, radius + 1)
            if (rectCoverage < 0.3) continue
            val rectCand = Vision.evaluateQuad(rectQuad, width, height, hintPx, 0.0, rectCoverage)
            if (rectCand != null) results.add(rectCand)
        }
        return results
    }

    private fun minAreaRectQuad(pts: List<PointF>): List<PointF>? {
        if (pts.size < 4) return null
        val m2 = MatOfPoint2f()
        return try {
            m2.fromList(pts.map { Point(it.x.toDouble(), it.y.toDouble()) })
            val rect = Imgproc.minAreaRect(m2)
            val center = rect.center
            val sz = rect.size
            val rad = Math.toRadians(rect.angle)
            val cosA = cos(rad)
            val sinA = sin(rad)
            val hw = sz.width / 2
            val hh = sz.height / 2
            val local = doubleArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
            val quad = ArrayList<PointF>(4)
            for (k in 0 until 4) {
                val px = local[k * 2]
                val py = local[k * 2 + 1]
                val rx = center.x + px * cosA - py * sinA
                val ry = center.y + px * sinA + py * cosA
                quad.add(PointF(rx.toFloat(), ry.toFloat()))
            }
            quad
        } catch (_: Exception) {
            null
        } finally {
            m2.release()
        }
    }

    private fun toPointList(contour: MatOfPoint): List<PointF> {
        val arr = contour.toArray()
        return List(arr.size) { PointF(arr[it].x.toFloat(), arr[it].y.toFloat()) }
    }

    // -----------------------------------------------------------------------
    // Otsu 分割候选
    // -----------------------------------------------------------------------

    private fun otsuCandidates(
        blur: Mat,
        edges: ByteArray,
        width: Int,
        height: Int,
        hintPx: List<PointF>?,
    ): List<RawQuad> {
        val n = width * height
        val minSide = min(width, height)
        val results = ArrayList<RawQuad>()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))

        for (polarity in 0 until 2) {
            val bin = Mat()
            Imgproc.threshold(blur, bin, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            if (polarity == 1) org.opencv.core.Core.bitwise_not(bin, bin)
            val cleaned = Mat()
            Imgproc.morphologyEx(bin, cleaned, Imgproc.MORPH_CLOSE, kernel)
            bin.release()

            val contours = ArrayList<MatOfPoint>()
            val hierarchy = Mat()
            Imgproc.findContours(cleaned, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE)
            hierarchy.release()
            cleaned.release()

            data class Item(val pts: List<PointF>, val area: Double, val contour: MatOfPoint)
            val items = ArrayList<Item>()
            for (c in contours) {
                val area = Imgproc.contourArea(c)
                if (area < n * 0.02 || area > n * 0.94) {
                    c.release()
                    continue
                }
                val pts = toPointList(c)
                var minX = Int.MAX_VALUE
                var maxX = Int.MIN_VALUE
                var minY = Int.MAX_VALUE
                var maxY = Int.MIN_VALUE
                for (p in pts) {
                    val x = p.x.toInt()
                    val y = p.y.toInt()
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (max(bw, bh) < minSide * 0.16) {
                    c.release()
                    continue
                }
                items.add(Item(pts, area, c))
            }
            items.sortByDescending { it.area }
            for (item in items.take(6)) {
                val quad = Vision.contourToQuad(item.pts)
                if (quad != null) {
                    val coverage = Vision.edgeCoverage(quad, edges, width, height, 2)
                    val cand = Vision.evaluateQuad(quad, width, height, hintPx, 0.35, coverage)
                    if (cand != null) results.add(cand.copy(contour = item.pts))
                }
                // 最小外接矩形候选（对明显倾斜/矩形的名片有帮助）
                val rectQuad = minAreaRectQuad(item.pts)
                if (rectQuad != null) {
                    val coverage = Vision.edgeCoverage(rectQuad, edges, width, height, 2)
                    val cand2 = Vision.evaluateQuad(rectQuad, width, height, hintPx, 0.0, coverage)
                    if (cand2 != null) results.add(cand2.copy(contour = item.pts))
                }
                item.contour.release()
            }
        }
        return results
    }

    // -----------------------------------------------------------------------
    // LSD 线段拟合精修
    // -----------------------------------------------------------------------

    private fun refineWithLsd(blur: Mat, corners: List<PointF>, width: Int, height: Int): List<PointF>? {
        if (lsdBroken) return null
        val linesMat = Mat()
        return try {
            val lsd = Imgproc.createLineSegmentDetector(Imgproc.LSD_REFINE_STD)
            lsd.detect(blur, linesMat)
            val rows = linesMat.rows()
            if (rows < 4) return null
            val buf = FloatArray(rows * 4)
            linesMat.get(0, 0, buf)
            refineWithSegments(corners, buf, rows)
        } catch (_: Throwable) {
            lsdBroken = true
            null
        } finally {
            linesMat.release()
        }
    }

    /**
     * 用靠近候选四边形各边的 LSD 线段（按线段长度加权 PCA）拟合四条边直线并求交。
     * 圆角名片的弧段与边方向不一致会被方向过滤剔除，交点落在圆弧延伸的直角顶点。
     */
    private fun refineWithSegments(corners: List<PointF>, segments: FloatArray, segCount: Int): List<PointF>? {
        val lengths = DoubleArray(4) { Vision.dist(corners[it], corners[(it + 1) % 4]) }
        val minLen = lengths.min()
        if (minLen < 10) return null
        val lines = arrayOfNulls<FittedEdge>(4)

        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val len = lengths[i]
            if (len < 1.0) continue
            val ux = (b.x - a.x).toDouble() / len
            val uy = (b.y - a.y).toDouble() / len
            val nx = -uy
            val ny = ux

            var sumW = 0.0
            var sumX = 0.0
            var sumY = 0.0
            val xs = ArrayList<Double>()
            val ys = ArrayList<Double>()
            val ws = ArrayList<Double>()

            for (s in 0 until segCount) {
                val x1 = segments[s * 4].toDouble()
                val y1 = segments[s * 4 + 1].toDouble()
                val x2 = segments[s * 4 + 2].toDouble()
                val y2 = segments[s * 4 + 3].toDouble()
                val dx = x2 - x1
                val dy = y2 - y1
                val segLen = hypot(dx, dy)
                if (segLen < len * 0.06) continue
                val dot = abs((dx * ux + dy * uy) / segLen)
                if (dot < 0.965) continue
                val d1 = abs(nx * (x1 - a.x) + ny * (y1 - a.y))
                val d2 = abs(nx * (x2 - a.x) + ny * (y2 - a.y))
                if (max(d1, d2) > len * 0.07) continue
                xs.add(x1); ys.add(y1); ws.add(segLen)
                xs.add(x2); ys.add(y2); ws.add(segLen)
                sumW += segLen * 2
                sumX += (x1 + x2) * segLen
                sumY += (y1 + y2) * segLen
            }
            if (xs.size < 4 || sumW < len * 0.3) continue
            val mx = sumX / sumW
            val my = sumY / sumW
            var sxx = 0.0
            var sxy = 0.0
            var syy = 0.0
            for (k in xs.indices) {
                val dx = xs[k] - mx
                val dy = ys[k] - my
                val w = ws[k]
                sxx += w * dx * dx
                sxy += w * dx * dy
                syy += w * dy * dy
            }
            val theta = 0.5 * atan2(2 * sxy, sxx - syy)
            var ldx = cos(theta)
            var ldy = sin(theta)
            if (ldx * ux + ldy * uy < 0) {
                ldx = -ldx
                ldy = -ldy
            }
            if (ldx * ux + ldy * uy < 0.96) continue
            var minT = Double.POSITIVE_INFINITY
            var maxT = Double.NEGATIVE_INFINITY
            for (k in xs.indices) {
                val t = (xs[k] - mx) * ldx + (ys[k] - my) * ldy
                if (t < minT) minT = t
                if (t > maxT) maxT = t
            }
            if (maxT - minT < len * 0.45) continue
            lines[i] = FittedEdge(mx, my, ldx, ldy)
        }
        return Vision.refineQuadFromLines(corners, lines, minLenFactor = 0.24, areaLow = 0.88, areaHigh = 1.25)
    }
}
