package com.klein.pocketscanner.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.klein.pocketscanner.BuildConfig
import com.klein.pocketscanner.cv.DocumentEdgeDetector
import com.klein.pocketscanner.cv.OpenCvBridge
import com.klein.pocketscanner.data.ProjectRepository
import com.klein.pocketscanner.export.DocumentExporter
import com.klein.pocketscanner.model.A4CollageLayout
import com.klein.pocketscanner.model.AspectRatioPreset
import com.klein.pocketscanner.model.CertTemplateType
import com.klein.pocketscanner.model.ExportFormat
import com.klein.pocketscanner.model.ExportQuality
import com.klein.pocketscanner.model.IdCardLayoutMode
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanFilterType
import com.klein.pocketscanner.model.ScanProject
import com.klein.pocketscanner.model.WatermarkConfig
import com.klein.pocketscanner.update.AppUpdateManager
import com.klein.pocketscanner.update.DownloadRoute
import com.klein.pocketscanner.update.UpdateCheckOutcome
import com.klein.pocketscanner.update.UpdateReleaseInfo
import com.klein.pocketscanner.util.BitmapIoUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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

data class RetouchDraftSession(
    val projectId: String,
    val pageId: String,
    val bitmap: Bitmap
)

sealed class UpdateDialogState {
    data object Hidden : UpdateDialogState()
    data class Available(val info: UpdateReleaseInfo) : UpdateDialogState()
    data class Downloading(
        val info: UpdateReleaseInfo,
        val route: DownloadRoute,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : UpdateDialogState()
    data class ReadyToInstall(val info: UpdateReleaseInfo, val apkFile: File) : UpdateDialogState()
    data class DownloadError(val info: UpdateReleaseInfo, val message: String) : UpdateDialogState()
}

class ScannerViewModel(application: Application) : AndroidViewModel(application) {

    val repository = ProjectRepository(application.applicationContext)
    val updateManager = AppUpdateManager(application.applicationContext)
    private val exporter = DocumentExporter(application.applicationContext, repository)

    private val _projects = MutableStateFlow<List<ScanProject>>(emptyList())
    val projects: StateFlow<List<ScanProject>> = _projects.asStateFlow()

    private val _currentProject = MutableStateFlow<ScanProject?>(null)
    val currentProject: StateFlow<ScanProject?> = _currentProject.asStateFlow()

    private val _cropDraft = MutableStateFlow<CropDraftSession?>(null)
    val cropDraft: StateFlow<CropDraftSession?> = _cropDraft.asStateFlow()

    private val _retouchDraft = MutableStateFlow<RetouchDraftSession?>(null)
    val retouchDraft: StateFlow<RetouchDraftSession?> = _retouchDraft.asStateFlow()

    private val _updateDialogState = MutableStateFlow<UpdateDialogState>(UpdateDialogState.Hidden)
    val updateDialogState: StateFlow<UpdateDialogState> = _updateDialogState.asStateFlow()

    private val _availableUpdate = MutableStateFlow<UpdateReleaseInfo?>(null)
    val availableUpdate: StateFlow<UpdateReleaseInfo?> = _availableUpdate.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private var downloadJob: Job? = null

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    init {
        OpenCvBridge.ensureInitialized()
        refreshProjects()
        // Silent, non-intrusive background update check on launch
        checkForUpdates(silent = true)
    }

    fun checkForUpdates(silent: Boolean = false) {
        if (_isCheckingUpdate.value) return
        viewModelScope.launch {
            _isCheckingUpdate.value = true
            val outcome = updateManager.checkLatestRelease(BuildConfig.VERSION_NAME)
            _isCheckingUpdate.value = false
            when (outcome) {
                is UpdateCheckOutcome.UpdateAvailable -> {
                    _availableUpdate.value = outcome.info
                    _updateDialogState.value = UpdateDialogState.Available(outcome.info)
                }
                is UpdateCheckOutcome.UpToDate -> {
                    _availableUpdate.value = null
                    if (!silent) {
                        _toastMessage.value = "当前已是最新版本 (v${BuildConfig.VERSION_NAME})"
                    }
                }
                is UpdateCheckOutcome.Failed -> {
                    if (!silent) {
                        _toastMessage.value = outcome.message
                    }
                }
            }
        }
    }

    fun openUpdateDialogIfAvailable() {
        val info = _availableUpdate.value
        if (info != null) {
            _updateDialogState.value = UpdateDialogState.Available(info)
        } else {
            checkForUpdates(silent = false)
        }
    }

