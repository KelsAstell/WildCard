package wolf.astell.namecard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.max

/** 联系人页：同一联系人的多个名片版本汇总，联系方式去重，点击进入联系人时间线 */
class ContactsScreen(
    private val hostContext: Context,
    initialCards: List<CardRecord>,
    initialContacts: List<ContactRecord>,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onContactsOpenHome()
        fun onContactsOpenAllCards()
        fun onContactsOpenTransfer()
        fun onContactsOpenWebUi()
        fun onContactsOpenSettings()
        fun onContactsOpenContact(contact: ContactRecord)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var cards: List<CardRecord> = initialCards
    private var contacts: List<ContactRecord> = initialContacts
    private lateinit var drawer: SideDrawer
    private lateinit var listBox: LinearLayout
    private lateinit var countPill: TextView

    init {
        background = DoodleBackgroundDrawable(hostContext)
        buildUi()
        drawer = SideDrawer(
            this,
            hostContext,
            onOpenHome = { callbacks.onContactsOpenHome() },
            onOpenAllCards = { callbacks.onContactsOpenAllCards() },
            onOpenContacts = {},
            onOpenTransfer = { callbacks.onContactsOpenTransfer() },
            onOpenWebUi = { callbacks.onContactsOpenWebUi() },
            onOpenSettings = { callbacks.onContactsOpenSettings() },
        )
        drawer.attach()
        renderList()
    }

    fun setData(newCards: List<CardRecord>, newContacts: List<ContactRecord>) {
        cards = newCards
        contacts = newContacts
        renderList()
    }

    fun dismissDrawer(): Boolean = drawer.dismiss()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (drawer.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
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
            Ui.tv(hostContext, "联系人", 20f, Ui.TEXT, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        countPill = Ui.pill(hostContext, "00", Ui.ACCENT, Ui.ACCENT_SOFT, 11.5f)
        header.addView(countPill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(header)

        val scroll = ScrollView(hostContext).apply { isVerticalScrollBarEnabled = false }
        listBox = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(10f), dp(18f), dp(24f))
        }
        scroll.addView(listBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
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

    private fun renderList() {
        countPill.text = String.format(Locale.US, "%02d", contacts.size)
        listBox.removeAllViews()
        if (contacts.isEmpty()) {
            val msg = if (cards.isEmpty()) "还没有联系人，扫描名片后会自动生成" else "暂无联系人"
            listBox.addView(
                Ui.tv(hostContext, msg, 14f, Ui.TEXT_MUTED).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(40f), 0, 0)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
            return
        }
        for (contact in contacts) {
            listBox.addView(
                buildContactRow(contact),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
        }
    }

    private fun buildContactRow(contact: ContactRecord): View {
        val contactCards = ContactAggregator.cardsOf(contact.id, cards)
        val links = ContactAggregator.dedupeLinks(contactCards)
        val latestCard = contactCards.maxByOrNull { it.updatedAt } ?: contactCards.lastOrNull()

        val row = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(10f), dp(12f), dp(10f))
            background = Ui.ripple(Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER))
            isClickable = true
            setOnClickListener { callbacks.onContactsOpenContact(contact) }
        }
        val thumbFrame = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(10f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        val thumb = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(decodeThumb(latestCard?.frontPath))
        }
        thumbFrame.addView(thumb, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        row.addView(thumbFrame, LinearLayout.LayoutParams(dp(88f), dp(56f)))

        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        val line1 = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val displayName = contact.name.ifBlank { "未命名联系人" }
        line1.addView(
            Ui.tv(hostContext, displayName, 15f, Ui.TEXT, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        val (fg, bg) = Ui.statusColors(contact.status)
        line1.addView(
            Ui.pill(hostContext, contact.status, fg, bg, 10f),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8f) },
        )
        col.addView(line1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val meta = buildString {
            append("${contactCards.size} 个名片版本")
            append(" · ${links.size} 条联系方式")
            append(" · 更新 ${ContactAggregator.formatDateShort(contact.updatedAt)}")
        }
        col.addView(
            Ui.tv(hostContext, meta, 11f, Ui.TEXT_SECONDARY).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) },
        )

        val catLine = if (links.isEmpty()) {
            "暂无联系信息"
        } else {
            val cats = links.map { it.category }.distinct()
            val shown = cats.take(3).joinToString(" · ")
            val suffix = if (cats.size > 3) " 等 ${cats.size} 类" else ""
            "$shown$suffix"
        }
        col.addView(
            Ui.tv(hostContext, catLine, 11f, if (links.isEmpty()) Ui.TEXT_MUTED else Ui.ACCENT).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3f) },
        )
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

    private fun decodeThumb(path: String?, targetPx: Int = 320): Bitmap? {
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
