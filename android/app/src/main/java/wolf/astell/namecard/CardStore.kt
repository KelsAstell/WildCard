package wolf.astell.namecard

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** 联系人备份合并导入结果统计 */
data class BackupImportResult(
    val contactsAdded: Int,
    val contactsUpdated: Int,
    val cardsAdded: Int,
    val cardsUpdated: Int,
)

/** 名片档案本地存储：图片以 JPEG 存在应用私有目录，索引存 cards.json，联系人存 contacts.json */
class CardStore(context: Context) {
    private val dir = File(context.filesDir, "cards").apply { mkdirs() }
    private val milestonesDir = File(dir, "milestones").apply { mkdirs() }
    private val indexFile = File(dir, "cards.json")
    private val contactsFile = File(dir, "contacts.json")

    @Synchronized
    fun list(): List<CardRecord> {
        val records = ArrayList<CardRecord>()
        val legacyStatus = HashMap<String, String>()
        try {
            if (indexFile.exists()) {
                val arr = JSONArray(indexFile.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val front = o.optString("front")
                    val back = o.optString("back").takeIf { it.isNotEmpty() }
                    if (front.isNotEmpty() && File(front).exists()) {
                        val links = ArrayList<QrLink>()
                        o.optJSONArray("links")?.let { linkArr ->
                            for (j in 0 until linkArr.length()) {
                                val l = linkArr.optJSONObject(j) ?: continue
                                val url = l.optString("url")
                                if (url.isNotEmpty()) {
                                    links.add(QrLink(l.optString("category", "网页"), url))
                                }
                            }
                        }
                        val created = o.getLong("createdAt")
                        val id = o.getString("id")
                        val legacy = o.optString("status", "").trim()
                        if (legacy.isNotEmpty()) legacyStatus[id] = legacy
                        records.add(
                            CardRecord(
                                id = id,
                                createdAt = created,
                                frontPath = front,
                                backPath = back?.takeIf { File(it).exists() },
                                name = o.optString("name", ""),
                                links = links,
                                updatedAt = o.optLong("updatedAt", created),
                                event = o.optString("event", ""),
                                contactId = o.optString("contactId", ""),
                            ),
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        return migrateContacts(records, legacyStatus).sortedByDescending { it.createdAt }
    }

    /**
     * 兼容旧数据：
     * 1. 没有联系人归属的旧名片，自动建立独立联系人并回写 contactId；
     * 2. 旧版状态存在名片上的，迁移到联系人下（优先保留非“未扩列”的最新状态）。
     */
    private fun migrateContacts(records: List<CardRecord>, legacyStatus: Map<String, String>): List<CardRecord> {
        val contacts = readContacts().toMutableList()
        val known = contacts.map { it.id }.toMutableSet()
        var cardsChanged = false
        var contactsChanged = false
        val updated = records.map { card ->
            if (card.contactId.isNotBlank() && card.contactId in known) {
                card
            } else {
                cardsChanged = true
                val cid = card.contactId.ifBlank { UUID.randomUUID().toString() }
                if (cid !in known) {
                    contacts.add(
                        ContactRecord(
                            id = cid,
                            name = card.name.ifBlank { "未命名联系人" },
                            createdAt = card.createdAt,
                            updatedAt = card.updatedAt,
                            status = legacyStatus[card.id]?.takeIf { it.isNotBlank() } ?: CardStatus.UNEXPANDED,
                        ),
                    )
                    known.add(cid)
                    contactsChanged = true
                }
                card.copy(contactId = cid)
            }
        }
        // 联系人缺少状态时，从旧名片状态中迁移
        val cardsByContact = updated.groupBy { it.contactId }
        for (i in contacts.indices) {
            val contact = contacts[i]
            if (contact.status.isBlank()) {
                val cards = cardsByContact[contact.id].orEmpty()
                val migrated = deriveContactStatus(cards, legacyStatus)
                contacts[i] = contact.copy(status = migrated)
                contactsChanged = true
            }
        }
        if (cardsChanged) writeIndex(updated)
        if (cardsChanged || contactsChanged) writeContacts(contacts)
        return updated
    }

    private fun deriveContactStatus(cards: List<CardRecord>, legacyStatus: Map<String, String>): String {
        if (cards.isEmpty()) return CardStatus.UNEXPANDED
        val nonDefault = cards.filter { card ->
            val s = legacyStatus[card.id]
            !s.isNullOrBlank() && s != CardStatus.UNEXPANDED
        }
        val chosen = (nonDefault.maxByOrNull { it.updatedAt } ?: cards.maxByOrNull { it.updatedAt })
            ?.let { legacyStatus[it.id] }
        return chosen?.takeIf { it.isNotBlank() } ?: CardStatus.UNEXPANDED
    }

    /** 读取全部联系人，最近更新的在前 */
    @Synchronized
    fun contacts(): List<ContactRecord> = readContacts()
        .map { if (it.status.isBlank()) it.copy(status = CardStatus.UNEXPANDED) else it }
        .sortedByDescending { it.updatedAt }

    private fun readContacts(): List<ContactRecord> {
        val out = ArrayList<ContactRecord>()
        try {
            if (contactsFile.exists()) {
                val arr = JSONArray(contactsFile.readText(Charsets.UTF_8))
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isEmpty()) continue
                    val created = o.optLong("createdAt", 0L)
                    val milestones = ArrayList<ContactMilestone>()
                    o.optJSONArray("milestones")?.let { mArr ->
                        for (j in 0 until mArr.length()) {
                            val m = mArr.optJSONObject(j) ?: continue
                            val mid = m.optString("id")
                            if (mid.isEmpty()) continue
                            val image = m.optString("image").takeIf { it.isNotEmpty() && File(it).exists() }
                            milestones.add(
                                ContactMilestone(
                                    id = mid,
                                    title = m.optString("title", ""),
                                    date = m.optLong("date", 0L),
                                    imagePath = image,
                                    kind = m.optString("kind", ContactMilestone.KIND_ANNIVERSARY)
                                        .ifBlank { ContactMilestone.KIND_ANNIVERSARY },
                                    story = m.optString("story", ""),
                                ),
                            )
                        }
                    }
                    out.add(
                        ContactRecord(
                            id = id,
                            name = o.optString("name", ""),
                            createdAt = created,
                            updatedAt = o.optLong("updatedAt", created),
                            status = o.optString("status", "").trim(),
                            expandedAt = o.optLong("expandedAt", 0L).takeIf { it > 0L },
                            milestones = milestones,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun writeContacts(contacts: List<ContactRecord>) {
        val arr = JSONArray()
        for (c in contacts) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("createdAt", c.createdAt)
                    put("updatedAt", c.updatedAt)
                    put("status", c.status.ifBlank { CardStatus.UNEXPANDED })
                    c.expandedAt?.let { put("expandedAt", it) }
                    if (c.milestones.isNotEmpty()) {
                        val mArr = JSONArray()
                        for (m in c.milestones) {
                            mArr.put(
                                JSONObject().apply {
                                    put("id", m.id)
                                    put("title", m.title)
                                    put("date", m.date)
                                    put("kind", m.kind)
                                    if (m.story.isNotEmpty()) put("story", m.story)
                                    m.imagePath?.let { put("image", it) }
                                },
                            )
                        }
                        put("milestones", mArr)
                    }
                },
            )
        }
        val tmp = File(dir, "contacts.json.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (contactsFile.exists()) contactsFile.delete()
        tmp.renameTo(contactsFile)
    }

    private fun writeIndex(records: List<CardRecord>) {
        val arr = JSONArray()
        for (r in records) {
            val o = JSONObject()
            o.put("id", r.id)
            o.put("createdAt", r.createdAt)
            o.put("updatedAt", r.updatedAt)
            if (r.event.isNotEmpty()) o.put("event", r.event)
            o.put("front", r.frontPath)
            if (r.backPath != null) o.put("back", r.backPath)
            o.put("name", r.name)
            if (r.contactId.isNotEmpty()) o.put("contactId", r.contactId)
            if (r.links.isNotEmpty()) {
                val linksArr = JSONArray()
                for (link in r.links) {
                    linksArr.put(JSONObject().apply {
                        put("category", link.category)
                        put("url", link.url)
                    })
                }
                o.put("links", linksArr)
            }
            arr.put(o)
        }
        val tmp = File(dir, "cards.json.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        if (indexFile.exists()) indexFile.delete()
        tmp.renameTo(indexFile)
    }

    /** 保存一张名片（正/背面位图会压缩为 JPEG 落盘），可归入已有联系人，否则新建联系人 */
    @Synchronized
    fun saveCard(
        front: Bitmap,
        back: Bitmap?,
        name: String,
        links: List<QrLink>,
        contactId: String? = null,
        event: String = "",
        createdAt: Long = System.currentTimeMillis(),
    ): CardRecord {
        val id = UUID.randomUUID().toString()
        val frontFile = File(dir, "${id}_front.jpg")
        writeJpeg(front, frontFile)
        var backPath: String? = null
        if (back != null) {
            val backFile = File(dir, "${id}_back.jpg")
            writeJpeg(back, backFile)
            backPath = backFile.absolutePath
        }
        val contacts = readContacts().toMutableList()
        val existingIndex = contactId?.let { cid -> contacts.indexOfFirst { it.id == cid } } ?: -1
        val targetContactId: String
        if (existingIndex >= 0) {
            targetContactId = contacts[existingIndex].id
            contacts[existingIndex] = contacts[existingIndex].copy(updatedAt = createdAt)
        } else {
            targetContactId = UUID.randomUUID().toString()
            contacts.add(
                ContactRecord(
                    id = targetContactId,
                    name = name.ifBlank { "未命名联系人" },
                    createdAt = createdAt,
                    updatedAt = createdAt,
                ),
            )
        }
        writeContacts(contacts)
        val record = CardRecord(
            id = id,
            createdAt = createdAt,
            frontPath = frontFile.absolutePath,
            backPath = backPath,
            name = name,
            links = links,
            updatedAt = createdAt,
            event = event.trim(),
            contactId = targetContactId,
        )
        val records = list().toMutableList()
        records.add(0, record)
        writeIndex(records)
        return record
    }

    /** 更新名片信息（昵称、联系信息、状态、所属联系人等），自动刷新最后编辑时间 */
    @Synchronized
    fun update(card: CardRecord, contactName: String? = null): CardRecord? {
        val records = list().toMutableList()
        val idx = records.indexOfFirst { it.id == card.id }
        if (idx < 0) return null
        val old = records[idx]
        val now = System.currentTimeMillis()
        val contacts = readContacts().toMutableList()
        val trimmedName = contactName?.trim().orEmpty()
        val fallbackName = trimmedName.ifBlank { card.name.ifBlank { "未命名联系人" } }
        // contactId 为空表示“新建联系人”，否则关联到指定联系人
        val targetContactId: String = if (card.contactId.isBlank()) {
            val cid = UUID.randomUUID().toString()
            contacts.add(ContactRecord(id = cid, name = fallbackName, createdAt = now, updatedAt = now))
            cid
        } else {
            val cidx = contacts.indexOfFirst { it.id == card.contactId }
            if (cidx >= 0) {
                val current = contacts[cidx]
                contacts[cidx] = current.copy(
                    name = trimmedName.ifBlank { current.name }.ifBlank { "未命名联系人" },
                    updatedAt = now,
                )
            } else {
                contacts.add(ContactRecord(id = card.contactId, name = fallbackName, createdAt = now, updatedAt = now))
            }
            card.contactId
        }
        // 换绑后清理不再被任何名片引用的旧联系人
        if (old.contactId.isNotBlank() && old.contactId != targetContactId) {
            val stillUsed = records.any { it.id != old.id && it.contactId == old.contactId }
            if (!stillUsed) contacts.removeAll { it.id == old.contactId }
        }
        writeContacts(contacts)
        // 图片只能通过 replaceImage 修改，元数据更新时始终保留原图片路径，避免并发覆盖
        val saved = card.copy(
            createdAt = old.createdAt,
            frontPath = old.frontPath,
            backPath = old.backPath,
            updatedAt = now,
            contactId = targetContactId,
        )
        records[idx] = saved
        writeIndex(records)
        return saved
    }

    /** 新建联系人（WebUI 等入口使用） */
    @Synchronized
    fun addContact(name: String, status: String = CardStatus.UNEXPANDED, expandedAt: Long? = null): ContactRecord {
        val now = System.currentTimeMillis()
        val normalizedStatus = status.trim().ifBlank { CardStatus.UNEXPANDED }
        val record = ContactRecord(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifBlank { "未命名联系人" },
            createdAt = now,
            updatedAt = now,
            status = normalizedStatus,
            expandedAt = expandedAt ?: if (normalizedStatus == CardStatus.EXPANDED) now else null,
        )
        val contacts = readContacts().toMutableList()
        contacts.add(record)
        writeContacts(contacts)
        return record
    }

    /** 更新联系人基础信息（名称/状态/扩列日期），保留名片与纪念日节点 */
    @Synchronized
    fun updateContact(
        contactId: String,
        name: String? = null,
        status: String? = null,
        expandedAt: Long? = null,
        clearExpandedAt: Boolean = false,
    ): ContactRecord? {
        val contacts = readContacts().toMutableList()
        val idx = contacts.indexOfFirst { it.id == contactId }
        if (idx < 0) return null
        val now = System.currentTimeMillis()
        val existing = contacts[idx]
        val newName = name?.trim()?.ifBlank { existing.name } ?: existing.name
        val newStatus = status?.trim()?.ifBlank { CardStatus.UNEXPANDED } ?: existing.status.ifBlank { CardStatus.UNEXPANDED }
        val newExpandedAt = when {
            clearExpandedAt -> null
            expandedAt != null -> expandedAt
            newStatus == CardStatus.EXPANDED && existing.expandedAt == null -> now
            else -> existing.expandedAt
        }
        val saved = existing.copy(
            name = newName.ifBlank { "未命名联系人" },
            status = newStatus,
            expandedAt = newExpandedAt,
            updatedAt = now,
        )
        contacts[idx] = saved
        writeContacts(contacts)
        return saved
    }

    /** 更新联系人的扩列状态，同一联系人的所有名片版本共享 */
    @Synchronized
    fun updateContactStatus(contactId: String, status: String): ContactRecord? {
        val contacts = readContacts().toMutableList()
        val idx = contacts.indexOfFirst { it.id == contactId }
        if (idx < 0) return null
        val now = System.currentTimeMillis()
        val normalized = status.trim().ifBlank { CardStatus.UNEXPANDED }
        val current = contacts[idx]
        // 首次变为“已扩列”时记录成为好友的日期，作为时间线节点
        val expandedAt = current.expandedAt ?: if (normalized == CardStatus.EXPANDED) now else null
        val saved = current.copy(status = normalized, expandedAt = expandedAt, updatedAt = now)
        contacts[idx] = saved
        writeContacts(contacts)
        return saved
    }

    /** 修改“扩列成为好友”日期（时间线节点） */
    @Synchronized
    fun updateContactExpandedAt(contactId: String, timestamp: Long): ContactRecord? {
        val contacts = readContacts().toMutableList()
        val idx = contacts.indexOfFirst { it.id == contactId }
        if (idx < 0) return null
        val saved = contacts[idx].copy(expandedAt = timestamp, updatedAt = System.currentTimeMillis())
        contacts[idx] = saved
        writeContacts(contacts)
        return saved
    }

    /** 给联系人添加时间线节点：自定义纪念日或纪念图片 */
    @Synchronized
    fun addMilestone(
        contactId: String,
        title: String,
        date: Long,
        kind: String,
        image: Bitmap? = null,
        story: String = "",
    ): ContactRecord? {
        val contacts = readContacts().toMutableList()
        val idx = contacts.indexOfFirst { it.id == contactId }
        if (idx < 0) return null
        val id = UUID.randomUUID().toString()
        var imagePath: String? = null
        if (image != null) {
            val file = File(milestonesDir, "${contactId}_${id}.jpg")
            writeJpeg(image, file)
            imagePath = file.absolutePath
        }
        val milestone = ContactMilestone(
            id = id,
            title = title.trim(),
            date = date,
            imagePath = imagePath,
            kind = kind,
            story = story.trim(),
        )
        val current = contacts[idx]
        val saved = current.copy(milestones = current.milestones + milestone, updatedAt = System.currentTimeMillis())
        contacts[idx] = saved
        writeContacts(contacts)
        return saved
    }

    /** 修改自定义纪念日/纪念图片的标题、日期与详情故事；story 为 null 时保留原值 */
    @Synchronized
    fun updateMilestone(contactId: String, milestoneId: String, title: String, date: Long, story: String? = null): ContactRecord? {
        val contacts = readContacts().toMutableList()
        val idx = contacts.indexOfFirst { it.id == contactId }
        if (idx < 0) return null
        val current = contacts[idx]
        val target = current.milestones.firstOrNull { it.id == milestoneId } ?: return null
        val newTitle = title.trim().ifBlank {
            target.title.ifBlank { if (target.kind == ContactMilestone.KIND_PHOTO) "纪念图片" else "纪念日" }
        }
        val saved = current.copy(
            milestones = current.milestones.map {
                if (it.id == milestoneId) {
                    it.copy(title = newTitle, date = date, story = story?.trim() ?: it.story)
                } else it
            },
            updatedAt = System.currentTimeMillis(),
        )
        contacts[idx] = saved
        writeContacts(contacts)
        return saved
    }

    /** 修改某个时间线节点的日期（纪念日/纪念图片） */
    @Synchronized
    fun updateMilestoneDate(contactId: String, milestoneId: String, date: Long): ContactRecord? {
        val contacts = readContacts().toMutableList()
        val idx = contacts.indexOfFirst { it.id == contactId }
        if (idx < 0) return null
        val current = contacts[idx]
        if (current.milestones.none { it.id == milestoneId }) return null
        val saved = current.copy(
            milestones = current.milestones.map { if (it.id == milestoneId) it.copy(date = date) else it },
            updatedAt = System.currentTimeMillis(),
        )
        contacts[idx] = saved
        writeContacts(contacts)
        return saved
    }

    /** 删除自建时间线节点，同时清理纪念图片文件 */
    @Synchronized
    fun deleteMilestone(contactId: String, milestoneId: String): ContactRecord? {
        val contacts = readContacts().toMutableList()
        val idx = contacts.indexOfFirst { it.id == contactId }
        if (idx < 0) return null
        val current = contacts[idx]
        val target = current.milestones.firstOrNull { it.id == milestoneId } ?: return null
        target.imagePath?.let { runCatching { File(it).delete() } }
        val saved = current.copy(
            milestones = current.milestones.filter { it.id != milestoneId },
            updatedAt = System.currentTimeMillis(),
        )
        contacts[idx] = saved
        writeContacts(contacts)
        return saved
    }

    /** 修改单张名片的收录日期（联系人的某张名片时间线节点） */
    @Synchronized
    fun updateCardCreatedAt(cardId: String, createdAt: Long): CardRecord? {
        val records = list().toMutableList()
        val idx = records.indexOfFirst { it.id == cardId }
        if (idx < 0) return null
        val old = records[idx]
        val now = System.currentTimeMillis()
        val saved = old.copy(createdAt = createdAt, updatedAt = now)
        records[idx] = saved
        writeIndex(records)
        if (old.contactId.isNotBlank()) {
            val contacts = readContacts().toMutableList()
            val ci = contacts.indexOfFirst { it.id == old.contactId }
            if (ci >= 0) {
                contacts[ci] = contacts[ci].copy(updatedAt = now)
                writeContacts(contacts)
            }
        }
        return saved
    }

    /** 合并导入联系人/名片备份：按 ID 更新已有记录并追加新记录，图片从临时路径复制到私有目录 */
    @Synchronized
    fun importContactsAndCards(
        importedContacts: List<ContactRecord>,
        importedCards: List<CardRecord>,
    ): BackupImportResult {
        // 先 list() 触发旧数据联系人迁移，再读取最新联系人列表
        val records = list().toMutableList()
        val contacts = readContacts().toMutableList()
        val contactIndex = contacts.withIndex().associate { it.value.id to it.index }.toMutableMap()
        var contactsAdded = 0
        var contactsUpdated = 0

        fun moveMilestoneImage(contactId: String, milestone: ContactMilestone): String? {
            val srcPath = milestone.imagePath ?: return null
            val src = File(srcPath)
            if (!src.exists()) return null
            val target = File(milestonesDir, "${contactId}_${milestone.id}.jpg")
            if (src.canonicalPath != target.canonicalPath) {
                target.parentFile?.mkdirs()
                src.copyTo(target, overwrite = true)
                runCatching { src.delete() }
            }
            return target.absolutePath
        }

        for (imported in importedContacts) {
            val existingIdx = contactIndex[imported.id]
            if (existingIdx == null) {
                val normalized = imported.copy(
                    milestones = imported.milestones.map { m ->
                        val moved = if (m.imagePath != null) moveMilestoneImage(imported.id, m) else null
                        m.copy(imagePath = moved)
                    },
                )
                contacts.add(normalized)
                contactIndex[imported.id] = contacts.size - 1
                contactsAdded++
            } else {
                val existing = contacts[existingIdx]
                val merged = LinkedHashMap<String, ContactMilestone>()
                for (m in existing.milestones) merged[m.id] = m
                for (m in imported.milestones) {
                    val old = merged[m.id]
                    val moved = if (m.imagePath != null) moveMilestoneImage(imported.id, m) else null
                    merged[m.id] = m.copy(imagePath = moved ?: old?.imagePath)
                }
                contacts[existingIdx] = existing.copy(
                    name = imported.name.ifBlank { existing.name },
                    status = imported.status.ifBlank { existing.status },
                    expandedAt = imported.expandedAt ?: existing.expandedAt,
                    updatedAt = maxOf(existing.updatedAt, imported.updatedAt),
                    milestones = merged.values.toList(),
                )
                contactsUpdated++
            }
        }

        val cardIndex = records.withIndex().associate { it.value.id to it.index }.toMutableMap()
        var cardsAdded = 0
        var cardsUpdated = 0
        for (imported in importedCards) {
            val frontTarget = File(dir, "${imported.id}_front.jpg")
            val srcFront = imported.frontPath.takeIf { it.isNotBlank() }?.let { File(it) }
            if (srcFront != null && srcFront.exists() && srcFront.canonicalPath != frontTarget.canonicalPath) {
                srcFront.copyTo(frontTarget, overwrite = true)
                runCatching { srcFront.delete() }
            }
            val backTarget = File(dir, "${imported.id}_back.jpg")
            val srcBack = imported.backPath?.takeIf { it.isNotBlank() }?.let { File(it) }
            var importedBackPath: String? = null
            if (srcBack != null && srcBack.exists()) {
                if (srcBack.canonicalPath != backTarget.canonicalPath) {
                    srcBack.copyTo(backTarget, overwrite = true)
                    runCatching { srcBack.delete() }
                }
                importedBackPath = backTarget.absolutePath
            }
            val existingIdx = cardIndex[imported.id]
            if (existingIdx == null) {
                if (!frontTarget.exists()) continue
                val record = imported.copy(frontPath = frontTarget.absolutePath, backPath = importedBackPath)
                records.add(record)
                cardIndex[imported.id] = records.size - 1
                cardsAdded++
            } else {
                val existing = records[existingIdx]
                records[existingIdx] = imported.copy(
                    frontPath = if (frontTarget.exists()) frontTarget.absolutePath else existing.frontPath,
                    backPath = importedBackPath ?: existing.backPath?.takeIf { File(it).exists() },
                )
                cardsUpdated++
            }
        }

        // 名片关联的联系人不存在时补齐，避免出现孤立名片
        for (i in records.indices) {
            val card = records[i]
            if (card.contactId.isNotBlank() && contactIndex.containsKey(card.contactId)) continue
            val cid = card.contactId.ifBlank { UUID.randomUUID().toString() }
            if (!contactIndex.containsKey(cid)) {
                contacts.add(
                    ContactRecord(
                        id = cid,
                        name = card.name.ifBlank { "未命名联系人" },
                        createdAt = card.createdAt,
                        updatedAt = card.updatedAt,
                    ),
                )
                contactIndex[cid] = contacts.size - 1
                contactsAdded++
            }
            if (card.contactId != cid) records[i] = card.copy(contactId = cid)
        }

        writeContacts(contacts)
        writeIndex(records)
        return BackupImportResult(contactsAdded, contactsUpdated, cardsAdded, cardsUpdated)
    }

    /** 更换正面或背面图片，自动刷新最后编辑时间 */
    @Synchronized
    fun replaceImage(id: String, side: Side, bitmap: Bitmap): CardRecord? {
        val records = list().toMutableList()
        val idx = records.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val old = records[idx]
        val targetPath = when (side) {
            Side.FRONT -> old.frontPath
            Side.BACK -> old.backPath ?: File(dir, "${id}_back.jpg").absolutePath
        }
        writeJpeg(bitmap, File(targetPath))
        val saved = old.copy(
            backPath = if (side == Side.BACK) targetPath else old.backPath,
            updatedAt = System.currentTimeMillis(),
        )
        records[idx] = saved
        writeIndex(records)
        return saved
    }

    @Synchronized
    fun delete(id: String) {
        val records = list()
        val target = records.firstOrNull { it.id == id }
        if (target != null) {
            runCatching { File(target.frontPath).delete() }
            target.backPath?.let { runCatching { File(it).delete() } }
        }
        val remaining = records.filter { it.id != id }
        if (target != null && target.contactId.isNotBlank() && remaining.none { it.contactId == target.contactId }) {
            val contacts = readContacts().toMutableList()
            val removed = contacts.firstOrNull { it.id == target.contactId }
            contacts.removeAll { it.id == target.contactId }
            writeContacts(contacts)
            removed?.milestones?.forEach { m -> m.imagePath?.let { runCatching { File(it).delete() } } }
        }
        writeIndex(remaining)
    }

    private fun writeJpeg(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 93, out)
        }
    }
}