    fun startApkDownload(route: DownloadRoute, onReadyToInstall: (File) -> Unit) {
        val info = when (val s = _updateDialogState.value) {
            is UpdateDialogState.Available -> s.info
            is UpdateDialogState.DownloadError -> s.info
            else -> return
        }
        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _updateDialogState.value = UpdateDialogState.Downloading(info, route, 0L, info.sizeBytes)
            try {
                val apkFile = updateManager.downloadApk(info, route) { downloaded, total ->
                    _updateDialogState.value = UpdateDialogState.Downloading(info, route, downloaded, total)
                }
                _updateDialogState.value = UpdateDialogState.ReadyToInstall(info, apkFile)
                if (updateManager.canRequestPackageInstalls()) {
                    onReadyToInstall(apkFile)
                }
            } catch (_: CancellationException) {
                _updateDialogState.value = UpdateDialogState.Available(info)
            } catch (e: Throwable) {
                _updateDialogState.value = UpdateDialogState.DownloadError(
                    info = info,
                    message = e.message ?: "下载失败，请尝试切换国内加速镜像"
                )
            }
        }
    }

    fun cancelApkDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun dismissUpdateDialog() {
        if (_updateDialogState.value !is UpdateDialogState.Downloading) {
            _updateDialogState.value = UpdateDialogState.Hidden
        }
    }

    fun clearToast() {
        _toastMessage.value = null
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

    fun createCertProjectAndOpen(
        template: CertTemplateType = CertTemplateType.ID_CARD,
        onCreated: (ScanProject) -> Unit
    ) {
        viewModelScope.launch {
            val created = repository.createNewProject(ProjectType.ID_CARD, certTemplate = template)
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
        certTemplate: CertTemplateType? = null,
        layoutMode: IdCardLayoutMode? = null,
        watermarkConfig: WatermarkConfig? = null
    ) {
        viewModelScope.launch {
            val proj = _currentProject.value?.takeIf { it.id == projectId }
                ?: repository.loadProject(projectId)
                ?: return@launch
            val updated = proj.copy(
                certTemplate = certTemplate ?: proj.certTemplate,
                idLayoutMode = layoutMode ?: proj.idLayoutMode,
                watermarkConfig = watermarkConfig ?: proj.watermarkConfig
            )
            val saved = repository.saveProjectMetadata(updated)
            _currentProject.value = saved
            refreshProjects()
        }
    }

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
                CropDraftSession(
                    projectId = projectId,
                    projectType = projectType,
                    existingPageId = null,
                    role = role,
                    sourceBitmap = bmp,
                    initialQuad = chosenQuad,
                    initialFilter = defaultFilter,
                    initialFilterStrength = defaultFilter.defaultStrength,
                    initialAspectPreset = AspectRatioPreset.AUTO_TRUE,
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
                CropDraftSession(
                    projectId = projectId,
                    projectType = projectType,
                    existingPageId = null,
                    role = role,
                    sourceBitmap = bmp,
                    initialQuad = detected,
                    initialFilter = defaultFilter,
                    initialFilterStrength = defaultFilter.defaultStrength,
                    initialAspectPreset = AspectRatioPreset.AUTO_TRUE,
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
            _toastMessage.value = "已柔和切边导入 ${uris.size} 页，支持导出 PDF 或 A4 拼页打印"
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

    fun prepareRetouchPage(
        projectId: String,
        pageId: String,
        onReady: () -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val session = withContext(Dispatchers.IO) {
                val proj = repository.loadProject(projectId) ?: return@withContext null
                val page = proj.pages.find { it.id == pageId } ?: return@withContext null
                val procFile = repository.getPageProcessedFile(projectId, page)
                val bmp = BitmapIoUtils.decodeFile(procFile, maxDimension = 2200) ?: return@withContext null
                RetouchDraftSession(projectId = projectId, pageId = pageId, bitmap = bmp)
            }
            _isBusy.value = false
            if (session != null) {
                _retouchDraft.value = session
                onReady()
            } else {
                _toastMessage.value = "无法加载待修补图像"
            }
        }
    }

    fun commitRetouchDraft(retouchedBitmap: Bitmap, onDone: () -> Unit) {
        val draft = _retouchDraft.value ?: return
        viewModelScope.launch {
            _isBusy.value = true
            val saved = repository.saveRetouchedPageBitmap(draft.projectId, draft.pageId, retouchedBitmap)
            _retouchDraft.value = null
            _isBusy.value = false
            if (saved != null) {
                _currentProject.value = saved
                refreshProjects()
                _toastMessage.value = "智能修补结果已保存"
            }
            onDone()
        }
    }

    fun discardRetouchDraft() {
        _retouchDraft.value = null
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

    fun saveExportToDevice(
        project: ScanProject,
        format: ExportFormat,
        quality: ExportQuality,
        collageLayout: A4CollageLayout = A4CollageLayout.AUTO,
        drawCutLines: Boolean = true
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val msg = runCatching {
                exporter.exportAndSaveToDevice(project, format, quality, collageLayout, drawCutLines)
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
        collageLayout: A4CollageLayout = A4CollageLayout.AUTO,
        drawCutLines: Boolean = true,
        onShareIntentReady: (Intent) -> Unit
    ) {
        viewModelScope.launch {
            _isBusy.value = true
            val intentResult = runCatching {
                val res = exporter.exportToCache(project, format, quality, collageLayout, drawCutLines)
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
