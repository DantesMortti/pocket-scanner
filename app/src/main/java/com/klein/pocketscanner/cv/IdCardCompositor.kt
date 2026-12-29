package com.klein.pocketscanner.cv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.klein.pocketscanner.model.CertTemplateType
import com.klein.pocketscanner.model.IdCardLayoutMode
import com.klein.pocketscanner.model.WatermarkConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Composites any standard certificate/card Front & Back (ID Card, Hukou Booklet, Driver's License,
 * Bank Card, Passport) onto:
 * - Standard A4 300-DPI sheet (2480 x 3508 px, 210mm x 297mm) at exact 1:1 physical millimeter scale
 * - Or Compact High-Res electronic sheet (1440 x 1960 px)
 * And overlays customizable anti-theft diagonal security watermarks.
 */
object IdCardCompositor {

    const val A4_WIDTH_MM = 210.0f
    const val A4_HEIGHT_MM = 297.0f
    const val ID_CARD_WIDTH_MM = 85.6f
    const val ID_CARD_HEIGHT_MM = 54.0f
    const val ID_CARD_CORNER_RADIUS_MM = 3.18f
    const val ID_CARD_ASPECT_RATIO = ID_CARD_WIDTH_MM / ID_CARD_HEIGHT_MM

    /**
     * Computes exact pixel size (width, height, cornerRadius) of [template] on an A4 canvas of
     * [a4WidthPx] x [a4HeightPx], preserving true 1:1 physical millimeter dimensions.
     */
    fun computeRealSizeTemplatePixels(
        a4WidthPx: Int,
        a4HeightPx: Int,
        template: CertTemplateType = CertTemplateType.ID_CARD
    ): Triple<Int, Int, Float> {
        val cardW = ((template.widthMm / A4_WIDTH_MM) * a4WidthPx).roundToInt()
        val cardH = ((template.heightMm / A4_HEIGHT_MM) * a4HeightPx).roundToInt()
        val cornerRadius = (template.cornerRadiusMm / template.widthMm) * cardW
        return Triple(cardW, cardH, cornerRadius)
    }

    /**
     * Legacy helper preserved for backward compatibility.
     */
    fun computeRealSizeCardPixels(a4WidthPx: Int, a4HeightPx: Int): Triple<Int, Int, Float> =
        computeRealSizeTemplatePixels(a4WidthPx, a4HeightPx, CertTemplateType.ID_CARD)

    fun composeIdCardSheet(
        frontBitmap: Bitmap?,
        backBitmap: Bitmap?,
        layoutMode: IdCardLayoutMode,
        watermark: WatermarkConfig,
        template: CertTemplateType = CertTemplateType.ID_CARD,
        previewScale: Boolean = false
    ): Bitmap {
        val (canvasW, canvasH) = when (layoutMode) {
            IdCardLayoutMode.A4_REAL_SIZE -> if (previewScale) 1240 to 1754 else 2480 to 3508
            IdCardLayoutMode.COMPACT_CARD -> if (previewScale) 900 to 1220 else 1440 to 1960
        }

        val output = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)

        val cardRects = mutableListOf<RectF>()

        when (layoutMode) {
            IdCardLayoutMode.A4_REAL_SIZE -> {
                val (cardW, cardH, radius) = computeRealSizeTemplatePixels(canvasW, canvasH, template)
                val left = (canvasW - cardW) / 2f
                // Larger templates like Hukou (105mm tall x 2 = 210mm) use a slightly tighter vertical gap
                val gapRatio = if (template.heightMm >= 85f) 0.18f else 0.34f
                val gap = cardH * gapRatio
                val totalBlockH = if (frontBitmap != null && backBitmap != null) {
                    cardH * 2f + gap
                } else {
                    cardH.toFloat()
                }
                val startTop = ((canvasH - totalBlockH) / 2f).coerceAtLeast(canvasH * 0.04f)

                var currentTop = startTop
                if (frontBitmap != null) {
                    val rect = RectF(left, currentTop, left + cardW, currentTop + cardH)
                    drawRoundedCard(canvas, frontBitmap, rect, radius)
                    cardRects.add(rect)
                    currentTop += cardH + gap
                }
                if (backBitmap != null) {
                    val rect = RectF(left, currentTop, left + cardW, currentTop + cardH)
                    drawRoundedCard(canvas, backBitmap, rect, radius)
                    cardRects.add(rect)
                }
                if (frontBitmap == null && backBitmap == null) {
                    drawPlaceholderSlots(
                        canvas = canvas,
                        left = left,
                        startTop = ((canvasH - (cardH * 2f + gap)) / 2f).coerceAtLeast(canvasH * 0.04f),
                        cardW = cardW.toFloat(),
                        cardH = cardH.toFloat(),
                        radius = radius,
                        gap = gap,
                        slot1Label = "待添加：${template.slot1Title}",
                        slot2Label = "待添加：${template.slot2Title}"
                    )
                }
            }

            IdCardLayoutMode.COMPACT_CARD -> {
                val cardW = canvasW * 0.84f
                val cardH = (cardW / template.aspectRatio).coerceAtMost(canvasH * 0.42f)
                val adjustedW = cardH * template.aspectRatio
                val radius = (template.cornerRadiusMm / template.widthMm) * adjustedW
                val left = (canvasW - adjustedW) / 2f
                val gap = cardH * 0.14f
                val totalBlockH = if (frontBitmap != null && backBitmap != null) {
                    cardH * 2f + gap
                } else {
                    cardH
                }
                var currentTop = (canvasH - totalBlockH) / 2f

                if (frontBitmap != null) {
                    val rect = RectF(left, currentTop, left + adjustedW, currentTop + cardH)
                    drawRoundedCard(canvas, frontBitmap, rect, radius)
                    cardRects.add(rect)
                    currentTop += cardH + gap
                }
                if (backBitmap != null) {
                    val rect = RectF(left, currentTop, left + adjustedW, currentTop + cardH)
                    drawRoundedCard(canvas, backBitmap, rect, radius)
                    cardRects.add(rect)
                }
                if (frontBitmap == null && backBitmap == null) {
                    drawPlaceholderSlots(
                        canvas = canvas,
                        left = left,
                        startTop = (canvasH - (cardH * 2f + gap)) / 2f,
                        cardW = adjustedW,
                        cardH = cardH,
                        radius = radius,
                        gap = gap,
                        slot1Label = "待添加：${template.slot1Title}",
                        slot2Label = "待添加：${template.slot2Title}"
                    )
                }
            }
        }

