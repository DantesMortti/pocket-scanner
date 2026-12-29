package com.klein.pocketscanner

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.klein.pocketscanner.cv.OpenCvBridge
import com.klein.pocketscanner.model.CertTemplateType
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.ui.ScannerViewModel
import com.klein.pocketscanner.ui.UpdateDialogState
import com.klein.pocketscanner.ui.components.UpdateDialog
import com.klein.pocketscanner.ui.screens.CameraCaptureScreen
import com.klein.pocketscanner.ui.screens.CropFilterScreen
import com.klein.pocketscanner.ui.screens.DocumentDetailScreen
import com.klein.pocketscanner.ui.screens.HomeScreen
import com.klein.pocketscanner.ui.screens.IdCardStudioScreen
import com.klein.pocketscanner.ui.screens.InpaintRetouchScreen
import com.klein.pocketscanner.ui.theme.PocketScannerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OpenCvBridge.ensureInitialized()
        enableEdgeToEdge()
        setContent {
            PocketScannerTheme {
                PocketScannerApp()
            }
        }
    }
}

@Composable
private fun PocketScannerApp(
    vm: ScannerViewModel = viewModel()
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val projects by vm.projects.collectAsState()
    val currentProject by vm.currentProject.collectAsState()
    val cropDraft by vm.cropDraft.collectAsState()
    val retouchDraft by vm.retouchDraft.collectAsState()
    val updateDialogState by vm.updateDialogState.collectAsState()
    val availableUpdate by vm.availableUpdate.collectAsState()
    val isCheckingUpdate by vm.isCheckingUpdate.collectAsState()
    val isBusy by vm.isBusy.collectAsState()
    val toastMessage by vm.toastMessage.collectAsState()

    val lifecycleOwner = LocalLifecycleOwner.current
    var canInstallPackages by remember { mutableStateOf(vm.updateManager.canRequestPackageInstalls()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canInstallPackages = vm.updateManager.canRequestPackageInstalls()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(toastMessage) {
        val msg = toastMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            vm.clearToast()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { paddingValues ->
            val _unused = paddingValues
            NavHost(
                navController = navController,
                startDestination = "home"
            ) {
                composable("home") {
                    HomeScreen(
                        projects = projects,
                        repository = vm.repository,
                        currentVersion = BuildConfig.VERSION_NAME,
                        hasUpdateAvailable = availableUpdate != null,
                        isCheckingUpdate = isCheckingUpdate,
                        onCheckUpdateClick = { vm.openUpdateDialogIfAvailable() },
                        onStartDocumentCamera = {
                            navController.navigate("camera?projectId=&type=DOCUMENT&role=PAGE&tpl=ID_CARD")
                        },
                        onStartCertStudio = { template ->
                            vm.createCertProjectAndOpen(template) { created ->
                                navController.navigate("idcard/${created.id}")
                            }
                        },
                        onImportGalleryToNewDocument = { uris ->
                            vm.importBatchUrisToDocument(
                                uris = uris,
                                existingProjectId = null,
                                onSingleReadyForCrop = {
                                    navController.navigate("crop")
                                },
                                onBatchComplete = { created ->
                                    navController.navigate("document/${created.id}")
                                }
                            )
                        },
                        onOpenProject = { proj ->
                            vm.openProject(proj.id) {
                                if (proj.type == ProjectType.ID_CARD) {
                                    navController.navigate("idcard/${proj.id}")
                                } else {
                                    navController.navigate("document/${proj.id}")
                                }
                            }
                        },
                        onDeleteProject = { proj ->
                            vm.deleteProject(proj.id)
                        },
                        onSaveExport = { proj, fmt, quality, collage, cutLines ->
                            vm.saveExportToDevice(proj, fmt, quality, collage, cutLines)
                        },
                        onShareExport = { proj, fmt, quality, collage, cutLines ->
                            vm.shareExport(proj, fmt, quality, collage, cutLines) { chooser ->
                                context.startActivity(chooser)
                            }
                        }
                    )
                }

                composable(
                    route = "camera?projectId={projectId}&type={type}&role={role}&tpl={tpl}",
                    arguments = listOf(
                        navArgument("projectId") { type = NavType.StringType; defaultValue = "" },
                        navArgument("type") { type = NavType.StringType; defaultValue = "DOCUMENT" },
                        navArgument("role") { type = NavType.StringType; defaultValue = "PAGE" },
                        navArgument("tpl") { type = NavType.StringType; defaultValue = "ID_CARD" }
                    )
                ) { backStackEntry ->
                    val projectIdArg = backStackEntry.arguments?.getString("projectId")?.takeIf { it.isNotBlank() }
                    val typeStr = backStackEntry.arguments?.getString("type") ?: "DOCUMENT"
                    val roleArg = backStackEntry.arguments?.getString("role") ?: "PAGE"
                    val tplStr = backStackEntry.arguments?.getString("tpl") ?: "ID_CARD"
                    val projectType = runCatching { ProjectType.valueOf(typeStr) }.getOrDefault(ProjectType.DOCUMENT)
                    val certTemplate = CertTemplateType.fromStoredName(tplStr)

                    CameraCaptureScreen(
                        projectType = projectType,
                        role = roleArg,
                        certTemplate = certTemplate,
                        onBack = { navController.popBackStack() },
                        onPhotoCaptured = { file, liveHintQuad ->
                            vm.prepareCropFromFile(
                                file = file,
                                liveHintQuad = liveHintQuad,
                                projectId = projectIdArg,
                                projectType = projectType,
                                role = roleArg
                            ) {
                                navController.navigate("crop") {
                                    popUpTo("camera?projectId={projectId}&type={type}&role={role}&tpl={tpl}") {
                                        inclusive = true
                                    }
                                }
                            }
                        },
                        onSingleGalleryPicked = { uri ->
                            vm.prepareCropFromUri(
                                uri = uri,
                                projectId = projectIdArg,
                                projectType = projectType,
                                role = roleArg
                            ) {
                                navController.navigate("crop") {
                                    popUpTo("camera?projectId={projectId}&type={type}&role={role}&tpl={tpl}") {
                                        inclusive = true
                                    }
                                }
                            }
                        },
                        onMultiGalleryPicked = { uris ->
                            vm.importBatchUrisToDocument(
                                uris = uris,
                                existingProjectId = projectIdArg,
                                onSingleReadyForCrop = {
                                    navController.navigate("crop") {
                                        popUpTo("camera?projectId={projectId}&type={type}&role={role}&tpl={tpl}") {
                                            inclusive = true
                                        }
                                    }
                                },
                                onBatchComplete = { proj ->
                                    navController.navigate("document/${proj.id}") {
                                        popUpTo("home") { inclusive = false }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }
                    )
                }

                composable("crop") {
                    val draft = cropDraft
                    if (draft == null) {
                        LaunchedEffect(Unit) {
                            navController.popBackStack()
                        }
                    } else {
                        CropFilterScreen(
                            draft = draft,
                            onCancel = {
                                vm.discardCropDraft()
                                navController.popBackStack()
                            },
                            onCommit = { quad, rot, filter, strength, aspectPreset, contrast, bright ->
                                vm.commitCropDraft(
                                    quad = quad,
                                    rotationDegrees = rot,
                                    filter = filter,
                                    filterStrength = strength,
                                    aspectPreset = aspectPreset,
                                    contrastBoost = contrast,
                                    brightnessOffset = bright
                                ) { savedProj ->
                                    val destRoute = if (savedProj.type == ProjectType.ID_CARD) {
                                        "idcard/${savedProj.id}"
                                    } else {
                                        "document/${savedProj.id}"
                                    }
                                    navController.navigate(destRoute) {
                                        popUpTo("home") { inclusive = false }
                                        launchSingleTop = true
                                    }
                                }
                            }
                        )
                    }
                }

                composable("retouch") {
                    val draft = retouchDraft
                    if (draft == null) {
                        LaunchedEffect(Unit) {
                            navController.popBackStack()
                        }
                    } else {
                        InpaintRetouchScreen(
                            sourceBitmap = draft.bitmap,
                            onCancel = {
                                vm.discardRetouchDraft()
                                navController.popBackStack()
                            },
                            onSaveRetouched = { repairedBitmap ->
                                vm.commitRetouchDraft(repairedBitmap) {
                                    navController.popBackStack()
                                }
                            }
                        )
                    }
                }

                composable(
                    route = "document/{projectId}",
                    arguments = listOf(navArgument("projectId") { type = NavType.StringType })
                ) { backStackEntry ->
                    val projectId = backStackEntry.arguments?.getString("projectId") ?: return@composable
                    LaunchedEffect(projectId) {
                        if (currentProject?.id != projectId) {
                            vm.openProject(projectId)
                        }
                    }
                    val proj = currentProject?.takeIf { it.id == projectId }
                    if (proj != null) {
                        DocumentDetailScreen(
                            project = proj,
                            repository = vm.repository,
                            onBack = { navController.popBackStack("home", inclusive = false) },
                            onAddByCamera = {
                                navController.navigate("camera?projectId=${proj.id}&type=DOCUMENT&role=PAGE&tpl=ID_CARD")
                            },
                            onAddFromGallery = { uris ->
                                vm.importBatchUrisToDocument(
                                    uris = uris,
                                    existingProjectId = proj.id,
                                    onSingleReadyForCrop = { navController.navigate("crop") },
                                    onBatchComplete = { }
                                )
                            },
                            onEditPage = { page ->
                                vm.prepareReEditPage(proj.id, page.id) {
                                    navController.navigate("crop")
                                }
                            },
                            onRetouchPage = { page ->
                                vm.prepareRetouchPage(proj.id, page.id) {
                                    navController.navigate("retouch")
                                }
                            },
                            onBatchApplyFilter = { filter, strength ->
                                vm.applyFilterToAllPages(proj.id, filter, strength)
                            },
                            onMovePage = { pageId, delta ->
                                vm.movePage(proj.id, pageId, delta)
                            },
                            onDeletePage = { pageId ->
                                vm.deletePage(proj.id, pageId)
                            },
                            onRenameProject = { newTitle ->
                                vm.renameProject(proj.id, newTitle)
                            },
                            onSaveExport = { fmt, quality, collage, cutLines ->
                                vm.saveExportToDevice(proj, fmt, quality, collage, cutLines)
                            },
                            onShareExport = { fmt, quality, collage, cutLines ->
                                vm.shareExport(proj, fmt, quality, collage, cutLines) { chooser ->
                                    context.startActivity(chooser)
                                }
                            }
                        )
                    }
                }

                composable(
                    route = "idcard/{projectId}",
                    arguments = listOf(navArgument("projectId") { type = NavType.StringType })
                ) { backStackEntry ->
                    val projectId = backStackEntry.arguments?.getString("projectId") ?: return@composable
                    LaunchedEffect(projectId) {
                        if (currentProject?.id != projectId) {
                            vm.openProject(projectId)
                        }
                    }
                    val proj = currentProject?.takeIf { it.id == projectId }
                    if (proj != null) {
                        IdCardStudioScreen(
                            project = proj,
                            repository = vm.repository,
                            onBack = { navController.popBackStack("home", inclusive = false) },
                            onCaptureSide = { side ->
                                navController.navigate(
                                    "camera?projectId=${proj.id}&type=ID_CARD&role=${side.roleKey}&tpl=${proj.certTemplate.name}"
                                )
                            },
                            onPickSideFromGallery = { side, uri ->
                                vm.prepareCropFromUri(
                                    uri = uri,
                                    projectId = proj.id,
                                    projectType = ProjectType.ID_CARD,
                                    role = side.roleKey
                                ) {
                                    navController.navigate("crop")
                                }
                            },
                            onEditExistingSide = { page ->
                                vm.prepareReEditPage(proj.id, page.id) {
                                    navController.navigate("crop")
                                }
                            },
                            onRetouchExistingSide = { page ->
                                vm.prepareRetouchPage(proj.id, page.id) {
                                    navController.navigate("retouch")
                                }
                            },
                            onUpdateCertTemplate = { tpl ->
                                vm.updateIdCardSettings(proj.id, certTemplate = tpl)
                            },
                            onUpdateLayoutMode = { mode ->
                                vm.updateIdCardSettings(proj.id, layoutMode = mode)
                            },
                            onUpdateWatermark = { wm ->
                                vm.updateIdCardSettings(proj.id, watermarkConfig = wm)
                            },
                            onRenameProject = { newTitle ->
                                vm.renameProject(proj.id, newTitle)
                            },
                            onSaveExport = { fmt, quality, collage, cutLines ->
                                vm.saveExportToDevice(proj, fmt, quality, collage, cutLines)
                            },
                            onShareExport = { fmt, quality, collage, cutLines ->
                                vm.shareExport(proj, fmt, quality, collage, cutLines) { chooser ->
                                    context.startActivity(chooser)
                                }
                            }
                        )
                    }
                }
            }
        }

        if (updateDialogState !is UpdateDialogState.Hidden) {
            UpdateDialog(
                currentVersion = BuildConfig.VERSION_NAME,
                state = updateDialogState,
                canInstallPackages = canInstallPackages,
                onStartDownload = { route ->
                    vm.startApkDownload(route) { apkFile ->
                        runCatching {
                            context.startActivity(vm.updateManager.buildInstallApkIntent(apkFile))
                        }
                    }
                },
                onCancelDownload = { vm.cancelApkDownload() },
                onInstallApk = { apkFile ->
                    runCatching {
                        context.startActivity(vm.updateManager.buildInstallApkIntent(apkFile))
                    }
                },
                onRequestInstallPermission = {
                    runCatching {
                        context.startActivity(vm.updateManager.buildInstallPermissionIntent())
                    }
                },
                onOpenInBrowser = { url ->
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                },
                onDismiss = { vm.dismissUpdateDialog() }
            )
        }

        if (isBusy) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("正在本地智能处理...", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
