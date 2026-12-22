package wolf.astell.namecard

import android.content.Context
import java.net.Inet4Address
import java.net.NetworkInterface

/** WebUI 服务配置：是否开启、端口、访问密码、监听范围 */
data class WebUiConfig(
    val enabled: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val password: String = "",
    /** true 表示监听 0.0.0.0（所有网络接口）；false 表示只监听当前局域网 IP */
    val bindAll: Boolean = false,
) {
    companion object {
        const val DEFAULT_PORT = 8765
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        const val WARNING_TEXT = "这样可能会增加被攻击及数据泄露的可能性，建议先备份所有数据"
    }
}

class WebUiConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("webui_settings", Context.MODE_PRIVATE)

    fun load(): WebUiConfig {
        val d = WebUiConfig()
        return WebUiConfig(
            enabled = prefs.getBoolean("enabled", d.enabled),
            port = prefs.getInt("port", d.port).coerceIn(WebUiConfig.MIN_PORT, WebUiConfig.MAX_PORT),
            password = prefs.getString("password", d.password) ?: "",
            bindAll = prefs.getBoolean("bind_all", d.bindAll),
        )
    }

    fun save(c: WebUiConfig) {
        prefs.edit()
            .putBoolean("enabled", c.enabled)
            .putInt("port", c.port.coerceIn(WebUiConfig.MIN_PORT, WebUiConfig.MAX_PORT))
            .putString("password", c.password)
            .putBoolean("bind_all", c.bindAll)
            .apply()
    }
}

/** 查找当前设备的局域网 IPv4 地址（优先 Wi-Fi 接口） */
object WebUiNetwork {
    fun findLanAddress(): String? {
        return try {
            val candidates = ArrayList<Pair<Int, String>>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                val priority = when {
                    name.startsWith("wlan") || name.startsWith("wifi") -> 0
                    name.startsWith("eth") || name.startsWith("en") -> 1
                    name.startsWith("rndis") || name.startsWith("usb") -> 2
                    name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("rmnet") || name.startsWith("ccmni") -> 4
                    else -> 3
                }
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        val host = addr.hostAddress ?: continue
                        candidates.add(priority to host)
                    }
                }
            }
            candidates.sortedBy { it.first }.firstOrNull()?.second
        } catch (_: Exception) {
            null
        }
    }
}