        if (watermark.enabled && watermark.text.isNotBlank()) {
            drawSecurityWatermark(
                canvas = canvas,
                canvasW = canvasW,
                canvasH = canvasH,
                cardRects = cardRects,
                config = watermark
            )
        }

        return output
    }

    private fun drawRoundedCard(canvas: Canvas, bitmap: Bitmap, dstRect: RectF, radius: Float) {
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (dstRect.width() * 0.0022f).coerceAtLeast(1.5f)
            color = Color.argb(65, 100, 116, 139)
        }

        val saveCount = canvas.save()
        val clipPath = Path().apply {
            addRoundRect(dstRect, radius, radius, Path.Direction.CW)
        }
        canvas.clipPath(clipPath)
        canvas.drawBitmap(bitmap, null, dstRect, bitmapPaint)
        canvas.restoreToCount(saveCount)

        canvas.drawRoundRect(dstRect, radius, radius, borderPaint)
    }

    private fun drawPlaceholderSlots(
        canvas: Canvas,
        left: Float,
        startTop: Float,
        cardW: Float,
        cardH: Float,
        radius: Float,
        gap: Float,
        slot1Label: String,
        slot2Label: String
    ) {
        val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.rgb(203, 213, 225)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(148, 163, 184)
            textSize = (cardH * 0.08f).coerceIn(22f, 48f)
            textAlign = Paint.Align.CENTER
        }
        val r1 = RectF(left, startTop, left + cardW, startTop + cardH)
        val r2 = RectF(left, startTop + cardH + gap, left + cardW, startTop + cardH * 2f + gap)
        canvas.drawRoundRect(r1, radius, radius, dashPaint)
        canvas.drawRoundRect(r2, radius, radius, dashPaint)
        canvas.drawText(slot1Label, r1.centerX(), r1.centerY(), textPaint)
        canvas.drawText(slot2Label, r2.centerX(), r2.centerY(), textPaint)
    }

    private fun drawSecurityWatermark(
        canvas: Canvas,
        canvasW: Int,
        canvasH: Int,
        cardRects: List<RectF>,
        config: WatermarkConfig
    ) {
        val dateStr = if (config.includeDate) {
            "  " + SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        } else {
            ""
        }
        val fullLabel = config.text.trim() + dateStr

        val alpha = (config.opacity.coerceIn(0.05f, 0.75f) * 255f).roundToInt()
        val baseRgb = config.colorHex.toInt() and 0x00FFFFFF
        val wmColor = (alpha shl 24) or baseRgb

        val textSizePx = (canvasW * 0.026f).coerceAtLeast(20f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = wmColor
            textSize = textSizePx
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        val targetBounds = if (!config.fullPageTiled && cardRects.isNotEmpty()) {
            val minL = cardRects.minOf { it.left }
            val minT = cardRects.minOf { it.top }
            val maxR = cardRects.maxOf { it.right }
            val maxB = cardRects.maxOf { it.bottom }
            val padX = (maxR - minL) * 0.12f
            val padY = (maxB - minT) * 0.09f
            RectF(
                (minL - padX).coerceAtLeast(0f),
                (minT - padY).coerceAtLeast(0f),
                (maxR + padX).coerceAtMost(canvasW.toFloat()),
                (maxB + padY).coerceAtMost(canvasH.toFloat())
            )
        } else {
            RectF(0f, 0f, canvasW.toFloat(), canvasH.toFloat())
        }

        val save = canvas.save()
        canvas.clipRect(targetBounds)

        val cx = targetBounds.centerX()
        val cy = targetBounds.centerY()
        canvas.rotate(-26f, cx, cy)

        val diag = hypot(targetBounds.width().toDouble(), targetBounds.height().toDouble()).toFloat()
        val textWidth = paint.measureText(fullLabel).coerceAtLeast(80f)
        val stepX = textWidth + textSizePx * 2.8f
        val stepY = textSizePx * 3.6f

        var y = cy - diag * 0.65f
        var rowIdx = 0
        while (y <= cy + diag * 0.65f) {
            val stagger = if (rowIdx % 2 == 0) 0f else stepX * 0.5f
            var x = cx - diag * 0.65f - stagger
            while (x <= cx + diag * 0.65f) {
                canvas.drawText(fullLabel, x, y, paint)
                x += stepX
            }
            y += stepY
            rowIdx++
        }

        canvas.restoreToCount(save)
    }
}
