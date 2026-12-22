package wolf.astell.namecard

import android.content.Context

/** 昼夜主题选项：天使蓝（白天）/ 恶魔绿（夜间）/ PCD 灰 / 跟随系统（仅蓝/绿） */
enum class ThemeMode(val label: String) {
    ANGEL_BLUE("天使蓝"),
    DEMON_GREEN("恶魔绿"),
    PCD_GRAY("PCD灰"),
    SYSTEM("跟随系统"),
}

data class SizePreset(val label: String, val width: Int, val height: Int)

object CameraSettingsOptions {
    val SIZES = listOf(
        SizePreset("480P", 640, 480),
        SizePreset("720P", 1280, 720),
        SizePreset("1080P", 1920, 1080),
        SizePreset("2K", 2560, 1440),
    )
    val QUALITIES = listOf("标准", "高清", "超清")
    val FPS = listOf(15, 30, 60)

    const val DEFAULT_WIDTH = 1280
    const val DEFAULT_HEIGHT = 720
    const val DEFAULT_QUALITY = 1
    const val DEFAULT_FPS = 30
}

/** 相机与主题偏好设置 */
data class AppSettings(
    val cameraId: String? = null,
    val sizeWidth: Int = CameraSettingsOptions.DEFAULT_WIDTH,
    val sizeHeight: Int = CameraSettingsOptions.DEFAULT_HEIGHT,
    val quality: Int = CameraSettingsOptions.DEFAULT_QUALITY,
    val fps: Int = CameraSettingsOptions.DEFAULT_FPS,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val followSystemRotation: Boolean = true,
    val enhanceStrength: Float = 1f,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("shika_settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val d = AppSettings()
        val theme = try {
            ThemeMode.valueOf(prefs.getString("theme", d.theme.name) ?: d.theme.name)
        } catch (_: Exception) {
            d.theme
        }
        return AppSettings(
            cameraId = prefs.getString("camera_id", null)?.takeIf { it.isNotEmpty() },
            sizeWidth = prefs.getInt("size_width", d.sizeWidth),
            sizeHeight = prefs.getInt("size_height", d.sizeHeight),
            quality = prefs.getInt("quality", d.quality).coerceIn(0, CameraSettingsOptions.QUALITIES.lastIndex),
            fps = prefs.getInt("fps", d.fps).takeIf { it in CameraSettingsOptions.FPS } ?: d.fps,
            theme = theme,
            followSystemRotation = prefs.getBoolean("follow_rotation", d.followSystemRotation),
            enhanceStrength = prefs.getFloat("enhance_strength", d.enhanceStrength).coerceIn(0f, 1f),
        )
    }

    fun save(s: AppSettings) {
        prefs.edit()
            .putString("camera_id", s.cameraId)
            .putInt("size_width", s.sizeWidth)
            .putInt("size_height", s.sizeHeight)
            .putInt("quality", s.quality)
            .putInt("fps", s.fps)
            .putString("theme", s.theme.name)
            .putBoolean("follow_rotation", s.followSystemRotation)
            .putFloat("enhance_strength", s.enhanceStrength)
            .apply()
    }

    /** 全局自定义扩列状态标签 */
    fun loadStatusTags(): List<String> = loadStringList("status_tags")

    fun saveStatusTags(tags: List<String>) = saveStringList("status_tags", tags)

    /** 全局可复用的收到展会标签 */
    fun loadEventTags(): List<String> = loadStringList("event_tags")

    fun saveEventTags(tags: List<String>) = saveStringList("event_tags", tags)

    private fun loadStringList(key: String): List<String> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return try {
            val arr = org.json.JSONArray(raw)
            val out = ArrayList<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optString(i).trim()
                if (item.isNotEmpty() && item !in out) out.add(item)
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveStringList(key: String, items: List<String>) {
        val arr = org.json.JSONArray()
        for (item in items) arr.put(item)
        prefs.edit().putString(key, arr.toString()).apply()
    }
}
