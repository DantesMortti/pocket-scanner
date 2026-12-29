package com.klein.pocketscanner.data

import android.content.Context
import android.graphics.Bitmap
import com.klein.pocketscanner.cv.IdCardCompositor
import com.klein.pocketscanner.cv.ScanFilterEngine
import com.klein.pocketscanner.model.AspectRatioPreset
import com.klein.pocketscanner.model.CertTemplateType
import com.klein.pocketscanner.model.IdCardLayoutMode
import com.klein.pocketscanner.model.IdCardSide
import com.klein.pocketscanner.model.NormalizedPoint
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanFilterType
import com.klein.pocketscanner.model.ScanProject
import com.klein.pocketscanner.model.ScannedPage
import com.klein.pocketscanner.model.WatermarkConfig
import com.klein.pocketscanner.util.BitmapIoUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Pure local offline repository storing scan projects under app-private filesDir/projects/<id>/.
 * Fully backward-compatible with v1.0.0 / v1.1.0 project.json metadata.
 */
class ProjectRepository(private val context: Context) {

    private val rootDir: File
        get() = File(context.filesDir, "projects").apply { mkdirs() }

    fun getProjectDir(projectId: String): File =
        File(rootDir, projectId).apply { mkdirs() }

    fun getPageProcessedFile(projectId: String, page: ScannedPage): File =
        File(getProjectDir(projectId), page.processedImageFileName)

    fun getPageRawFile(projectId: String, page: ScannedPage): File =
        File(getProjectDir(projectId), page.rawImageFileName)

    suspend fun loadAllProjects(): List<ScanProject> = withContext(Dispatchers.IO) {
        val dirs = rootDir.listFiles()?.filter { it.isDirectory } ?: emptyList()
        dirs.mapNotNull { dir ->
            val metaFile = File(dir, "project.json")
            if (!metaFile.exists()) return@mapNotNull null
            runCatching { parseProjectJson(JSONObject(metaFile.readText(Charsets.UTF_8))) }.getOrNull()
        }.sortedByDescending { it.updatedAt }
    }

    suspend fun loadProject(projectId: String): ScanProject? = withContext(Dispatchers.IO) {
        val metaFile = File(getProjectDir(projectId), "project.json")
        if (!metaFile.exists()) return@withContext null
        runCatching { parseProjectJson(JSONObject(metaFile.readText(Charsets.UTF_8))) }.getOrNull()
    }

