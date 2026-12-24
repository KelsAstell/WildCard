package wolf.astell.namecard

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

data class WebUiStatus(
    val running: Boolean,
    val bindHost: String? = null,
    val port: Int = 0,
    val accessUrl: String? = null,
    val error: String? = null,
)

/**
 * 纯 Java Socket 实现的局域网 WebUI 服务：
 * - 静态页面与内置接口文档（/、/docs）
 * - 需要访问密码鉴权的 REST API（/api 下的接口）
 * - 只支持图片上传（base64 / data URL），不提供拍照
 */
class WebUiServer(
    private val context: Context,
    private val store: CardStore,
    private val onDataChanged: () -> Unit,
) {
    companion object {
        private const val TAG = "WildCardWebUi"
        private const val MAX_BODY = 30 * 1024 * 1024
        private const val MAX_HEADER_LINE = 8192
        private const val MAX_IMAGE_SIDE = 2400
        private const val QR_IMAGE_MAX_SIDE = 1600
        private const val JSON_TYPE = "application/json; charset=utf-8"
    }

    private class HttpError(val status: Int, message: String) : Exception(message)

    private data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: ByteArray,
    ) {
        val bodyText: String get() = String(body, Charsets.UTF_8)
    }

    @Volatile
    private var running = false

    @Volatile
    private var config: WebUiConfig? = null

    @Volatile
    private var bindHost: String? = null

    @Volatile
    private var accessUrl: String? = null

    @Volatile
    private var lastError: String? = null

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var executor: ExecutorService? = null

    fun status(): WebUiStatus = WebUiStatus(
        running = running,
        bindHost = bindHost,
        port = config?.port ?: 0,
        accessUrl = accessUrl,
        error = lastError,
    )

    @Synchronized
    fun start(cfg: WebUiConfig, lanIp: String?): WebUiStatus {
        stopLocked()
        config = cfg
        lastError = null
        if (!cfg.enabled) return status()
        if (cfg.password.isBlank()) {
            lastError = "请先设置访问密码"
            return status()
        }
        if (cfg.port !in WebUiConfig.MIN_PORT..WebUiConfig.MAX_PORT) {
            lastError = "端口号需在 ${WebUiConfig.MIN_PORT} - ${WebUiConfig.MAX_PORT} 之间"
            return status()
        }
        val host = if (cfg.bindAll) "0.0.0.0" else (lanIp ?: "127.0.0.1")
        var socket: ServerSocket? = null
        try {
            val addr = InetAddress.getByName(host)
            socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(addr, cfg.port), 50)
            serverSocket = socket
            bindHost = host
            val displayHost = if (host == "0.0.0.0" || host == "127.0.0.1") (lanIp ?: "127.0.0.1") else host
            accessUrl = "http://$displayHost:${cfg.port}"
            executor = Executors.newCachedThreadPool { r ->
                Thread(r, "WebUiHttp").apply { isDaemon = true }
            }
            running = true
            val ss = socket
            acceptThread = Thread({ acceptLoop(ss) }, "WebUiAccept").apply {
                isDaemon = true
                start()
            }
            Log.i(TAG, "WebUI started on $host:${cfg.port}")
        } catch (e: Exception) {
            running = false
            lastError = when (e) {
                is java.net.BindException -> "无法监听 $host:${cfg.port}（端口可能已被占用）"
                else -> "启动失败：${e.message ?: e.javaClass.simpleName}"
            }
            Log.w(TAG, "start failed", e)
            runCatching { socket?.close() }
            serverSocket = null
            bindHost = null
            accessUrl = null
        }
        return status()
    }

    @Synchronized
    fun stop() {
        stopLocked()
    }

    private fun stopLocked() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        executor?.shutdownNow()
        executor = null
        bindHost = null
        accessUrl = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: Exception) {
                if (running) Log.w(TAG, "accept failed", e)
                break
            }
            try {
                executor?.execute { handleClient(client) }
            } catch (_: Exception) {
                runCatching { client.close() }
            }
        }
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 15000
            val input = BufferedInputStream(client.getInputStream())
            val output = BufferedOutputStream(client.getOutputStream())
            val request = try {
                readRequest(input, output)
            } catch (e: HttpError) {
                sendError(output, e.status, e.message ?: "请求错误")
                output.flush()
                return
            }
            if (request == null) {
                sendError(output, 400, "请求格式不正确")
                output.flush()
                return
            }
            try {
                route(request, output)
            } catch (e: HttpError) {
                sendError(output, e.status, e.message ?: "请求错误")
            } catch (e: Exception) {
                Log.e(TAG, "request failed: ${request.method} ${request.path}", e)
                sendError(output, 500, "服务器内部错误")
            }
            output.flush()
        } catch (_: Exception) {
        } finally {
            runCatching { client.close() }
        }
    }

    private fun readRequest(input: InputStream, output: OutputStream): HttpRequest? {
        val first = readLine(input) ?: return null
        val parts = first.split(" ").filter { it.isNotEmpty() }
        if (parts.size < 2) throw HttpError(400, "请求行格式不正确")
        val method = parts[0].uppercase()
        val target = parts[1]
        val headers = HashMap<String, String>()
        var headerCount = 0
        while (true) {
            val line = readLine(input) ?: throw HttpError(400, "请求头不完整")
            if (line.isEmpty()) break
            if (++headerCount > 100) throw HttpError(400, "请求头过多")
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val key = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers[key] = value
        }
        val contentLength = headers["content-length"]?.trim()?.toLongOrNull() ?: 0L
        if (contentLength > MAX_BODY) throw HttpError(413, "请求体过大")
        if (headers["expect"]?.contains("100-continue", ignoreCase = true) == true && contentLength > 0) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII))
            output.flush()
        }
        val body = if (contentLength > 0) readBytes(input, contentLength.toInt()) else ByteArray(0)
        val qIndex = target.indexOf('?')
        val rawPath = if (qIndex >= 0) target.substring(0, qIndex) else target
        return HttpRequest(method, rawPath, headers, body)
    }

    private fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString("UTF-8")
            }
            if (b == '\n'.code) return out.toString("UTF-8").trimEnd('\r')
            out.write(b)
            if (out.size() > MAX_HEADER_LINE) throw HttpError(400, "请求头过长")
        }
    }

    private fun readBytes(input: InputStream, length: Int): ByteArray {
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(data, offset, length - offset)
            if (n <= 0) throw HttpError(400, "请求体不完整")
            offset += n
        }
        return data
    }

    private fun route(req: HttpRequest, output: OutputStream) {
        if (req.method == "GET") {
            when (req.path) {
                "/", "/index.html" -> {
                    sendAsset(output, "webui/index.html", "text/html; charset=utf-8")
                    return
                }
                "/style.css" -> {
                    sendAsset(output, "webui/style.css", "text/css; charset=utf-8")
                    return
                }
                "/app.js" -> {
                    sendAsset(output, "webui/app.js", "application/javascript; charset=utf-8")
                    return
                }
                "/motion.js" -> {
                    sendAsset(output, "webui/motion.js", "application/javascript; charset=utf-8")
                    return
                }
                "/docs", "/docs.html" -> {
                    sendAsset(output, "webui/docs.html", "text/html; charset=utf-8")
                    return
                }
                "/logo.png", "/favicon.ico" -> {
                    sendAsset(output, "webui/logo.png", "image/png")
                    return
                }
                "/pc_background.png" -> {
                    sendAsset(output, "webui/pc_background.png", "image/png")
                    return
                }
            }
        }
        if (req.path.startsWith("/api/")) {
            val cfg = config
            if (cfg == null || !running) throw HttpError(503, "WebUI 服务未运行")
            if (!isAuthorized(req, cfg.password)) throw HttpError(401, "未授权：请提供正确的访问密码")
            routeApi(req, output)
            return
        }
        throw HttpError(404, "未找到资源")
    }

    private fun isAuthorized(req: HttpRequest, password: String): Boolean {
        if (password.isEmpty()) return false
        val auth = req.headers["authorization"]
        if (auth != null && auth.startsWith("Bearer ", ignoreCase = true)) {
            val token = auth.substring(7).trim()
            if (secureEquals(token, password)) return true
        }
        val headerPw = req.headers["x-access-password"]?.trim()
        return headerPw != null && secureEquals(headerPw, password)
    }

    private fun secureEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    private fun routeApi(req: HttpRequest, output: OutputStream) {
        val raw = req.path.removePrefix("/api/")
        val segs = raw.split("/").filter { it.isNotEmpty() }.map { decode(it) }
        if (segs.isEmpty()) throw HttpError(404, "接口不存在")
        when (segs[0]) {
            "contacts" -> routeContactsApi(req, output, segs)
            "cards" -> routeCardsApi(req, output, segs)
            "qr" -> routeQrApi(req, output, segs)
            "device" -> {
                if (req.method != "GET" || segs.size != 1) throw HttpError(405, "请求方法不支持")
                sendJson(output, 200, deviceJson())
            }
            else -> throw HttpError(404, "接口不存在")
        }
    }

    private fun deviceJson(): JSONObject {
        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batteryLevel = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val batteryStatus = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = batteryStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            batteryStatus == BatteryManager.BATTERY_STATUS_FULL

        val storageStat = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
        val storageTotal = storageStat?.let { it.blockCountLong * it.blockSizeLong } ?: 0L
        val storageFree = storageStat?.let { it.availableBlocksLong * it.blockSizeLong } ?: 0L

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { activityManager?.getMemoryInfo(memInfo) }
        val ramTotal = memInfo.totalMem
        val ramAvail = memInfo.availMem

        val appVersion = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "1.0"

        val st = status()
        val battery = JSONObject().apply {
            put("level", batteryLevel)
            put("charging", charging)
        }
        val storage = JSONObject().apply {
            put("total", storageTotal)
            put("free", storageFree)
            put("used", (storageTotal - storageFree).coerceAtLeast(0L))
        }
        val ram = JSONObject().apply {
            put("total", ramTotal)
            put("available", ramAvail)
            put("used", (ramTotal - ramAvail).coerceAtLeast(0L))
        }
        val connection = JSONObject().apply {
            put("running", st.running)
            put("url", st.accessUrl ?: JSONObject.NULL)
            put("bindHost", st.bindHost ?: JSONObject.NULL)
            put("port", st.port)
            put("bindAll", config?.bindAll ?: false)
        }
        val system = JSONObject().apply {
            put("manufacturer", Build.MANUFACTURER)
            put("model", Build.MODEL)
            put("device", Build.DEVICE)
            put("android", Build.VERSION.RELEASE)
            put("sdk", Build.VERSION.SDK_INT)
            put("uptimeMs", SystemClock.elapsedRealtime())
            put("appVersion", appVersion)
        }
        return JSONObject().apply {
            put("battery", battery)
            put("storage", storage)
            put("ram", ram)
            put("connection", connection)
            put("system", system)
            put("serverTime", System.currentTimeMillis())
        }
    }

    private fun routeContactsApi(req: HttpRequest, output: OutputStream, segs: List<String>) {
        when {
            segs.size == 1 -> when (req.method) {
                "GET" -> {
                    val cards = store.list()
                    val arr = JSONArray()
                    for (c in store.contacts()) arr.put(contactSummaryJson(c, cards))
                    sendJson(output, 200, arr)
                }

                "POST" -> {
                    val body = parseJsonBody(req)
                    val name = body.optString("name", "").trim()
                    if (name.isEmpty()) throw HttpError(400, "缺少联系人名称 name")
                    val status = body.optString("status", CardStatus.UNEXPANDED).trim().ifBlank { CardStatus.UNEXPANDED }
                    val expandedAt = optionalTimestamp(body, "expandedAt")
                    val saved = store.addContact(name, status, expandedAt)
                    onDataChanged()
                    sendJson(output, 201, contactDetailJson(saved, store.list()))
                }

                else -> throw HttpError(405, "请求方法不支持")
            }

            segs.size == 2 -> when (req.method) {
                "GET" -> {
                    val contact = store.contacts().firstOrNull { it.id == segs[1] } ?: throw HttpError(404, "联系人不存在")
                    sendJson(output, 200, contactDetailJson(contact, store.list()))
                }

                "PUT" -> {
                    val body = parseJsonBody(req)
                    var name: String? = null
                    if (body.has("name")) {
                        name = body.optString("name", "").trim()
                        if (name.isEmpty()) throw HttpError(400, "联系人名称不能为空")
                    }
                    val status = if (body.has("status")) body.optString("status", "").trim() else null
                    var expandedAt: Long? = null
                    var clearExpandedAt = false
                    if (body.has("expandedAt")) {
                        val raw = body.opt("expandedAt")
                        if (raw == null || raw == JSONObject.NULL || (raw is String && raw.trim().isEmpty())) {
                            clearExpandedAt = true
                        } else {
                            val ts = parseTimestamp(raw) ?: throw HttpError(400, "expandedAt 必须是毫秒时间戳")
                            if (ts <= 0L) clearExpandedAt = true else expandedAt = ts
                        }
                    }
                    val saved = store.updateContact(segs[1], name, status, expandedAt, clearExpandedAt)
                        ?: throw HttpError(404, "联系人不存在")
                    onDataChanged()
                    sendJson(output, 200, contactDetailJson(saved, store.list()))
                }

                else -> throw HttpError(405, "请求方法不支持")
            }

            segs.size == 3 && segs[2] == "milestones" -> {
                if (req.method != "POST") throw HttpError(405, "请求方法不支持")
                val contactId = segs[1]
                val body = parseJsonBody(req)
                val kindRaw = body.optString("kind", ContactMilestone.KIND_ANNIVERSARY).trim().lowercase()
                val kind = when (kindRaw) {
                    ContactMilestone.KIND_ANNIVERSARY, "" -> ContactMilestone.KIND_ANNIVERSARY
                    ContactMilestone.KIND_PHOTO -> ContactMilestone.KIND_PHOTO
                    else -> throw HttpError(400, "kind 仅支持 anniversary 或 photo")
                }
                val date = requiredTimestamp(body, "date", "缺少节点日期 date")
                val title = body.optString("title", "").trim().ifBlank {
                    if (kind == ContactMilestone.KIND_PHOTO) "纪念图片" else "纪念日"
                }
                val story = body.optString("story", "").trim()
                val imageRaw = body.optString("imageBase64", "").trim()
                var bmp: Bitmap? = null
                if (imageRaw.isNotEmpty()) bmp = decodeImage(imageRaw, "纪念图片")
                if (kind == ContactMilestone.KIND_PHOTO && bmp == null) {
                    throw HttpError(400, "纪念图片节点需要上传 imageBase64")
                }
                val saved = try {
                    store.addMilestone(contactId, title, date, kind, bmp, story) ?: throw HttpError(404, "联系人不存在")
                } finally {
                    runCatching { bmp?.recycle() }
                }
                onDataChanged()
                sendJson(output, 201, contactDetailJson(saved, store.list()))
            }

            segs.size == 4 && segs[2] == "milestones" -> {
                val contactId = segs[1]
                val mid = segs[3]
                when (req.method) {
                    "PUT" -> {
                        val body = parseJsonBody(req)
                        val contact = store.contacts().firstOrNull { it.id == contactId } ?: throw HttpError(404, "联系人不存在")
                        val existing = contact.milestones.firstOrNull { it.id == mid } ?: throw HttpError(404, "时间线节点不存在")
                        val title = if (body.has("title")) body.optString("title", "").trim() else existing.title
                        val date = if (body.has("date")) requiredTimestamp(body, "date", "date 必须是毫秒时间戳") else existing.date
                        val story = if (body.has("story")) body.optString("story", "").trim() else null
                        val saved = store.updateMilestone(contactId, mid, title, date, story) ?: throw HttpError(404, "时间线节点不存在")
                        onDataChanged()
                        sendJson(output, 200, contactDetailJson(saved, store.list()))
                    }

                    "DELETE" -> {
                        val saved = store.deleteMilestone(contactId, mid) ?: throw HttpError(404, "时间线节点不存在")
                        onDataChanged()
                        sendJson(output, 200, contactDetailJson(saved, store.list()))
                    }

                    else -> throw HttpError(405, "请求方法不支持")
                }
            }

            segs.size == 5 && segs[2] == "milestones" && segs[4] == "image" -> {
                if (req.method != "GET") throw HttpError(405, "请求方法不支持")
                val contact = store.contacts().firstOrNull { it.id == segs[1] } ?: throw HttpError(404, "联系人不存在")
                val m = contact.milestones.firstOrNull { it.id == segs[3] } ?: throw HttpError(404, "时间线节点不存在")
                val file = m.imagePath?.let { File(it) }
                if (file == null || !file.exists()) throw HttpError(404, "该节点没有纪念图片")
                sendResponse(output, 200, "image/jpeg", file.readBytes(), mapOf("Cache-Control" to "private, max-age=60"))
            }

            else -> throw HttpError(404, "接口不存在")
        }
    }

    private fun routeCardsApi(req: HttpRequest, output: OutputStream, segs: List<String>) {
        when {
            segs.size == 1 -> when (req.method) {
                "GET" -> {
                    val contactsById = store.contacts().associate { it.id to it.name }
                    val arr = JSONArray()
                    for (card in store.list()) arr.put(cardJson(card, contactsById))
                    sendJson(output, 200, arr)
                }

                "POST" -> {
                    val body = parseJsonBody(req)
                    val name = body.optString("name", "").trim()
                    if (name.isEmpty()) throw HttpError(400, "缺少名片昵称 name")
                    val event = body.optString("event", "").trim()
                    val createdAt = if (body.has("createdAt") && !body.isNull("createdAt")) {
                        requiredTimestamp(body, "createdAt", "createdAt 必须是毫秒时间戳")
                    } else {
                        System.currentTimeMillis()
                    }
                    val links = parseLinks(body.optJSONArray("links"))
                    val frontRaw = body.optString("frontImageBase64", "").trim()
                    if (frontRaw.isEmpty()) throw HttpError(400, "缺少正面图片 frontImageBase64")
                    val front = decodeImage(frontRaw, "正面图片")
                    val backRaw = body.optString("backImageBase64", "").trim()
                    val back = if (backRaw.isEmpty()) null else try {
                        decodeImage(backRaw, "背面图片")
                    } catch (e: HttpError) {
                        runCatching { front.recycle() }
                        throw e
                    }
                    val rawContactId = body.optString("contactId", "").trim()
                    val contactName = body.optString("contactName", "").trim()
                    val saved = try {
                        synchronized(store) {
                            var targetContactId: String? = null
                            if (rawContactId.isNotEmpty()) {
                                if (store.contacts().none { it.id == rawContactId }) throw HttpError(404, "指定的联系人不存在")
                                targetContactId = rawContactId
                            } else if (contactName.isNotEmpty()) {
                                targetContactId = store.addContact(contactName).id
                            }
                            store.saveCard(front, back, name, links, targetContactId, event, createdAt)
                        }
                    } finally {
                        runCatching { front.recycle() }
                        runCatching { back?.recycle() }
                    }
                    onDataChanged()
                    val contactsById = store.contacts().associate { it.id to it.name }
                    sendJson(output, 201, cardJson(saved, contactsById))
                }

                else -> throw HttpError(405, "请求方法不支持")
            }

            segs.size == 2 -> when (req.method) {
                "GET" -> {
                    val card = store.list().firstOrNull { it.id == segs[1] } ?: throw HttpError(404, "名片不存在")
                    val contactsById = store.contacts().associate { it.id to it.name }
                    sendJson(output, 200, cardJson(card, contactsById))
                }

                "PUT" -> {
                    val id = segs[1]
                    val body = parseJsonBody(req)
                    // 先校验并解码图片，避免图片非法时元数据已被部分修改
                    val frontRaw = body.optString("frontImageBase64", "").trim()
                    val backRaw = body.optString("backImageBase64", "").trim()
                    var frontBmp: Bitmap? = null
                    var backBmp: Bitmap? = null
                    try {
                        if (frontRaw.isNotEmpty()) frontBmp = decodeImage(frontRaw, "正面图片")
                        if (backRaw.isNotEmpty()) backBmp = decodeImage(backRaw, "背面图片")
                    } catch (e: HttpError) {
                        runCatching { frontBmp?.recycle() }
                        runCatching { backBmp?.recycle() }
                        throw e
                    }
                    val saved = try {
                        synchronized(store) {
                            val existing = store.list().firstOrNull { it.id == id } ?: throw HttpError(404, "名片不存在")
                            val name = if (body.has("name")) {
                                val n = body.optString("name", "").trim()
                                if (n.isEmpty()) throw HttpError(400, "名片昵称不能为空")
                                n
                            } else existing.name
                            val event = if (body.has("event")) body.optString("event", "").trim() else existing.event
                            val links = if (body.has("links")) parseLinks(body.optJSONArray("links")) else existing.links
                            val contactId = if (body.has("contactId")) body.optString("contactId", "").trim() else existing.contactId
                            val contactName = if (body.has("contactName")) body.optString("contactName", "").trim() else ""
                            if (contactId.isNotEmpty() && contactId != existing.contactId && store.contacts().none { it.id == contactId }) {
                                throw HttpError(404, "指定的联系人不存在")
                            }
                            val desired = existing.copy(name = name, event = event, links = links, contactId = contactId)
                            var current = store.update(desired, contactName = contactName.takeIf { it.isNotEmpty() }) ?: existing
                            if (body.has("createdAt")) {
                                val ts = requiredTimestamp(body, "createdAt", "createdAt 必须是毫秒时间戳")
                                current = store.updateCardCreatedAt(id, ts) ?: current
                            }
                            val fb = frontBmp
                            if (fb != null) current = store.replaceImage(id, Side.FRONT, fb) ?: current
                            val bb = backBmp
                            if (bb != null) current = store.replaceImage(id, Side.BACK, bb) ?: current
                            current
                        }
                    } finally {
                        runCatching { frontBmp?.recycle() }
                        runCatching { backBmp?.recycle() }
                    }
                    onDataChanged()
                    val contactsById = store.contacts().associate { it.id to it.name }
                    sendJson(output, 200, cardJson(saved, contactsById))
                }

                else -> throw HttpError(405, "请求方法不支持")
            }

            segs.size == 3 && req.method == "GET" && (segs[2] == "front" || segs[2] == "back") -> {
                val card = store.list().firstOrNull { it.id == segs[1] } ?: throw HttpError(404, "名片不存在")
                val path = if (segs[2] == "front") card.frontPath else card.backPath
                val file = path?.let { File(it) }
                if (file == null || !file.exists()) {
                    throw HttpError(404, if (segs[2] == "front") "正面图片不存在" else "背面图片不存在")
                }
                sendResponse(output, 200, "image/jpeg", file.readBytes(), mapOf("Cache-Control" to "private, max-age=60"))
            }

            else -> throw HttpError(404, "接口不存在")
        }
    }

    private fun routeQrApi(req: HttpRequest, output: OutputStream, segs: List<String>) {
        if (segs.size != 2 || segs[1] != "detect") throw HttpError(404, "接口不存在")
        if (req.method != "POST") throw HttpError(405, "请求方法不支持")
        val body = parseJsonBody(req)
        val raw = body.optString("imageBase64", "").trim()
        if (raw.isEmpty()) throw HttpError(400, "缺少图片 imageBase64")
        val mode = body.optString("mode", "auto").trim().lowercase().ifBlank { "auto" }
        if (mode != "auto" && mode != "point" && mode != "rect") {
            throw HttpError(400, "mode 仅支持 auto / point / rect")
        }
        val bitmap = decodeImage(raw, "图片", QR_IMAGE_MAX_SIDE)
        try {
            val w = bitmap.width
            val h = bitmap.height
            val hits: List<QrHit> = when (mode) {
                "point" -> {
                    val x = normalizedValue(body, "x").toFloat()
                    val y = normalizedValue(body, "y").toFloat()
                    listOfNotNull(detectWithEnhanced(bitmap) { QrLinks.detectLinkNear(it, x, y) })
                }

                "rect" -> {
                    val left = normalizedValue(body, "left").toFloat()
                    val top = normalizedValue(body, "top").toFloat()
                    val right = normalizedValue(body, "right").toFloat()
                    val bottom = normalizedValue(body, "bottom").toFloat()
                    listOfNotNull(
                        detectWithEnhanced(bitmap) {
                            QrLinks.detectLinkInRect(it, left, top, right, bottom)
                        },
                    )
                }

                else -> detectAutoLinks(bitmap)
            }
            val arr = JSONArray()
            for (hit in hits) {
                arr.put(
                    JSONObject().apply {
                        put(
                            "rect",
                            JSONObject().apply {
                                put("left", normalizeRectValue(hit.rect.left, w))
                                put("top", normalizeRectValue(hit.rect.top, h))
                                put("right", normalizeRectValue(hit.rect.right, w))
                                put("bottom", normalizeRectValue(hit.rect.bottom, h))
                            },
                        )
                        put("category", hit.link.category)
                        put("url", hit.link.url)
                    },
                )
            }
            sendJson(output, 200, JSONObject().apply { put("hits", arr) })
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    /** 先识别原图，未命中或不足两个时补充识别增强图（与 App 确认页一致） */
    private fun detectAutoLinks(bitmap: Bitmap): List<QrHit> {
        val found = LinkedHashMap<String, QrHit>()
        fun merge(hits: List<QrHit>) {
            for (hit in hits) {
                val key = hit.link.category + "|" + hit.link.url
                if (!found.containsKey(key)) found[key] = hit
            }
        }
        runCatching { merge(QrLinks.detectLinks(bitmap)) }
        if (found.size < 2) {
            val enhanced = runCatching { Vision.enhanceCard(bitmap, 1f) }.getOrNull()
            if (enhanced != null) {
                try {
                    runCatching { merge(QrLinks.detectLinks(enhanced)) }
                } finally {
                    runCatching { enhanced.recycle() }
                }
            }
        }
        return found.values.toList()
    }

    private fun detectWithEnhanced(bitmap: Bitmap, detect: (Bitmap) -> QrHit?): QrHit? {
        runCatching { detect(bitmap) }.getOrNull()?.let { return it }
        val enhanced = runCatching { Vision.enhanceCard(bitmap, 1f) }.getOrNull() ?: return null
        return try {
            runCatching { detect(enhanced) }.getOrNull()
        } finally {
            runCatching { enhanced.recycle() }
        }
    }

    private fun normalizedValue(body: JSONObject, key: String): Double {
        val raw = body.opt(key)
        if (raw == null || raw == JSONObject.NULL) throw HttpError(400, "缺少参数 $key")
        val v = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        } ?: throw HttpError(400, "$key 必须是 0-1 之间的数字")
        if (v.isNaN() || v.isInfinite()) throw HttpError(400, "$key 必须是 0-1 之间的数字")
        return v.coerceIn(0.0, 1.0)
    }

    private fun normalizeRectValue(value: Float, size: Int): Double {
        if (size <= 0) return 0.0
        val normalized = (value / size).toDouble().coerceIn(0.0, 1.0)
        return (normalized * 10000.0).roundToInt() / 10000.0
    }

    private fun contactSummaryJson(c: ContactRecord, cards: List<CardRecord>): JSONObject {
        val contactCards = ContactAggregator.cardsOf(c.id, cards)
        val links = ContactAggregator.dedupeLinks(contactCards)
        return JSONObject().apply {
            put("id", c.id)
            put("name", c.name)
            put("status", c.status.ifBlank { CardStatus.UNEXPANDED })
            put("createdAt", c.createdAt)
            put("updatedAt", c.updatedAt)
            put("expandedAt", c.expandedAt ?: JSONObject.NULL)
            put("cardCount", contactCards.size)
            put("milestoneCount", c.milestones.size)
            put("links", linksJson(links))
        }
    }

    private fun linksJson(links: List<QrLink>): JSONArray {
        val arr = JSONArray()
        for (l in links) {
            arr.put(
                JSONObject().apply {
                    put("category", l.category)
                    put("url", l.url)
                },
            )
        }
        return arr
    }

    private fun cardJson(card: CardRecord, contactsById: Map<String, String>): JSONObject {
        val frontUrl = "/api/cards/${encodeSegment(card.id)}/front?v=${card.updatedAt}"
        val backUrl = card.backPath?.takeIf { File(it).exists() }
            ?.let { "/api/cards/${encodeSegment(card.id)}/back?v=${card.updatedAt}" }
        return JSONObject().apply {
            put("id", card.id)
            put("name", card.name)
            put("event", card.event)
            put("createdAt", card.createdAt)
            put("updatedAt", card.updatedAt)
            put("contactId", card.contactId)
            put("contactName", contactsById[card.contactId] ?: "")
            put("links", linksJson(card.links))
            put("frontUrl", frontUrl)
            put("backUrl", backUrl ?: JSONObject.NULL)
        }
    }

    private fun milestoneJson(contactId: String, m: ContactMilestone): JSONObject {
        val imageVersion = m.imagePath?.let { File(it) }?.takeIf { it.exists() }?.lastModified() ?: 0L
        val imageUrl = if (imageVersion > 0L) {
            "/api/contacts/${encodeSegment(contactId)}/milestones/${encodeSegment(m.id)}/image?v=$imageVersion"
        } else null
        return JSONObject().apply {
            put("id", m.id)
            put("title", m.title)
            put("date", m.date)
            put("kind", m.kind)
            put("story", m.story)
            put("imageUrl", imageUrl ?: JSONObject.NULL)
        }
    }

    private fun contactDetailJson(c: ContactRecord, cards: List<CardRecord>): JSONObject {
        val contactCards = ContactAggregator.cardsOf(c.id, cards)
        val contactsById = mapOf(c.id to c.name)
        val obj = contactSummaryJson(c, cards)
        val cardsArr = JSONArray()
        for (card in contactCards.sortedByDescending { it.createdAt }) cardsArr.put(cardJson(card, contactsById))
        obj.put("cards", cardsArr)
        val msArr = JSONArray()
        for (m in c.milestones) msArr.put(milestoneJson(c.id, m))
        obj.put("milestones", msArr)
        val timeline = JSONArray()
        for (node in ContactAggregator.buildTimeline(c, cards)) {
            val o = JSONObject().apply {
                put("key", node.key)
                put("type", when (node.type) {
                    TimelineNodeType.CARD -> "card"
                    TimelineNodeType.FRIEND -> "friend"
                    TimelineNodeType.ANNIVERSARY -> "anniversary"
                    TimelineNodeType.PHOTO -> "photo"
                })
                put("date", node.date)
                put("title", node.title)
                put("subtitle", node.subtitle)
                if (node.story.isNotBlank()) put("story", node.story)
                node.card?.let { put("cardId", it.id) }
                node.milestone?.let { put("milestoneId", it.id) }
            }
            timeline.put(o)
        }
        obj.put("timeline", timeline)
        return obj
    }

    private fun parseJsonBody(req: HttpRequest): JSONObject {
        val text = req.bodyText.trim()
        if (text.isEmpty()) return JSONObject()
        return try {
            JSONObject(text)
        } catch (_: JSONException) {
            throw HttpError(400, "请求体不是合法的 JSON 对象")
        }
    }

    private fun parseTimestamp(value: Any?): Long? = when (value) {
        null, JSONObject.NULL -> null
        is Number -> value.toLong()
        is String -> value.trim().toLongOrNull()
        else -> null
    }

    private fun optionalTimestamp(body: JSONObject, key: String): Long? {
        if (!body.has(key) || body.isNull(key)) return null
        val ts = parseTimestamp(body.opt(key)) ?: throw HttpError(400, "$key 必须是毫秒时间戳")
        return ts.takeIf { it > 0L }
    }

    private fun requiredTimestamp(body: JSONObject, key: String, message: String): Long {
        if (!body.has(key) || body.isNull(key)) throw HttpError(400, message)
        val ts = parseTimestamp(body.opt(key)) ?: throw HttpError(400, message)
        if (ts <= 0L) throw HttpError(400, message)
        return ts
    }

    private fun parseLinks(arr: JSONArray?): List<QrLink> {
        val out = ArrayList<QrLink>()
        if (arr == null) return out
        val limit = minOf(arr.length(), 200)
        for (i in 0 until limit) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url", "").trim()
            if (url.isEmpty()) continue
            if (url.length > 2048) throw HttpError(400, "联系方式 URL 过长")
            var category = o.optString("category", "").trim()
            if (category.isEmpty()) category = "网页"
            if (category.length > 32) category = category.substring(0, 32)
            out.add(QrLink(category, url))
        }
        return out
    }

    private fun decodeImage(raw: String, fieldLabel: String, maxSide: Int = MAX_IMAGE_SIDE): Bitmap {
        val dataPart = if (raw.startsWith("data:", ignoreCase = true)) {
            val idx = raw.indexOf(',')
            if (idx < 0) throw HttpError(400, "$fieldLabel 图片数据格式不正确")
            raw.substring(idx + 1)
        } else raw
        val bytes = try {
            Base64.decode(dataPart, Base64.DEFAULT)
        } catch (_: Exception) {
            throw HttpError(400, "$fieldLabel 图片数据不是有效的 base64")
        }
        if (bytes.isEmpty()) throw HttpError(400, "$fieldLabel 图片数据为空")
        if (bytes.size > 25 * 1024 * 1024) throw HttpError(400, "$fieldLabel 图片过大")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw HttpError(400, "$fieldLabel 不是有效的图片")
        }
        var sample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / sample > maxSide) sample *= 2
        return BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: throw HttpError(400, "$fieldLabel 图片解码失败")
    }

    private fun decode(text: String): String = try {
        URLDecoder.decode(text, "UTF-8")
    } catch (_: Exception) {
        throw HttpError(400, "URL 编码不正确")
    }

    private fun encodeSegment(text: String): String = try {
        URLEncoder.encode(text, "UTF-8").replace("+", "%20")
    } catch (_: Exception) {
        text
    }

    private fun sendAsset(output: OutputStream, name: String, mime: String) {
        val bytes = try {
            context.assets.open(name).use { it.readBytes() }
        } catch (_: Exception) {
            throw HttpError(404, "资源不存在")
        }
        sendResponse(output, 200, mime, bytes, mapOf("Cache-Control" to "no-cache"))
    }

    private fun sendJson(output: OutputStream, status: Int, payload: Any) {
        val text = when (payload) {
            is JSONArray -> payload.toString()
            is JSONObject -> payload.toString()
            else -> payload.toString()
        }
        sendResponse(output, status, JSON_TYPE, text.toByteArray(Charsets.UTF_8), mapOf("Cache-Control" to "no-store"))
    }

    private fun sendError(output: OutputStream, status: Int, message: String) {
        val body = JSONObject().apply { put("error", message) }.toString().toByteArray(Charsets.UTF_8)
        sendResponse(output, status, JSON_TYPE, body, mapOf("Cache-Control" to "no-store"))
    }

    private fun sendResponse(
        output: OutputStream,
        status: Int,
        mime: String?,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        if (mime != null) sb.append("Content-Type: ").append(mime).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("X-Content-Type-Options: nosniff\r\n")
        for ((k, v) in extraHeaders) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        503 -> "Service Unavailable"
        else -> "OK"
    }
}
