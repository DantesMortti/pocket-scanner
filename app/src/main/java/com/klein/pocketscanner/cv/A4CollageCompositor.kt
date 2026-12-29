package com.klein.pocketscanner.cv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import com.klein.pocketscanner.model.A4CollageLayout
import com.klein.pocketscanner.model.ExportQuality
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Multi-invoice / multi-card A4 smart collage compositor:
 * Automatically packs multiple scanned invoices, train tickets, receipts, or ID/bank cards onto
 * standard A4 sheets (210mm x 297mm) with optional dashed scissor cut lines for effortless printing.
 */
object A4CollageCompositor {

    /**
     * Resolves (cols, rows) per A4 sheet for [itemCount] items under [layout].
     */
    fun resolveGrid(itemCount: Int, layout: A4CollageLayout): Pair<Int, Int> {
        if (layout != A4CollageLayout.AUTO && layout.cols > 0 && layout.rows > 0) {
            return layout.cols to layout.rows
        }
        return when {
            itemCount <= 1 -> 1 to 1
            itemCount == 2 -> 1 to 2 // 2-in-1 vertical stack (great for VAT invoices)
            itemCount <= 4 -> 2 to 2 // 4-in-1 grid (great for train tickets / receipts / cards)
            itemCount <= 6 -> 2 to 3 // 6-in-1 compact grid
            else -> 3 to 3           // 9-in-1 dense card/ticket sheet
        }
    }

    /**
     * Composes [bitmaps] into one or more portrait A4 sheet bitmaps.
     */
    fun composeA4CollageSheets(
        bitmaps: List<Bitmap>,
        layout: A4CollageLayout = A4CollageLayout.AUTO,
        quality: ExportQuality = ExportQuality.HIGH_PRINT,
        drawCutLines: Boolean = true
    ): List<Bitmap> {
        if (bitmaps.isEmpty()) return emptyList()

        val (cols, rows) = resolveGrid(bitmaps.size, layout)
        val perSheet = (cols * rows).coerceAtLeast(1)

        // Exact A4 ratio (210 / 297) scaled to quality tier
        val sheetH = when (quality) {
            ExportQuality.HIGH_PRINT -> 3508
            ExportQuality.BALANCED -> 2339
            ExportQuality.COMPACT -> 1754
        }
        val sheetW = ((sheetH * 210f) / 297f).roundToInt()

        val marginX = sheetW * 0.048f
        val marginY = sheetH * 0.042f
        val gapX = if (cols > 1) sheetW * 0.028f else 0f
        val gapY = if (rows > 1) sheetH * 0.024f else 0f

        val cellW = (sheetW - marginX * 2f - gapX * (cols - 1)) / cols.toFloat()
        val cellH = (sheetH - marginY * 2f - gapY * (rows - 1)) / rows.toFloat()

        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (sheetW * 0.0012f).coerceAtLeast(1.5f)
            color = Color.argb(60, 148, 163, 184)
        }
        val cutLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (sheetW * 0.0014f).coerceAtLeast(2f)
            color = Color.argb(110, 100, 116, 139)
            pathEffect = DashPathEffect(floatArrayOf(18f, 14f), 0f)
        }

        val sheets = mutableListOf<Bitmap>()
        var offset = 0
        while (offset < bitmaps.size) {
            val chunk = bitmaps.subList(offset, min(bitmaps.size, offset + perSheet))
            val sheet = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(sheet)
            canvas.drawColor(Color.WHITE)

            // Draw dashed scissor cut lines between grid columns & rows
            if (drawCutLines) {
                for (c in 1 until cols) {
                    val lineX = marginX + c * cellW + (c - 0.5f) * gapX
                    canvas.drawLine(lineX, marginY * 0.6f, lineX, sheetH - marginY * 0.6f, cutLinePaint)
                }
                for (r in 1 until rows) {
                    val lineY = marginY + r * cellH + (r - 0.5f) * gapY
                    canvas.drawLine(marginX * 0.6f, lineY, sheetW - marginX * 0.6f, lineY, cutLinePaint)
                }
            }

            // Place each scanned invoice/card centered inside its A4 cell (aspect-preserving fit)
            chunk.forEachIndexed { idx, bmp ->
                val c = idx % cols
                val r = idx / cols
                val cellLeft = marginX + c * (cellW + gapX)
                val cellTop = marginY + r * (cellH + gapY)

                val pad = min(cellW, cellH) * 0.025f
                val availW = cellW - pad * 2f
                val availH = cellH - pad * 2f
                val scale = min(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
                val drawW = bmp.width * scale
                val drawH = bmp.height * scale
                val left = cellLeft + (cellW - drawW) * 0.5f
                val top = cellTop + (cellH - drawH) * 0.5f
                val dstRect = RectF(left, top, left + drawW, top + drawH)

                canvas.drawBitmap(bmp, null, dstRect, bmpPaint)
                canvas.drawRect(dstRect, borderPaint)
            }

            sheets.add(sheet)
            offset += perSheet
        }

        return sheets
    }
}
