package com.klein.pocketscanner.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.klein.pocketscanner.cv.DocumentEdgeDetector
import com.klein.pocketscanner.model.CertTemplateType
import com.klein.pocketscanner.model.DetectionGuidance
import com.klein.pocketscanner.model.IdCardSide
import com.klein.pocketscanner.model.NormalizedPoint
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ProjectType
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun CameraCaptureScreen(
    projectType: ProjectType,
    role: String,
    certTemplate: CertTemplateType = CertTemplateType.ID_CARD,
    onBack: () -> Unit,
    onPhotoCaptured: (File, NormalizedQuad?) -> Unit,
    onSingleGalleryPicked: (Uri) -> Unit,
    onMultiGalleryPicked: (List<Uri>) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val singlePhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onSingleGalleryPicked(uri)
    }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) onMultiGalleryPicked(uris)
    }

    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_AUTO) }
    var showGrid by remember { mutableStateOf(false) }
    var autoCaptureEnabled by remember { mutableStateOf(true) }
    var isCapturing by remember { mutableStateOf(false) }
    var focusRingPoint by remember { mutableStateOf<Offset?>(null) }

    // Live smart quad tracking states
    var targetQuad by remember { mutableStateOf<NormalizedQuad?>(null) }
    var smoothedQuad by remember { mutableStateOf<NormalizedQuad?>(null) }
    var analysisFrameWidth by remember { mutableIntStateOf(1080) }
    var analysisFrameHeight by remember { mutableIntStateOf(1440) }
    var guidance by remember { mutableStateOf(DetectionGuidance.SEARCHING) }
    var missedFrames by remember { mutableIntStateOf(0) }
    var stableAnchorQuad by remember { mutableStateOf<NormalizedQuad?>(null) }
    var stableSinceMs by remember { mutableLongStateOf(0L) }
    var autoShutterProgress by remember { mutableFloatStateOf(0f) }

    val quadOverlayAlpha by animateFloatAsState(
        targetValue = if (smoothedQuad != null && missedFrames < 7) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "quadAlpha"
    )

    // 60-FPS spring-damped interpolation loop so detected border glides smoothly without frame jitter
    LaunchedEffect(targetQuad) {
        while (targetQuad != null) {
            val tgt = targetQuad ?: break
            val curr = smoothedQuad
            smoothedQuad = if (curr == null) {
                tgt
            } else {
                curr.lerpTo(tgt, 0.28f)
            }
            if (smoothedQuad?.maxCornerDelta(tgt) ?: 0f < 0.0015f) break
            delay(16L)
        }
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setFlashMode(flashMode)
            .build()
    }

    LaunchedEffect(flashMode) {
        imageCapture.flashMode = flashMode
    }

    fun triggerCapture() {
        if (!hasCameraPermission || isCapturing) return
        isCapturing = true
        autoShutterProgress = 0f
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val capturedHint = smoothedQuad
        val camDir = File(context.cacheDir, "camera").apply { mkdirs() }
        val photoFile = File(camDir, "capture_${System.currentTimeMillis()}.jpg")
        val outputOptions = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        imageCapture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    isCapturing = false
                    onPhotoCaptured(photoFile, capturedHint)
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                }
            }
        )
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { analysisExecutor.shutdown() }
        }
    }

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    var cameraControlRef by remember { mutableStateOf<androidx.camera.core.CameraControl?>(null) }

    LaunchedEffect(hasCameraPermission) {
        if (!hasCameraPermission) return@LaunchedEffect
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            runCatching {
                val cameraProvider = providerFuture.get()
                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

                var lastAnalyzedMs = 0L
                val imageAnalysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                            val now = SystemClock.elapsedRealtime()
                            // Throttle live CV analysis to ~10 FPS for silky UI & cool battery
                            if (isCapturing || now - lastAnalyzedMs < 95L) {
                                imageProxy.close()
                                return@setAnalyzer
                            }
                            lastAnalyzedMs = now

                            try {
                                val rawBmp = imageProxy.toBitmap()
                                val rot = imageProxy.imageInfo.rotationDegrees
                                val maxAnalyze = 280f
                                val preScale = min(1f, maxAnalyze / max(rawBmp.width, rawBmp.height).toFloat())
                                val mat = Matrix().apply {
                                    postScale(preScale, preScale)
                                    if (rot != 0) postRotate(rot.toFloat())
                                }
                                val uprightBmp = Bitmap.createBitmap(
                                    rawBmp, 0, 0, rawBmp.width, rawBmp.height, mat, true
                                )
                                if (uprightBmp !== rawBmp) rawBmp.recycle()

                                val upW = uprightBmp.width
                                val upH = uprightBmp.height
                                val detection = DocumentEdgeDetector.detectQuadWithConfidence(
                                    bitmap = uprightBmp,
                                    fastPreviewMode = true
                                )
                                uprightBmp.recycle()

                                ContextCompat.getMainExecutor(context).execute {
                                    analysisFrameWidth = upW
                                    analysisFrameHeight = upH

                                    if (detection.quad != null) {
                                        missedFrames = 0
                                        targetQuad = detection.quad
                                        guidance = if (autoCaptureEnabled) {
                                            detection.guidance
                                        } else if (detection.guidance == DetectionGuidance.HOLD_STEADY) {
                                            DetectionGuidance.LOCKED_MANUAL
                                        } else {
                                            detection.guidance
                                        }

                                        // Check stability for auto-shutter
                                        if (autoCaptureEnabled &&
                                            !isCapturing &&
                                            detection.guidance == DetectionGuidance.HOLD_STEADY
                                        ) {
                                            val anchor = stableAnchorQuad
                                            if (anchor == null || detection.quad.maxCornerDelta(anchor) > 0.025f) {
                                                stableAnchorQuad = detection.quad
                                                stableSinceMs = now
                                                autoShutterProgress = 0.08f
                                            } else {
                                                val elapsed = (now - stableSinceMs).coerceAtLeast(0L)
                                                val prog = (elapsed / 820f).coerceIn(0f, 1f)
                                                autoShutterProgress = prog
                                                if (prog >= 1f) {
                                                    stableAnchorQuad = null
                                                    autoShutterProgress = 0f
                                                    triggerCapture()
                                                }
                                            }
                                        } else {
                                            stableAnchorQuad = null
                                            autoShutterProgress = 0f
                                        }
                                    } else {
                                        missedFrames++
                                        autoShutterProgress = 0f
                                        stableAnchorQuad = null
                                        if (missedFrames >= 7) {
                                            targetQuad = null
                                            smoothedQuad = null
                                            guidance = DetectionGuidance.SEARCHING
                                        }
                                    }
                                }
                            } catch (_: Throwable) {
                                // Ignore transient frame conversion errors
                            } finally {
                                imageProxy.close()
                            }
                        }
                    }

                cameraProvider.unbindAll()
                val camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                    imageAnalysis
                )
                cameraControlRef = camera.cameraControl
            }
        }, ContextCompat.getMainExecutor(context))
    }

    val statusText = when {
        projectType == ProjectType.ID_CARD && smoothedQuad == null && role == IdCardSide.FRONT.roleKey ->
            "请将${certTemplate.shortLabel}「${certTemplate.slot1Title}」置于框内"
        projectType == ProjectType.ID_CARD && smoothedQuad == null && role == IdCardSide.BACK.roleKey ->
            "请将${certTemplate.shortLabel}「${certTemplate.slot2Title}」置于框内"
        else -> guidance.message
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (hasCameraPermission) {
            AndroidView(
                factory = { previewView },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            focusRingPoint = offset
                            val factory = previewView.meteringPointFactory
                            val point = factory.createPoint(offset.x, offset.y)
                            val action = FocusMeteringAction.Builder(point).build()
                            cameraControlRef?.startFocusAndMetering(action)
                        }
                    }
            )

            // Live Smart Quad Tracking Overlay + Guide Frames
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                if (showGrid) {
                    val gridColor = Color.White.copy(alpha = 0.16f)
                    drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), strokeWidth = 1.dp.toPx())
                }

                // Draw smooth real-time tracked document polygon
                val liveQ = smoothedQuad
                if (liveQ != null && quadOverlayAlpha > 0.02f) {
                    val fw = analysisFrameWidth.coerceAtLeast(1).toFloat()
                    val fh = analysisFrameHeight.coerceAtLeast(1).toFloat()
                    val fillScale = max(w / fw, h / fh)
                    val offX = (w - fw * fillScale) * 0.5f
                    val offY = (h - fh * fillScale) * 0.5f

                    fun mapLive(pt: NormalizedPoint): Offset = Offset(
                        x = (offX + pt.x * fw * fillScale).coerceIn(0f, w),
                        y = (offY + pt.y * fh * fillScale).coerceIn(0f, h)
                    )

                    val tl = mapLive(liveQ.topLeft)
                    val tr = mapLive(liveQ.topRight)
                    val br = mapLive(liveQ.bottomRight)
                    val bl = mapLive(liveQ.bottomLeft)

                    val polyPath = Path().apply {
                        moveTo(tl.x, tl.y)
                        lineTo(tr.x, tr.y)
                        lineTo(br.x, br.y)
                        lineTo(bl.x, bl.y)
                        close()
                    }

                    val isReady = guidance == DetectionGuidance.HOLD_STEADY ||
                        guidance == DetectionGuidance.LOCKED_MANUAL
                    val polyColor = if (isReady) Color(0xFF2DD4BF) else Color(0xFF38BDF8)

                    drawPath(
                        path = polyPath,
                        color = polyColor.copy(alpha = 0.20f * quadOverlayAlpha)
                    )
                    drawPath(
                        path = polyPath,
                        color = polyColor.copy(alpha = 0.92f * quadOverlayAlpha),
                        style = Stroke(width = 2.8.dp.toPx())
                    )

                    listOf(tl, tr, br, bl).forEach { corner ->
                        drawCircle(
                            color = Color.White.copy(alpha = quadOverlayAlpha),
                            radius = 6.dp.toPx(),
                            center = corner
                        )
                        drawCircle(
                            color = polyColor.copy(alpha = quadOverlayAlpha),
                            radius = 4.dp.toPx(),
                            center = corner
                        )
                    }
                } else if (projectType == ProjectType.ID_CARD) {
                    // Exact physical template aspect ratio guide box (ID Card / Hukou / Driver's License / Bank Card / Passport)
                    val boxW = w * 0.84f
                    val boxH = (boxW / certTemplate.aspectRatio).coerceAtMost(h * 0.56f)
                    val adjustedW = boxH * certTemplate.aspectRatio
                    val left = (w - adjustedW) / 2f
                    val top = (h - boxH) / 2f - h * 0.04f
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.58f),
                        topLeft = Offset(left, top),
                        size = Size(adjustedW, boxH),
                        cornerRadius = CornerRadius(14.dp.toPx(), 14.dp.toPx()),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                focusRingPoint?.let { pt ->
                    drawCircle(
                        color = Color(0xFFFACC15),
                        radius = 24.dp.toPx(),
                        center = pt,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "需要相机权限以拍摄扫描文档",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "你也可以直接点击下方「相册导入」选择已有照片进行柔和切边扫描",
                    color = Color.White.copy(alpha = 0.75f),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(20.dp))
                Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                    Text("授予相机权限")
                }
            }
        }

        // Top Toolbar + Smart Status Pill
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
                }

                // Auto-Capture Smart Toggle Pill
                Surface(
                    onClick = {
                        autoCaptureEnabled = !autoCaptureEnabled
                        autoShutterProgress = 0f
                    },
                    color = if (autoCaptureEnabled) {
                        Color(0xFF0D9488).copy(alpha = 0.88f)
                    } else {
                        Color.White.copy(alpha = 0.18f)
                    },
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (autoCaptureEnabled) "自动抓拍 · 开" else "手动快门",
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showGrid = !showGrid }) {
                        Icon(
                            imageVector = Icons.Default.GridOn,
                            contentDescription = "网格辅助线",
                            tint = if (showGrid) Color(0xFF2DD4BF) else Color.White.copy(alpha = 0.6f)
                        )
                    }
                    IconButton(
                        onClick = {
                            flashMode = when (flashMode) {
                                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                                else -> ImageCapture.FLASH_MODE_AUTO
                            }
                        }
                    ) {
                        val flashIcon = when (flashMode) {
                            ImageCapture.FLASH_MODE_ON -> Icons.Default.FlashOn
                            ImageCapture.FLASH_MODE_OFF -> Icons.Default.FlashOff
                            else -> Icons.Default.FlashAuto
                        }
                        Icon(flashIcon, contentDescription = "闪光灯", tint = Color.White)
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Surface(
                color = Color.Black.copy(alpha = 0.58f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text(
                    text = statusText,
                    color = if (guidance == DetectionGuidance.HOLD_STEADY) Color(0xFF5EEAD4) else Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }

        // Bottom Controls Bar
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.62f))
                .navigationBarsPadding()
                .padding(horizontal = 28.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Surface(
                onClick = {
                    val req = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    if (projectType == ProjectType.ID_CARD) {
                        singlePhotoPicker.launch(req)
                    } else {
                        multiPhotoPicker.launch(req)
                    }
                },
                color = Color.White.copy(alpha = 0.16f),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Outlined.PhotoLibrary,
                        contentDescription = "相册导入",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("相册导入", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                }
            }

            // Shutter Button with Auto-Capture Stability Countdown Ring
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(78.dp)
            ) {
                if (autoShutterProgress > 0.02f) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawArc(
                            color = Color(0xFF2DD4BF),
                            startAngle = -90f,
                            sweepAngle = 360f * autoShutterProgress,
                            useCenter = false,
                            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                Surface(
                    onClick = { triggerCapture() },
                    shape = CircleShape,
                    color = Color.White,
                    modifier = Modifier
                        .size(66.dp)
                        .border(3.5.dp, Color(0xFF2DD4BF).copy(alpha = 0.85f), CircleShape)
                ) {
                    if (isCapturing) {
                        Box(contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 3.dp
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.width(88.dp))
        }
    }
}
