package com.klein.pocketscanner.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

data class NormalizedPoint(
    val x: Float,
    val y: Float
) {
    fun clamp(minVal: Float = 0f, maxVal: Float = 1f): NormalizedPoint = NormalizedPoint(
        x = x.coerceIn(minVal, maxVal),
        y = y.coerceIn(minVal, maxVal)
    )

    fun distanceTo(other: NormalizedPoint): Float =
        hypot((x - other.x).toDouble(), (y - other.y).toDouble()).toFloat()

    fun lerpTo(target: NormalizedPoint, fraction: Float): NormalizedPoint {
        val t = fraction.coerceIn(0f, 1f)
        return NormalizedPoint(
            x = x + (target.x - x) * t,
            y = y + (target.y - y) * t
        )
    }
}

data class NormalizedQuad(
    val topLeft: NormalizedPoint,
    val topRight: NormalizedPoint,
    val bottomRight: NormalizedPoint,
    val bottomLeft: NormalizedPoint
) {
    fun toList(): List<NormalizedPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun clamp(): NormalizedQuad = NormalizedQuad(
        topLeft = topLeft.clamp(),
        topRight = topRight.clamp(),
        bottomRight = bottomRight.clamp(),
        bottomLeft = bottomLeft.clamp()
    )

    fun lerpTo(target: NormalizedQuad, fraction: Float): NormalizedQuad = NormalizedQuad(
        topLeft = topLeft.lerpTo(target.topLeft, fraction),
        topRight = topRight.lerpTo(target.topRight, fraction),
        bottomRight = bottomRight.lerpTo(target.bottomRight, fraction),
        bottomLeft = bottomLeft.lerpTo(target.bottomLeft, fraction)
    )

    fun maxCornerDelta(other: NormalizedQuad): Float {
        return maxOf(
            topLeft.distanceTo(other.topLeft),
            topRight.distanceTo(other.topRight),
            bottomRight.distanceTo(other.bottomRight),
            bottomLeft.distanceTo(other.bottomLeft)
        )
    }

    fun expandOutward(margin: Float = 0.0045f): NormalizedQuad {
        val cx = (topLeft.x + topRight.x + bottomRight.x + bottomLeft.x) * 0.25f
        val cy = (topLeft.y + topRight.y + bottomRight.y + bottomLeft.y) * 0.25f
        fun push(pt: NormalizedPoint): NormalizedPoint {
            val dx = pt.x - cx
            val dy = pt.y - cy
            val len = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1e-4f)
            return NormalizedPoint(
                x = pt.x + (dx / len) * margin,
                y = pt.y + (dy / len) * margin
            ).clamp(0.003f, 0.997f)
        }
        val expanded = NormalizedQuad(push(topLeft), push(topRight), push(bottomRight), push(bottomLeft))
        return if (expanded.isConvexAndValid()) expanded else this
    }

    fun isConvexAndValid(minArea: Float = 0.015f): Boolean {
        val pts = toList()
        var sign = 0
        for (i in 0 until 4) {
            val a = pts[i]
            val b = pts[(i + 1) % 4]
            val c = pts[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(cross) < 1e-5f) return false
            val currentSign = if (cross > 0f) 1 else -1
            if (sign == 0) {
                sign = currentSign
            } else if (sign != currentSign) {
                return false
            }
        }
        return area() >= minArea
    }

    fun area(): Float {
        val pts = toList()
        var sum = 0f
        for (i in 0 until 4) {
            val p1 = pts[i]
            val p2 = pts[(i + 1) % 4]
            sum += (p1.x * p2.y - p2.x * p1.y)
        }
        return abs(sum) * 0.5f
    }

    companion object {
        fun full(): NormalizedQuad = NormalizedQuad(
            topLeft = NormalizedPoint(0f, 0f),
            topRight = NormalizedPoint(1f, 0f),
            bottomRight = NormalizedPoint(1f, 1f),
            bottomLeft = NormalizedPoint(0f, 1f)
        )

        fun defaultInset(inset: Float = 0.06f): NormalizedQuad = NormalizedQuad(
            topLeft = NormalizedPoint(inset, inset),
            topRight = NormalizedPoint(1f - inset, inset),
            bottomRight = NormalizedPoint(1f - inset, 1f - inset),
            bottomLeft = NormalizedPoint(inset, 1f - inset)
        )

        fun fromUnorderedPoints(points: List<NormalizedPoint>): NormalizedQuad {
            require(points.size == 4) { "Expected 4 corner points" }
            val cx = points.map { it.x }.average().toFloat()
            val cy = points.map { it.y }.average().toFloat()
            val sorted = points.sortedBy { atan2((it.y - cy).toDouble(), (it.x - cx).toDouble()) }
            val tlIndex = sorted.indices.minByOrNull { sorted[it].x + sorted[it].y } ?: 0
            val ordered = List(4) { idx -> sorted[(tlIndex + idx) % 4].clamp() }
            val a = ordered[0]
            val b = ordered[1]
            val c = ordered[2]
            val cross = (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x)
            return if (cross >= 0f) {
                NormalizedQuad(ordered[0], ordered[1], ordered[2], ordered[3])
            } else {
                NormalizedQuad(ordered[0], ordered[3], ordered[2], ordered[1])
            }
        }
    }
}

