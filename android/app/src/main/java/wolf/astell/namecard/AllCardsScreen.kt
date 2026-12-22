package wolf.astell.namecard

import android.app.DatePickerDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.ImageSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max

/** 所有名片页：查看、搜索、高级筛选、进入详情/编辑全部已收集名片 */
class AllCardsScreen(
    private val hostContext: Context,
    initialCards: List<CardRecord>,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onAllCardsOpen(card: CardRecord)
        fun onAllCardsOpenHome()
        fun onAllCardsOpenContacts()
        fun onAllCardsOpenTransfer()
        fun onAllCardsOpenWebUi()
        fun onAllCardsOpenSettings()
        fun onAllCardsGetContacts(): List<ContactRecord>
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var allCards: List<CardRecord> = initialCards
    private var contactCounts: Map<String, Int> = initialCards.groupingBy { it.contactId }.eachCount()
    private var contactStatusById: Map<String, String> = emptyMap()
    private lateinit var drawer: SideDrawer
    private var query: String = ""
    private lateinit var searchInput: EditText
    private lateinit var listBox: LinearLayout
    private lateinit var countPill: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var filterPanel: LinearLayout
    private lateinit var filterToggle: TextView
    private lateinit var filterReset: TextView

    private var filterExpanded = false
    /** 当前展开的下拉筛选：null / "event" / "status" */
    private var openDropdown: String? = null
    private val selectedEvents = LinkedHashSet<String>()
    private val selectedStatuses = LinkedHashSet<String>()
    private var dateStart: Long? = null
    private var dateEnd: Long? = null

    init {
        background = DoodleBackgroundDrawable(hostContext)
        buildUi()
        drawer = SideDrawer(
            this,
            hostContext,
            onOpenHome = { callbacks.onAllCardsOpenHome() },
            onOpenAllCards = {},
            onOpenContacts = { callbacks.onAllCardsOpenContacts() },
            onOpenTransfer = { callbacks.onAllCardsOpenTransfer() },
            onOpenWebUi = { callbacks.onAllCardsOpenWebUi() },
            onOpenSettings = { callbacks.onAllCardsOpenSettings() },
        )
        drawer.attach()
        refreshContactStatus()
        renderFilters()
        renderList()
    }

    private fun refreshContactStatus() {
        contactStatusById = callbacks.onAllCardsGetContacts().associate { it.id to it.status }
    }

    private fun statusOf(card: CardRecord): String =
        contactStatusById[card.contactId]?.takeIf { it.isNotBlank() } ?: CardStatus.UNEXPANDED

    fun dismissDrawer(): Boolean = drawer.dismiss()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (drawer.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    fun setCards(newCards: List<CardRecord>) {
        allCards = newCards
        contactCounts = newCards.groupingBy { it.contactId }.eachCount()
        refreshContactStatus()
        renderFilters()
        renderList()
    }

    private fun buildUi() {
        val root = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20f), dp(16f), dp(18f), dp(4f))
        }
        header.addView(
            Ui.tv(hostContext, "所有名片", 20f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        countPill = Ui.pill(hostContext, "00", Ui.ACCENT, Ui.ACCENT_SOFT, 11.5f)
        header.addView(countPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(header)

        val searchWrap = FrameLayout(hostContext).apply {
            setPadding(dp(18f), dp(8f), dp(18f), dp(4f))
        }
        searchInput = EditText(hostContext).apply {
            hint = "搜索昵称、状态、展会、联系信息（支持 * ? 通配符）"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE, dp(14f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    updateFilterBar()
                    renderList()
                }
            })
        }
        searchWrap.addView(
            searchInput,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT),
        )
        root.addView(searchWrap)

        val filterBar = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18f), dp(4f), dp(18f), dp(6f))
        }
        filterToggle = Ui.button(hostContext, "高级筛选", Ui.BtnStyle.CHIP, 12f).apply {
            setOnClickListener {
                filterExpanded = !filterExpanded
                if (!filterExpanded) openDropdown = null
                renderFilters()
            }
        }
        filterBar.addView(
            filterToggle,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32f)),
        )
        filterReset = Ui.tv(hostContext, "清空筛选", 11.5f, Ui.TEXT_MUTED).apply {
            isClickable = true
            setPadding(dp(12f), dp(8f), dp(6f), dp(8f))
            setOnClickListener { resetFilters() }
        }
        filterBar.addView(
            filterReset,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(6f)
            },
        )
        root.addView(filterBar)

        scrollView = ScrollView(hostContext).apply { isVerticalScrollBarEnabled = false }
        val scrollContent = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        filterPanel = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(4f), dp(18f), dp(8f))
        }
        scrollContent.addView(
            filterPanel,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        listBox = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(4f), dp(18f), dp(24f))
        }
        scrollContent.addView(
            listBox,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        scrollView.addView(scrollContent, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scrollView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // 进入页面时淡入并轻微上移，配合首页下拉过渡
        root.alpha = 0f
        root.translationY = dp(18f).toFloat()
        root.post {
            root.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(220)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    private fun activeFilterCount(): Int =
        selectedEvents.size + selectedStatuses.size + if (dateStart != null || dateEnd != null) 1 else 0

    private fun updateFilterBar() {
        val count = activeFilterCount()
        filterToggle.text = if (count > 0) "高级筛选 · $count" else "高级筛选"
        filterToggle.setTextColor(if (filterExpanded || count > 0) Ui.ACCENT else Ui.TEXT)
        filterToggle.background = Ui.ripple(
            if (filterExpanded || count > 0) {
                Ui.rounded(Ui.ACCENT_SOFT, dp(13f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER)
            } else {
                Ui.rounded(Ui.SURFACE, dp(13f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            },
        )
        filterReset.visibility = if (count > 0 || query.isNotBlank()) View.VISIBLE else View.GONE
    }

    private fun resetFilters() {
        selectedEvents.clear()
        selectedStatuses.clear()
        dateStart = null
        dateEnd = null
        openDropdown = null
        filterExpanded = false
        query = ""
        if (searchInput.text?.isNotEmpty() == true) searchInput.setText("")
        renderFilters()
        renderList()
    }

    private fun eventOptions(): List<String> {
        val out = allCards.map { it.event.trim() }.filter { it.isNotEmpty() }.distinct().toMutableList()
        for (tag in selectedEvents) if (tag !in out) out.add(tag)
        return out
    }

    private fun statusOptions(): List<String> {
        val out = CardStatus.PRESETS.toMutableList()
        for (card in allCards) {
            val status = statusOf(card)
            if (status !in out) out.add(status)
        }
        for (tag in selectedStatuses) if (tag !in out) out.add(tag)
        return out
    }

    private fun renderFilters() {
        updateFilterBar()
        filterPanel.removeAllViews()
        if (!filterExpanded) {
            filterPanel.visibility = View.GONE
            return
        }
        filterPanel.visibility = View.VISIBLE

        // 收录时间范围
        filterPanel.addView(Ui.tv(hostContext, "收录时间", 11.5f, Ui.ACCENT, bold = true))
        val dateRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dateRow.addView(
            dateButton(if (dateStart != null) formatDay(dateStart!!) else "开始日期", dateStart != null) {
                pickDate(isStart = true)
            },
        )
        dateRow.addView(
            Ui.tv(hostContext, "至", 12f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
                rightMargin = dp(8f)
            },
        )
        dateRow.addView(
            dateButton(if (dateEnd != null) formatDay(dateEnd!!) else "结束日期", dateEnd != null) {
                pickDate(isStart = false)
            },
        )
        if (dateStart != null || dateEnd != null) {
            dateRow.addView(
                Ui.tv(hostContext, "清除", 11.5f, Ui.TEXT_MUTED).apply {
                    isClickable = true
                    setPadding(dp(10f), dp(8f), dp(4f), dp(8f))
                    setOnClickListener {
                        dateStart = null
                        dateEnd = null
                        renderFilters()
                        renderList()
                    }
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    leftMargin = dp(6f)
                },
            )
        }
        filterPanel.addView(
            dateRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )

        filterPanel.addView(
            buildMultiSelect("展会", "event", eventOptions(), selectedEvents),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
        filterPanel.addView(
            buildMultiSelect("状态标签", "status", statusOptions(), selectedStatuses),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
            },
        )
    }

    private fun dateButton(text: String, active: Boolean, onClick: () -> Unit): TextView = TextView(hostContext).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(if (active) Ui.ACCENT else Ui.TEXT_SECONDARY)
        gravity = Gravity.CENTER
        includeFontPadding = false
        if (active) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
        background = Ui.ripple(
            Ui.rounded(
                if (active) Ui.ACCENT_SOFT else Ui.SURFACE_ALT,
                dp(12f).toFloat(),
                dp(1f).toFloat(),
                if (active) Ui.ACCENT_BORDER else Ui.BORDER,
            ),
        )
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun pickDate(isStart: Boolean) {
        val cal = Calendar.getInstance()
        val initial = if (isStart) dateStart ?: dateEnd else dateEnd ?: dateStart
        if (initial != null) cal.timeInMillis = initial
        DatePickerDialog(
            hostContext,
            { _, year, month, day ->
                val picked = Calendar.getInstance().apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, day)
                    if (isStart) {
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    } else {
                        set(Calendar.HOUR_OF_DAY, 23)
                        set(Calendar.MINUTE, 59)
                        set(Calendar.SECOND, 59)
                        set(Calendar.MILLISECOND, 999)
                    }
                }.timeInMillis
                if (isStart) {
                    dateStart = picked
                    if (dateEnd != null && dateEnd!! < picked) dateEnd = null
                } else {
                    dateEnd = picked
                    if (dateStart != null && dateStart!! > picked) dateStart = null
                }
                renderFilters()
                renderList()
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH),
        ).show()
    }

    private fun formatDay(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(timestamp))

    private fun buildMultiSelect(
        title: String,
        key: String,
        options: List<String>,
        selected: MutableSet<String>,
    ): View {
        val box = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = if (selected.isNotEmpty() || openDropdown == key) {
                Ui.ripple(Ui.rounded(Ui.ACCENT_SOFT, dp(13f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER))
            } else {
                Ui.ripple(Ui.rounded(Ui.SURFACE, dp(13f).toFloat(), dp(1f).toFloat(), Ui.BORDER))
            }
            isClickable = true
            setOnClickListener {
                openDropdown = if (openDropdown == key) null else key
                renderFilters()
            }
        }
        header.addView(Ui.tv(hostContext, title, 12.5f, Ui.TEXT_SECONDARY, bold = true))
        val summary = when {
            selected.isEmpty() -> "全部"
            selected.size <= 2 -> selected.joinToString("、")
            else -> "已选 ${selected.size} 项"
        }
        header.addView(
            Ui.tv(hostContext, summary, 12f, if (selected.isEmpty()) Ui.TEXT_MUTED else Ui.ACCENT, bold = selected.isNotEmpty()).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10f) },
        )
        header.addView(Ui.tv(hostContext, if (openDropdown == key) "▴" else "▾", 13f, Ui.TEXT_MUTED))
        box.addView(header)

        if (openDropdown == key) {
            val dropdown = LinearLayout(hostContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
                background = Ui.rounded(Ui.SURFACE_ALT, dp(13f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            }
            if (options.isEmpty()) {
                dropdown.addView(
                    Ui.tv(hostContext, "暂无可选项", 12f, Ui.TEXT_MUTED).apply {
                        setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                    },
                )
            } else {
                for (opt in options) {
                    val checked = opt in selected
                    val row = LinearLayout(hostContext).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(8f), dp(9f), dp(8f), dp(9f))
                        background = Ui.ripple(
                            Ui.rounded(
                                if (checked) Ui.ACCENT_SOFT else 0x00000000,
                                dp(10f).toFloat(),
                            ),
                        )
                        isClickable = true
                        setOnClickListener {
                            if (checked) selected.remove(opt) else selected.add(opt)
                            renderFilters()
                            renderList()
                        }
                    }
                    val check = TextView(hostContext).apply {
                        gravity = Gravity.CENTER
                        includeFontPadding = false
                        text = if (checked) "✓" else ""
                        setTextColor(Ui.ON_ACCENT)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                        background = Ui.rounded(
                            if (checked) Ui.ACCENT else Ui.SURFACE,
                            dp(5f).toFloat(),
                            dp(1.2f).toFloat(),
                            if (checked) Ui.ACCENT else Ui.BORDER,
                        )
                    }
                    row.addView(check, LinearLayout.LayoutParams(dp(18f), dp(18f)))
                    row.addView(
                        Ui.tv(hostContext, opt, 12.5f, if (checked) Ui.TEXT else Ui.TEXT_SECONDARY, bold = checked),
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(9f) },
                    )
                    dropdown.addView(
                        row,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
                    )
                }
            }
            box.addView(
                dropdown,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        }
        return box
    }

    private fun matchesQuery(card: CardRecord, q: String): Boolean {
        val fields = ArrayList<String>()
        fields.add(card.name)
        fields.add(statusOf(card))
        fields.add(card.event)
        fields.add(HomeScreen.formatFullTime(card.createdAt))
        fields.add(HomeScreen.formatFullTime(card.updatedAt))
        for (link in card.links) {
            fields.add(link.category)
            fields.add(link.url)
        }
        return if (q.contains('*') || q.contains('?')) {
            val regex = wildcardRegex(q)
            fields.any { regex.matches(it.trim()) }
        } else {
            fields.any { it.contains(q, ignoreCase = true) }
        }
    }

    private fun wildcardRegex(pattern: String): Regex {
        val sb = StringBuilder()
        for (ch in pattern) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> sb.append(Regex.escape(ch.toString()))
            }
        }
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    private fun cardMatches(card: CardRecord): Boolean {
        val q = query.trim()
        if (q.isNotEmpty() && !matchesQuery(card, q)) return false
        if (selectedEvents.isNotEmpty() && card.event.trim() !in selectedEvents) return false
        if (selectedStatuses.isNotEmpty() && statusOf(card) !in selectedStatuses) return false
        val start = dateStart
        if (start != null && card.createdAt < start) return false
        val end = dateEnd
        if (end != null && card.createdAt > end) return false
        return true
    }

    private fun renderList() {
        val filtered = allCards.filter { cardMatches(it) }
        countPill.text = String.format(Locale.US, "%02d", filtered.size)
        listBox.removeAllViews()
        if (filtered.isEmpty()) {
            val msg = if (allCards.isEmpty()) "还没有名片，去首页扫描一张吧" else "没有匹配的名片"
            listBox.addView(
                Ui.tv(hostContext, msg, 14f, Ui.TEXT_MUTED).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(40f), 0, 0)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            return
        }
        for (card in filtered) {
            listBox.addView(
                buildCardRow(card),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
        }
    }

    private fun buildCardRow(card: CardRecord): View {
        val row = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
            background = Ui.ripple(Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER))
            isClickable = true
            setOnClickListener { callbacks.onAllCardsOpen(card) }
        }
        val thumbFrame = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(10f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        val thumb = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(decodeThumb(card.frontPath))
        }
        thumbFrame.addView(thumb, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        row.addView(thumbFrame, LinearLayout.LayoutParams(dp(96f), dp(60f)))

        val col = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
        }
        val line1 = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        line1.addView(
            Ui.tv(hostContext, card.name.ifBlank { "未命名名片" }, 14.5f, Ui.TEXT, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val cardStatus = statusOf(card)
        val (fg, bg) = Ui.statusColors(cardStatus)
        line1.addView(
            Ui.pill(hostContext, cardStatus, fg, bg, 10f),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8f) },
        )
        col.addView(line1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val metaLine = buildString {
            append("最后编辑 ${HomeScreen.formatFullTime(card.updatedAt)}")
            if (card.event.isNotBlank()) append(" · ${card.event}")
        }
        col.addView(
            Ui.tv(hostContext, metaLine, 11f, Ui.TEXT_SECONDARY).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
        )
        if (card.links.isEmpty()) {
            col.addView(
                Ui.tv(hostContext, "暂无联系信息", 11f, Ui.TEXT_MUTED).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) },
            )
        } else {
            val cats = card.links.map { it.category }.distinct()
            val summary = SpannableStringBuilder()
            val iconSize = dp(12f)
            cats.forEachIndexed { index, cat ->
                if (index > 0) summary.append("  |  ")
                val start = summary.length
                summary.append(" ")
                Ui.categoryIconDrawable(hostContext, cat, Ui.ACCENT, iconSize)?.let { icon ->
                    summary.setSpan(ImageSpan(icon), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                summary.append(" ").append(cat)
            }
            col.addView(
                Ui.tv(hostContext, "", 11f, Ui.ACCENT).apply {
                    text = summary
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) },
            )
        }
        row.addView(
            col,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(12f)
                rightMargin = dp(6f)
            },
        )
        row.addView(Ui.tv(hostContext, "›", 18f, Ui.TEXT_MUTED))
        return row
    }

    private fun decodeThumb(path: String?, targetPx: Int = 360): Bitmap? {
        if (path == null) return null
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
