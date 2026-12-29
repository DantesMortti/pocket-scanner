package com.klein.pocketscanner.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.klein.pocketscanner.cv.A4CollageCompositor
import com.klein.pocketscanner.data.ProjectRepository
import com.klein.pocketscanner.model.A4CollageLayout
import com.klein.pocketscanner.model.ExportFormat
import com.klein.pocketscanner.model.ExportQuality
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanProject
import com.klein.pocketscanner.util.BitmapIoUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ExportResult(
    val files: List<File>,
    val mimeType: String,
    val savedLocationMessage: String
)

/**
 * Standardized multi-format document exporter with selectable DPI / compression quality tiers
 * and multi-invoice / multi-card A4 Collage sheet generation.
 */
class DocumentExporter(
    private val context: Context,
    private val repository: ProjectRepository
) {

    private val exportCacheDir: File
        get() = File(context.cacheDir, "exports").apply { mkdirs() }

    suspend fun exportToCache(
        project: ScanProject,
        format: ExportFormat,
        quality: ExportQuality = ExportQuality.HIGH_PRINT,
        collageLayout: A4CollageLayout = A4CollageLayout.AUTO,
        drawCutLines: Boolean = true
    ): ExportResult = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 3600_000L
        exportCacheDir.listFiles()?.forEach { f ->
            if (f.lastModified() < cutoff) f.delete()
        }

        val safeBaseName = sanitizeFileName(project.title)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())

        val sourceBitmaps = loadExportBitmaps(project, quality)
        require(sourceBitmaps.isNotEmpty()) { "当前项目还没有可导出的扫描页面" }

        try {
            when (format) {
                ExportFormat.PDF_A4 -> {
                    val outFile = File(exportCacheDir, "${safeBaseName}_${stamp}.pdf")
                    writePdf(
                        bitmaps = sourceBitmaps,
                        outputFile = outFile,
                        fitA4 = true,
                        fullBleedA4 = project.type == ProjectType.ID_CARD,
                        jpegQuality = quality.jpegQuality
                    )
                    ExportResult(
                        files = listOf(outFile),
                        mimeType = "application/pdf",
                        savedLocationMessage = outFile.name
                    )
                }

                ExportFormat.PDF_A4_COLLAGE -> {
                    val outFile = File(exportCacheDir, "${safeBaseName}_A4拼页_${stamp}.pdf")
                    val sheets = A4CollageCompositor.composeA4CollageSheets(
                        bitmaps = sourceBitmaps,
                        layout = collageLayout,
                        quality = quality,
                        drawCutLines = drawCutLines
                    )
                    try {
                        writePdf(
                            bitmaps = sheets,
                            outputFile = outFile,
                            fitA4 = true,
                            fullBleedA4 = true,
                            jpegQuality = quality.jpegQuality
                        )
                    } finally {
                        sheets.forEach { it.recycle() }
                    }
                    ExportResult(
                        files = listOf(outFile),
                        mimeType = "application/pdf",
                        savedLocationMessage = outFile.name
                    )
                }

                ExportFormat.A4_COLLAGE_JPG -> {
                    val sheets = A4CollageCompositor.composeA4CollageSheets(
                        bitmaps = sourceBitmaps,
                        layout = collageLayout,
                        quality = quality,
                        drawCutLines = drawCutLines
                    )
                    val files = try {
                        sheets.mapIndexed { idx, sheet ->
                            val suffix = if (sheets.size > 1) "_A4拼页${idx + 1}" else "_A4拼页"
                            val f = File(exportCacheDir, "${safeBaseName}${suffix}_${stamp}.jpg")
                            BitmapIoUtils.saveJpeg(sheet, f, quality = quality.jpegQuality)
                            f
                        }
                    } finally {
                        sheets.forEach { it.recycle() }
                    }
                    ExportResult(
                        files = files,
                        mimeType = "image/jpeg",
                        savedLocationMessage = "${files.size} 张 A4 拼页图"
                    )
                }

                ExportFormat.PDF_FIT -> {
                    val outFile = File(exportCacheDir, "${safeBaseName}_${stamp}.pdf")
                    writePdf(
                        bitmaps = sourceBitmaps,
                        outputFile = outFile,
                        fitA4 = false,
                        fullBleedA4 = false,
                        jpegQuality = quality.jpegQuality
                    )
                    ExportResult(
                        files = listOf(outFile),
                        mimeType = "application/pdf",
                        savedLocationMessage = outFile.name
                    )
                }

                ExportFormat.JPG -> {
                    val files = sourceBitmaps.mapIndexed { idx, bmp ->
                        val suffix = if (sourceBitmaps.size > 1) "_第${idx + 1}页" else ""
                        val f = File(exportCacheDir, "${safeBaseName}${suffix}_${stamp}.jpg")
                        BitmapIoUtils.saveJpeg(bmp, f, quality = quality.jpegQuality)
                        f
                    }
                    ExportResult(
                        files = files,
                        mimeType = "image/jpeg",
                        savedLocationMessage = "${files.size} 张 JPG"
                    )
                }

                ExportFormat.PNG -> {
                    val files = sourceBitmaps.mapIndexed { idx, bmp ->
                        val suffix = if (sourceBitmaps.size > 1) "_第${idx + 1}页" else ""
                        val f = File(exportCacheDir, "${safeBaseName}${suffix}_${stamp}.png")
                        BitmapIoUtils.savePng(bmp, f)
                        f
                    }
                    ExportResult(
                        files = files,
                        mimeType = "image/png",
                        savedLocationMessage = "${files.size} 张无损 PNG"
                    )
                }

                ExportFormat.LONG_IMAGE -> {
                    val outFile = File(exportCacheDir, "${safeBaseName}_长图_${stamp}.jpg")
                    val longBmp = stitchLongImage(sourceBitmaps, quality)
                    try {
                        BitmapIoUtils.saveJpeg(longBmp, outFile, quality = quality.jpegQuality)
                    } finally {
                        longBmp.recycle()
                    }
                    ExportResult(
                        files = listOf(outFile),
                        mimeType = "image/jpeg",
                        savedLocationMessage = outFile.name
                    )
                }
            }
        } finally {
            sourceBitmaps.forEach { it.recycle() }
        }
    }

    suspend fun exportAndSaveToDevice(
        project: ScanProject,
        format: ExportFormat,
        quality: ExportQuality = ExportQuality.HIGH_PRINT,
        collageLayout: A4CollageLayout = A4CollageLayout.AUTO,
        drawCutLines: Boolean = true
    ): String = withContext(Dispatchers.IO) {
        val result = exportToCache(project, format, quality, collageLayout, drawCutLines)
        val isPdf = format == ExportFormat.PDF_A4 ||
            format == ExportFormat.PDF_FIT ||
            format == ExportFormat.PDF_A4_COLLAGE
        val totalKb = (result.files.sumOf { it.length() } / 1024L).coerceAtLeast(1L)
        val sizeStr = if (totalKb >= 1024) String.format("%.1f MB", totalKb / 1024f) else "${totalKb} KB"

        if (isPdf) {
            val file = result.files.first()
            saveFileToDownloads(file, "application/pdf")
            "已保存至「下载/PocketScan/${file.name}」($sizeStr)"
        } else {
            result.files.forEach { file ->
                saveImageToGallery(file, result.mimeType)
            }
            if (result.files.size == 1) {
                "已保存至系统相册「Pictures/PocketScan」($sizeStr)"
            } else {
                "已将 ${result.files.size} 张图片保存至系统相册 ($sizeStr)"
            }
        }
    }

    fun buildShareIntent(result: ExportResult): Intent {
        val authority = "${context.packageName}.fileprovider"
        val uris = ArrayList<Uri>(result.files.map { file ->
            FileProvider.getUriForFile(context, authority, file)
        })

        return if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = result.mimeType
                putExtra(Intent.EXTRA_STREAM, uris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = result.mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    private suspend fun loadExportBitmaps(
        project: ScanProject,
        quality: ExportQuality
    ): List<Bitmap> {
        if (project.type == ProjectType.ID_CARD) {
            if (project.pages.isEmpty()) return emptyList()
            val fullSheet = repository.renderIdCardCompositeBitmap(project, previewScale = false)
            val maxSide = max(fullSheet.width, fullSheet.height)
            if (maxSide > quality.maxDimensionPx * 1.42f) {
                val scale = (quality.maxDimensionPx * 1.414f) / maxSide.toFloat()
                val scaled = Bitmap.createScaledBitmap(
                    fullSheet,
                    (fullSheet.width * scale).roundToInt().coerceAtLeast(600),
                    (fullSheet.height * scale).roundToInt().coerceAtLeast(800),
                    true
                )
                if (scaled !== fullSheet) fullSheet.recycle()
                return listOf(scaled)
            }
            return listOf(fullSheet)
        }
        return project.pages.mapNotNull { page ->
            val file = repository.getPageProcessedFile(project.id, page)
            BitmapIoUtils.decodeFile(file, maxDimension = quality.maxDimensionPx)
        }
    }

    private fun writePdf(
        bitmaps: List<Bitmap>,
        outputFile: File,
        fitA4: Boolean,
        fullBleedA4: Boolean,
        jpegQuality: Int
    ) {
        val pdf = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        try {
            bitmaps.forEachIndexed { index, rawBmp ->
                val bmp = if (jpegQuality < 92) {
                    val bos = ByteArrayOutputStream()
                    rawBmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, bos)
                    val bytes = bos.toByteArray()
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: rawBmp
                } else {
                    rawBmp
                }

                val isLandscape = bmp.width > bmp.height && !fullBleedA4
                val pageWidthPt: Int
                val pageHeightPt: Int

                if (fitA4) {
                    pageWidthPt = if (isLandscape) 842 else 595
                    pageHeightPt = if (isLandscape) 595 else 842
                } else {
                    pageWidthPt = 595
                    pageHeightPt = ((595f * bmp.height.toFloat()) / bmp.width.toFloat())
                        .roundToInt()
                        .coerceAtLeast(120)
                }

                val pageInfo = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, index + 1).create()
                val page = pdf.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                val dstRect = if (!fitA4 || fullBleedA4) {
                    RectF(0f, 0f, pageWidthPt.toFloat(), pageHeightPt.toFloat())
                } else {
                    val marginPt = 18f
                    val availW = pageWidthPt - marginPt * 2f
                    val availH = pageHeightPt - marginPt * 2f
                    val scale = min(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
                    val drawW = bmp.width * scale
                    val drawH = bmp.height * scale
                    val left = (pageWidthPt - drawW) / 2f
                    val top = (pageHeightPt - drawH) / 2f
                    RectF(left, top, left + drawW, top + drawH)
                }

                canvas.drawBitmap(bmp, null, dstRect, paint)
                pdf.finishPage(page)
                if (bmp !== rawBmp) bmp.recycle()
            }

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { out ->
                pdf.writeTo(out)
            }
        } finally {
            pdf.close()
        }
    }

    private fun stitchLongImage(bitmaps: List<Bitmap>, quality: ExportQuality): Bitmap {
        if (bitmaps.size == 1) {
            return bitmaps.first().copy(Bitmap.Config.ARGB_8888, false)
        }

        val maxTotalHeight = 16000
        var targetWidth = min(1560, quality.maxDimensionPx)
        val padding = 24
        val gap = 22

        fun calcHeight(w: Int): Int {
            val contentW = w - padding * 2
            var h = padding * 2
            bitmaps.forEachIndexed { i, b ->
                h += ((b.height.toFloat() / b.width.toFloat()) * contentW).roundToInt()
                if (i < bitmaps.lastIndex) h += gap
            }
            return h
        }

        var totalHeight = calcHeight(targetWidth)
        if (totalHeight > maxTotalHeight) {
            val ratio = maxTotalHeight.toFloat() / totalHeight.toFloat()
            targetWidth = (targetWidth * ratio).roundToInt().coerceAtLeast(640)
            totalHeight = calcHeight(targetWidth)
        }

        val out = Bitmap.createBitmap(targetWidth, totalHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(241, 245, 249))

        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = Color.rgb(203, 213, 225)
        }

        val contentW = targetWidth - padding * 2
        var currentY = padding.toFloat()
        for (i in bitmaps.indices) {
            val bmp = bitmaps[i]
            val pageH = (bmp.height.toFloat() / bmp.width.toFloat()) * contentW
            val rect = RectF(
                padding.toFloat(),
                currentY,
                (padding + contentW).toFloat(),
                currentY + pageH
            )
            canvas.drawBitmap(bmp, null, rect, bmpPaint)
            canvas.drawRect(rect, borderPaint)
            currentY += pageH + gap
        }
        return out
    }

    private fun saveFileToDownloads(sourceFile: File, mimeType: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, sourceFile.name)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/PocketScan")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法写入系统下载目录")
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "PocketScan"
            ).apply { mkdirs() }
            sourceFile.copyTo(File(dir, sourceFile.name), overwrite = true)
        }
    }

    private fun saveImageToGallery(sourceFile: File, mimeType: String) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PocketScan")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("无法保存到系统相册")
        resolver.openOutputStream(uri)?.use { out ->
            sourceFile.inputStream().use { input -> input.copyTo(out) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        return cleaned.ifBlank { "轻扫文档" }.take(48)
    }
}
