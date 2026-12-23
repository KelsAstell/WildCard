package wolf.astell.namecard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.min

/** 名片详情浮层：正反面、收录/编辑时间、扩列状态、联系信息、编辑与删除 */
class CardViewerOverlay(
    private val hostContext: Context,
    initialCard: CardRecord,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onViewerClose()
        fun onViewerDelete()
        fun onViewerSave(bitmap: Bitmap, name: String)
        fun onViewerOpenLink(url: String)
        fun onViewerEdit(card: CardRecord)
        fun onViewerGetStatusTags(): List<String>
        fun onViewerAddStatusTag(tag: String)
        fun onViewerRemoveStatusTag(tag: String)
        fun onViewerGetContactName(contactId: String): String
        fun onViewerGetContactCards(contactId: String): List<CardRecord>
        fun onViewerGetContactStatus(contactId: String): String
        fun onViewerSetContactStatus(contactId: String, status: String)
        fun onViewerOpenCard(card: CardRecord)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var card: CardRecord = initialCard
    private var contactStatus: String = CardStatus.UNEXPANDED
    private var frontBmp: Bitmap? = BitmapFactory.decodeFile(card.frontPath)
    private var backBmp: Bitmap? = card.backPath?.let { BitmapFactory.decodeFile(it) }
    private val panel = LinearLayout(hostContext)
    private var scrollView: ScrollView? = null
    private var confirming = false
    private var deleting = false
    private var statusDialog: View? = null

    init {
        Ui.enableBackdropBlur(this)
        setBackgroundColor(Ui.SCRIM)
        setOnClickListener { callbacks.onViewerClose() }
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
        contactStatus = callbacks.onViewerGetContactStatus(initialCard.contactId)
            .ifBlank { CardStatus.UNEXPANDED }
        rebuild()
    }

    fun setCard(updated: CardRecord, reloadImages: Boolean = false) {
        val contactChanged = updated.contactId != card.contactId
        card = updated
        if (contactChanged) {
            contactStatus = callbacks.onViewerGetContactStatus(updated.contactId)
                .ifBlank { CardStatus.UNEXPANDED }
        }
        if (reloadImages) {
            frontBmp = BitmapFactory.decodeFile(card.frontPath)
            backBmp = card.backPath?.let { BitmapFactory.decodeFile(it) }
        }
        rebuild()
    }

    /** 返回键先关闭状态弹窗；未打开弹窗返回 false */
    fun dismissDialog(): Boolean {
        if (statusDialog != null) {
            removeStatusDialog()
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

    private fun removeStatusDialog(immediate: Boolean = false) {
        val d = statusDialog ?: return
        statusDialog = null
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
        removeStatusDialog(immediate = true)
        panel.removeAllViews()
        // 头部
        val head = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headCol = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        val title = if (card.name.isNotBlank()) card.name else HomeScreen.formatCardTime(card.createdAt) + " 建档"
        headCol.addView(Ui.tv(hostContext, title, 21f, Ui.TEXT, bold = true))
        val contactName = callbacks.onViewerGetContactName(card.contactId)
        val contactCards = callbacks.onViewerGetContactCards(card.contactId)
        val metaText = buildString {
            append("收录时间：${HomeScreen.formatFullTime(card.createdAt)}")
            append("\n最后编辑：${HomeScreen.formatFullTime(card.updatedAt)}")
            if (card.event.isNotBlank()) append("\n在 ${card.event} 上收到了该名片")
        }
        headCol.addView(
            Ui.tv(hostContext, metaText, 11.5f, Ui.TEXT_MUTED).apply { setLineSpacing(dp(3f).toFloat(), 1f) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            },
        )
        head.addView(headCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val closeBtn = Ui.iconButton(hostContext, "✕").apply { setOnClickListener { callbacks.onViewerClose() } }
        head.addView(closeBtn, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        panel.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12f)
        })

        // 同一联系人的多张名片
        if (contactCards.size > 1) {
            panel.addView(
                buildVersionStrip(contactCards),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12f)
                },
            )
        }

        // 正反两面
        val grid = LinearLayout(hostContext).apply { orientation = LinearLayout.HORIZONTAL }
        val stamp = HomeScreen.formatFileStamp(card.createdAt)
        grid.addView(
            buildFigure("正面", frontBmp, "名片正面-$stamp.jpg"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (backBmp != null) {
            grid.addView(
                buildFigure("背面", backBmp, "名片背面-$stamp.jpg"),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12f) },
            )
        }
        panel.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 扩列状态（挂在联系人下）
        val (statusFg, statusBg) = Ui.statusColors(contactStatus)
        val statusRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
            background = Ui.ripple(Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.BORDER))
            isClickable = true
            setOnClickListener { showStatusDialog() }
        }
        statusRow.addView(Ui.tv(hostContext, "扩列状态", 11.5f, Ui.TEXT_SECONDARY))
        statusRow.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        statusRow.addView(
            Ui.pill(hostContext, contactStatus, statusFg, statusBg, 10.5f),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8f) },
        )
        statusRow.addView(Ui.tv(hostContext, "更改 ›", 11.5f, Ui.TEXT_MUTED))
        panel.addView(
            statusRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) },
        )

        // 联系信息（二维码链接）
        val linksWrap = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12f), 0, 0)
        }
        linksWrap.addView(Ui.tv(hostContext, "联系信息", 10.5f, Ui.ACCENT, bold = true))
        if (card.links.isEmpty()) {
            linksWrap.addView(
                Ui.tv(hostContext, "暂无联系信息", 12f, Ui.TEXT_MUTED),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
            )
        }
        for (link in card.links) {
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
                background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
                isClickable = true
                setOnClickListener {
                    // 点击联系信息即视为已扩列（状态记录在联系人上）
                    if (contactStatus != CardStatus.EXPANDED) {
                        contactStatus = CardStatus.EXPANDED
                        callbacks.onViewerSetContactStatus(card.contactId, CardStatus.EXPANDED)
                        rebuild()
                    }
                    callbacks.onViewerOpenLink(link.url)
                }
            }
            row.addView(Ui.categoryPill(hostContext, link.category, Ui.ACCENT, Ui.ACCENT_SOFT, 10.5f))
            row.addView(
                Ui.tv(hostContext, link.url, 12f, Ui.TEXT).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10f) },
            )
            row.addView(Ui.tv(hostContext, "›", 15f, Ui.TEXT_MUTED), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            })
            linksWrap.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            })
        }
        panel.addView(linksWrap, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 页脚
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))

        if (confirming) {
            foot.addView(Ui.tv(hostContext, "确定删除这张名片？", 12f, Ui.DANGER), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8f)
            })
            val confirmBtn = Ui.button(hostContext, if (deleting) "删除中…" else "确认删除", Ui.BtnStyle.DANGER, 12.5f).apply {
                isEnabled = !deleting
                setOnClickListener {
                    if (deleting) return@setOnClickListener
                    deleting = true
                    rebuild()
                    callbacks.onViewerDelete()
                }
            }
            foot.addView(confirmBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34f)))
            val cancelBtn = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 12.5f).apply {
                isEnabled = !deleting
                setOnClickListener {
                    confirming = false
                    rebuild()
                }
            }
            foot.addView(cancelBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34f)).apply { leftMargin = dp(8f) })
        } else {
            val delBtn = Ui.button(hostContext, "删除名片", Ui.BtnStyle.QUIET_DANGER, 12.5f).apply {
                setOnClickListener {
                    confirming = true
                    rebuild()
                }
            }
            foot.addView(delBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34f)))
            val editFoot = Ui.button(hostContext, "编辑名片", Ui.BtnStyle.SOFT, 12.5f).apply {
                setOnClickListener { callbacks.onViewerEdit(card) }
            }
            foot.addView(editFoot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34f)).apply { leftMargin = dp(8f) })
        }
        panel.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun applyStatus(newStatus: String) {
        removeStatusDialog(immediate = true)
        if (contactStatus == newStatus) return
        contactStatus = newStatus
        callbacks.onViewerSetContactStatus(card.contactId, newStatus)
        rebuild()
    }

    private fun showStatusDialog() {
        removeStatusDialog(immediate = true)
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
        box.addView(Ui.tv(hostContext, "更改扩列状态", 17f, Ui.TEXT, bold = true))
        for (preset in CardStatus.PRESETS) {
            val selected = contactStatus == preset
            val row = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                isClickable = true
                background = if (selected) {
                    Ui.ripple(Ui.rounded(Ui.ACCENT_SOFT, dp(11f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER))
                } else {
                    Ui.ripple(Ui.rounded(0x00000000, dp(11f).toFloat()))
                }
                setOnClickListener { applyStatus(preset) }
            }
            val (fg, bg) = Ui.statusColors(preset)
            row.addView(Ui.pill(hostContext, preset, fg, bg, 11f))
            row.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
            if (selected) row.addView(Ui.tv(hostContext, "✓", 14f, Ui.ACCENT, bold = true))
            box.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6f)
                },
            )
        }
        // 全局自定义标签（跨名片复用）
        val globalTags = callbacks.onViewerGetStatusTags()
        val displayTags = globalTags.toMutableList()
        if (contactStatus !in CardStatus.PRESETS && contactStatus !in displayTags) {
            displayTags.add(0, contactStatus)
        }
        if (displayTags.isNotEmpty()) {
            box.addView(
                Ui.tv(hostContext, "自定义标签", 10.5f, Ui.TEXT_MUTED, bold = true),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10f)
                    leftMargin = dp(4f)
                },
            )
            for (tag in displayTags) {
                val selected = contactStatus == tag
                val row = LinearLayout(hostContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), dp(9f), dp(12f), dp(9f))
                    isClickable = true
                    background = if (selected) {
                        Ui.ripple(Ui.rounded(Ui.ACCENT_SOFT, dp(11f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER))
                    } else {
                        Ui.ripple(Ui.rounded(0x00000000, dp(11f).toFloat()))
                    }
                    setOnClickListener { applyStatus(tag) }
                }
                val (fg, bg) = Ui.statusColors(tag)
                row.addView(Ui.pill(hostContext, tag, fg, bg, 11f))
                row.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
                if (selected) row.addView(Ui.tv(hostContext, "✓", 14f, Ui.ACCENT, bold = true))
                if (tag in globalTags) {
                    val removeBtn = Ui.tv(hostContext, "删除", 11f, Ui.TEXT_MUTED).apply {
                        isClickable = true
                        setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
                        background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
                        setOnClickListener {
                            callbacks.onViewerRemoveStatusTag(tag)
                            showStatusDialog()
                        }
                    }
                    row.addView(removeBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = dp(8f)
                    })
                }
                box.addView(
                    row,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dp(4f)
                    },
                )
            }
        }
        val customRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            isClickable = true
            background = Ui.ripple(Ui.rounded(0x00000000, dp(11f).toFloat()))
            setOnClickListener { showCustomStatusDialog() }
        }
        customRow.addView(Ui.tv(hostContext, "＋ 新建自定义标签…", 13f, Ui.TEXT))
        customRow.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        customRow.addView(Ui.tv(hostContext, "›", 15f, Ui.TEXT_MUTED))
        box.addView(
            customRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { removeStatusDialog() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(36f)))
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        scrim.addView(box, FrameLayout.LayoutParams(min(resources.displayMetrics.widthPixels - dp(48f), dp(460f)), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        statusDialog = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, box)
    }

    private fun showCustomStatusDialog() {
        removeStatusDialog(immediate = true)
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
        box.addView(Ui.tv(hostContext, "新建自定义标签", 17f, Ui.TEXT, bold = true))
        box.addView(
            Ui.tv(hostContext, "标签会保存为全局标签，其它名片也能直接选择", 11f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
        )
        val input = EditText(hostContext).apply {
            hint = "输入标签名称"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        box.addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(10f) })
        val error = Ui.tv(hostContext, "", 11f, Ui.DANGER).apply { visibility = View.GONE }
        box.addView(error, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { removeStatusDialog() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(36f)))
        val save = Ui.button(hostContext, "保存", Ui.BtnStyle.PRIMARY, 13f).apply {
            setOnClickListener {
                val value = input.text.toString().trim()
                if (value.isEmpty()) {
                    error.text = "请输入标签名称"
                    error.visibility = View.VISIBLE
                } else if (value in CardStatus.PRESETS) {
                    applyStatus(value)
                } else {
                    callbacks.onViewerAddStatusTag(value)
                    applyStatus(value)
                }
            }
        }
        foot.addView(save, LinearLayout.LayoutParams(dp(84f), dp(36f)).apply { leftMargin = dp(8f) })
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        scrim.addView(box, FrameLayout.LayoutParams(min(resources.displayMetrics.widthPixels - dp(48f), dp(460f)), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        statusDialog = scrim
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

    /** 同一联系人的名片版本条：横向缩略图，当前版本高亮，点击切换查看其它版本 */
    private fun buildVersionStrip(cards: List<CardRecord>): View {
        val wrap = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(Ui.tv(hostContext, "该联系人有${cards.size}个版本的名片", 10.5f, Ui.ACCENT, bold = true))
        val row = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (version in cards) {
            val current = version.id == card.id
            val item = LinearLayout(hostContext).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                setOnClickListener {
                    if (!current) callbacks.onViewerOpenCard(version)
                }
            }
            val frame = FrameLayout(hostContext).apply {
                background = Ui.rounded(Ui.SURFACE_ALT, dp(9f).toFloat())
                clipToOutline = true
                // 边框画在前景层，避免给缩略图留白边
                foreground = Ui.rounded(
                    0x00000000,
                    dp(9f).toFloat(),
                    dp(if (current) 2f else 1f).toFloat(),
                    if (current) Ui.ACCENT else Ui.BORDER,
                )
            }
            val img = ImageView(hostContext).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(decodeVersionThumb(version.frontPath))
            }
            frame.addView(img, FrameLayout.LayoutParams(dp(78f), dp(50f)))
            item.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val label = if (current) "当前版本" else HomeScreen.formatCardTime(version.createdAt)
            item.addView(
                Ui.tv(hostContext, label, 9.5f, if (current) Ui.ACCENT else Ui.TEXT_SECONDARY, bold = current).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(dp(84f), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
            )
            row.addView(item, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(8f)
            })
        }
        val scroll = android.widget.HorizontalScrollView(hostContext).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        wrap.addView(
            scroll,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6f) },
        )
        return wrap
    }

    private fun decodeVersionThumb(path: String?): Bitmap? {
        if (path == null) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 220) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        }
    }

    private fun buildFigure(label: String, bmp: Bitmap?, fileName: String): View {
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(14f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
        }
        val img = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(bmp)
            background = Ui.rounded(Ui.SURFACE, dp(9f).toFloat())
            clipToOutline = true
        }
        frame.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(128f)))
        col.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val cap = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f), 0, 0)
        }
        cap.addView(Ui.tv(hostContext, label, 12f, Ui.TEXT, bold = true), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val saveBtn = Ui.button(hostContext, "保存图片", Ui.BtnStyle.SOFT, 11.5f).apply {
            setOnClickListener {
                if (bmp != null) callbacks.onViewerSave(bmp, fileName)
            }
        }
        cap.addView(saveBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(30f)))
        col.addView(cap)
        return col
    }
}
