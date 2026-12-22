package wolf.astell.namecard

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/** 名片档案本地存储：图片以 JPEG 存在应用私有目录，索引存 cards.json，联系人存 contacts.json */
class CardStore(context: Context) {
    private val dir = File(context.filesDir, "cards").apply { mkdirs() }
    private val indexFile = File(dir, "cards.json")
    private val contactsFile = File(dir, "contacts.json")

    fun list(): List<CardRecord> {
        val records = ArrayList<CardRecord>()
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
                        records.add(
                            CardRecord(
                                id = o.getString("id"),
                                createdAt = created,
                                frontPath = front,
                                backPath = back?.takeIf { File(it).exists() },
                                name = o.optString("name", ""),
                                links = links,
                                updatedAt = o.optLong("updatedAt", created),
                                status = o.optString("status", CardStatus.UNEXPANDED).takeIf { it.isNotBlank() } ?: CardStatus.UNEXPANDED,
                                event = o.optString("event", ""),
                                contactId = o.optString("contactId", ""),
                            ),
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        return migrateContacts(records).sortedByDescending { it.createdAt }
    }

    /** 兼容旧数据：没有联系人归属的旧名片，自动建立独立联系人并回写 contactId */
    private fun migrateContacts(records: List<CardRecord>): List<CardRecord> {
        if (records.all { it.contactId.isNotBlank() }) return records
        val contacts = readContacts().toMutableList()
        val known = contacts.map { it.id }.toMutableSet()
        var cardsChanged = false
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
                        ),
                    )
                    known.add(cid)
                }
                card.copy(contactId = cid)
            }
        }
        if (cardsChanged) {
            writeIndex(updated)
            writeContacts(contacts)
        }
        return updated
    }

    /** 读取全部联系人，最近更新的在前 */
    fun contacts(): List<ContactRecord> = readContacts().sortedByDescending { it.updatedAt }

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
                    out.add(
                        ContactRecord(
                            id = id,
                            name = o.optString("name", ""),
                            createdAt = created,
                            updatedAt = o.optLong("updatedAt", created),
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
            o.put("status", r.status)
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
    fun saveCard(
        front: Bitmap,
        back: Bitmap?,
        name: String,
        links: List<QrLink>,
        contactId: String? = null,
    ): CardRecord {
        val id = UUID.randomUUID().toString()
        val createdAt = System.currentTimeMillis()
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
            status = CardStatus.UNEXPANDED,
            event = "",
            contactId = targetContactId,
        )
        val records = list().toMutableList()
        records.add(0, record)
        writeIndex(records)
        return record
    }

    /** 更新名片信息（昵称、联系信息、状态、所属联系人等），自动刷新最后编辑时间 */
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

    /** 更换正面或背面图片，自动刷新最后编辑时间 */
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
            contacts.removeAll { it.id == target.contactId }
            writeContacts(contacts)
        }
        writeIndex(remaining)
    }

    private fun writeJpeg(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 93, out)
        }
    }
}
