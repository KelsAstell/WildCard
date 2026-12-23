package wolf.astell.namecard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.max
import kotlin.math.min

/** 名片编辑浮层：更改昵称、更换图片、联系信息增删改查 */
class CardEditOverlay(
    private val hostContext: Context,
    initialCard: CardRecord,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onEditClose()
        fun onEditSave(card: CardRecord, contactName: String)
        fun onEditPickImage(side: Side)
        fun onEditGetEventTags(): List<String>
        fun onEditEventTagSelected(tag: String)
        fun onEditGetContacts(): List<ContactRecord>
        fun onEditGetContactCardCounts(): Map<String, Int>
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var card: CardRecord = initialCard
    private var editingName: String = initialCard.name
    private var editingEvent: String = initialCard.event
    private var selectedContactId: String = initialCard.contactId
    private var editingContactName: String = initialCard.name
    private val editingLinks: MutableList<QrLink> = initialCard.links.toMutableList()
    private var frontBmp: Bitmap? = decodeSample(card.frontPath)
    private var backBmp: Bitmap? = decodeSample(card.backPath)
    private var modal: View? = null

    init {
        val contact = callbacks.onEditGetContacts().firstOrNull { it.id == initialCard.contactId }
        editingContactName = contact?.name?.takeIf { it.isNotBlank() }
            ?: initialCard.name.ifBlank { "未命名联系人" }
        Ui.enableBackdropBlur(this)
        setBackgroundColor(Ui.SCRIM)
        isClickable = true
        setOnClickListener { }
        rebuild()
    }

    /** 换图等外部更新后同步数据，保留用户尚未保存的昵称/联系信息编辑 */
    fun setCard(updated: CardRecord) {
        card = updated
        frontBmp = decodeSample(card.frontPath)
        backBmp = decodeSample(card.backPath)
        rebuild()
    }

    /** 返回键先关闭内部弹窗；未打开弹窗返回 false */
    fun dismissModal(): Boolean {
        if (modal != null) {
            removeModal()
            return true
        }
        return false
    }

    private fun decodeSample(path: String?): Bitmap? {
        if (path == null) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val maxDim = max(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 900) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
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

    private fun removeModal(immediate: Boolean = false) {
        val m = modal ?: return
        modal = null
        hideKeyboard()
        if (immediate) {
            removeView(m)
        } else {
            Ui.animateOverlayOut(m) { removeView(m) }
        }
    }

    private fun rebuild() {
        removeAllViews()
        modal = null
        hideKeyboard()
        val panel = LinearLayout(hostContext).apply {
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
        }

        // 头部
        val head = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(
            Ui.tv(hostContext, "编辑名片", 20f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val closeBtn = Ui.iconButton(hostContext, "✕").apply { setOnClickListener { callbacks.onEditClose() } }
        head.addView(closeBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        panel.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f)
        })

        // 昵称
        panel.addView(Ui.tv(hostContext, "昵称", 11.5f, Ui.ACCENT, bold = true))
        val nameInput = EditText(hostContext).apply {
            setText(editingName)
            setSelection(text.length)
            hint = "输入昵称"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    editingName = s?.toString().orEmpty()
                }
            })
        }
        panel.addView(
            nameInput,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(6f) },
        )
        val nameError = Ui.tv(hostContext, "请输入昵称", 11f, Ui.DANGER).apply { visibility = View.GONE }
        panel.addView(
            nameError,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
        )

        // 所属联系人：支持输入联想已有联系人，也可直接输入新联系人名称
        val contacts = callbacks.onEditGetContacts()
        val contactCounts = callbacks.onEditGetContactCardCounts()
        panel.addView(
            Ui.tv(hostContext, "所属联系人", 11.5f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        val contactSuggestBox = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val contactNameInput = EditText(hostContext).apply {
            setText(editingContactName)
            setSelection(text.length)
            hint = "输入联系人名称"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        fun renderContactSuggestions(query: String) {
            contactSuggestBox.removeAllViews()
            val q = query.trim()
            val matches = if (q.isEmpty()) emptyList() else contacts
                .filter { it.name.isNotBlank() && it.name.contains(q, ignoreCase = true) }
                .take(6)
            if (matches.isEmpty()) {
                contactSuggestBox.visibility = View.GONE
                return
            }
            contactSuggestBox.visibility = View.VISIBLE
            for (c in matches) {
                val count = contactCounts[c.id] ?: 0
                val row = LinearLayout(hostContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                    background = Ui.ripple(Ui.rounded(Ui.SURFACE_ALT, dp(10f).toFloat(), dp(1f).toFloat(), Ui.BORDER))
                    isClickable = true
                    setOnClickListener {
                        selectedContactId = c.id
                        editingContactName = c.name
                        contactNameInput.setText(c.name)
                        contactNameInput.setSelection(c.name.length)
                        contactSuggestBox.visibility = View.GONE
                        contactNameInput.clearFocus()
                        hideKeyboard()
                    }
                }
                row.addView(
                    Ui.tv(hostContext, c.name, 12.5f, Ui.TEXT, bold = true).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                row.addView(Ui.tv(hostContext, "$count 个版本", 10.5f, Ui.TEXT_MUTED))
                contactSuggestBox.addView(
                    row,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(4f)
                    },
                )
            }
        }
        contactNameInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                editingContactName = s?.toString().orEmpty()
                val exact = contacts.firstOrNull { it.name.isNotBlank() && it.name == editingContactName.trim() }
                selectedContactId = exact?.id ?: ""
                renderContactSuggestions(editingContactName)
            }
        })
        panel.addView(
            contactNameInput,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(6f) },
        )
        panel.addView(contactSuggestBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(
            Ui.tv(hostContext, "输入一个字可匹配已有联系人，输入新名称则新建联系人", 10.5f, Ui.TEXT_MUTED).apply {
                setPadding(dp(2f), dp(4f), 0, 0)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        // 收到名片的展会（自定义字段，支持输入联想历史展会）
        panel.addView(
            Ui.tv(hostContext, "收到名片的展会", 11.5f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        val eventInput = EditText(hostContext).apply {
            setText(editingEvent)
            setSelection(text.length)
            hint = "如：艾斯家的聚"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        val eventTags = callbacks.onEditGetEventTags().filter { it.isNotBlank() }
        val chipsRow = LinearLayout(hostContext).apply { orientation = LinearLayout.HORIZONTAL }
        val chipScroll = android.widget.HorizontalScrollView(hostContext).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
            visibility = View.GONE
        }
        fun renderEventSuggestions(query: String) {
            chipsRow.removeAllViews()
            val q = query.trim()
            val matches = eventTags.filter { q.isEmpty() || it.contains(q, ignoreCase = true) }.take(8)
            if (matches.isEmpty()) {
                chipScroll.visibility = View.GONE
                return
            }
            chipScroll.visibility = View.VISIBLE
            for (tag in matches) {
                val chip = Ui.button(hostContext, tag, Ui.BtnStyle.CHIP, 11f).apply {
                    setOnClickListener {
                        editingEvent = tag
                        eventInput.setText(tag)
                        eventInput.setSelection(tag.length)
                        renderEventSuggestions(tag)
                        callbacks.onEditEventTagSelected(tag)
                    }
                }
                chipsRow.addView(
                    chip,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30f)).apply { rightMargin = dp(6f) },
                )
            }
        }
        eventInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                editingEvent = s?.toString().orEmpty()
                renderEventSuggestions(editingEvent)
            }
        })
        panel.addView(
            eventInput,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(6f) },
        )
        panel.addView(
            chipScroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        renderEventSuggestions(editingEvent)

        // 图片
        panel.addView(
            Ui.tv(hostContext, "名片图片", 11.5f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        val imgRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        imgRow.addView(
            buildImageColumn("正面", frontBmp, Side.FRONT),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        imgRow.addView(
            buildImageColumn("背面", backBmp, Side.BACK),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12f) },
        )
        panel.addView(imgRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6f)
        })

        // 联系信息
        panel.addView(
            Ui.tv(hostContext, "联系信息", 11.5f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) },
        )
        if (editingLinks.isEmpty()) {
            panel.addView(
                Ui.tv(hostContext, "暂无联系信息", 12f, Ui.TEXT_MUTED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
            )
        }
        for ((index, link) in editingLinks.withIndex()) {
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(7f), dp(8f), dp(7f))
                background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            }
            row.addView(Ui.categoryPill(hostContext, link.category, Ui.ACCENT, Ui.ACCENT_SOFT, 10f))
            val urlView = Ui.tv(hostContext, link.url, 12f, Ui.TEXT).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isClickable = true
                setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
                background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
                setOnClickListener { showLinkEditor(index, link) }
            }
            row.addView(
                urlView,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = dp(6f)
                    rightMargin = dp(4f)
                },
            )
            val delBtn = Ui.tv(hostContext, "✕", 14f, Ui.DANGER, bold = true).apply {
                gravity = Gravity.CENTER
                isClickable = true
                setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
                background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
                contentDescription = "删除联系信息"
                setOnClickListener {
                    if (index in editingLinks.indices) {
                        editingLinks.removeAt(index)
                        rebuild()
                    }
                }
            }
            row.addView(delBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28f)))
            panel.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            })
        }
        val addLinkBtn = Ui.button(hostContext, "+ 添加联系信息", Ui.BtnStyle.SOFT, 12.5f).apply {
            setOnClickListener { showLinkEditor(null, null) }
        }
        panel.addView(
            addLinkBtn,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(36f)).apply { topMargin = dp(8f) },
        )

        // 页脚
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancelBtn = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply {
            setOnClickListener { callbacks.onEditClose() }
        }
        foot.addView(cancelBtn, LinearLayout.LayoutParams(dp(84f), dp(38f)))
        val saveBtn = Ui.button(hostContext, "保存修改", Ui.BtnStyle.PRIMARY, 13f).apply {
            setOnClickListener {
                val name = editingName.trim()
                if (name.isEmpty()) {
                    nameError.visibility = View.VISIBLE
                    nameInput.requestFocus()
                } else {
                    val contactName = editingContactName.trim().ifEmpty { name }
                    callbacks.onEditSave(
                        card.copy(
                            name = name,
                            links = editingLinks.toList(),
                            event = editingEvent.trim(),
                            contactId = selectedContactId,
                        ),
                        contactName,
                    )
                }
            }
        }
        foot.addView(saveBtn, LinearLayout.LayoutParams(dp(108f), dp(38f)).apply { leftMargin = dp(8f) })
        panel.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(hostContext).apply {
            isVerticalScrollBarEnabled = false
            addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val panelW = min(resources.displayMetrics.widthPixels - dp(32f), dp(680f))
        addView(scroll, LayoutParams(panelW, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    private fun buildImageColumn(label: String, bmp: Bitmap?, side: Side): View {
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
        }
        if (bmp != null) {
            val img = ImageView(hostContext).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageBitmap(bmp)
            }
            frame.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        } else {
            frame.addView(
                Ui.tv(hostContext, "未添加图片", 11.5f, Ui.TEXT_MUTED).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
            )
        }
        col.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(96f)))
        val cap = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6f), 0, 0)
        }
        cap.addView(
            Ui.tv(hostContext, label, 12f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val pickBtn = Ui.button(hostContext, if (bmp != null) "更换图片" else "添加图片", Ui.BtnStyle.CHIP, 11f).apply {
            setOnClickListener { callbacks.onEditPickImage(side) }
        }
        cap.addView(pickBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(28f)))
        col.addView(cap)
        return col
    }

    private fun showContactPicker() {
        removeModal(immediate = true)
        val contacts = callbacks.onEditGetContacts()
        val counts = callbacks.onEditGetContactCardCounts()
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
        box.addView(Ui.tv(hostContext, "选择所属联系人", 17f, Ui.TEXT, bold = true))
        box.addView(
            Ui.tv(hostContext, "同一联系人的不同版本名片可以归在一起", 11f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
        )
        fun optionRow(title: String, subtitle: String, checked: Boolean, onClick: () -> Unit) {
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                background = Ui.ripple(
                    Ui.rounded(
                        if (checked) Ui.ACCENT_SOFT else 0x00000000,
                        dp(11f).toFloat(),
                        if (checked) dp(1f).toFloat() else 0f,
                        if (checked) Ui.ACCENT_BORDER else 0x00000000,
                    ),
                )
                isClickable = true
                setOnClickListener { onClick() }
            }
            val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
            col.addView(Ui.tv(hostContext, title, 13f, Ui.TEXT, bold = checked))
            if (subtitle.isNotEmpty()) {
                col.addView(
                    Ui.tv(hostContext, subtitle, 10.5f, Ui.TEXT_MUTED),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2f) },
                )
            }
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (checked) row.addView(Ui.tv(hostContext, "✓", 14f, Ui.ACCENT, bold = true))
            box.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        }
        optionRow("＋ 新建联系人", "保存时自动创建一个新联系人", selectedContactId.isBlank()) {
            selectedContactId = ""
            if (editingContactName.isBlank()) editingContactName = editingName.trim()
            removeModal(immediate = true)
            rebuild()
        }
        for (c in contacts) {
            val count = counts[c.id] ?: 0
            optionRow(c.name.ifBlank { "未命名联系人" }, "$count 张名片", c.id == selectedContactId) {
                selectedContactId = c.id
                editingContactName = c.name
                removeModal(immediate = true)
                rebuild()
            }
        }
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { removeModal() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(36f)))
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(hostContext).apply {
            isVerticalScrollBarEnabled = false
            addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        val boxW = min(resources.displayMetrics.widthPixels - dp(48f), dp(500f))
        val boxH = min(resources.displayMetrics.heightPixels - dp(120f), dp(560f))
        scrim.addView(scroll, FrameLayout.LayoutParams(boxW, boxH, Gravity.CENTER))
        modal = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, scroll)
    }

    private fun showLinkEditor(index: Int?, link: QrLink?) {
        removeModal(immediate = true)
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
        box.addView(Ui.tv(hostContext, if (index == null) "添加联系信息" else "编辑联系信息", 17f, Ui.TEXT, bold = true))
        box.addView(
            Ui.tv(hostContext, "类型", 11f, Ui.TEXT_MUTED, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        val catInput = EditText(hostContext).apply {
            setText(link?.category.orEmpty())
            hint = "如 QQ、哔哩哔哩，留空自动识别"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_NEXT or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        box.addView(catInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42f)).apply { topMargin = dp(4f) })
        box.addView(
            Ui.tv(hostContext, "链接 / 内容", 11f, Ui.TEXT_MUTED, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) },
        )
        val urlInput = EditText(hostContext).apply {
            setText(link?.url.orEmpty())
            setSelection(text.length)
            hint = "网址或联系方式"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13.5f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = false
            maxLines = 3
            minHeight = dp(62f)
            gravity = Gravity.TOP or Gravity.START
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
        }
        box.addView(urlInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        val error = Ui.tv(hostContext, "", 11f, Ui.DANGER).apply { visibility = View.GONE }
        box.addView(error, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { removeModal() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(36f)))
        val save = Ui.button(hostContext, "保存", Ui.BtnStyle.PRIMARY, 13f).apply {
            setOnClickListener {
                val cat = catInput.text.toString().trim()
                val raw = urlInput.text.toString().trim()
                if (raw.isEmpty()) {
                    error.text = "请输入链接或内容"
                    error.visibility = View.VISIBLE
                } else {
                    val cleaned = QrLinks.cleanUrl(raw)
                    val finalUrl = cleaned ?: raw
                    val finalCategory = cat.ifEmpty {
                        if (cleaned != null) QrLinks.classify(cleaned) else "其他"
                    }
                    val updated = QrLink(finalCategory, finalUrl)
                    if (index != null && index in editingLinks.indices) {
                        editingLinks[index] = updated
                    } else {
                        editingLinks.add(updated)
                    }
                    removeModal(immediate = true)
                    rebuild()
                }
            }
        }
        foot.addView(save, LinearLayout.LayoutParams(dp(84f), dp(36f)).apply { leftMargin = dp(8f) })
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val boxW = min(resources.displayMetrics.widthPixels - dp(48f), dp(500f))
        scrim.addView(box, FrameLayout.LayoutParams(boxW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        modal = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, box)
        urlInput.requestFocus()
        urlInput.postDelayed({
            try {
                val imm = hostContext.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(urlInput, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Exception) {
            }
        }, 120)
    }
}
