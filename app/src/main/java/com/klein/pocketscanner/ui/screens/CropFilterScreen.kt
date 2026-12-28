package com.klein.pocketscanner.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Shader
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.RotateLeft
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.klein.pocketscanner.cv.DocumentEdgeDetector
import com.klein.pocketscanner.cv.IdCardCompositor
import com.klein.pocketscanner.cv.ScanFilterEngine
import com.klein.pocketscanner.model.AspectRatioPreset
import com.klein.pocketscanner.model.NormalizedPoint
import com.klein.pocketscanner.model.NormalizedQuad
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanFilterType
import com.klein.pocketscanner.ui.CropDraftSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class EditStage {
    CROP,
    FILTER
}

@Composable
fun CropFilterScreen(
    draft: CropDraftSession,
    onCancel: () -> Unit,
    onCommit: (
        quad: NormalizedQuad,
        rotationDegrees: Int,
        filter: ScanFilterType,
        filterStrength: Float,
        aspectPreset: AspectRatioPreset,
        contrastBoost: Float,
        brightnessOffset: Float
    ) -> Unit
) {
    val scope = rememberCoroutineScope()

    var stage by remember { mutableStateOf(EditStage.CROP) }
    var rotationDegrees by remember { mutableIntStateOf(draft.initialRotation) }
    var quad by remember { mutableStateOf(draft.initialQuad) }
    var selectedFilter by remember { mutableStateOf(draft.initialFilter) }
    var filterStrength by remember { mutableFloatStateOf(draft.initialFilterStrength) }
    var aspectPreset by remember { mutableStateOf(draft.initialAspectPreset) }
    var contrastBoost by remember { mutableFloatStateOf(draft.initialContrast) }
    var brightnessOffset by remember { mutableFloatStateOf(draft.initialBrightness) }
    var showAdjustSliders by remember { mutableStateOf(false) }
    var blurWarning by remember { mutableStateOf(draft.qualityHint) }

    val rotatedBitmap = remember(draft.sourceBitmap, rotationDegrees) {
        ScanFilterEngine.rotateBitmapIfNeeded(draft.sourceBitmap, rotationDegrees)
    }

    /**
     * Smoothly glides current quad corners to [destination] over ~210ms for a refined tactile feel.
     */
    fun animateQuadTo(destination: NormalizedQuad) {
        scope.launch {
            val start = quad
            val steps = 12
            for (i in 1..steps) {
                val t = i.toFloat() / steps.toFloat()
                val easeOut = 1f - (1f - t) * (1f - t) * (1f - t)
                quad = start.lerpTo(destination, easeOut)
                delay(16L)
            }
            quad = destination
        }
    }

    var warpedPreviewBase by remember { mutableStateOf<Bitmap?>(null) }
    var filteredPreview by remember { mutableStateOf<Bitmap?>(null) }
    var filterThumbnails by remember { mutableStateOf<Map<ScanFilterType, Bitmap>>(emptyMap()) }
    var isProcessingPreview by remember { mutableStateOf(false) }

    // Build perspective-rectified preview & live mini thumbnails for all 6 standardized filters
    LaunchedEffect(stage, rotatedBitmap, quad, aspectPreset) {
        if (stage == EditStage.FILTER) {
            isProcessingPreview = true
            val forcedRatio = if (draft.projectType == ProjectType.ID_CARD) {
                IdCardCompositor.ID_CARD_ASPECT_RATIO
            } else {
                null
            }
            val warped = withContext(Dispatchers.Default) {
                ScanFilterEngine.warpPerspective(
                    source = rotatedBitmap,
                    quad = quad,
                    maxDimension = 1320,
                    forcedAspectRatio = forcedRatio,
                    aspectPreset = aspectPreset
                )
            }
            warpedPreviewBase = warped

            // Render crisp mini thumbnail cards asynchronously so filter switching is visual & intuitive
            val thumbs = withContext(Dispatchers.Default) {
                val scale = min(1f, 136f / max(warped.width, warped.height).toFloat())
                val tw = (warped.width * scale).roundToInt().coerceAtLeast(48)
                val th = (warped.height * scale).roundToInt().coerceAtLeast(48)
                val miniBase = Bitmap.createScaledBitmap(warped, tw, th, true)
                ScanFilterType.entries.associateWith { f ->
                    ScanFilterEngine.applyFilter(
                        bitmap = miniBase,
                        filter = f,
                        filterStrength = f.defaultStrength
                    )
                }
            }
            filterThumbnails = thumbs
            isProcessingPreview = false
        }
    }

    // Apply selected filter, softness strength, and tone sliders in real time
    LaunchedEffect(warpedPreviewBase, selectedFilter, filterStrength, contrastBoost, brightnessOffset) {
        val base = warpedPreviewBase ?: return@LaunchedEffect
        isProcessingPreview = true
        val out = withContext(Dispatchers.Default) {
            ScanFilterEngine.applyFilter(
                bitmap = base,
                filter = selectedFilter,
                filterStrength = filterStrength,
                contrastBoost = contrastBoost,
                brightnessOffset = brightnessOffset
            )
        }
        filteredPreview = out
        isProcessingPreview = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0F172A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = {
                    if (stage == EditStage.FILTER) {
                        stage = EditStage.CROP
                    } else {
                        onCancel()
                    }
                }
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
            }

            Text(
                text = if (stage == EditStage.CROP) "智能切边与比例微调" else "柔和增强与色彩校准",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (stage == EditStage.FILTER) {
                IconButton(onClick = { showAdjustSliders = !showAdjustSliders }) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = "亮度对比度",
                        tint = if (showAdjustSliders) Color(0xFF2DD4BF) else Color.White
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(48.dp))
            }
        }

        // Non-blocking Smart Blur Quality Tip Banner
        blurWarning?.let { tip ->
            Surface(
                color = Color(0xFF78350F).copy(alpha = 0.85f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = tip,
                        color = Color(0xFFFEF3C7),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { blurWarning = null },
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "关闭提示",
                            tint = Color(0xFFFEF3C7),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }
        }

        // Main Interactive Viewport
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            if (stage == EditStage.CROP) {
                QuadCropInteractiveCanvas(
                    bitmap = rotatedBitmap,
                    quad = quad,
                    onQuadChange = { quad = it }
                )
            } else {
                val previewToShow = filteredPreview ?: warpedPreviewBase
                if (previewToShow != null) {
                    Image(
                        bitmap = previewToShow.asImageBitmap(),
                        contentDescription = "柔和增强预览",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp)
                    )
                }
                if (isProcessingPreview) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.42f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        CircularProgressIndicator(
                            color = Color(0xFF2DD4BF),
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
        }

        // Bottom Controls Sheet
        Surface(
            color = Color(0xFF1E293B),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (stage == EditStage.CROP) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    // Standardized Paper Aspect Ratio Presets (for Document projects)
                    if (draft.projectType == ProjectType.DOCUMENT) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "画幅：",
                                color = Color(0xFF94A3B8),
                                style = MaterialTheme.typography.labelMedium
                            )
                            AspectRatioPreset.entries.forEach { preset ->
                                FilterChip(
                                    selected = aspectPreset == preset,
                                    onClick = { aspectPreset = preset },
                                    label = { Text(preset.label, style = MaterialTheme.typography.labelSmall) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = Color(0xFF0D9488),
                                        selectedLabelColor = Color.White,
                                        labelColor = Color(0xFFCBD5E1)
                                    )
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        TextButton(
                            onClick = {
                                rotationDegrees = ((rotationDegrees - 90) % 360 + 360) % 360
                                scope.launch {
                                    val bmp = ScanFilterEngine.rotateBitmapIfNeeded(draft.sourceBitmap, rotationDegrees)
                                    val detected = withContext(Dispatchers.Default) { DocumentEdgeDetector.detectQuad(bmp) }
                                    animateQuadTo(detected)
                                }
                            }
                        ) {
                            Icon(Icons.Default.RotateLeft, contentDescription = null, tint = Color.White)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("左旋", color = Color.White)
                        }

                        TextButton(
                            onClick = {
                                rotationDegrees = (rotationDegrees + 90) % 360
                                scope.launch {
                                    val bmp = ScanFilterEngine.rotateBitmapIfNeeded(draft.sourceBitmap, rotationDegrees)
                                    val detected = withContext(Dispatchers.Default) { DocumentEdgeDetector.detectQuad(bmp) }
                                    animateQuadTo(detected)
                                }
                            }
                        ) {
                            Icon(Icons.Default.RotateRight, contentDescription = null, tint = Color.White)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("右旋", color = Color.White)
                        }

                        TextButton(
                            onClick = {
                                scope.launch {
                                    val detected = withContext(Dispatchers.Default) {
                                        DocumentEdgeDetector.detectQuad(rotatedBitmap)
                                    }
                                    animateQuadTo(detected)
                                }
                            }
                        ) {
                            Icon(Icons.Default.AutoFixHigh, contentDescription = null, tint = Color(0xFF2DD4BF))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("智能切边", color = Color(0xFF2DD4BF))
                        }

                        TextButton(onClick = { animateQuadTo(NormalizedQuad.full()) }) {
                            Icon(Icons.Default.CropFree, contentDescription = null, tint = Color.White)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("全图", color = Color.White)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Button(
                        onClick = { stage = EditStage.FILTER },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                    ) {
                        Text("下一步：透视拉平与柔和增强", fontWeight = FontWeight.Bold)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    // Fine Brightness / Contrast Accordion (optional)
                    if (showAdjustSliders) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("对比度", color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(56.dp))
                                Slider(
                                    value = contrastBoost,
                                    onValueChange = { contrastBoost = it },
                                    valueRange = 0.78f..1.38f,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    contrastBoost = 1.0f
                                    brightnessOffset = 0.0f
                                    filterStrength = selectedFilter.defaultStrength
                                }) {
                                    Text("重置", color = Color(0xFF94A3B8), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("亮  度", color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(56.dp))
                                Slider(
                                    value = brightnessOffset,
                                    onValueChange = { brightnessOffset = it },
                                    valueRange = -0.16f..0.16f,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // Always-accessible Filter Softness / Intensity Slider (0%..100%)
                    if (selectedFilter != ScanFilterType.ORIGINAL) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "柔和强度",
                                color = Color(0xFFCBD5E1),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.width(62.dp)
                            )
                            Slider(
                                value = filterStrength,
                                onValueChange = { filterStrength = it },
                                valueRange = 0.15f..1.0f,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${(filterStrength * 100).roundToInt()}%",
                                color = Color(0xFF5EEAD4),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.width(42.dp)
                            )
                        }
                    }

                    // Visual Filter Thumbnail Strip (Pudding Scan style)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ScanFilterType.entries.forEach { filter ->
                            val isSelected = selectedFilter == filter
                            val thumb = filterThumbnails[filter]
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) Color(0xFF0F766E) else Color(0xFF334155),
                                border = if (isSelected) BorderStroke(2.dp, Color(0xFF5EEAD4)) else null,
                                modifier = Modifier
                                    .width(74.dp)
                                    .clickable {
                                        selectedFilter = filter
                                        filterStrength = filter.defaultStrength
                                    }
                            ) {
                                Column(
                                    modifier = Modifier.padding(6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 60.dp, height = 66.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF0F172A)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (thumb != null) {
                                            Image(
                                                bitmap = thumb.asImageBitmap(),
                                                contentDescription = filter.label,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(5.dp))
                                    Text(
                                        text = filter.label,
                                        color = Color.White,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = selectedFilter.subtitle,
                        color = Color(0xFF94A3B8),
                        style = MaterialTheme.typography.labelSmall
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedButton(
                            onClick = { stage = EditStage.CROP },
                            modifier = Modifier
                                .weight(0.38f)
                                .height(48.dp)
                        ) {
                            Text("重调切边", color = Color.White)
                        }

                        Button(
                            onClick = {
                                onCommit(
                                    quad,
                                    rotationDegrees,
                                    selectedFilter,
                                    filterStrength,
                                    aspectPreset,
                                    contrastBoost,
                                    brightnessOffset
                                )
                            },
                            modifier = Modifier
                                .weight(0.62f)
                                .height(48.dp)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("完成确认", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Interactive 4-corner & 4-midpoint crop overlay with soft anti-aliased ring handles & 2.8x Magnifier Loupe.
 */
@Composable
private fun QuadCropInteractiveCanvas(
    bitmap: Bitmap,
    quad: NormalizedQuad,
    onQuadChange: (NormalizedQuad) -> Unit
) {
    var activeHandle by remember { mutableIntStateOf(-1) }
    var activeTouchNorm by remember { mutableStateOf<NormalizedPoint?>(null) }
    var currentQuad by remember { mutableStateOf(quad) }

    LaunchedEffect(quad) {
        currentQuad = quad
    }

    val bitmapShader = remember(bitmap) {
        BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    Canvas(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(bitmap) {
                detectDragGestures(
                    onDragStart = { startOffset ->
                        val rect = computeFitRect(size.width.toFloat(), size.height.toFloat(), bitmap.width, bitmap.height)
                        val corners = currentQuad.toList().map { normToScreen(it, rect) }
                        val midpoints = List(4) { i ->
                            val a = corners[i]
                            val b = corners[(i + 1) % 4]
                            Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
                        }
                        val allHandles = corners + midpoints
                        val thresholdPx = 48.dp.toPx()

                        var nearestIdx = -1
                        var nearestDist = Float.MAX_VALUE
                        allHandles.forEachIndexed { idx, pt ->
                            val d = hypot((pt.x - startOffset.x).toDouble(), (pt.y - startOffset.y).toDouble()).toFloat()
                            if (d < thresholdPx && d < nearestDist) {
                                nearestDist = d
                                nearestIdx = idx
                            }
                        }
                        activeHandle = nearestIdx
                        if (nearestIdx in 0..3) {
                            activeTouchNorm = currentQuad.toList()[nearestIdx]
                        } else if (nearestIdx in 4..7) {
                            val i1 = nearestIdx - 4
                            val i2 = (i1 + 1) % 4
                            val pts = currentQuad.toList()
                            activeTouchNorm = NormalizedPoint(
                                (pts[i1].x + pts[i2].x) * 0.5f,
                                (pts[i1].y + pts[i2].y) * 0.5f
                            )
                        }
                    },
                    onDrag = { change, dragAmount ->
                        if (activeHandle < 0) return@detectDragGestures
                        change.consume()
                        val rect = computeFitRect(size.width.toFloat(), size.height.toFloat(), bitmap.width, bitmap.height)
                        if (rect.width <= 1f || rect.height <= 1f) return@detectDragGestures

                        val dxNorm = dragAmount.x / rect.width
                        val dyNorm = dragAmount.y / rect.height
                        val pts = currentQuad.toList().toMutableList()

                        if (activeHandle in 0..3) {
                            val updatedPt = NormalizedPoint(
                                x = (pts[activeHandle].x + dxNorm).coerceIn(0f, 1f),
                                y = (pts[activeHandle].y + dyNorm).coerceIn(0f, 1f)
                            )
                            pts[activeHandle] = updatedPt
                            val candidate = NormalizedQuad(pts[0], pts[1], pts[2], pts[3])
                            if (candidate.isConvexAndValid(minArea = 0.01f)) {
                                currentQuad = candidate
                                activeTouchNorm = updatedPt
                                onQuadChange(candidate)
                            }
                        } else if (activeHandle in 4..7) {
                            val i1 = activeHandle - 4
                            val i2 = (i1 + 1) % 4
                            pts[i1] = NormalizedPoint(
                                x = (pts[i1].x + dxNorm).coerceIn(0f, 1f),
                                y = (pts[i1].y + dyNorm).coerceIn(0f, 1f)
                            )
                            pts[i2] = NormalizedPoint(
                                x = (pts[i2].x + dxNorm).coerceIn(0f, 1f),
                                y = (pts[i2].y + dyNorm).coerceIn(0f, 1f)
                            )
                            val candidate = NormalizedQuad(pts[0], pts[1], pts[2], pts[3])
                            if (candidate.isConvexAndValid(minArea = 0.01f)) {
                                currentQuad = candidate
                                activeTouchNorm = NormalizedPoint(
                                    (pts[i1].x + pts[i2].x) * 0.5f,
                                    (pts[i1].y + pts[i2].y) * 0.5f
                                )
                                onQuadChange(candidate)
                            }
                        }
                    },
                    onDragEnd = {
                        activeHandle = -1
                        activeTouchNorm = null
                    },
                    onDragCancel = {
                        activeHandle = -1
                        activeTouchNorm = null
                    }
                )
            }
    ) {
        val fitRect = computeFitRect(size.width, size.height, bitmap.width, bitmap.height)

        drawIntoCanvas { canvas ->
            val dstRectF = android.graphics.RectF(fitRect.left, fitRect.top, fitRect.right, fitRect.bottom)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
            canvas.nativeCanvas.drawBitmap(bitmap, null, dstRectF, paint)
        }

        val tl = normToScreen(currentQuad.topLeft, fitRect)
        val tr = normToScreen(currentQuad.topRight, fitRect)
        val br = normToScreen(currentQuad.bottomRight, fitRect)
        val bl = normToScreen(currentQuad.bottomLeft, fitRect)

        // Soft translucent mask outside quad
        val maskPath = Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(fitRect)
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }
        drawPath(maskPath, color = Color.Black.copy(alpha = 0.46f))

        val quadPath = Path().apply {
            moveTo(tl.x, tl.y)
            lineTo(tr.x, tr.y)
            lineTo(br.x, br.y)
            lineTo(bl.x, bl.y)
            close()
        }
        val accent = Color(0xFF2DD4BF)
        // Soft outer glow + crisp inner border
        drawPath(quadPath, color = accent.copy(alpha = 0.28f), style = Stroke(width = 6.dp.toPx()))
        drawPath(quadPath, color = accent, style = Stroke(width = 2.2.dp.toPx()))

        val corners = listOf(tl, tr, br, bl)
        for (i in 0 until 4) {
            val a = corners[i]
            val b = corners[(i + 1) % 4]
            val mid = Offset((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
            drawCircle(color = Color.White, radius = 6.dp.toPx(), center = mid)
            drawCircle(color = accent, radius = 6.dp.toPx(), center = mid, style = Stroke(width = 2.dp.toPx()))
        }

        // Translucent ring corner handles (so you can see the exact paper corner INSIDE the handle!)
        corners.forEachIndexed { idx, pt ->
            val isDraggingThis = activeHandle == idx
            val outerR = if (isDraggingThis) 14.dp.toPx() else 11.dp.toPx()
            drawCircle(color = accent.copy(alpha = 0.22f), radius = outerR, center = pt)
            drawCircle(color = Color.White, radius = outerR, center = pt, style = Stroke(width = 2.5.dp.toPx()))
            drawCircle(color = accent, radius = 3.dp.toPx(), center = pt)
        }

        // Precision 2.8x Magnifier Loupe
        val loupeTarget = activeTouchNorm
        if (loupeTarget != null) {
            val loupeRadius = 58.dp.toPx()
            val margin = 16.dp.toPx()
            val loupeCenterX = if (loupeTarget.x < 0.5f) {
                size.width - margin - loupeRadius
            } else {
                margin + loupeRadius
            }
            val loupeCenterY = margin + loupeRadius

            val zoom = 2.8f
            val srcX = loupeTarget.x * bitmap.width
            val srcY = loupeTarget.y * bitmap.height

            drawIntoCanvas { canvas ->
                val shaderMatrix = Matrix().apply {
                    postTranslate(-srcX, -srcY)
                    postScale(zoom, zoom)
                    postTranslate(loupeCenterX, loupeCenterY)
                }
                bitmapShader.setLocalMatrix(shaderMatrix)
                val shaderPaint = android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
                ).apply {
                    shader = bitmapShader
                }
                val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.BLACK
                }
                canvas.nativeCanvas.drawCircle(loupeCenterX, loupeCenterY, loupeRadius, bgPaint)
                canvas.nativeCanvas.drawCircle(loupeCenterX, loupeCenterY, loupeRadius, shaderPaint)
            }

            val loupeCenter = Offset(loupeCenterX, loupeCenterY)
            drawCircle(color = Color.White, radius = loupeRadius, center = loupeCenter, style = Stroke(width = 3.dp.toPx()))
            val cross = 13.dp.toPx()
            drawLine(accent, Offset(loupeCenterX - cross, loupeCenterY), Offset(loupeCenterX + cross, loupeCenterY), 1.8.dp.toPx())
            drawLine(accent, Offset(loupeCenterX, loupeCenterY - cross), Offset(loupeCenterX, loupeCenterY + cross), 1.8.dp.toPx())
        }
    }
}

private fun computeFitRect(canvasW: Float, canvasH: Float, bmpW: Int, bmpH: Int): Rect {
    val pad = 28f
    val availW = (canvasW - pad * 2f).coerceAtLeast(1f)
    val availH = (canvasH - pad * 2f).coerceAtLeast(1f)
    val scale = min(availW / bmpW.toFloat(), availH / bmpH.toFloat())
    val drawW = bmpW * scale
    val drawH = bmpH * scale
    val left = (canvasW - drawW) * 0.5f
    val top = (canvasH - drawH) * 0.5f
    return Rect(left, top, left + drawW, top + drawH)
}

private fun normToScreen(pt: NormalizedPoint, fitRect: Rect): Offset = Offset(
    x = fitRect.left + pt.x * fitRect.width,
    y = fitRect.top + pt.y * fitRect.height
)