    suspend fun createNewProject(
        type: ProjectType,
        certTemplate: CertTemplateType = CertTemplateType.ID_CARD,
        customTitle: String? = null
    ): ScanProject = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("MMdd_HHmm", Locale.CHINA).format(Date(now))
        val defaultTitle = when (type) {
            ProjectType.DOCUMENT -> "扫描文档_$stamp"
            ProjectType.ID_CARD -> "${certTemplate.defaultTitlePrefix}_$stamp"
        }
        val project = ScanProject(
            id = UUID.randomUUID().toString(),
            title = customTitle?.takeIf { it.isNotBlank() } ?: defaultTitle,
            type = type,
            createdAt = now,
            updatedAt = now,
            pages = emptyList(),
            certTemplate = certTemplate
        )
        saveProjectMetadata(project)
        project
    }

    suspend fun saveProjectMetadata(project: ScanProject): ScanProject = withContext(Dispatchers.IO) {
        val updated = project.copy(updatedAt = System.currentTimeMillis())
        val dir = getProjectDir(updated.id)
        val metaFile = File(dir, "project.json")
        metaFile.writeText(serializeProjectJson(updated).toString(2), Charsets.UTF_8)
        updated
    }

    suspend fun addOrUpdateScannedPage(
        projectId: String,
        existingPageId: String?,
        rawBitmap: Bitmap?,
        quad: NormalizedQuad,
        rotationDegrees: Int,
        filter: ScanFilterType,
        filterStrength: Float = filter.defaultStrength,
        aspectPreset: AspectRatioPreset = AspectRatioPreset.AUTO_TRUE,
        contrastBoost: Float = 1.0f,
        brightnessOffset: Float = 0.0f,
        role: String = "PAGE"
    ): ScanProject? = withContext(Dispatchers.IO) {
        val project = loadProject(projectId) ?: return@withContext null
        val dir = getProjectDir(projectId)

        val pageId = existingPageId ?: UUID.randomUUID().toString()
        val rawFileName = "raw_$pageId.jpg"
        val procFileName = "proc_$pageId.jpg"
        val rawFile = File(dir, rawFileName)
        val procFile = File(dir, procFileName)

        val sourceBitmap: Bitmap = when {
            rawBitmap != null -> {
                BitmapIoUtils.saveJpeg(rawBitmap, rawFile, quality = 94)
                rawBitmap
            }
            rawFile.exists() -> BitmapIoUtils.decodeFile(rawFile, maxDimension = 2560) ?: return@withContext null
            else -> return@withContext null
        }

        val forcedRatio = if (project.type == ProjectType.ID_CARD) {
            project.certTemplate.aspectRatio
        } else {
            null
        }

        val processedBitmap = ScanFilterEngine.processScan(
            source = sourceBitmap,
            quad = quad,
            rotationDegrees = rotationDegrees,
            filter = filter,
            filterStrength = filterStrength,
            aspectPreset = aspectPreset,
            contrastBoost = contrastBoost,
            brightnessOffset = brightnessOffset,
            maxOutputDimension = if (project.type == ProjectType.ID_CARD) 1900 else 2480,
            forcedAspectRatio = forcedRatio
        )
        BitmapIoUtils.saveJpeg(processedBitmap, procFile, quality = 93)
        processedBitmap.recycle()
        if (rawBitmap == null) {
            sourceBitmap.recycle()
        }

        val newPage = ScannedPage(
            id = pageId,
            rawImageFileName = rawFileName,
            processedImageFileName = procFileName,
            quad = quad,
            filter = filter,
            filterStrength = filterStrength,
            aspectPreset = aspectPreset,
            rotationDegrees = ((rotationDegrees % 360) + 360) % 360,
            contrastBoost = contrastBoost,
            brightnessOffset = brightnessOffset,
            role = role
        )

        val updatedPages = if (project.type == ProjectType.ID_CARD && role != "PAGE") {
            val filtered = project.pages.filterNot { it.role == role || it.id == pageId }.toMutableList()
            project.pages.filter { it.role == role && it.id != pageId }.forEach { old ->
                File(dir, old.rawImageFileName).delete()
                File(dir, old.processedImageFileName).delete()
            }
            filtered.add(newPage)
            filtered.sortedBy { if (it.role == IdCardSide.FRONT.roleKey) 0 else 1 }
        } else {
            val idx = project.pages.indexOfFirst { it.id == pageId }
            if (idx >= 0) {
                project.pages.toMutableList().apply { set(idx, newPage) }
            } else {
                project.pages + newPage
            }
        }

        saveProjectMetadata(project.copy(pages = updatedPages))
    }

    /**
     * Overwrites the processed page bitmap with the user's inpaint-retouched bitmap.
     */
    suspend fun saveRetouchedPageBitmap(
        projectId: String,
        pageId: String,
        retouchedBitmap: Bitmap
    ): ScanProject? = withContext(Dispatchers.IO) {
        val project = loadProject(projectId) ?: return@withContext null
        val page = project.pages.find { it.id == pageId } ?: return@withContext null
        val procFile = getPageProcessedFile(projectId, page)
        BitmapIoUtils.saveJpeg(retouchedBitmap, procFile, quality = 94)
        saveProjectMetadata(project)
    }

    suspend fun applyFilterToAllPages(
        projectId: String,
        filter: ScanFilterType,
        filterStrength: Float = filter.defaultStrength
    ): ScanProject? = withContext(Dispatchers.IO) {
        val project = loadProject(projectId) ?: return@withContext null
        val dir = getProjectDir(projectId)
        val forcedRatio = if (project.type == ProjectType.ID_CARD) project.certTemplate.aspectRatio else null

        val updatedPages = project.pages.map { page ->
            val rawFile = File(dir, page.rawImageFileName)
            val procFile = File(dir, page.processedImageFileName)
            val rawBmp = BitmapIoUtils.decodeFile(rawFile, maxDimension = 2560)
            if (rawBmp != null) {
                val processed = ScanFilterEngine.processScan(
                    source = rawBmp,
                    quad = page.quad,
                    rotationDegrees = page.rotationDegrees,
                    filter = filter,
                    filterStrength = filterStrength,
                    aspectPreset = page.aspectPreset,
                    contrastBoost = page.contrastBoost,
                    brightnessOffset = page.brightnessOffset,
                    maxOutputDimension = if (project.type == ProjectType.ID_CARD) 1900 else 2480,
                    forcedAspectRatio = forcedRatio
                )
                BitmapIoUtils.saveJpeg(processed, procFile, quality = 93)
                processed.recycle()
                rawBmp.recycle()
            }
            page.copy(filter = filter, filterStrength = filterStrength)
        }
        saveProjectMetadata(project.copy(pages = updatedPages))
    }

    suspend fun deletePage(projectId: String, pageId: String): ScanProject? = withContext(Dispatchers.IO) {
        val project = loadProject(projectId) ?: return@withContext null
        val dir = getProjectDir(projectId)
        val target = project.pages.find { it.id == pageId }
        if (target != null) {
            File(dir, target.rawImageFileName).delete()
            File(dir, target.processedImageFileName).delete()
        }
        val remaining = project.pages.filterNot { it.id == pageId }
        saveProjectMetadata(project.copy(pages = remaining))
    }

    suspend fun movePage(projectId: String, pageId: String, delta: Int): ScanProject? = withContext(Dispatchers.IO) {
        val project = loadProject(projectId) ?: return@withContext null
        val list = project.pages.toMutableList()
        val idx = list.indexOfFirst { it.id == pageId }
        if (idx < 0) return@withContext project
        val targetIdx = (idx + delta).coerceIn(0, list.lastIndex)
        if (targetIdx == idx) return@withContext project
        val item = list.removeAt(idx)
        list.add(targetIdx, item)
        saveProjectMetadata(project.copy(pages = list))
    }

    suspend fun deleteProject(projectId: String) = withContext(Dispatchers.IO) {
        getProjectDir(projectId).deleteRecursively()
    }

    suspend fun renderIdCardCompositeBitmap(
        project: ScanProject,
        previewScale: Boolean
    ): Bitmap = withContext(Dispatchers.IO) {
        val frontPage = project.pages.find { it.role == IdCardSide.FRONT.roleKey }
        val backPage = project.pages.find { it.role == IdCardSide.BACK.roleKey }
        val frontBmp = frontPage?.let { BitmapIoUtils.decodeFile(getPageProcessedFile(project.id, it), 1900) }
        val backBmp = backPage?.let { BitmapIoUtils.decodeFile(getPageProcessedFile(project.id, it), 1900) }
        try {
            IdCardCompositor.composeIdCardSheet(
                frontBitmap = frontBmp,
                backBitmap = backBmp,
                layoutMode = project.idLayoutMode,
                watermark = project.watermarkConfig,
                template = project.certTemplate,
                previewScale = previewScale
            )
        } finally {
            frontBmp?.recycle()
            backBmp?.recycle()
        }
    }

    private fun serializeProjectJson(project: ScanProject): JSONObject {
        val pagesArr = JSONArray()
        for (p in project.pages) {
            val quadObj = JSONObject().apply {
                put("tlX", p.quad.topLeft.x.toDouble())
                put("tlY", p.quad.topLeft.y.toDouble())
                put("trX", p.quad.topRight.x.toDouble())
                put("trY", p.quad.topRight.y.toDouble())
                put("brX", p.quad.bottomRight.x.toDouble())
                put("brY", p.quad.bottomRight.y.toDouble())
                put("blX", p.quad.bottomLeft.x.toDouble())
                put("blY", p.quad.bottomLeft.y.toDouble())
            }
            pagesArr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("rawImageFileName", p.rawImageFileName)
                    put("processedImageFileName", p.processedImageFileName)
                    put("quad", quadObj)
                    put("filter", p.filter.name)
                    put("filterStrength", p.filterStrength.toDouble())
                    put("aspectPreset", p.aspectPreset.name)
                    put("rotationDegrees", p.rotationDegrees)
                    put("contrastBoost", p.contrastBoost.toDouble())
                    put("brightnessOffset", p.brightnessOffset.toDouble())
                    put("role", p.role)
                }
            )
        }

        val wm = project.watermarkConfig
        val wmObj = JSONObject().apply {
            put("enabled", wm.enabled)
            put("text", wm.text)
            put("includeDate", wm.includeDate)
            put("opacity", wm.opacity.toDouble())
            put("colorHex", wm.colorHex)
            put("fullPageTiled", wm.fullPageTiled)
        }

        return JSONObject().apply {
            put("id", project.id)
            put("title", project.title)
            put("type", project.type.name)
            put("certTemplate", project.certTemplate.name)
            put("createdAt", project.createdAt)
            put("updatedAt", project.updatedAt)
            put("idLayoutMode", project.idLayoutMode.name)
            put("watermarkConfig", wmObj)
            put("pages", pagesArr)
        }
    }

    private fun parseProjectJson(obj: JSONObject): ScanProject {
        val type = runCatching {
            ProjectType.valueOf(obj.optString("type", ProjectType.DOCUMENT.name))
        }.getOrDefault(ProjectType.DOCUMENT)

        val certTemplate = CertTemplateType.fromStoredName(
            obj.optString("certTemplate", CertTemplateType.ID_CARD.name)
        )

        val pagesArr = obj.optJSONArray("pages") ?: JSONArray()
        val pages = mutableListOf<ScannedPage>()
        for (i in 0 until pagesArr.length()) {
            val p = pagesArr.getJSONObject(i)
            val q = p.optJSONObject("quad")
            val quad = if (q != null) {
                NormalizedQuad(
                    topLeft = NormalizedPoint(q.optDouble("tlX", 0.0).toFloat(), q.optDouble("tlY", 0.0).toFloat()),
                    topRight = NormalizedPoint(q.optDouble("trX", 1.0).toFloat(), q.optDouble("trY", 0.0).toFloat()),
                    bottomRight = NormalizedPoint(q.optDouble("brX", 1.0).toFloat(), q.optDouble("brY", 1.0).toFloat()),
                    bottomLeft = NormalizedPoint(q.optDouble("blX", 0.0).toFloat(), q.optDouble("blY", 1.0).toFloat())
                )
            } else {
                NormalizedQuad.full()
            }
            val filter = ScanFilterType.fromStoredName(
                name = p.optString("filter", ""),
                projectType = type
            )
            val aspectPreset = runCatching {
                AspectRatioPreset.valueOf(p.optString("aspectPreset", AspectRatioPreset.AUTO_TRUE.name))
            }.getOrDefault(AspectRatioPreset.AUTO_TRUE)

            pages.add(
                ScannedPage(
                    id = p.getString("id"),
                    rawImageFileName = p.getString("rawImageFileName"),
                    processedImageFileName = p.getString("processedImageFileName"),
                    quad = quad,
                    filter = filter,
                    filterStrength = p.optDouble("filterStrength", filter.defaultStrength.toDouble()).toFloat(),
                    aspectPreset = aspectPreset,
                    rotationDegrees = p.optInt("rotationDegrees", 0),
                    contrastBoost = p.optDouble("contrastBoost", 1.0).toFloat(),
                    brightnessOffset = p.optDouble("brightnessOffset", 0.0).toFloat(),
                    role = p.optString("role", "PAGE")
                )
            )
        }

        val wmObj = obj.optJSONObject("watermarkConfig")
        val wm = if (wmObj != null) {
            WatermarkConfig(
                enabled = wmObj.optBoolean("enabled", true),
                text = wmObj.optString("text", "仅供办理相关业务使用 再次复印无效"),
                includeDate = wmObj.optBoolean("includeDate", true),
                opacity = wmObj.optDouble("opacity", 0.20).toFloat(),
                colorHex = wmObj.optLong("colorHex", 0xFFD32F2F),
                fullPageTiled = wmObj.optBoolean("fullPageTiled", false)
            )
        } else {
            WatermarkConfig()
        }

        val layoutMode = runCatching {
            IdCardLayoutMode.valueOf(obj.optString("idLayoutMode", IdCardLayoutMode.A4_REAL_SIZE.name))
        }.getOrDefault(IdCardLayoutMode.A4_REAL_SIZE)

        return ScanProject(
            id = obj.getString("id"),
            title = obj.optString("title", "未命名扫描"),
            type = type,
            createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
            pages = pages,
            certTemplate = certTemplate,
            idLayoutMode = layoutMode,
            watermarkConfig = wm
        )
    }
}