/**
 * Standardized physical certificate & card templates (exact GB/ISO/ICAO millimeter specifications).
 */
enum class CertTemplateType(
    val label: String,
    val shortLabel: String,
    val sizeDesc: String,
    val widthMm: Float,
    val heightMm: Float,
    val cornerRadiusMm: Float,
    val slot1Title: String,
    val slot2Title: String,
    val defaultTitlePrefix: String
) {
    ID_CARD(
        label = "二代身份证",
        shortLabel = "身份证",
        sizeDesc = "85.6 × 54.0 mm (GB 11643)",
        widthMm = 85.6f,
        heightMm = 54.0f,
        cornerRadiusMm = 3.18f,
        slot1Title = "人像面（正面）",
        slot2Title = "国徽面（反面）",
        defaultTitlePrefix = "身份证扫描"
    ),
    HUKOU_BOOKLET(
        label = "居民户口本",
        shortLabel = "户口本",
        sizeDesc = "143.0 × 105.0 mm (标准内页)",
        widthMm = 143.0f,
        heightMm = 105.0f,
        cornerRadiusMm = 1.5f,
        slot1Title = "户主页（首页）",
        slot2Title = "本人页（登记卡）",
        defaultTitlePrefix = "户口本扫描"
    ),
    DRIVER_LICENSE(
        label = "机动车驾驶证",
        shortLabel = "驾驶证",
        sizeDesc = "88.0 × 60.0 mm (GA 482)",
        widthMm = 88.0f,
        heightMm = 60.0f,
        cornerRadiusMm = 2.0f,
        slot1Title = "驾驶证正页",
        slot2Title = "驾驶证副页",
        defaultTitlePrefix = "驾驶证扫描"
    ),
    BANK_CARD(
        label = "银行卡 / 社保卡",
        shortLabel = "银行卡",
        sizeDesc = "85.6 × 54.0 mm (ISO ID-1)",
        widthMm = 85.6f,
        heightMm = 54.0f,
        cornerRadiusMm = 3.18f,
        slot1Title = "卡号面（正面）",
        slot2Title = "签名栏（背面）",
        defaultTitlePrefix = "银行卡扫描"
    ),
    PASSPORT(
        label = "中国护照",
        shortLabel = "护照",
        sizeDesc = "125.0 × 88.0 mm (ICAO TD3)",
        widthMm = 125.0f,
        heightMm = 88.0f,
        cornerRadiusMm = 2.5f,
        slot1Title = "个人信息页",
        slot2Title = "备注 / 签证页",
        defaultTitlePrefix = "护照扫描"
    );

    val aspectRatio: Float
        get() = widthMm / heightMm

    companion object {
        fun fromStoredName(name: String): CertTemplateType =
            entries.find { it.name == name } ?: ID_CARD
    }
}

