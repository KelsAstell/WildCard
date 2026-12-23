package wolf.astell.namecard

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.net.Uri
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Result
import com.google.zxing.ResultPoint
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader
import java.util.Locale
import kotlin.math.hypot

/**
 * 二维码网址识别：解码、去除常见跟踪参数、归类常见网址类型（QQ、哔哩哔哩等）
 */
object QrLinks {

    private const val HTTP = "http"
    private const val HTTPS = "https"

    private val APP_SCHEMES = setOf(
        "mqqapi", "weixin", "alipays", "taobao", "tbopen", "openapp.jdmobile",
        "snssdk1128", "snssdk1233", "xhsdiscover", "bilibili", "dingtalk",
        "weibo", "sinaweibo", "zhihu", "neteasemusic", "linkedin", "douyin",
    )

    /** 跟踪参数精确名（小写） */
    private val TRACKING_EXACT = setOf(
        "spm", "scm", "from", "source", "ref", "referrer", "ref_src", "ref_url",
        "src_type", "jump_from", "timestamp", "ts", "unique_k", "bsource", "bbid",
        "bctid", "buvid", "bbuniqueid", "bbsource", "bbcid", "web_id",
        "previous_page", "enter_from", "is_from_webapp", "sender_device",
        "u_code", "did", "iid", "si", "feature", "ab_channel", "is_story_h5",
        "modal_from", "click_id", "clickid", "trackid", "track_id", "traceid",
        "trace_id", "yclid", "gclid", "fbclid", "msclkid", "igshid",
        "mc_cid", "mc_eid", "_ga", "_gl", "from_spmid", "from_source",
    )

    /** 跟踪参数前缀（小写） */
    private val TRACKING_PREFIXES = listOf(
        "utm_", "spm", "scm", "share_", "vd_", "xsec_", "from_", "track", "trace",
        "click_", "refer", "ref_", "mc_", "igsh", "yclid", "gclid", "fbclid",
    )

    private data class Rule(
        val category: String,
        val domains: List<String>,
        val schemes: List<String> = emptyList(),
    )

    /** 按顺序匹配，更具体的规则放在前面（如 weixin.qq.com 要先于 qq.com） */
    private val RULES = listOf(
        Rule("哔哩哔哩", listOf("bilibili.com", "b23.tv", "bilibili.tv"), listOf("bilibili")),
        Rule("微信", listOf("weixin.qq.com", "wechat.com", "weixin.com"), listOf("weixin")),
        Rule("QQ音乐", listOf("y.qq.com")),
        Rule("腾讯文档", listOf("docs.qq.com")),
        Rule("QQ", listOf("qq.com", "qq.cn"), listOf("mqqapi")),
        Rule("抖音", listOf("douyin.com", "iesdouyin.com"), listOf("douyin", "snssdk1128", "snssdk1233")),
        Rule("小红书", listOf("xiaohongshu.com", "xhslink.com"), listOf("xhsdiscover")),
        Rule("淘宝", listOf("taobao.com", "tmall.com", "tb.cn"), listOf("taobao", "tbopen")),
        Rule("京东", listOf("jd.com", "3.cn", "jingdong.com"), listOf("openapp.jdmobile")),
        Rule("微博", listOf("weibo.com", "weibo.cn", "weibo.co"), listOf("weibo", "sinaweibo")),
        Rule("知乎", listOf("zhihu.com"), listOf("zhihu")),
        Rule("网易云音乐", listOf("music.163.com", "163cn.tv"), listOf("neteasemusic")),
        Rule("支付宝", listOf("alipay.com"), listOf("alipays")),
        Rule("钉钉", listOf("dingtalk.com"), listOf("dingtalk")),
        Rule("领英", listOf("linkedin.com", "linkedin.cn", "lnkd.in"), listOf("linkedin")),
        Rule("GitHub", listOf("github.com", "github.io", "githubusercontent.com")),
    )

