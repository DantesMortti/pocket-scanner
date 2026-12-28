package com.klein.pocketscanner.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.klein.pocketscanner.cv.DocumentEdgeDetector
import com.klein.pocketscanner.cv.OpenCvBridge
import com.klein.pocketscanner.data.ProjectRepository
import com.klein.pocketscanner.export.DocumentExporter
import com.klein.pocketscanner.model.AspectRatioPreset
import com.klein.pocketscanner.model.ExportFormat
import com.klein.pocketscanner.model.ExportQuality
import com.klein.pocketscanner.model.IdCardLayoutMode
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanFilterType
import com.klein.pocketscanner.model.ScanProject
import com.klein.pocketscanner.model.WatermarkConfig
import com.klein.pocketscanner.util.BitmapIoUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Draft session holding an active image being cropped & filtered before committing to disk.
 */
data class CropDraftSession(
    val projectId: String?,
    val projectType: ProjectType,
    val existingPageId: String?,
    val role: String,
    val sourceBitmap: Bitmap,
    val initialQuad: NormalizedQuad,
    val initialRotation: Int = 0,
    val initialFilter: ScanFilterType = ScanFilterType.SOFT_ENHANCE,
    val initialFilterStrength: Float = initialFilter.defaultStrength,
    val initialAspectPreset: AspectRatioPreset = AspectRatioPreset.AUTO_TRUE,
    val initialContrast: Float = 1.0f,
    val initialBrightness: Float = 0.0f,
    val qualityHint: String? = null
)

class ScannerViewModel(application: Application) : AndroidViewModel(application) {

    val repository = ProjectRepository(application.applicationContext)
    private val exporter = DocumentExporter(application.applicationContext, repository)

    private val _projects = MutableStateFlow<List<ScanProject>>(emptyList())
    val projects: StateFlow<List<ScanProject>> = _projects.asStateFlow()

    private val _currentProject = MutableStateFlow<ScanProject?>(null)
    val currentProject: StateFlow<ScanProject?> = _currentProject.asStateFlow()

    private val _cropDraft = MutableStateFlow<CropDraftSession?>(null)
    val cropDraft: StateFlow<CropDraftSession?> = _cropDraft.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    init {
        OpenCvBridge.ensureInitialized()
        refreshProjects()
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun postMessage(msg: String) {
        _toastMessage.value = msg
    }

    fun refreshProjects() {
        viewModelScope.launch {
            _projects.value = repository.loadAllProjects()
        }
    }

    fun openProject(projectId: String, onLoaded: ((ScanProject) -> Unit)? = null) {
        viewModelScope.launch {
            val loaded = repository.loadProject(projectId)
            _currentProject.value = loaded
            if (loaded != null) {
                onLoaded?.invoke(loaded)
            }
        }
    }

    fun createIdCardProjectAndOpen(onCreated: (ScanProject) -> Unit) {
        viewModelScope.launch {
            val created = repository.createNewProject(ProjectType.ID_CARD)
            _currentProject.value = created
            refreshProjects()
            onCreated(created)
        }
    }

    fun renameProject(projectId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            val target = repository.loadProject(projectId) ?: return@launch
            val saved = repository.saveProjectMetadata(target.copy(title = trimmed))
            if (_currentProject.value?.id == projectId) {
                _currentProject.value = saved
            }
            refreshProjects()
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            repository.deleteProject(projectId)
            if (_currentProject.value?.id == projectId) {
                _currentProject.value = null
            }
            refreshProjects()
            _toastMessage.value = "已删除扫描项目"
        }
    }

    fun updateIdCardSettings(
        projectId: String,
        layoutMode: IdCardLayoutMode? = null,
        watermarkConfig: WatermarkConfig? = null
    ) {
        viewModelScope.launch {
            val proj = _currentProject.value?.takeIf { it.id == projectId }
                ?: repository.loadProject(projectId)
                ?: return@launch
            val updated = proj.copy(
                idLayoutMode = layoutMode ?: proj.idLayoutMode,
                watermarkConfig = watermarkConfig ?: proj.watermarkConfig
            )
            val saved = repository.saveProjectMetadata(updated)
            _currentProject.value = saved
            refreshProjects()
        }
    }

