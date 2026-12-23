package wolf.astell.namecard

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF

enum class Side { FRONT, BACK }

/** 单面扫描结果：原始场景、四角、拉正原图、画质增强图 */
data class ScanResult(
    val side: Side,
    val scene: Bitmap,
    val corners: List<PointF>,
    val raw: Bitmap,
    val enhanced: Bitmap,
    val enhanceStrength: Float = 1f,
    val rotation: Int = 0,
    /** 校正图上识别到的二维码（rect 为旋转后预览图坐标系），链接可在确认页编辑 */
    val qrHits: List<QrHit> = emptyList(),
    val qrChecked: Boolean = false,
)

/** 二维码中识别出的网址（已去除跟踪参数并归类） */
data class QrLink(
    val category: String,
    val url: String,
)

/** 校正图上定位到的二维码：位置 + 链接 */
data class QrHit(
    val rect: RectF,
    val link: QrLink,
)

/** 扩列状态：未扩列 / 已扩列 / 已失效 / 用户自定义 */
object CardStatus {
    const val UNEXPANDED = "未扩列"
    const val EXPANDED = "已扩列"
    const val EXPIRED = "已失效"
    val PRESETS = listOf(UNEXPANDED, EXPANDED, EXPIRED)
}

/** 联系人时间线上的自定义节点：纪念日或纪念图片 */
data class ContactMilestone(
    val id: String,
    val title: String,
    val date: Long,
    val imagePath: String? = null,
    val kind: String = KIND_ANNIVERSARY,
    /** 详情故事（可选） */
    val story: String = "",
) {
    companion object {
        const val KIND_ANNIVERSARY = "anniversary"
        const val KIND_PHOTO = "photo"
    }
}

/** 联系人：同一联系人的多张名片（不同版本）通过 contactId 关联到这里 */
data class ContactRecord(
    val id: String,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    /** 是否已扩列等状态挂在联系人下，同一联系人的所有名片版本共享 */
    val status: String = CardStatus.UNEXPANDED,
    /** 扩列成为好友的日期（时间线节点） */
    val expandedAt: Long? = null,
    /** 自定义纪念日与纪念图片 */
    val milestones: List<ContactMilestone> = emptyList(),
)

/** 名片档案记录（图片存于应用私有目录） */
data class CardRecord(
    val id: String,
    val createdAt: Long,
    val frontPath: String,
    val backPath: String? = null,
    val name: String = "",
    val links: List<QrLink> = emptyList(),
    val updatedAt: Long = createdAt,
    /** 收到名片的展会（自定义字段） */
    val event: String = "",
    /** 所属联系人 ID，多个版本的卡片可指向同一联系人 */
    val contactId: String = "",
)

/** 用场景图 + 四角生成拉正并增强后的扫描结果 */
fun buildScanResult(
    scene: Bitmap,
    corners: List<PointF>,
    side: Side,
    enhanceStrength: Float = 1f,
): ScanResult {
    val raw = Vision.warpCard(scene, corners)
    val enhanced = Vision.enhanceCard(raw, enhanceStrength)
    return ScanResult(
        side = side,
        scene = scene,
        corners = corners,
        raw = raw,
        enhanced = enhanced,
        enhanceStrength = enhanceStrength,
        rotation = 0,
    )
}

fun fullQuad(width: Float, height: Float): List<PointF> = listOf(
    PointF(0f, 0f),
    PointF(width, 0f),
    PointF(width, height),
    PointF(0f, height),
)