    /** 从多张名片图片中识别二维码网址（自动去重、清洗、归类） */
    fun extract(vararg bitmaps: Bitmap?): List<QrLink> {
        val out = LinkedHashMap<String, QrLink>()
        for (bmp in bitmaps) {
            if (bmp == null) continue
            for (raw in decodeAll(bmp)) {
                val cleaned = cleanUrl(raw) ?: continue
                val link = QrLink(classify(cleaned), cleaned)
                val key = link.category + "|" + link.url
                if (!out.containsKey(key)) out[key] = link
            }
        }
        return out.values.toList()
    }

    /** 在校正后的名片图上检测二维码网址及位置（rect 为传入 bitmap 像素坐标，已去重/清洗/归类） */
    fun detectLinks(bitmap: Bitmap): List<QrHit> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList()
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        )
        val found = ArrayList<Pair<Result, RectF>>()
        decodeWithBounds(w, h, pixels, hints, found, tiles = true)
        if (found.size < 2) {
            // 反色兜底：浅色二维码 / 深色底二维码；部分命中时也补扫剩余的二维码
            val inverted = IntArray(pixels.size) { pixels[it] xor 0x00FFFFFF }
            decodeWithBounds(w, h, inverted, hints, found, tiles = false)
        }
        val out = LinkedHashMap<String, QrHit>()
        for ((result, rect) in found) {
            val cleaned = cleanUrl(result.text) ?: continue
            val link = QrLink(classify(cleaned), cleaned)
            val key = link.category + "|" + link.url
            if (!out.containsKey(key)) out[key] = QrHit(rect, link)
        }
        return out.values.toList()
    }

    private fun decodeWithBounds(
        w: Int,
        h: Int,
        pixels: IntArray,
        hints: Map<DecodeHintType, Any>,
        out: MutableList<Pair<Result, RectF>>,
        tiles: Boolean,
    ) {
        val multi = QRCodeMultiReader()
        val single = QRCodeReader()
        val factories = listOf<() -> BinaryBitmap>(
            { BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, pixels))) },
            { BinaryBitmap(GlobalHistogramBinarizer(RGBLuminanceSource(w, h, pixels))) },
        )
        // 两种二值化都完整尝试，不能在部分命中时提前返回：
        // 一种阈值只解出其中一个码时，另一种阈值仍可能补上另一个
        for (factory in factories) {
            var multiHit = false
            try {
                multi.decodeMultiple(factory(), hints)?.forEach { result ->
                    val rect = boundsOf(result, w, h)
                    if (rect != null) {
                        multiHit = true
                        addUnique(out, result, rect)
                    }
                }
            } catch (_: Exception) {
            }
            if (!multiHit) {
                try {
                    val result = single.decode(factory(), hints)
                    val rect = boundsOf(result, w, h)
                    if (rect != null) addUnique(out, result, rect)
                } catch (_: Exception) {
                }
            }
        }
        // 并排/上下多个二维码时多码检测器容易只锁定其中一个，分区单码补扫
        if (tiles && out.size < 2) {
            decodeByTiles(w, h, pixels, hints, out)
        }
    }

    private fun addUnique(out: MutableList<Pair<Result, RectF>>, result: Result, rect: RectF) {
        if (result.text.isEmpty()) return
        if (out.any { it.first.text == result.text }) return
        out.add(result to rect)
    }

    /** 将图片切成左右/上下重叠分区，逐区用单码解码器补扫，结果回填为整图坐标 */
    private fun decodeByTiles(
        w: Int,
        h: Int,
        pixels: IntArray,
        hints: Map<DecodeHintType, Any>,
        out: MutableList<Pair<Result, RectF>>,
    ) {
        if (w < 64 || h < 64) return
        val reader = QRCodeReader()
        val regions = listOf(
            RectF(0f, 0f, w * 0.62f, h.toFloat()),
            RectF(w * 0.38f, 0f, w.toFloat(), h.toFloat()),
            RectF(0f, 0f, w.toFloat(), h * 0.62f),
            RectF(0f, h * 0.38f, w.toFloat(), h.toFloat()),
        )
        for (region in regions) {
            val x = region.left.toInt().coerceIn(0, w - 1)
            val y = region.top.toInt().coerceIn(0, h - 1)
            val cw = region.right.toInt().coerceIn(x + 1, w) - x
            val ch = region.bottom.toInt().coerceIn(y + 1, h) - y
            if (cw < 32 || ch < 32) continue
            val crop = IntArray(cw * ch)
            for (row in 0 until ch) {
                System.arraycopy(pixels, (y + row) * w + x, crop, row * cw, cw)
            }
            val factories = listOf<() -> BinaryBitmap>(
                { BinaryBitmap(HybridBinarizer(RGBLuminanceSource(cw, ch, crop))) },
                { BinaryBitmap(GlobalHistogramBinarizer(RGBLuminanceSource(cw, ch, crop))) },
            )
            for (factory in factories) {
                try {
                    val result = reader.decode(factory(), hints)
                    val rect = boundsOf(result, cw, ch) ?: continue
                    rect.offset(x.toFloat(), y.toFloat())
                    addUnique(out, result, rect)
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * 在指定归一化坐标附近手动补识别二维码：
     * 依次尝试不同取景范围、放大倍数与反色，成功时把二维码框换算回整图坐标。
     */
    fun detectLinkNear(bitmap: Bitmap, normX: Float, normY: Float): QrHit? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val cx = normX.coerceIn(0f, 1f) * w
        val cy = normY.coerceIn(0f, 1f) * h
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val hints = decodeHints()
        val minSide = minOf(w, h).toFloat()
        val halves = floatArrayOf(0.10f, 0.17f, 0.26f, 0.36f)
        for (frac in halves) {
            val half = maxOf(56f, minSide * frac)
            val left = (cx - half).coerceIn(0f, w - 1f).toInt()
            val top = (cy - half).coerceIn(0f, h - 1f).toInt()
            val right = (cx + half).coerceAtLeast(left + 24f).coerceAtMost(w.toFloat()).toInt()
            val bottom = (cy + half).coerceAtLeast(top + 24f).coerceAtMost(h.toFloat()).toInt()
            decodeRectHit(pixels, w, left, top, right, bottom, hints, cx, cy, half)?.let { return it }
        }
        return null
    }

    /** 按用户手动框选的归一化矩形区域重试识别二维码 */
    fun detectLinkInRect(
        bitmap: Bitmap,
        normLeft: Float,
        normTop: Float,
        normRight: Float,
        normBottom: Float,
    ): QrHit? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val x0 = minOf(normLeft, normRight).coerceIn(0f, 1f) * w
        val x1 = maxOf(normLeft, normRight).coerceIn(0f, 1f) * w
        val y0 = minOf(normTop, normBottom).coerceIn(0f, 1f) * h
        val y1 = maxOf(normTop, normBottom).coerceIn(0f, 1f) * h
        val padX = maxOf(12f, (x1 - x0) * 0.12f)
        val padY = maxOf(12f, (y1 - y0) * 0.12f)
        val left = (x0 - padX).coerceIn(0f, w - 1f).toInt()
        val top = (y0 - padY).coerceIn(0f, h - 1f).toInt()
        val right = (x1 + padX).coerceAtLeast(left + 16f).coerceAtMost(w.toFloat()).toInt()
        val bottom = (y1 + padY).coerceAtLeast(top + 16f).coerceAtMost(h.toFloat()).toInt()
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val cx = (x0 + x1) / 2f
        val cy = (y0 + y1) / 2f
        val fallbackHalf = maxOf(x1 - x0, y1 - y0) / 2f
        return decodeRectHit(pixels, w, left, top, right, bottom, decodeHints(), cx, cy, fallbackHalf)
    }

    private fun decodeHints(): Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
    )

    private fun decodeRectHit(
        pixels: IntArray,
        w: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        hints: Map<DecodeHintType, Any>,
        fallbackX: Float,
        fallbackY: Float,
        fallbackHalf: Float,
    ): QrHit? {
        val cw = right - left
        val ch = bottom - top
        if (cw < 24 || ch < 24) return null
        val crop = IntArray(cw * ch)
        for (row in 0 until ch) {
            System.arraycopy(pixels, (top + row) * w + left, crop, row * cw, cw)
        }
        val reader = QRCodeReader()
        for (scale in intArrayOf(1, 2, 3)) {
            val sw = cw * scale
            val sh = ch * scale
            if (sw > 1400 || sh > 1400) continue
            val base = if (scale == 1) crop else upscalePixels(crop, cw, ch, scale)
            for (invert in booleanArrayOf(false, true)) {
                val data = if (invert) IntArray(base.size) { base[it] xor 0x00FFFFFF } else base
                for (binarizer in listOf(
                    HybridBinarizer(RGBLuminanceSource(sw, sh, data)),
                    GlobalHistogramBinarizer(RGBLuminanceSource(sw, sh, data)),
                )) {
                    val result = try {
                        reader.decode(BinaryBitmap(binarizer), hints)
                    } catch (_: Exception) {
                        null
                    }
                    if (result == null || result.text.isEmpty()) continue
                    val cleaned = cleanUrl(result.text) ?: continue
                    val rawRect = boundsOf(result, sw, sh)
                    val rect = if (rawRect != null) {
                        RectF(
                            left + rawRect.left / scale,
                            top + rawRect.top / scale,
                            left + rawRect.right / scale,
                            top + rawRect.bottom / scale,
                        )
                    } else {
                        val rx = maxOf(16f, fallbackHalf * 0.6f)
                        RectF(fallbackX - rx, fallbackY - rx, fallbackX + rx, fallbackY + rx)
                    }
                    val safe = RectF(
                        rect.left.coerceIn(left.toFloat(), right.toFloat()),
                        rect.top.coerceIn(top.toFloat(), bottom.toFloat()),
                        rect.right.coerceIn(left.toFloat(), right.toFloat()),
                        rect.bottom.coerceIn(top.toFloat(), bottom.toFloat()),
                    )
                    if (safe.width() < 4f || safe.height() < 4f) {
                        safe.set(
                            (fallbackX - 16f).coerceIn(left.toFloat(), right.toFloat()),
                            (fallbackY - 16f).coerceIn(top.toFloat(), bottom.toFloat()),
                            (fallbackX + 16f).coerceIn(left.toFloat(), right.toFloat()),
                            (fallbackY + 16f).coerceIn(top.toFloat(), bottom.toFloat()),
                        )
                    }
                    return QrHit(safe, QrLink(classify(cleaned), cleaned))
                }
            }
        }
        return null
    }

    private fun upscalePixels(src: IntArray, w: Int, h: Int, scale: Int): IntArray {
        val ow = w * scale
        val out = IntArray(ow * h * scale)
        for (y in 0 until h * scale) {
            val sy = y / scale
            for (x in 0 until ow) {
                out[y * ow + x] = src[sy * w + x / scale]
            }
        }
        return out
    }

    /** 由 ZXing 返回的定位点（3 个定位图案中心）推算二维码外接框 */
    private fun boundsOf(result: Result, w: Int, h: Int): RectF? {
        val pts: Array<ResultPoint> = result.resultPoints ?: return null
        if (pts.size < 3) return null
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        for (p in pts.take(4)) {
            xs.add(p.x)
            ys.add(p.y)
        }
        if (pts.size == 3) {
            val a = pts[0]
            val b = pts[1]
            val c = pts[2]
            val dab = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())
            val dac = hypot((a.x - c.x).toDouble(), (a.y - c.y).toDouble())
            val dbc = hypot((b.x - c.x).toDouble(), (b.y - c.y).toDouble())
            val missing = when {
                dab >= dac && dab >= dbc -> a.x + b.x - c.x to a.y + b.y - c.y
                dac >= dab && dac >= dbc -> a.x + c.x - b.x to a.y + c.y - b.y
                else -> b.x + c.x - a.x to b.y + c.y - a.y
            }
            xs.add(missing.first)
            ys.add(missing.second)
        }
        val minX = xs.min()
        val maxX = xs.max()
        val minY = ys.min()
        val maxY = ys.max()
        val bw = maxX - minX
        val bh = maxY - minY
        if (bw < 2f || bh < 2f) return null
        // 定位图案中心到二维码外沿仍有一圈模块宽度，向外扩一点让框贴合
        val padX = bw * 0.08f + 2f
        val padY = bh * 0.08f + 2f
        val left = (minX - padX).coerceIn(0f, w.toFloat())
        val top = (minY - padY).coerceIn(0f, h.toFloat())
        val right = (maxX + padX).coerceIn(left + 1f, w.toFloat())
        val bottom = (maxY + padY).coerceIn(top + 1f, h.toFloat())
        return RectF(left, top, right, bottom)
    }

    // -----------------------------------------------------------------------
    // 二维码解码
    // -----------------------------------------------------------------------

    /**
     * 取景实时解码：只做当前方向识别（ZXing 的 QR 定位本身对旋转不敏感），
     * 命中后立即返回，避免多方向多二值化反复扫描造成取景卡顿。
     */
    fun decodeLive(bitmap: Bitmap): List<String> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList()
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        )
        decodeLivePass(w, h, pixels, hints)?.let { return it }
        // 反色兜底：浅色二维码 / 深色底二维码
        val inverted = IntArray(pixels.size) { pixels[it] xor 0x00FFFFFF }
        return decodeLivePass(w, h, inverted, hints) ?: emptyList()
    }

    private fun decodeLivePass(w: Int, h: Int, pixels: IntArray, hints: Map<DecodeHintType, Any>): List<String>? {
        val multi = QRCodeMultiReader()
        val single = QRCodeReader()
        for (binarizer in listOf(HybridBinarizer(RGBLuminanceSource(w, h, pixels)), GlobalHistogramBinarizer(RGBLuminanceSource(w, h, pixels)))) {
            val binary = BinaryBitmap(binarizer)
            val found = LinkedHashSet<String>()
            try {
                multi.decodeMultiple(binary, hints)?.forEach { if (it.text.isNotEmpty()) found.add(it.text) }
            } catch (_: Exception) {
            }
            if (found.isEmpty()) {
                try {
                    val res = single.decode(BinaryBitmap(binarizer), hints)
                    if (res.text.isNotEmpty()) found.add(res.text)
                } catch (_: Exception) {
                }
            }
            if (found.isNotEmpty()) return found.toList()
        }
        return null
    }

    private fun decodeAll(bitmap: Bitmap): List<String> {
        val found = ArrayList<String>()
        val reader = QRCodeReader()
        val hints = mapOf(
            DecodeHintType.TRY_HARDER to true,
            DecodeHintType.CHARACTER_SET to "UTF-8",
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        )
        for (deg in intArrayOf(0, 90, 180, 270)) {
            val rotated = if (deg == 0) bitmap else rotate(bitmap, deg)
            tryDecode(rotated, reader, hints)?.let { if (it !in found) found.add(it) }
            if (rotated !== bitmap) rotated.recycle()
        }
        return found
    }

    private fun tryDecode(bitmap: Bitmap, reader: QRCodeReader, hints: Map<DecodeHintType, Any>): String? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val source = RGBLuminanceSource(w, h, pixels)
        for (binarizer in listOf(HybridBinarizer(source), GlobalHistogramBinarizer(source))) {
            try {
                return reader.decode(BinaryBitmap(binarizer), hints).text
            } catch (_: Exception) {
            }
        }
        // 反色兜底：浅色二维码 / 深色底二维码
        val inverted = IntArray(pixels.size) { pixels[it] xor 0x00FFFFFF }
        val invSource = RGBLuminanceSource(w, h, inverted)
        for (binarizer in listOf(HybridBinarizer(invSource), GlobalHistogramBinarizer(invSource))) {
            try {
                return reader.decode(BinaryBitmap(binarizer), hints).text
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun rotate(source: Bitmap, degrees: Int): Bitmap {
        val matrix = Matrix()
        matrix.postRotate(degrees.toFloat())
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    // -----------------------------------------------------------------------
    // 网址清洗
    // -----------------------------------------------------------------------

    /** 去除跟踪参数；非网址内容返回 null */
    fun cleanUrl(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = try {
            Uri.parse(text)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val isWeb = scheme == HTTP || scheme == HTTPS
        if (!isWeb && scheme !in APP_SCHEMES) return null
        // 网页链接必须有 host，避免误识别普通文本
        if (isWeb && uri.host.isNullOrEmpty()) return null

        val builder = uri.buildUpon()
        builder.clearQuery()
        val encodedQuery = uri.encodedQuery
        if (!encodedQuery.isNullOrEmpty()) {
            for (pair in encodedQuery.split('&')) {
                if (pair.isEmpty()) continue
                val idx = pair.indexOf('=')
                val rawKey = if (idx >= 0) pair.substring(0, idx) else pair
                val rawVal = if (idx >= 0) pair.substring(idx + 1) else null
                val key = Uri.decode(rawKey)
                if (isTrackingParam(key)) continue
                builder.appendQueryParameter(key, if (rawVal != null) Uri.decode(rawVal) else "")
            }
        }
        return try {
            builder.build().toString()
        } catch (_: Exception) {
            text
        }
    }

    private fun isTrackingParam(name: String): Boolean {
        val k = name.lowercase(Locale.ROOT)
        if (k in TRACKING_EXACT) return true
        return TRACKING_PREFIXES.any { k.startsWith(it) }
    }

    /**
     * 用于重复比对的规范化键：域名小写、去掉默认端口与末尾斜杠、查询参数排序。
     * 调用前应已通过 [cleanUrl] 去除跟踪参数。
     */
    fun canonicalKey(url: String): String {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return url.trim()
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return url.trim()
        if (scheme != HTTP && scheme != HTTPS) return url.trim()
        val host = uri.host?.lowercase(Locale.ROOT) ?: return url.trim()
        val port = uri.port
        val defaultPort = (scheme == HTTP && port == 80) || (scheme == HTTPS && port == 443)
        val authority = if (port != -1 && !defaultPort) "$host:$port" else host
        val path = uri.encodedPath.orEmpty().let { if (it.length > 1) it.trimEnd('/') else it }
        val builder = Uri.Builder().scheme(scheme).encodedAuthority(authority).encodedPath(path)
        val query = uri.encodedQuery
        if (!query.isNullOrEmpty()) {
            val params = ArrayList<Pair<String, String>>()
            for (pair in query.split('&')) {
                if (pair.isEmpty()) continue
                val idx = pair.indexOf('=')
                val k = Uri.decode(if (idx >= 0) pair.substring(0, idx) else pair)
                val v = if (idx >= 0) Uri.decode(pair.substring(idx + 1)) else ""
                params.add(k to v)
            }
            params.sortWith(compareBy({ it.first.lowercase(Locale.ROOT) }, { it.second }))
            for ((k, v) in params) builder.appendQueryParameter(k, v)
        }
        uri.encodedFragment?.takeIf { it.isNotEmpty() }?.let { builder.encodedFragment(it) }
        return try {
            builder.build().toString()
        } catch (_: Exception) {
            url.trim()
        }
    }

    // -----------------------------------------------------------------------
    // 网址归类
    // -----------------------------------------------------------------------

    /** 将网页链接转换为对应 App 的深链（QQ、哔哩哔哩），无法确定时返回 null */
    fun appUri(url: String): Uri? {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        return when (classify(url)) {
            "QQ" -> qqGroupJoinUri(uri) ?: qqAppUri(uri, scheme)
            "哔哩哔哩" -> bilibiliAppUri(uri, scheme)
            else -> null
        }
    }

    /** 是否为 qm.qq.com/q/xxx 短链（需要联网解析跳转后才能拿到二维码 key） */
    fun isQqShortLink(url: String): Boolean {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "qm.qq.com" && uri.path.orEmpty().startsWith("/q/")
    }

    /** 是否为 bot.q.qq.com/s/xxx 短链（302 到 qun.qq.com 后由 QQ 打开） */
    fun isQqBotShortLink(url: String): Boolean {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return false
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "bot.q.qq.com" && uri.path.orEmpty().startsWith("/s/")
    }

    /** 在后台线程跟踪短链跳转，返回最终地址 */
    fun resolveFinalUrl(url: String): String? = resolveRedirect(url)?.toString()

    /** 把 qun.qq.com/qunpro/robot/qunshare 机器人分享页转成 QQ 原生名片页深链 */
    fun qqBotCardScheme(finalUrl: String): String? {
        val uri = try {
            Uri.parse(finalUrl)
        } catch (_: Exception) {
            return null
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host != "qun.qq.com" || !uri.path.orEmpty().startsWith("/qunpro/robot/qunshare")) return null
        val uin = uri.getQueryParameter("robot_uin")?.takeIf { it.isNotEmpty() } ?: return null
        val sb = StringBuilder("mqqapi://trooprobot/show_card?uin=").append(uin)
        uri.getQueryParameter("robot_appid")?.takeIf { it.isNotEmpty() }?.let {
            sb.append("&robot_appid=").append(it)
        }
        uri.getQueryParameter("biz_type")?.takeIf { it.isNotEmpty() }?.let {
            sb.append("&biz_type=").append(it)
        }
        sb.append("&external_share=1")
        return sb.toString()
    }

    /**
     * 在后台线程调用：跟踪 qm.qq.com 短链跳转，提取最终链接里的 k，
     * 构造可唤起 QQ 加群/名片页的 mqqopensdkapi 深链。
     */
    fun resolveQqJoinScheme(url: String): Uri? {
        val finalUri = resolveRedirect(url) ?: return null
        return qqGroupJoinUri(finalUri)
    }

    /** qm.qq.com/cgi-bin/qm/qr?k=KEY → 手Q 加群/名片组件深链 */
    private fun qqGroupJoinUri(uri: Uri): Uri? {
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host != "qm.qq.com") return null
        if (!uri.path.orEmpty().startsWith("/cgi-bin/qm/qr")) return null
        val key = uri.getQueryParameter("k")?.takeIf { it.isNotEmpty() } ?: return null
        return Uri.parse(
            "mqqopensdkapi://bizAgent/qm/qr?url=http%3A%2F%2Fqm.qq.com%2Fcgi-bin%2Fqm%2Fqr%3Ffrom%3Dapp%26p%3Dandroid%26k%3D" +
                Uri.encode(key),
        )
    }

    private fun resolveRedirect(url: String): Uri? {
        var current = url
        for (step in 0 until 5) {
            var conn: java.net.HttpURLConnection? = null
            try {
                val obj = java.net.URL(current).openConnection()
                if (obj !is java.net.HttpURLConnection) return null
                conn = obj
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 4000
                conn.readTimeout = 4000
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13)")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return null
                    current = java.net.URL(java.net.URL(current), location).toString()
                    continue
                }
                return if (code in 200..299) Uri.parse(current) else null
            } catch (_: Exception) {
                return null
            } finally {
                conn?.disconnect()
            }
        }
        return null
    }

    private fun qqAppUri(uri: Uri, scheme: String): Uri? {
        if (scheme == "mqqapi" || scheme == "mqq" || scheme == "qimapi") return uri
        val uin = uri.getQueryParameter("uin")?.takeIf { it.isNotEmpty() }
            ?: uri.getQueryParameter("rawuin")?.takeIf { it.isNotEmpty() }
            ?: return null
        val cardType = if (uri.getQueryParameter("card_type") == "group") "group" else "person"
        return Uri.parse("mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$uin&card_type=$cardType&source=qrcode")
    }

    private fun bilibiliAppUri(uri: Uri, scheme: String): Uri? {
        if (scheme == "bilibili") return uri
        if (scheme != HTTP && scheme != HTTPS) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val segments = uri.pathSegments
        if (host == "space.bilibili.com") {
            val mid = segments.firstOrNull()?.takeIf { it.all(Char::isDigit) } ?: return null
            return Uri.parse("bilibili://space/$mid")
        }
        val videoIdx = segments.indexOf("video")
        if (videoIdx >= 0) {
            val id = segments.getOrNull(videoIdx + 1)?.substringBefore('.').orEmpty()
            if (id.matches(Regex("(BV[0-9A-Za-z]+|av\\d+)", RegexOption.IGNORE_CASE))) {
                return Uri.parse("bilibili://video/$id")
            }
        }
        return null
    }

    fun classify(url: String): String {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            return "网页"
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: ""
        val host = uri.host?.lowercase(Locale.ROOT) ?: ""
        for (rule in RULES) {
            if (scheme in rule.schemes) return rule.category
            for (domain in rule.domains) {
                if (host == domain || host.endsWith(".$domain")) return rule.category
            }
        }
        return if (scheme == HTTP || scheme == HTTPS) "网页" else "链接"
    }
}