/**
 * Standardized A4 multi-card / multi-invoice collage grid presets.
 */
enum class A4CollageLayout(val label: String, val cols: Int, val rows: Int, val description: String) {
    AUTO("智能排满", 0, 0, "根据页数自动选择最优网格（2/4/6/9 合 1），省纸不裁字"),
    GRID_1X2("2合1 上下", 1, 2, "每页 A4 排 2 张（推荐增值税电子发票、大票据）"),
    GRID_2X2("4合1 田字", 2, 2, "每页 A4 排 4 张（推荐火车票、出租车票、多张证件）"),
    GRID_2X3("6合1 紧凑", 2, 3, "每页 A4 排 6 张（推荐多张报销发票、小票合打）"),
    GRID_3X3("9合1 卡片", 3, 3, "每页 A4 排 9 张（推荐名片、小卡片批量排满）")
}

/**
 * Standardized 6-preset commercial filter suite (backward-compatible with v1.0.0 / v1.1.0).
 */
enum class ScanFilterType(val label: String, val subtitle: String, val defaultStrength: Float) {
    SOFT_ENHANCE("柔和增强", "无光晕柔光去阴影，纸面温润不刺眼（推荐日常文档）", 0.85f),
    ENHANCE("清晰增亮", "纯白底色与文字锐化，红章与蓝字更醒目（适合打印归档）", 0.90f),
    ID_NATURAL("证件原色", "自动白平衡校准，完整保留证件防伪底纹与自然肤色", 0.82f),
    BLACK_WHITE("省墨黑白", "柔和抗锯齿黑白文档，字迹平滑无毛刺（适合黑白复印）", 0.88f),
    GRAYSCALE("柔和灰度", "平滑光场灰阶过渡，适合票据与带插图文档", 0.85f),
    ORIGINAL("原图直出", "仅做高精度双三次透视切边，零色彩改动", 1.0f);

    companion object {
        fun fromStoredName(name: String, projectType: ProjectType = ProjectType.DOCUMENT): ScanFilterType {
            return entries.find { it.name == name }
                ?: if (projectType == ProjectType.ID_CARD) ID_NATURAL else SOFT_ENHANCE
        }

        fun defaultForProject(projectType: ProjectType): ScanFilterType =
            if (projectType == ProjectType.ID_CARD) ID_NATURAL else SOFT_ENHANCE
    }
}

enum class AspectRatioPreset(val label: String, val portraitRatioWidthOverHeight: Float?) {
    AUTO_TRUE("智能比例", null),
    ISO_A4("标准 A4", 210f / 297f),
    ID_CARD("二代证/银行卡", 85.6f / 54.0f),
    HUKOU("户口本内页", 143f / 105f),
    DRIVER_LICENSE("驾驶证", 88f / 60f),
    PASSPORT_BOOKLET("护照信息页", 125f / 88f)
}

enum class ExportQuality(val label: String, val maxDimensionPx: Int, val jpegQuality: Int, val hint: String) {
    HIGH_PRINT("超清打印 (300 DPI)", 2480, 95, "画质最细腻，适合正式打印存档"),
    BALANCED("标准均衡 (200 DPI)", 1754, 88, "清晰度与体积兼顾，适合日常微信/邮件发送"),
    COMPACT("轻量省流 (150 DPI)", 1280, 78, "小体积快速上传，适合网申系统附件大小限制")
}

enum class ProjectType(val label: String) {
    DOCUMENT("文档扫描"),
    ID_CARD("证件/卡证")
}

