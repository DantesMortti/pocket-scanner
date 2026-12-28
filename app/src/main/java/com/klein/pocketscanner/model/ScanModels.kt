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

    /**
     * Smoothly interpolates all 4 corners toward [target] for silky camera & UI animations.
     */
    fun lerpTo(target: NormalizedQuad, fraction: Float): NormalizedQuad = NormalizedQuad(
        topLeft = topLeft.lerpTo(target.topLeft, fraction),
        topRight = topRight.lerpTo(target.topRight, fraction),
        bottomRight = bottomRight.lerpTo(target.bottomRight, fraction),
        bottomLeft = bottomLeft.lerpTo(target.bottomLeft, fraction)
    )

    /**
     * Maximum corner displacement relative to [other], used for camera auto-shutter stability locking.
     */
    fun maxCornerDelta(other: NormalizedQuad): Float {
        return maxOf(
            topLeft.distanceTo(other.topLeft),
            topRight.distanceTo(other.topRight),
            bottomRight.distanceTo(other.bottomRight),
            bottomLeft.distanceTo(other.bottomLeft)
        )
    }

    /**
     * Gently expands the quad outward from its centroid by [margin] in normalized coordinates
     * so auto-cropping leaves a soft breathing border around edge characters.
     */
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
 * Standardized 5-preset commercial filter suite (backward-compatible with v1.0.0 saved JSON names).
 */
enum class ScanFilterType(val label: String, val subtitle: String, val defaultStrength: Float) {
    SOFT_ENHANCE("柔和增强", "无光晕柔光去阴影，纸面温润不刺眼（推荐日常文档）", 0.85f),
    ENHANCE("清晰增亮", "纯白底色与文字锐化，红章与蓝字更醒目（适合打印归档）", 0.90f),
    ID_NATURAL("证件原色", "自动白平衡校准，完整保留身份证防伪底纹与自然肤色", 0.82f),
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

/**
 * Standardized target aspect ratio / paper presets during perspective rectification.
 */
enum class AspectRatioPreset(val label: String, val portraitRatioWidthOverHeight: Float?) {
    AUTO_TRUE("智能比例", null),
    ISO_A4("标准 A4", 210f / 297f),
    ID_CARD("二代证/卡", 85.6f / 54.0f),
    PASSPORT_BOOKLET("护照/户口本", 125f / 88f)
}

/**
 * Standardized export quality tiers.
 */
enum class ExportQuality(val label: String, val maxDimensionPx: Int, val jpegQuality: Int, val hint: String) {
    HIGH_PRINT("超清打印 (300 DPI)", 2480, 95, "画质最细腻，适合正式打印存档"),
    BALANCED("标准均衡 (200 DPI)", 1754, 88, "清晰度与体积兼顾，适合日常微信/邮件发送"),
    COMPACT("轻量省流 (150 DPI)", 1280, 78, "小体积快速上传，适合网申系统附件大小限制")
}

enum class ProjectType(val label: String) {
    DOCUMENT("文档扫描"),
    ID_CARD("身份证/证件")
}

enum class IdCardSide(val roleKey: String, val title: String, val hint: String) {
    FRONT("ID_FRONT", "人像面（正面）", "将身份证人像面放入框内拍摄或选图"),
    BACK("ID_BACK", "国徽面（反面）", "将身份证国徽面放入框内拍摄或选图")
}

enum class IdCardLayoutMode(val label: String, val description: String) {
    A4_REAL_SIZE("A4 纸 1:1 等比", "标准 A4 画布按 85.6×54mm 真实尺寸排版，直接打印即 1:1 复印件"),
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
    val idLayoutMode: IdCardLayoutMode = IdCardLayoutMode.A4_REAL_SIZE,
    val watermarkConfig: WatermarkConfig = WatermarkConfig()
)

enum class ExportFormat(val label: String, val extension: String, val description: String) {
    PDF_A4("PDF 文档（A4 标准）", "pdf", "多页自动合并为标准 A4 尺寸 PDF，适合正式归档与打印"),
    PDF_FIT("PDF 文档（原比例无白边）", "pdf", "按每页实际扫描比例满铺生成 PDF，手机阅读更饱满"),
    JPG("高清 JPG 图片", "jpg", "通用高画质图片格式，单页保存相册或多页批量导出"),
    PNG("无损 PNG 图片", "png", "无损清晰字迹边缘，适合含精细文字与公章的扫描件"),
    LONG_IMAGE("多页拼接长图", "jpg", "将所有页面纵向拼接为一张高清长图，方便微信/聊天一键发送")
}

/**
 * Live camera frame detection result with confidence & smart user guidance.
 */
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
