package wolf.astell.namecard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 联系人数据导入/导出：打包为 ZIP（backup.json + 图片）。
 * 导出内容包含全部联系人、名片正反面图片、联系信息、扩列日期、时间线纪念日与纪念图片。
 */
object ContactBackup {
    const val MIME_TYPE = "application/zip"
    private const val ENTRY_JSON = "backup.json"
    private const val VERSION = 1
    private const val MAX_JSON_BYTES = 20 * 1024 * 1024

    data class ExportResult(val contactCount: Int, val cardCount: Int, val imageCount: Int)

    data class ImportResult(
        val contactCount: Int,
        val cardCount: Int,
        val merge: BackupImportResult,
    )

    fun suggestedFileName(timestamp: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date(timestamp))
        return "WildCard联系人备份-$stamp.zip"
    }

    /** 将当前联系人/名片/图片写入 ZIP 输出流 */
    fun exportTo(store: CardStore, output: OutputStream): ExportResult {
        val cards = store.list()
        val contacts = store.contacts()
        val images = ArrayList<Pair<String, File>>()

        val contactsArr = JSONArray()
        for (c in contacts) {
            val milestonesArr = JSONArray()
            for (m in c.milestones) {
                val mo = JSONObject().apply {
                    put("id", m.id)
                    put("title", m.title)
                    put("date", m.date)
                    put("kind", m.kind)
                    if (m.story.isNotEmpty()) put("story", m.story)
                }
                val imageFile = m.imagePath?.let { File(it) }
                if (imageFile != null && imageFile.exists() && imageFile.canRead()) {
                    val entry = "images/milestones/${safeName(c.id)}_${safeName(m.id)}.jpg"
                    mo.put("image", entry)
                    images.add(entry to imageFile)
                }
                milestonesArr.put(mo)
            }
            contactsArr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("createdAt", c.createdAt)
                    put("updatedAt", c.updatedAt)
                    put("status", c.status)
                    c.expandedAt?.let { put("expandedAt", it) }
                    if (milestonesArr.length() > 0) put("milestones", milestonesArr)
                },
            )
        }

        val cardsArr = JSONArray()
        for (card in cards) {
            val co = JSONObject().apply {
                put("id", card.id)
                put("createdAt", card.createdAt)
                put("updatedAt", card.updatedAt)
                if (card.event.isNotEmpty()) put("event", card.event)
                put("name", card.name)
                if (card.contactId.isNotEmpty()) put("contactId", card.contactId)
            }
            val frontFile = File(card.frontPath)
            if (frontFile.exists() && frontFile.canRead()) {
                val entry = "images/cards/${safeName(card.id)}_front.jpg"
                co.put("front", entry)
                images.add(entry to frontFile)
            }
            val backFile = card.backPath?.let { File(it) }
            if (backFile != null && backFile.exists() && backFile.canRead()) {
                val entry = "images/cards/${safeName(card.id)}_back.jpg"
                co.put("back", entry)
                images.add(entry to backFile)
            }
            if (card.links.isNotEmpty()) {
                val linksArr = JSONArray()
                for (link in card.links) {
                    linksArr.put(
                        JSONObject().apply {
                            put("category", link.category)
                            put("url", link.url)
                        },
                    )
                }
                co.put("links", linksArr)
            }
            cardsArr.put(co)
        }

        val root = JSONObject().apply {
            put("app", "WildCard")
            put("version", VERSION)
            put("exportedAt", System.currentTimeMillis())
            put("contacts", contactsArr)
            put("cards", cardsArr)
        }

        ZipOutputStream(BufferedOutputStream(output)).use { zip ->
            zip.putNextEntry(ZipEntry(ENTRY_JSON))
            zip.write(root.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((entryName, file) in images) {
                zip.putNextEntry(ZipEntry(entryName))
                FileInputStream(file).use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
            zip.finish()
        }
        return ExportResult(contacts.size, cards.size, images.size)
    }

    /** 从 ZIP 备份流中读取并合并导入联系人/名片数据 */
    fun importFrom(context: Context, store: CardStore, input: InputStream): ImportResult {
        val tmpDir = File(context.cacheDir, "contact_import").apply {
            deleteRecursively()
            mkdirs()
        }
        val basePath = tmpDir.canonicalPath + File.separator
        var jsonText: String? = null
        try {
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    if (entry.isDirectory) {
                        zip.closeEntry()
                        continue
                    }
                    if (name == ENTRY_JSON) {
                        val bytes = zip.readBytes()
                        if (bytes.size > MAX_JSON_BYTES) {
                            throw IllegalArgumentException("备份文件中的索引数据过大")
                        }
                        jsonText = String(bytes, Charsets.UTF_8)
                    } else if (name.startsWith("images/") && !name.contains("..")) {
                        val dest = File(tmpDir, name).canonicalFile
                        if (!dest.path.startsWith(basePath)) {
                            zip.closeEntry()
                            continue
                        }
                        dest.parentFile?.mkdirs()
                        dest.outputStream().use { out -> zip.copyTo(out) }
                    }
                    zip.closeEntry()
                }
            }
            val text = jsonText ?: throw IllegalArgumentException("备份文件中缺少 backup.json")
            val root = JSONObject(text)
            val version = root.optInt("version", 1)
            if (version > VERSION) throw IllegalArgumentException("备份文件版本过高，请升级应用后再导入")

            fun resolveImage(relative: String?): String? {
                if (relative.isNullOrBlank() || relative.contains("..")) return null
                val file = File(tmpDir, relative)
                return if (file.exists()) file.absolutePath else null
            }

            val contacts = ArrayList<ContactRecord>()
            val contactsArr = root.optJSONArray("contacts") ?: JSONArray()
            for (i in 0 until contactsArr.length()) {
                val o = contactsArr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isEmpty()) continue
                val milestones = ArrayList<ContactMilestone>()
                o.optJSONArray("milestones")?.let { mArr ->
                    for (j in 0 until mArr.length()) {
                        val m = mArr.optJSONObject(j) ?: continue
                        val mid = m.optString("id")
                        if (mid.isEmpty()) continue
                        milestones.add(
                            ContactMilestone(
                                id = mid,
                                title = m.optString("title", ""),
                                date = m.optLong("date", 0L),
                                imagePath = resolveImage(m.optString("image")),
                                kind = m.optString("kind", ContactMilestone.KIND_ANNIVERSARY)
                                    .ifBlank { ContactMilestone.KIND_ANNIVERSARY },
                                story = m.optString("story", ""),
                            ),
                        )
                    }
                }
                val created = o.optLong("createdAt", 0L)
                contacts.add(
                    ContactRecord(
                        id = id,
                        name = o.optString("name", ""),
                        createdAt = created,
                        updatedAt = o.optLong("updatedAt", created),
                        status = o.optString("status", "").trim().ifBlank { CardStatus.UNEXPANDED },
                        expandedAt = o.optLong("expandedAt", 0L).takeIf { it > 0L },
                        milestones = milestones,
                    ),
                )
            }

            val cards = ArrayList<CardRecord>()
            val cardsArr = root.optJSONArray("cards") ?: JSONArray()
            for (i in 0 until cardsArr.length()) {
                val o = cardsArr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isEmpty()) continue
                val front = resolveImage(o.optString("front")) ?: continue
                val back = resolveImage(o.optString("back"))
                val links = ArrayList<QrLink>()
                o.optJSONArray("links")?.let { linkArr ->
                    for (j in 0 until linkArr.length()) {
                        val l = linkArr.optJSONObject(j) ?: continue
                        val url = l.optString("url")
                        if (url.isNotEmpty()) links.add(QrLink(l.optString("category", "网页"), url))
                    }
                }
                val created = o.optLong("createdAt", 0L)
                cards.add(
                    CardRecord(
                        id = id,
                        createdAt = created,
                        frontPath = front,
                        backPath = back,
                        name = o.optString("name", ""),
                        links = links,
                        updatedAt = o.optLong("updatedAt", created),
                        event = o.optString("event", ""),
                        contactId = o.optString("contactId", ""),
                    ),
                )
            }

            val merge = store.importContactsAndCards(contacts, cards)
            return ImportResult(contacts.size, cards.size, merge)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    private fun safeName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").ifBlank { "item" }
}
