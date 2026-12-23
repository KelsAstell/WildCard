package wolf.astell.namecard

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class TimelineNodeType { CARD, FRIEND, ANNIVERSARY, PHOTO }

/** 联系人时间线上的一个节点：某个版本的名片 / 扩列成为好友 / 纪念日 / 纪念图片 */
data class TimelineNode(
    val key: String,
    val type: TimelineNodeType,
    val date: Long,
    val title: String,
    val subtitle: String,
    val card: CardRecord? = null,
    val milestone: ContactMilestone? = null,
    val story: String = "",
)

/** 联系人维度的汇总逻辑：名片版本排序、联系方式去重、时间线节点组装 */
object ContactAggregator {

    /** 某联系人名下的全部名片版本，按收录时间升序 */
    fun cardsOf(contactId: String, cards: List<CardRecord>): List<CardRecord> =
        cards.filter { it.contactId == contactId }.sortedBy { it.createdAt }

    /** 合并多个版本名片的联系方式，按规范化链接去重（新版本优先保留） */
    fun dedupeLinks(cards: List<CardRecord>): List<QrLink> {
        val seen = HashSet<String>()
        val out = ArrayList<QrLink>()
        for (card in cards.sortedByDescending { it.createdAt }) {
            for (link in card.links) {
                val key = QrLinkIndex.linkKey(link.url)
                if (seen.add(key)) out.add(link)
            }
        }
        return out
    }

    /** 扩列成为好友的日期：优先使用显式记录，旧数据回退到联系人更新时间 */
    fun friendDate(contact: ContactRecord): Long? =
        contact.expandedAt ?: contact.updatedAt.takeIf { contact.status == CardStatus.EXPANDED }

    /** 将名片版本、成为好友、纪念日、纪念图片合并为一条按时间升序排列的时间线 */
    fun buildTimeline(contact: ContactRecord, cards: List<CardRecord>): List<TimelineNode> {
        val contactCards = cardsOf(contact.id, cards)
        val nodes = ArrayList<TimelineNode>()
        val versionCount = contactCards.size
        contactCards.forEachIndexed { index, card ->
            val event = card.event.trim()
            val subtitle = buildString {
                if (event.isNotEmpty()) append("在 $event 收到")
                if (card.links.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append("含 ${card.links.size} 条联系信息")
                }
                if (isEmpty()) append("名片收录")
            }
            nodes.add(
                TimelineNode(
                    key = "card:${card.id}",
                    type = TimelineNodeType.CARD,
                    date = card.createdAt,
                    title = if (versionCount > 1) "收到第 ${index + 1} 版名片" else "收到名片",
                    subtitle = subtitle,
                    card = card,
                ),
            )
        }
        friendDate(contact)?.let { date ->
            nodes.add(
                TimelineNode(
                    key = "friend",
                    type = TimelineNodeType.FRIEND,
                    date = date,
                    title = "扩列成为好友",
                    subtitle = "从这一天开始成为好友",
                ),
            )
        }
        for (m in contact.milestones) {
            val photo = m.kind == ContactMilestone.KIND_PHOTO
            nodes.add(
                TimelineNode(
                    key = "milestone:${m.id}",
                    type = if (photo) TimelineNodeType.PHOTO else TimelineNodeType.ANNIVERSARY,
                    date = m.date,
                    title = m.title.ifBlank { if (photo) "纪念图片" else "纪念日" },
                    subtitle = if (photo) "纪念图片" else "自定义纪念日",
                    milestone = m,
                    story = m.story,
                ),
            )
        }
        return nodes.sortedWith(compareBy<TimelineNode> { it.date }.thenBy { nodeOrder(it.type) })
    }

    private fun nodeOrder(type: TimelineNodeType): Int = when (type) {
        TimelineNodeType.FRIEND -> 0
        TimelineNodeType.CARD -> 1
        TimelineNodeType.ANNIVERSARY -> 2
        TimelineNodeType.PHOTO -> 3
    }

    fun formatDateCN(timestamp: Long): String =
        SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(Date(timestamp))

    fun formatDateShort(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(timestamp))
}
