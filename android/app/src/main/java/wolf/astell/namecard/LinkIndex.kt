package wolf.astell.namecard

/** 二维码链接命中的已建档名片 */
data class LinkMatch(
    val record: CardRecord,
    val matchedLink: QrLink,
    val matchedKey: String,
    val sharedLinkCount: Int,
) {
    val key: String get() = record.id + "|" + matchedKey
}

/**
 * 二维码链接倒排索引：规范化链接 -> 最新名片 ID。
 *
 * 查询复杂度只与当前要查询的链接数量有关（哈希查找 O(1)），
 * 与已建档名片总量无关，适合百万级数据量下的实时检索。
 * 保存/编辑名片时增量更新，不需要重建全量索引。
 */
class QrLinkIndex {
    /** 每个规范化链接优先指向最近更新的名片 */
    private val keyToCardId = HashMap<String, String>()
    /** 仅在同一个链接被多张名片共享时才分配列表，避免百万级唯一链接的内存膨胀 */
    private val overflowByKey = HashMap<String, MutableList<String>>()
    private val cardsById = HashMap<String, CardRecord>()
    private val keysByCardId = HashMap<String, List<String>>()

    @Synchronized
    fun isEmpty(): Boolean = keyToCardId.isEmpty()

    @Synchronized
    fun clear() {
        keyToCardId.clear()
        overflowByKey.clear()
        cardsById.clear()
        keysByCardId.clear()
    }

    /** 全量重建索引（应用启动或整表刷新时使用） */
    @Synchronized
    fun rebuild(cards: List<CardRecord>) {
        keyToCardId.clear()
        overflowByKey.clear()
        cardsById.clear()
        keysByCardId.clear()
        for (card in cards) putLocked(card)
    }

    /** 增量更新单张名片（保存、编辑、换图后调用） */
    @Synchronized
    fun put(card: CardRecord) {
        putLocked(card)
    }

    /** 删除名片时增量移除，不影响其他链接与名片 */
    @Synchronized
    fun remove(cardId: String) {
        val keys = keysByCardId.remove(cardId) ?: emptyList()
        cardsById.remove(cardId)
        for (key in keys) {
            if (keyToCardId[key] == cardId) {
                promoteLocked(key)
            } else {
                overflowByKey[key]?.remove(cardId)
                if (overflowByKey[key]?.isEmpty() == true) overflowByKey.remove(key)
            }
        }
    }

    /** 取景页实时命中：按规范化链接直接定位名片 */
    @Synchronized
    fun findCardByKey(key: String): CardRecord? = keyToCardId[key]?.let { cardsById[it] }

    /** 确认页检索：优先返回命中链接数最多的名片，其次最近更新的名片 */
    @Synchronized
    fun findMatch(links: List<QrLink>): LinkMatch? {
        if (links.isEmpty() || keyToCardId.isEmpty()) return null
        val counts = HashMap<String, Int>()
        val firstKey = HashMap<String, String>()
        val firstLink = HashMap<String, QrLink>()
        for (link in links) {
            val key = linkKey(link.url)
            if (firstKey.containsKey(key)) continue
            val cardId = keyToCardId[key] ?: continue
            counts[cardId] = (counts[cardId] ?: 0) + 1
            if (!firstKey.containsKey(cardId)) {
                firstKey[cardId] = key
                firstLink[cardId] = link
            }
        }
        if (counts.isEmpty()) return null
        var bestId: String? = null
        var bestCount = 0
        var bestUpdated = Long.MIN_VALUE
        for ((cardId, count) in counts) {
            val record = cardsById[cardId] ?: continue
            if (count > bestCount || (count == bestCount && record.updatedAt > bestUpdated)) {
                bestId = cardId
                bestCount = count
                bestUpdated = record.updatedAt
            }
        }
        val record = bestId?.let { cardsById[it] } ?: return null
        val id = record.id
        return LinkMatch(
            record = record,
            matchedLink = firstLink[id] ?: links.first(),
            matchedKey = firstKey[id] ?: linkKey(links.first().url),
            sharedLinkCount = counts[id] ?: 1,
        )
    }

    private fun putLocked(card: CardRecord) {
        // 先清理这张名片的旧链接映射，保证编辑链接后不残留旧索引
        removeLocked(card.id)
        cardsById[card.id] = card
        val keys = card.links.map { linkKey(it.url) }.distinct()
        keysByCardId[card.id] = keys
        for (key in keys) {
            val currentId = keyToCardId[key]
            val current = currentId?.let { cardsById[it] }
            when {
                currentId == null || current == null -> keyToCardId[key] = card.id
                card.updatedAt >= current.updatedAt -> {
                    addOverflowLocked(key, currentId)
                    keyToCardId[key] = card.id
                }
                else -> addOverflowLocked(key, card.id)
            }
        }
    }

    private fun removeLocked(cardId: String) {
        val keys = keysByCardId.remove(cardId) ?: emptyList()
        cardsById.remove(cardId)
        for (key in keys) {
            if (keyToCardId[key] == cardId) {
                promoteLocked(key)
            } else {
                overflowByKey[key]?.remove(cardId)
                if (overflowByKey[key]?.isEmpty() == true) overflowByKey.remove(key)
            }
        }
    }

    private fun addOverflowLocked(key: String, cardId: String) {
        val list = overflowByKey[key] ?: ArrayList<String>().also { overflowByKey[key] = it }
        if (cardId !in list) list.add(cardId)
    }

    private fun promoteLocked(key: String) {
        val list = overflowByKey[key]?.filter { cardsById.containsKey(it) }?.toMutableList()
        if (list.isNullOrEmpty()) {
            keyToCardId.remove(key)
            overflowByKey.remove(key)
            return
        }
        val best = list.maxByOrNull { cardsById[it]?.updatedAt ?: Long.MIN_VALUE } ?: run {
            keyToCardId.remove(key)
            overflowByKey.remove(key)
            return
        }
        keyToCardId[key] = best
        list.remove(best)
        if (list.isEmpty()) overflowByKey.remove(key) else overflowByKey[key] = list
    }

    companion object {
        /** 规范化链接作为索引键：去除跟踪参数并统一域名/路径/参数顺序 */
        fun linkKey(url: String): String {
            val cleaned = QrLinks.cleanUrl(url) ?: url.trim()
            return QrLinks.canonicalKey(cleaned)
        }
    }
}
