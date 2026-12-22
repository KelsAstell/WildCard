package wolf.astell.namecard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** 将联系人时间线渲染为可分享的长图 */
object TimelineShareRenderer {
    private const val W = 1080
    private const val MARGIN = 56
    private const val GUTTER = 72
    private const val CARD_RADIUS = 32f
    private const val HEADER_PAD = 36
    private const val NODE_PAD = 28
    private const val NODE_GAP = 26

    private data class NodeRender(
        val node: TimelineNode,
        val date: StaticLayout,
        val title: StaticLayout,
        val subtitle: StaticLayout?,
        val imagePath: String?,
        val imageHeight: Int,
        val height: Int,
    )

    fun render(context: Context, contact: ContactRecord, cards: List<CardRecord>): Bitmap {
        val contactCards = ContactAggregator.cardsOf(contact.id, cards)
        val links = ContactAggregator.dedupeLinks(contactCards)
        val nodes = ContactAggregator.buildTimeline(contact, cards)
        val friendDate = ContactAggregator.friendDate(contact)

        val headerW = W - MARGIN * 2
        val headerInnerW = headerW - HEADER_PAD * 2
        val label = textLayout("WILDCARD · 联系人时间线", 28f, Ui.ACCENT, true, headerInnerW)
        val name = textLayout(contact.name.ifBlank { "未命名联系人" }, 64f, Ui.TEXT, true, headerInnerW)
        val metaText = buildString {
            append("状态：${contact.status}")
            append(" · ${contactCards.size} 个名片版本")
            append(" · ${links.size} 条联系方式")
        }
        val meta = textLayout(metaText, 30f, Ui.TEXT_SECONDARY, false, headerInnerW)
        val friend = friendDate?.let {
            textLayout("扩列成为好友：${ContactAggregator.formatDateCN(it)}", 30f, Ui.TEXT_SECONDARY, false, headerInnerW)
        }
        val linksTitle = if (links.isNotEmpty()) {
            textLayout("联系方式 · 去重后 ${links.size} 条", 26f, Ui.ACCENT, true, headerInnerW)
        } else null
        val linkLayouts = links.map { textLayout("${it.category}  ${it.url}", 26f, Ui.TEXT, false, headerInnerW) }

        var headerInnerHeight = HEADER_PAD
        headerInnerHeight += label.height + 10
        headerInnerHeight += name.height + 12
        headerInnerHeight += meta.height
        if (friend != null) headerInnerHeight += 6 + friend.height
        if (linksTitle != null) {
            headerInnerHeight += 18 + linksTitle.height
            for (l in linkLayouts) headerInnerHeight += 6 + l.height
        }
        headerInnerHeight += HEADER_PAD
        val headerHeight = headerInnerHeight

        val timelineTitle = textLayout("时间线", 30f, Ui.ACCENT, true, W - MARGIN * 2)
        val timelineTitleTop = MARGIN + headerHeight + 30
        val timelineTop = timelineTitleTop + timelineTitle.height + 22

        val nodeW = W - MARGIN * 2 - GUTTER
        val nodeInnerW = nodeW - NODE_PAD * 2
        val nodeRenders = nodes.map { node ->
            val date = textLayout(
                ContactAggregator.formatDateCN(node.date),
                30f,
                nodeColor(node.type),
                true,
                nodeInnerW,
            )
            val title = textLayout(node.title, 40f, Ui.TEXT, true, nodeInnerW)
            val subtitle = if (node.subtitle.isNotBlank()) {
                textLayout(node.subtitle, 28f, Ui.TEXT_SECONDARY, false, nodeInnerW)
            } else null
            val imagePath = when (node.type) {
                TimelineNodeType.CARD -> node.card?.frontPath
                TimelineNodeType.PHOTO -> node.milestone?.imagePath
                else -> null
            }?.takeIf { it.isNotBlank() && File(it).exists() }
            val imageHeight = if (imagePath != null) {
                if (node.type == TimelineNodeType.PHOTO) 420 else 300
            } else 0
            var h = NODE_PAD
            h += date.height + 8
            h += title.height
            if (subtitle != null) h += 8 + subtitle.height
            if (imageHeight > 0) h += 18 + imageHeight
            h += NODE_PAD
            NodeRender(node, date, title, subtitle, imagePath, imageHeight, h)
        }

        var y = timelineTop
        val nodeTops = ArrayList<Int>()
        for (n in nodeRenders) {
            nodeTops.add(y)
            y += n.height + NODE_GAP
        }
        val timelineBottom = if (nodeRenders.isEmpty()) timelineTop else y - NODE_GAP
        val footerTop = timelineBottom + 36
        val footerText = textLayout("由 WildCard · 斯宝名片生成", 26f, Ui.TEXT_MUTED, false, W - MARGIN * 2, Layout.Alignment.ALIGN_CENTER)
        val totalH = footerTop + footerText.height + MARGIN

        val bitmap = Bitmap.createBitmap(W, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bg = DoodleBackgroundDrawable(context)
        bg.setBounds(0, 0, W, totalH)
        bg.draw(canvas)

        val fillSurface = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Ui.SURFACE }
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Ui.BORDER }
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = Ui.BORDER; strokeCap = Paint.Cap.ROUND }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val dotHolePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Ui.SURFACE }
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }

        // 头部信息卡
        val headerRect = RectF(MARGIN.toFloat(), MARGIN.toFloat(), (W - MARGIN).toFloat(), (MARGIN + headerHeight).toFloat())
        canvas.drawRoundRect(headerRect, CARD_RADIUS, CARD_RADIUS, fillSurface)
        canvas.drawRoundRect(headerRect, CARD_RADIUS, CARD_RADIUS, border)
        var cy = MARGIN + HEADER_PAD
        val textX = MARGIN + HEADER_PAD
        drawLayout(canvas, label, textX, cy)
        cy += label.height + 10
        drawLayout(canvas, name, textX, cy)
        cy += name.height + 12
        drawLayout(canvas, meta, textX, cy)
        cy += meta.height
        if (friend != null) {
            cy += 6
            drawLayout(canvas, friend, textX, cy)
            cy += friend.height
        }
        if (linksTitle != null) {
            cy += 18
            drawLayout(canvas, linksTitle, textX, cy)
            cy += linksTitle.height
            for (l in linkLayouts) {
                cy += 6
                drawLayout(canvas, l, textX, cy)
                cy += l.height
            }
        }

        // 时间线标题与竖线
        drawLayout(canvas, timelineTitle, MARGIN, timelineTitleTop)
        val railX = MARGIN + 20f
        if (nodeRenders.isNotEmpty()) {
            canvas.drawLine(railX, timelineTop.toFloat(), railX, timelineBottom.toFloat(), railPaint)
        }

        for ((index, n) in nodeRenders.withIndex()) {
            val top = nodeTops[index]
            val dotY = top + NODE_PAD + 17f
            dotPaint.color = nodeColor(n.node.type)
            canvas.drawCircle(railX, dotY, 14f, dotPaint)
            canvas.drawCircle(railX, dotY, 6f, dotHolePaint)

            val left = MARGIN + GUTTER
            val right = W - MARGIN
            val rect = RectF(left.toFloat(), top.toFloat(), right.toFloat(), (top + n.height).toFloat())
            canvas.drawRoundRect(rect, CARD_RADIUS, CARD_RADIUS, fillSurface)
            canvas.drawRoundRect(rect, CARD_RADIUS, CARD_RADIUS, border)

            val contentX = left + NODE_PAD
            cy = top + NODE_PAD
            drawLayout(canvas, n.date, contentX, cy)
            cy += n.date.height + 8
            drawLayout(canvas, n.title, contentX, cy)
            cy += n.title.height
            if (n.subtitle != null) {
                cy += 8
                drawLayout(canvas, n.subtitle, contentX, cy)
                cy += n.subtitle.height
            }
            if (n.imagePath != null && n.imageHeight > 0) {
                cy += 18
                val dst = RectF(contentX.toFloat(), cy.toFloat(), (right - NODE_PAD).toFloat(), (cy + n.imageHeight).toFloat())
                val bmp = decodeSampled(n.imagePath)
                if (bmp != null) {
                    drawCenterCropRounded(canvas, bmp, dst, 20f, bitmapPaint)
                    bmp.recycle()
                }
            }
        }

        drawLayout(canvas, footerText, MARGIN, footerTop)
        return bitmap
    }

    private fun nodeColor(type: TimelineNodeType): Int = when (type) {
        TimelineNodeType.FRIEND, TimelineNodeType.CARD -> Ui.ACCENT
        TimelineNodeType.ANNIVERSARY -> 0xFFF59E0B.toInt()
        TimelineNodeType.PHOTO -> 0xFF10B981.toInt()
    }

    private fun textLayout(
        text: String,
        textSize: Float,
        color: Int,
        bold: Boolean,
        width: Int,
        alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    ): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.textSize = textSize
            this.color = color
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, max(1, width))
            .setAlignment(alignment)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.05f)
            .build()
    }

    private fun drawLayout(canvas: Canvas, layout: StaticLayout, x: Int, y: Int) {
        canvas.save()
        canvas.translate(x.toFloat(), y.toFloat())
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawCenterCropRounded(canvas: Canvas, bmp: Bitmap, dst: RectF, radius: Float, paint: Paint) {
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        if (bw <= 0f || bh <= 0f) return
        val dstRatio = dst.width() / dst.height()
        val src = if (bw / bh > dstRatio) {
            val w = bh * dstRatio
            Rect(((bw - w) / 2f).toInt(), 0, ((bw + w) / 2f).toInt(), bh.toInt())
        } else {
            val h = bw / dstRatio
            Rect(0, ((bh - h) / 2f).toInt(), bw.toInt(), ((bh + h) / 2f).toInt())
        }
        val clip = Path().apply { addRoundRect(dst, radius, radius, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawBitmap(bmp, src, dst, paint)
        canvas.restore()
    }

    private fun decodeSampled(path: String, targetPx: Int = 1000): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val maxDim = max(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > targetPx) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        }
    }

    fun shareFileName(contactName: String, timestamp: Long = System.currentTimeMillis()): String {
        val safe = contactName.ifBlank { "联系人" }
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .take(24)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date(timestamp))
        return "WildCard时间线-$safe-$stamp.png"
    }
}