    /**
     * Starts a single-image crop & filter session from a captured camera file.
     * Uses high-resolution OpenCV detection (or blends with live preview quad hint if detection missed)
     * plus smart scene-aware default filter (ID_NATURAL for ID cards, SOFT_ENHANCE for documents).
     */
    fun prepareCropFromFile(
        file: File,
        liveHintQuad: NormalizedQuad?,
        projectId: String?,
        projectType: ProjectType,
        role: String,
        onReady: () -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val draft = withContext(Dispatchers.IO) {
                val bmp = BitmapIoUtils.decodeFile(file, maxDimension = 2560) ?: return@withContext null
                val stillDetection = DocumentEdgeDetector.detectQuadWithConfidence(bmp, fastPreviewMode = false)
                val chosenQuad = when {
                    stillDetection.quad != null && stillDetection.confidence >= 0.42f -> stillDetection.quad
                    liveHintQuad != null && liveHintQuad.isConvexAndValid(0.08f) -> liveHintQuad
                    stillDetection.quad != null -> stillDetection.quad
                    else -> NormalizedQuad.defaultInset(0.055f)
                }
                val sharpness = DocumentEdgeDetector.assessSharpness(bmp)
                val defaultFilter = ScanFilterType.defaultForProject(projectType)
                val defaultAspect = if (projectType == ProjectType.ID_CARD) {
                    AspectRatioPreset.ID_CARD
                } else {
                    AspectRatioPreset.AUTO_TRUE
                }
                CropDraftSession(
                    projectId = projectId,
                    projectType = projectType,
                    existingPageId = null,
                    role = role,
                    sourceBitmap = bmp,
                    initialQuad = chosenQuad,
                    initialFilter = defaultFilter,
                    initialFilterStrength = defaultFilter.defaultStrength,
                    initialAspectPreset = defaultAspect,
                    qualityHint = sharpness.hintMessage
                )
            }
            _isBusy.value = false
            if (draft != null) {
                _cropDraft.value = draft
                onReady()
            } else {
                _toastMessage.value = "无法读取拍摄图片，请重试"
            }
        }
    }

    fun prepareCropFromUri(
        uri: Uri,
        projectId: String?,
        projectType: ProjectType,
        role: String,
        onReady: () -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val ctx = getApplication<Application>().applicationContext
            val draft = withContext(Dispatchers.IO) {
                val bmp = BitmapIoUtils.decodeUriNormalized(ctx, uri, maxDimension = 2560) ?: return@withContext null
                val detected = DocumentEdgeDetector.detectQuad(bmp)
                val sharpness = DocumentEdgeDetector.assessSharpness(bmp)
                val defaultFilter = ScanFilterType.defaultForProject(projectType)
                val defaultAspect = if (projectType == ProjectType.ID_CARD) {
                    AspectRatioPreset.ID_CARD
                } else {
                    AspectRatioPreset.AUTO_TRUE
                }
                CropDraftSession(
                    projectId = projectId,
                    projectType = projectType,
                    existingPageId = null,
                    role = role,
                    sourceBitmap = bmp,
                    initialQuad = detected,
                    initialFilter = defaultFilter,
                    initialFilterStrength = defaultFilter.defaultStrength,
                    initialAspectPreset = defaultAspect,
                    qualityHint = sharpness.hintMessage
                )
            }
            _isBusy.value = false
            if (draft != null) {
                _cropDraft.value = draft
                onReady()
            } else {
                _toastMessage.value = "无法读取所选相册图片"
            }
        }
    }

    /**
     * Batch import multiple gallery images into a document project with OpenCV soft edge detection & SOFT_ENHANCE.
     */
    fun importBatchUrisToDocument(
        uris: List<Uri>,
        existingProjectId: String?,
        onSingleReadyForCrop: () -> Unit,
        onBatchComplete: (ScanProject) -> Unit
    ) {
        if (uris.isEmpty()) return
        if (uris.size == 1) {
            prepareCropFromUri(
                uri = uris.first(),
                projectId = existingProjectId,
                projectType = ProjectType.DOCUMENT,
                role = "PAGE",
                onReady = onSingleReadyForCrop
            )
            return
        }

        viewModelScope.launch {
            _isBusy.value = true
            val ctx = getApplication<Application>().applicationContext
            val finalProject = withContext(Dispatchers.IO) {
                var proj = if (existingProjectId != null) {
                    repository.loadProject(existingProjectId)
                } else {
                    null
                } ?: repository.createNewProject(ProjectType.DOCUMENT)

                val defaultFilter = ScanFilterType.SOFT_ENHANCE
                for (uri in uris) {
                    val bmp = BitmapIoUtils.decodeUriNormalized(ctx, uri, maxDimension = 2560) ?: continue
                    val quad = DocumentEdgeDetector.detectQuad(bmp)
                    proj = repository.addOrUpdateScannedPage(
                        projectId = proj.id,
                        existingPageId = null,
                        rawBitmap = bmp,
                        quad = quad,
                        rotationDegrees = 0,
                        filter = defaultFilter,
                        filterStrength = defaultFilter.defaultStrength,
                        aspectPreset = AspectRatioPreset.AUTO_TRUE,
                        contrastBoost = 1.0f,
                        brightnessOffset = 0.0f,
                        role = "PAGE"
                    ) ?: proj
                    bmp.recycle()
                }
                proj
            }
            _currentProject.value = finalProject
            refreshProjects()
            _isBusy.value = false
            _toastMessage.value = "已使用柔和增强导入 ${uris.size} 页文档，点击任意页可微调"
            onBatchComplete(finalProject)
        }
    }

    fun prepareReEditPage(
        projectId: String,
        pageId: String,
        onReady: () -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val draft = withContext(Dispatchers.IO) {
                val proj = repository.loadProject(projectId) ?: return@withContext null
                val page = proj.pages.find { it.id == pageId } ?: return@withContext null
                val rawFile = repository.getPageRawFile(projectId, page)
                val bmp = BitmapIoUtils.decodeFile(rawFile, maxDimension = 2560) ?: return@withContext null
                CropDraftSession(
                    projectId = proj.id,
                    projectType = proj.type,
                    existingPageId = page.id,
                    role = page.role,
                    sourceBitmap = bmp,
                    initialQuad = page.quad,
                    initialRotation = page.rotationDegrees,
                    initialFilter = page.filter,
                    initialFilterStrength = page.filterStrength,
                    initialAspectPreset = page.aspectPreset,
                    initialContrast = page.contrastBoost,
                    initialBrightness = page.brightnessOffset
                )
            }
            _isBusy.value = false
            if (draft != null) {
                _cropDraft.value = draft
                onReady()
            } else {
                _toastMessage.value = "无法加载原始图片"
            }
        }
    }

    fun commitCropDraft(
        quad: NormalizedQuad,
        rotationDegrees: Int,
        filter: ScanFilterType,
        filterStrength: Float,
        aspectPreset: AspectRatioPreset,
        contrastBoost: Float,
        brightnessOffset: Float,
        onCommitted: (ScanProject) -> Unit
    ) {
        val draft = _cropDraft.value ?: return
        viewModelScope.launch {
            _isBusy.value = true
            val savedProject = withContext(Dispatchers.IO) {
                val targetProject = if (draft.projectId != null) {
                    repository.loadProject(draft.projectId)
                } else {
                    null
                } ?: repository.createNewProject(draft.projectType)

                repository.addOrUpdateScannedPage(
                    projectId = targetProject.id,
                    existingPageId = draft.existingPageId,
                    rawBitmap = if (draft.existingPageId == null) draft.sourceBitmap else null,
                    quad = quad,
                    rotationDegrees = rotationDegrees,
                    filter = filter,
                    filterStrength = filterStrength,
                    aspectPreset = aspectPreset,
                    contrastBoost = contrastBoost,
                    brightnessOffset = brightnessOffset,
                    role = draft.role
                )
            }
            _cropDraft.value = null
            _isBusy.value = false
            if (savedProject != null) {
                _currentProject.value = savedProject
                refreshProjects()
                onCommitted(savedProject)
            } else {
                _toastMessage.value = "保存扫描页失败"
            }
        }
    }

    fun applyFilterToAllPages(projectId: String, filter: ScanFilterType, strength: Float) {
        viewModelScope.launch {
            _isBusy.value = true
            val updated = repository.applyFilterToAllPages(projectId, filter, strength)
            _isBusy.value = false
            if (updated != null) {
                _currentProject.value = updated
                refreshProjects()
                _toastMessage.value = "已为全部 ${updated.pages.size} 页统一应用「${filter.label}」"
            }
        }
    }

    fun discardCropDraft() {
        _cropDraft.value = null
    }

    fun deletePage(projectId: String, pageId: String) {
        viewModelScope.launch {
            val updated = repository.deletePage(projectId, pageId)
            if (updated != null) {
                _currentProject.value = updated
                refreshProjects()
            }
        }
    }

    fun movePage(projectId: String, pageId: String, delta: Int) {
        viewModelScope.launch {
            val updated = repository.movePage(projectId, pageId, delta)
            if (updated != null) {
                _currentProject.value = updated
                refreshProjects()
            }
        }
    }

    fun saveExportToDevice(project: ScanProject, format: ExportFormat, quality: ExportQuality) {
        viewModelScope.launch {
            _isBusy.value = true
            val msg = runCatching {
                exporter.exportAndSaveToDevice(project, format, quality)
            }.getOrElse { e ->
                "导出失败：${e.message ?: "未知错误"}"
            }
            _isBusy.value = false
            _toastMessage.value = msg
        }
    }

    fun shareExport(
        project: ScanProject,
        format: ExportFormat,
        quality: ExportQuality,
        onShareIntentReady: (Intent) -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val intentResult = runCatching {
                val res = exporter.exportToCache(project, format, quality)
                exporter.buildShareIntent(res)
            }
            _isBusy.value = false
            intentResult.onSuccess { intent ->
                onShareIntentReady(Intent.createChooser(intent, "分享 / 导出「${project.title}」"))
            }.onFailure { e ->
                _toastMessage.value = "生成分享文件失败：${e.message ?: "未知错误"}"
            }
        }
    }
}
