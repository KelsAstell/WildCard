package wolf.astell.namecard

import android.app.DatePickerDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Calendar
import kotlin.math.max
import kotlin.math.min

/** 联系人详情与时间线浮层：汇总联系方式（去重）、名片版本、扩列日期、自定义纪念日/图片 */
class ContactDetailOverlay(
    private val hostContext: Context,
    initialContact: ContactRecord,
    initialCards: List<CardRecord>,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onContactClose()
        fun onContactOpenLink(url: String)
        fun onContactOpenCard(card: CardRecord)
        fun onContactAddAnniversary(contactId: String, title: String, date: Long, story: String)
        fun onContactAddPhoto(contactId: String, title: String, date: Long, story: String)
        fun onContactEditMilestone(contactId: String, milestoneId: String, title: String, date: Long, story: String)
        fun onContactEditNodeDate(contactId: String, node: TimelineNode, date: Long)
        fun onContactDeleteMilestone(contactId: String, milestoneId: String)
        fun onContactShare(contactId: String)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var contact: ContactRecord = initialContact
    private var cards: List<CardRecord> = initialCards
    private val panel = LinearLayout(hostContext)
    private var scrollView: ScrollView? = null
    private var dialog: View? = null

    init {
        Ui.enableBackdropBlur(this)
        setBackgroundColor(Ui.SCRIM)
        setOnClickListener { callbacks.onContactClose() }
        panel.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(18f), dp(20f), dp(16f))
            background = DoodleBackgroundDrawable(
                hostContext,
                baseColor = Ui.SURFACE,
                cornerRadiusPx = dp(20f).toFloat(),
                borderWidthPx = dp(1f).toFloat(),
                borderColor = Ui.BORDER,
            )
            clipToOutline = true
            isClickable = true
            setOnClickListener { }
        }
        val screenW = resources.displayMetrics.widthPixels
        val panelW = min(screenW - dp(32f), dp(680f))
        val scroll = ScrollView(hostContext).apply {
            isVerticalScrollBarEnabled = false
            addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        scrollView = scroll
        addView(scroll, LayoutParams(panelW, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        rebuild()
    }

    fun setData(updatedContact: ContactRecord, updatedCards: List<CardRecord>) {
        contact = updatedContact
        cards = updatedCards
        rebuild()
    }

    /** 返回键先关闭内部弹窗；未打开弹窗返回 false */
    fun dismissDialog(): Boolean {
        if (dialog != null) {
            removeDialog()
            return true
        }
        return false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0) return
        scrollView?.let { scroll ->
            val lp = scroll.layoutParams as? LayoutParams ?: return@let
            val target = min(w - dp(32f), dp(680f))
            if (lp.width != target) {
                lp.width = target
                scroll.layoutParams = lp
            }
        }
    }

    private fun removeDialog(immediate: Boolean = false) {
        val d = dialog ?: return
        dialog = null
        hideKeyboard()
        if (immediate) {
            removeView(d)
        } else {
            Ui.animateOverlayOut(d) { removeView(d) }
        }
    }

    private fun hideKeyboard() {
        try {
            val imm = hostContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val focus = findFocus() ?: return
            imm.hideSoftInputFromWindow(focus.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    private fun rebuild() {
        removeDialog(immediate = true)
        panel.removeAllViews()
        val contactCards = ContactAggregator.cardsOf(contact.id, cards)
        val links = ContactAggregator.dedupeLinks(contactCards)
        val nodes = ContactAggregator.buildTimeline(contact, cards)
        val friendDate = ContactAggregator.friendDate(contact)

        // 头部
        val head = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headCol = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        headCol.addView(
            Ui.tv(hostContext, contact.name.ifBlank { "未命名联系人" }, 21f, Ui.TEXT, bold = true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
        )
        val meta = buildString {
            append("${contactCards.size} 张名片")
            append(" · ${links.size} 条联系方式")
            append("\n创建时间：${ContactAggregator.formatDateShort(contact.createdAt)}")
        }
        headCol.addView(
            Ui.tv(hostContext, meta, 11.5f, Ui.TEXT_MUTED).apply { setLineSpacing(dp(3f).toFloat(), 1f) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            },
        )
        head.addView(headCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val closeBtn = Ui.iconButton(hostContext, "✕").apply { setOnClickListener { callbacks.onContactClose() } }
        head.addView(closeBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        panel.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 状态与扩列日期
        val statusRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, 0)
        }
        val (statusFg, statusBg) = Ui.statusColors(contact.status)
        statusRow.addView(Ui.pill(hostContext, contact.status, statusFg, statusBg, 10.5f))
        statusRow.addView(
            Ui.tv(
                hostContext,
                if (friendDate != null) "扩列成为好友：${ContactAggregator.formatDateCN(friendDate)}" else "还没有记录扩列成为好友的日期",
                11.5f,
                Ui.TEXT_SECONDARY,
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            },
        )
        panel.addView(statusRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 合并去重后的联系方式
        val linksWrap = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(14f), 0, 0)
        }
        linksWrap.addView(Ui.tv(hostContext, "联系方式 · 已去重 ${links.size} 条", 10.5f, Ui.ACCENT, bold = true))
        if (links.isEmpty()) {
            linksWrap.addView(
                Ui.tv(hostContext, "暂无联系信息", 12f, Ui.TEXT_MUTED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        }
        for (link in links) {
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                background = Ui.ripple(Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.BORDER))
                isClickable = true
                setOnClickListener { callbacks.onContactOpenLink(link.url) }
            }
            row.addView(Ui.categoryPill(hostContext, link.category, Ui.ACCENT, Ui.ACCENT_SOFT, 10.5f))
            row.addView(
                Ui.tv(hostContext, link.url, 12f, Ui.TEXT).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10f) },
            )
            row.addView(
                Ui.tv(hostContext, "›", 15f, Ui.TEXT_MUTED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dp(8f)
                },
            )
            linksWrap.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        }
        panel.addView(linksWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 操作按钮
        val addRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12f), 0, 0)
        }
        val addAnniversary = Ui.button(hostContext, "＋ 纪念日", Ui.BtnStyle.CHIP, 12.5f).apply {
            setOnClickListener { showAddNodeDialog(photo = false) }
        }
        addRow.addView(
            addAnniversary,
            LinearLayout.LayoutParams(0, dp(38f), 1f).apply { rightMargin = dp(8f) },
        )
        val addPhoto = Ui.button(hostContext, "＋ 纪念图片", Ui.BtnStyle.CHIP, 12.5f).apply {
            setOnClickListener { showAddNodeDialog(photo = true) }
        }
        addRow.addView(addPhoto, LinearLayout.LayoutParams(0, dp(38f), 1f))
        panel.addView(addRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val shareBtn = Ui.button(hostContext, "分享时间线图片", Ui.BtnStyle.PRIMARY, 13f).apply {
            setOnClickListener { callbacks.onContactShare(contact.id) }
        }
        panel.addView(
            shareBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42f)).apply { topMargin = dp(8f) },
        )

        // 时间线
        panel.addView(
            Ui.tv(hostContext, "时间线", 10.5f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(16f)
            },
        )
        panel.addView(
            Ui.tv(hostContext, "按时间先后排列 · 点节点右上角「改日期」可调整时间", 10.5f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3f)
                bottomMargin = dp(6f)
            },
        )
        if (nodes.isEmpty()) {
            panel.addView(
                Ui.tv(hostContext, "暂无时间线节点", 12f, Ui.TEXT_MUTED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        } else {
            val timeline = TimelineRailContainer(hostContext)
            for ((index, node) in nodes.withIndex()) {
                timeline.addView(
                    buildTimelineRow(node),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = if (index == 0) dp(4f) else dp(2f)
                        bottomMargin = if (index == nodes.lastIndex) 0 else dp(8f)
                    },
                )
            }
            panel.addView(timeline, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun buildTimelineRow(node: TimelineNode): View {
        val row = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val dotColor = when (node.type) {
            TimelineNodeType.FRIEND -> Ui.ACCENT
            TimelineNodeType.CARD -> Ui.ACCENT
            TimelineNodeType.ANNIVERSARY -> 0xFFF59E0B.toInt()
            TimelineNodeType.PHOTO -> 0xFF10B981.toInt()
        }
        val rail = TimelineRailView(hostContext, dotColor)
        row.addView(rail, LinearLayout.LayoutParams(dp(22f), LinearLayout.LayoutParams.MATCH_PARENT))

        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = Ui.rounded(Ui.SURFACE_ALT, dp(14f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            if (node.type == TimelineNodeType.CARD && node.card != null) {
                isClickable = true
                setOnClickListener { node.card?.let { callbacks.onContactOpenCard(it) } }
            }
        }

        val topRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(
            Ui.tv(hostContext, ContactAggregator.formatDateCN(node.date), 12f, dotColor, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val editDate = Ui.tv(hostContext, "改日期", 10.5f, Ui.ACCENT).apply {
            isClickable = true
            setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
            background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
            setOnClickListener { pickNodeDate(node) }
        }
        topRow.addView(editDate, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val milestone = node.milestone
        if (milestone != null) {
            val edit = Ui.tv(hostContext, "编辑", 10.5f, Ui.ACCENT).apply {
                isClickable = true
                setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
                setOnClickListener { showEditNodeDialog(milestone) }
            }
            topRow.addView(edit, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val del = Ui.tv(hostContext, "删除", 10.5f, Ui.DANGER).apply {
                isClickable = true
                setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
                setOnClickListener { showDeleteConfirm(node) }
            }
            topRow.addView(del, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        card.addView(topRow)

        card.addView(
            Ui.tv(hostContext, node.title, 15f, Ui.TEXT, bold = true).apply {
                setPadding(0, dp(4f), 0, 0)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        if (node.subtitle.isNotBlank()) {
            card.addView(
                Ui.tv(hostContext, node.subtitle, 11.5f, Ui.TEXT_SECONDARY),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(3f)
                },
            )
        }
        if (node.story.isNotBlank()) {
            card.addView(
                Ui.tv(hostContext, node.story, 12f, Ui.TEXT_SECONDARY).apply {
                    setLineSpacing(dp(3f).toFloat(), 1.2f)
                    setPadding(0, dp(6f), 0, 0)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
        }

        val imagePath: String? = when (node.type) {
            TimelineNodeType.CARD -> node.card?.frontPath
            TimelineNodeType.PHOTO -> milestone?.imagePath
            else -> null
        }
        if (!imagePath.isNullOrBlank()) {
            val bmp = decodeImage(imagePath)
            if (bmp != null) {
                val frame = FrameLayout(hostContext).apply {
                    background = Ui.rounded(Ui.SURFACE_ALT, dp(10f).toFloat())
                    clipToOutline = true
                    // 边框画在前景层，图片铺满整个框，避免白边
                    foreground = Ui.rounded(0x00000000, dp(10f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
                    if (node.type == TimelineNodeType.CARD && node.card != null) {
                        isClickable = true
                        setOnClickListener { node.card?.let { callbacks.onContactOpenCard(it) } }
                    }
                }
                val image = ImageView(hostContext).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(bmp)
                }
                val imgHeight = if (node.type == TimelineNodeType.PHOTO) dp(168f) else dp(118f)
                frame.addView(image, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                card.addView(
                    frame,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, imgHeight).apply { topMargin = dp(8f) },
                )
            }
        }
        if (node.type == TimelineNodeType.CARD && node.card != null) {
            card.addView(
                Ui.tv(hostContext, "点击查看名片 ›", 10.5f, Ui.ACCENT, bold = true).apply {
                    gravity = Gravity.END
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        }
        row.addView(
            card,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4f) },
        )
        return row
    }

    private fun nowNoon(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 12)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun pickDate(initial: Long, onPicked: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply { timeInMillis = initial }
        DatePickerDialog(
            hostContext,
            { _, year, month, day ->
                val picked = Calendar.getInstance().apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, day)
                    set(Calendar.HOUR_OF_DAY, 12)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                onPicked(picked)
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH),
        ).show()
    }

    private fun pickNodeDate(node: TimelineNode) {
        pickDate(node.date) { picked ->
            callbacks.onContactEditNodeDate(contact.id, node, picked)
        }
    }

    private fun showAddNodeDialog(photo: Boolean) {
        removeDialog(immediate = true)
        val scrim = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.SCRIM)
            isClickable = true
            setOnClickListener { }
        }
        Ui.enableBackdropBlur(scrim)
        val box = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        box.addView(Ui.tv(hostContext, if (photo) "添加纪念图片" else "添加自定义纪念日", 17f, Ui.TEXT, bold = true))
        box.addView(
            Ui.tv(hostContext, if (photo) "选择一张图片并记录一个时间线节点" else "记录一个值得纪念的日期，会显示在时间线中", 11f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            },
        )
        val input = EditText(hostContext).apply {
            hint = if (photo) "名称，如：第一次合影" else "名称，如：相识纪念日"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        box.addView(
            input,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(10f) },
        )
        box.addView(
            Ui.tv(hostContext, "详情故事（可选）", 11f, Ui.TEXT_MUTED, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
        val storyInput = EditText(hostContext).apply {
            hint = if (photo) "写下这张图片背后的故事" else "写下这一天想记住的事"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        box.addView(
            storyInput,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(84f)).apply { topMargin = dp(4f) },
        )

        var chosenDate = nowNoon()
        val dateRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        dateRow.addView(Ui.tv(hostContext, "日期", 11.5f, Ui.TEXT_MUTED, bold = true))
        val dateBtn = TextView(hostContext).apply {
            text = ContactAggregator.formatDateCN(chosenDate)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Ui.ACCENT)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            background = Ui.ripple(Ui.rounded(Ui.ACCENT_SOFT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER))
            isClickable = true
            setOnClickListener {
                pickDate(chosenDate) { picked ->
                    chosenDate = picked
                    text = ContactAggregator.formatDateCN(picked)
                }
            }
        }
        dateRow.addView(dateBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(10f)
        })
        box.addView(dateRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { removeDialog() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(38f)))
        val confirm = Ui.button(hostContext, if (photo) "选择图片" else "添加", Ui.BtnStyle.PRIMARY, 13f).apply {
            setOnClickListener {
                val title = input.text.toString().trim().ifBlank { if (photo) "纪念图片" else "纪念日" }
                val story = storyInput.text.toString().trim()
                val date = chosenDate
                removeDialog()
                if (photo) {
                    callbacks.onContactAddPhoto(contact.id, title, date, story)
                } else {
                    callbacks.onContactAddAnniversary(contact.id, title, date, story)
                }
            }
        }
        foot.addView(confirm, LinearLayout.LayoutParams(dp(if (photo) 96f else 80f), dp(38f)).apply { leftMargin = dp(8f) })
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val cardW = min(dp(460f), resources.displayMetrics.widthPixels - dp(40f))
        scrim.addView(
            box,
            FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        dialog = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, box)
        input.requestFocus()
        input.postDelayed({
            try {
                val imm = hostContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Exception) {
            }
        }, 120)
    }

    private fun showEditNodeDialog(milestone: ContactMilestone) {
        removeDialog(immediate = true)
        val isPhoto = milestone.kind == ContactMilestone.KIND_PHOTO
        val scrim = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.SCRIM)
            isClickable = true
            setOnClickListener { }
        }
        Ui.enableBackdropBlur(scrim)
        val box = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        box.addView(Ui.tv(hostContext, if (isPhoto) "编辑纪念图片" else "编辑自定义纪念日", 17f, Ui.TEXT, bold = true))
        box.addView(
            Ui.tv(hostContext, "修改名称、日期与详情故事", 11f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            },
        )
        val input = EditText(hostContext).apply {
            setText(milestone.title)
            hint = if (isPhoto) "名称，如：第一次合影" else "名称，如：相识纪念日"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        box.addView(
            input,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(10f) },
        )
        box.addView(
            Ui.tv(hostContext, "详情故事（可选）", 11f, Ui.TEXT_MUTED, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
        val storyInput = EditText(hostContext).apply {
            setText(milestone.story)
            hint = if (isPhoto) "写下这张图片背后的故事" else "写下这一天想记住的事"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isSingleLine = false
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        box.addView(
            storyInput,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(84f)).apply { topMargin = dp(4f) },
        )

        var chosenDate = milestone.date
        val dateRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        dateRow.addView(Ui.tv(hostContext, "日期", 11.5f, Ui.TEXT_MUTED, bold = true))
        val dateBtn = TextView(hostContext).apply {
            text = ContactAggregator.formatDateCN(chosenDate)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Ui.ACCENT)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            background = Ui.ripple(Ui.rounded(Ui.ACCENT_SOFT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER))
            isClickable = true
            setOnClickListener {
                pickDate(chosenDate) { picked ->
                    chosenDate = picked
                    text = ContactAggregator.formatDateCN(picked)
                }
            }
        }
        dateRow.addView(
            dateBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(10f)
            },
        )
        box.addView(dateRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { removeDialog() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(38f)))
        val confirm = Ui.button(hostContext, "保存", Ui.BtnStyle.PRIMARY, 13f).apply {
            setOnClickListener {
                val title = input.text.toString().trim().ifBlank { milestone.title }
                val story = storyInput.text.toString().trim()
                val date = chosenDate
                removeDialog()
                callbacks.onContactEditMilestone(contact.id, milestone.id, title, date, story)
            }
        }
        foot.addView(confirm, LinearLayout.LayoutParams(dp(84f), dp(38f)).apply { leftMargin = dp(8f) })
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val cardW = min(dp(460f), resources.displayMetrics.widthPixels - dp(40f))
        scrim.addView(
            box,
            FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        dialog = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, box)
    }

    private fun showDeleteConfirm(node: TimelineNode) {
        removeDialog(immediate = true)
        val milestone = node.milestone ?: return
        val scrim = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.SCRIM)
            isClickable = true
            setOnClickListener { }
        }
        Ui.enableBackdropBlur(scrim)
        val box = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        box.addView(Ui.tv(hostContext, "删除时间线节点", 17f, Ui.TEXT, bold = true))
        box.addView(
            Ui.tv(
                hostContext,
                if (milestone.kind == ContactMilestone.KIND_PHOTO) "确定删除「${node.title}」？纪念图片会一并删除。" else "确定删除「${node.title}」？",
                12f,
                Ui.TEXT_SECONDARY,
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
            },
        )
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { removeDialog() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(38f)))
        val confirm = Ui.button(hostContext, "删除", Ui.BtnStyle.DANGER, 13f).apply {
            setOnClickListener {
                removeDialog()
                callbacks.onContactDeleteMilestone(contact.id, milestone.id)
            }
        }
        foot.addView(confirm, LinearLayout.LayoutParams(dp(84f), dp(38f)).apply { leftMargin = dp(8f) })
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val cardW = min(dp(420f), resources.displayMetrics.widthPixels - dp(40f))
        scrim.addView(box, FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        dialog = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, box)
    }

    private fun decodeImage(path: String, targetPx: Int = 720): Bitmap? {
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
}

/** 时间线容器：在所有行背后绘制一条连续竖线，贯穿行间空隙 */
private class TimelineRailContainer(context: Context) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Ui.BORDER
        strokeCap = Paint.Cap.ROUND
    }
    private val dotY = TimelineRailView.dotCenterY(context)
    private val railCx = 11f * density

    init {
        orientation = VERTICAL
        setWillNotDraw(false)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (childCount >= 2) {
            val top = getChildAt(0).top + dotY
            val bottom = getChildAt(childCount - 1).top + dotY
            if (bottom > top) canvas.drawLine(railCx, top, railCx, bottom, linePaint)
        }
        super.dispatchDraw(canvas)
    }
}

/** 时间线行左侧的圆点（竖线由 TimelineRailContainer 统一绘制） */
private class TimelineRailView(
    context: Context,
    dotColor: Int,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = dotColor
    }
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Ui.SURFACE
    }
    private val dotY = dotCenterY(context)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        canvas.drawCircle(cx, dotY, 5f * density, dotPaint)
        canvas.drawCircle(cx, dotY, 2f * density, holePaint)
    }

    companion object {
        fun dotCenterY(context: Context): Float = 24f * context.resources.displayMetrics.density
    }
}