enum class IdCardSide(val roleKey: String, val defaultTitle: String) {
    FRONT("ID_FRONT", "正面 / 首页"),
    BACK("ID_BACK", "反面 / 副页")
}

enum class IdCardLayoutMode(val label: String, val description: String) {
    A4_REAL_SIZE("A4 纸 1:1 等比", "标准 A4 画布按真实毫米尺寸排版，直接打印即 1:1 复印件"),
    COMPACT_CARD("紧凑电子版", "高清双面居中拼接，适合手机查看与微信发送")
}

data class WatermarkConfig(
    val enabled: Boolean = true,
    val text: String = "仅供办理相关业务使用 再次复印无效",
    val includeDate: Boolean = true,
    val opacity: Float = 0.20f,
    val colorHex: Long = 0xFFD32F2F,
    val fullPageTiled: Boolean = false
)

data class ScannedPage(
    val id: String,
    val rawImageFileName: String,
    val processedImageFileName: String,
    val quad: NormalizedQuad = NormalizedQuad.full(),
    val filter: ScanFilterType = ScanFilterType.SOFT_ENHANCE,
    val filterStrength: Float = 0.85f,
    val aspectPreset: AspectRatioPreset = AspectRatioPreset.AUTO_TRUE,
    val rotationDegrees: Int = 0,
    val contrastBoost: Float = 1.0f,
    val brightnessOffset: Float = 0.0f,
    val role: String = "PAGE"
)

data class ScanProject(
    val id: String,
    val title: String,
    val type: ProjectType,
    val createdAt: Long,
    val updatedAt: Long,
    val pages: List<ScannedPage>,
    val certTemplate: CertTemplateType = CertTemplateType.ID_CARD,
    val idLayoutMode: IdCardLayoutMode = IdCardLayoutMode.A4_REAL_SIZE,
    val watermarkConfig: WatermarkConfig = WatermarkConfig()
)

enum class ExportFormat(val label: String, val extension: String, val description: String) {
    PDF_A4("PDF 文档（A4 标准）", "pdf", "多页合并为标准 A4 尺寸 PDF，适合正式归档与打印"),
    PDF_A4_COLLAGE("A4 拼页打印 PDF（发票/卡片）", "pdf", "将多张发票、小票或卡片自动排满一页 A4（带虚线裁剪线）"),
    PDF_FIT("PDF 文档（原比例无白边）", "pdf", "按每页实际扫描比例满铺生成 PDF，手机阅读更饱满"),
    JPG("高清 JPG 图片", "jpg", "通用高画质图片格式，单页保存相册或多页批量导出"),
    PNG("无损 PNG 图片", "png", "无损清晰字迹边缘，适合含精细文字与公章的扫描件"),
    LONG_IMAGE("多页拼接长图", "jpg", "将所有页面纵向拼接为一张高清长图，方便微信/聊天一键发送"),
    A4_COLLAGE_JPG("A4 拼页高清图（发票/卡片）", "jpg", "将多张发票或卡片自动排满 A4 图片，一键存相册或发微信")
}

enum class DetectionGuidance(val message: String) {
    SEARCHING("将文档或证件置于框内，正在智能寻边..."),
    TOO_SMALL("检测到目标较小，请稍微靠近一点"),
    TOO_SKEWED("拍摄角度较斜，请尽量正对纸面"),
    HOLD_STEADY("已锁定边缘 · 保持稳定自动拍摄"),
    LOCKED_MANUAL("已识别边缘 · 点击快门即可拍摄")
}

data class LiveQuadDetection(
    val quad: NormalizedQuad?,
    val confidence: Float,
    val guidance: DetectionGuidance
)

enum class RetouchToolMode(val label: String, val description: String) {
    SMART_INPAINT("智能修补", "OpenCV 智能重建背景纹理，消除手指、污渍、折痕与订书钉"),
    PAPER_ERASER("纸色纯净擦", "自动采样周围纸面底色柔和覆盖，适合清除笔迹杂点与黑边")
}
