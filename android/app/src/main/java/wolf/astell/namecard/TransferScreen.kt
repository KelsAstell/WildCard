package wolf.astell.namecard

import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 导入/导出页：备份全部联系人数据为 ZIP，或从 ZIP 合并导入联系人数据 */
class TransferScreen(
    private val hostContext: Context,
    initialContacts: Int,
    initialCards: Int,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onTransferOpenHome()
        fun onTransferOpenAllCards()
        fun onTransferOpenContacts()
        fun onTransferOpenWebUi()
        fun onTransferOpenSettings()
        fun onTransferExport()
        fun onTransferImport()
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private lateinit var drawer: SideDrawer
    private lateinit var summaryText: TextView
    private lateinit var statusText: TextView
    private var contactCount = initialContacts
    private var cardCount = initialCards

    init {
        background = DoodleBackgroundDrawable(hostContext)
        buildUi()
        drawer = SideDrawer(
            this,
            hostContext,
            onOpenHome = { callbacks.onTransferOpenHome() },
            onOpenAllCards = { callbacks.onTransferOpenAllCards() },
            onOpenContacts = { callbacks.onTransferOpenContacts() },
            onOpenTransfer = {},
            onOpenWebUi = { callbacks.onTransferOpenWebUi() },
            onOpenSettings = { callbacks.onTransferOpenSettings() },
        )
        drawer.attach()
    }

    fun dismissDrawer(): Boolean = drawer.dismiss()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (drawer.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    fun setSummary(contacts: Int, cards: Int) {
        contactCount = contacts
        cardCount = cards
        if (::summaryText.isInitialized) updateSummary()
    }

    fun setStatus(message: String, isError: Boolean = false) {
        if (!::statusText.isInitialized) return
        statusText.visibility = View.VISIBLE
        statusText.text = message
        statusText.setTextColor(if (isError) Ui.DANGER else Ui.ACCENT)
        statusText.background = Ui.rounded(
            if (isError) Ui.DANGER_SOFT else Ui.ACCENT_SOFT,
            dp(14f).toFloat(),
            dp(1f).toFloat(),
            if (isError) Ui.DANGER_BORDER else Ui.ACCENT_BORDER,
        )
    }

    private fun updateSummary() {
        summaryText.text = "当前已保存 $contactCount 个联系人 · $cardCount 张名片"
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
            Ui.tv(hostContext, "导入/导出", 20f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        root.addView(header)

        val scroll = ScrollView(hostContext).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(8f), dp(18f), dp(24f))
        }

        // 当前数据概览
        val summaryCard = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        summaryCard.addView(Ui.tv(hostContext, "当前数据", 11f, Ui.ACCENT, bold = true))
        summaryText = Ui.tv(hostContext, "", 15f, Ui.TEXT, bold = true).apply {
            setPadding(0, dp(6f), 0, 0)
        }
        summaryCard.addView(summaryText)
        updateSummary()
        list.addView(summaryCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 导出
        list.addView(
            buildActionCard(
                title = "导出联系人数据",
                desc = "将全部联系人、名片正反面图片、联系方式、扩列状态与日期、扩列成为好友的时间线、纪念日和纪念图片打包为一个 ZIP 备份文件，可用于备份或迁移到其他设备。",
                buttonText = "导出为 ZIP 文件",
                primary = true,
            ) { callbacks.onTransferExport() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        // 导入
        list.addView(
            buildActionCard(
                title = "导入联系人数据",
                desc = "选择之前导出的 ZIP 备份文件导入。按联系人和名片 ID 合并：已存在的记录会更新，新的记录会追加，不会删除现有数据；相同的纪念日节点不会重复添加。",
                buttonText = "选择 ZIP 文件导入",
                primary = false,
            ) { callbacks.onTransferImport() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        // 最近操作结果
        statusText = Ui.tv(hostContext, "", 12.5f, Ui.ACCENT).apply {
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            visibility = View.GONE
        }
        list.addView(
            statusText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        list.addView(
            Ui.tv(hostContext, "提示：ZIP 中的图片保存在应用私有目录，备份文件可直接分享或在另一台设备上导入。", 11f, Ui.TEXT_MUTED).apply {
                setLineSpacing(dp(3f).toFloat(), 1.1f)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(14f)
            },
        )

        scroll.addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun buildActionCard(
        title: String,
        desc: String,
        buttonText: String,
        primary: Boolean,
        onClick: () -> Unit,
    ): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        card.addView(Ui.tv(hostContext, title, 14.5f, Ui.TEXT, bold = true))
        card.addView(
            Ui.tv(hostContext, desc, 12f, Ui.TEXT_SECONDARY).apply {
                setLineSpacing(dp(3f).toFloat(), 1.08f)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            },
        )
        val button = Ui.button(
            hostContext,
            buttonText,
            if (primary) Ui.BtnStyle.PRIMARY else Ui.BtnStyle.SOFT,
            13.5f,
        ).apply {
            setOnClickListener { onClick() }
        }
        card.addView(
            button,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42f)).apply {
                topMargin = dp(12f)
            },
        )
        return card
    }
}
