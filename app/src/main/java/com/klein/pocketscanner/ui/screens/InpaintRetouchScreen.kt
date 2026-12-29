package com.klein.pocketscanner.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.klein.pocketscanner.cv.InpaintRetouchEngine
import com.klein.pocketscanner.model.NormalizedPoint
import com.klein.pocketscanner.model.RetouchToolMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * Interactive finger-brush intelligent retouch & inpainting studio:
 * Paint over unwanted fingers, stains, creases, staple marks, or stray ink -> instant OpenCV Telea
 * inpainting on finger release, with multi-step Undo and press-to-compare Original.
 */
@Composable
fun InpaintRetouchScreen(
    sourceBitmap: Bitmap,
    onCancel: () -> Unit,
    onSaveRetouched: (Bitmap) -> Unit
) {
    val scope = rememberCoroutineScope()

    var currentBitmap by remember(sourceBitmap) { mutableStateOf(sourceBitmap) }
    val undoStack = remember(sourceBitmap) { mutableStateListOf<Bitmap>() }
    var toolMode by remember { mutableStateOf(RetouchToolMode.SMART_INPAINT) }
    var brushSizeNorm by remember { mutableFloatStateOf(0.036f) }
    var isRepairing by remember { mutableStateOf(false) }
    var isPeekingOriginal by remember { mutableStateOf(false) }

    val activeStrokeNorm = remember { mutableStateListOf<NormalizedPoint>() }

    fun commitActiveStroke() {
        val points = activeStrokeNorm.toList()
        activeStrokeNorm.clear()
        if (points.isEmpty() || isRepairing) return

        val beforeBmp = currentBitmap
        scope.launch {
            isRepairing = true
            val repaired = withContext(Dispatchers.Default) {
                InpaintRetouchEngine.applyRetouchStroke(
                    source = beforeBmp,
                    strokePointsNorm = points,
                    brushRadiusNorm = brushSizeNorm,
                    mode = toolMode
                )
            }
            if (undoStack.size >= 10) {
                undoStack.removeAt(0)
            }
            undoStack.add(beforeBmp)
            currentBitmap = repaired
            isRepairing = false
        }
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
            IconButton(onClick = onCancel) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "智能修补",
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "涂抹污渍、手指或杂点，松手自动修补",
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelSmall
                )
            }

            Row {
                IconButton(
                    onClick = {
                        if (undoStack.isNotEmpty() && !isRepairing) {
                            currentBitmap = undoStack.removeAt(undoStack.lastIndex)
                        }
                    },
                    enabled = undoStack.isNotEmpty() && !isRepairing
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "撤销",
                        tint = if (undoStack.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.3f)
                    )
                }
                IconButton(
                    onClick = {
                        if (undoStack.isNotEmpty() && !isRepairing) {
                            undoStack.clear()
                            currentBitmap = sourceBitmap
                        }
                    },
                    enabled = undoStack.isNotEmpty() && !isRepairing
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "还原",
                        tint = if (undoStack.isNotEmpty()) Color.White else Color.White.copy(alpha = 0.3f)
                    )
                }
            }
        }

        // Main Interactive Brush Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            val shownBitmap = if (isPeekingOriginal) sourceBitmap else currentBitmap

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(currentBitmap, toolMode, brushSizeNorm, isRepairing) {
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                if (isRepairing) return@detectDragGestures
                                val rect = computeCanvasFitRect(
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                    currentBitmap.width,
                                    currentBitmap.height
                                )
                                if (rect.contains(startOffset)) {
                                    activeStrokeNorm.clear()
                                    activeStrokeNorm.add(
                                        NormalizedPoint(
                                            ((startOffset.x - rect.left) / rect.width).coerceIn(0f, 1f),
                                            ((startOffset.y - rect.top) / rect.height).coerceIn(0f, 1f)
                                        )
                                    )
                                }
                            },
                            onDrag = { change, _ ->
                                if (isRepairing || activeStrokeNorm.isEmpty()) return@detectDragGestures
                                change.consume()
                                val rect = computeCanvasFitRect(
                                    size.width.toFloat(),
                                    size.height.toFloat(),
                                    currentBitmap.width,
                                    currentBitmap.height
                                )
                                val pos = change.position
                                activeStrokeNorm.add(
                                    NormalizedPoint(
                                        ((pos.x - rect.left) / rect.width).coerceIn(0f, 1f),
                                        ((pos.y - rect.top) / rect.height).coerceIn(0f, 1f)
                                    )
                                )
                            },
                            onDragEnd = { commitActiveStroke() },
                            onDragCancel = { activeStrokeNorm.clear() }
                        )
                    }
                    .pointerInput(currentBitmap, toolMode, brushSizeNorm, isRepairing) {
                        detectTapGestures { tapOffset ->
                            if (isRepairing) return@detectTapGestures
                            val rect = computeCanvasFitRect(
                                size.width.toFloat(),
                                size.height.toFloat(),
                                currentBitmap.width,
                                currentBitmap.height
                            )
                            if (rect.contains(tapOffset)) {
                                activeStrokeNorm.clear()
                                activeStrokeNorm.add(
                                    NormalizedPoint(
                                        ((tapOffset.x - rect.left) / rect.width).coerceIn(0f, 1f),
                                        ((tapOffset.y - rect.top) / rect.height).coerceIn(0f, 1f)
                                    )
                                )
                                commitActiveStroke()
                            }
                        }
                    }
            ) {
                val fitRect = computeCanvasFitRect(size.width, size.height, shownBitmap.width, shownBitmap.height)
                drawIntoCanvas { canvas ->
                    val dst = android.graphics.RectF(fitRect.left, fitRect.top, fitRect.right, fitRect.bottom)
                    val paint = android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG
                    )
                    canvas.nativeCanvas.drawBitmap(shownBitmap, null, dst, paint)
                }

                // Draw live semi-transparent brush trail while user is painting
                if (activeStrokeNorm.isNotEmpty()) {
                    val strokePx = brushSizeNorm * min(fitRect.width, fitRect.height) * 2f
                    val brushColor = if (toolMode == RetouchToolMode.SMART_INPAINT) {
                        Color(0xFFF43F5E).copy(alpha = 0.48f)
                    } else {
                        Color(0xFF2DD4BF).copy(alpha = 0.48f)
                    }
                    if (activeStrokeNorm.size == 1) {
                        val pt = activeStrokeNorm[0]
                        drawCircle(
                            color = brushColor,
                            radius = strokePx * 0.5f,
                            center = Offset(fitRect.left + pt.x * fitRect.width, fitRect.top + pt.y * fitRect.height)
                        )
                    } else {
                        val path = Path()
                        activeStrokeNorm.forEachIndexed { i, pt ->
                            val sx = fitRect.left + pt.x * fitRect.width
                            val sy = fitRect.top + pt.y * fitRect.height
                            if (i == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
                        }
                        drawPath(
                            path = path,
                            color = brushColor,
                            style = Stroke(
                                width = strokePx,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }
                }
            }

            if (isPeekingOriginal) {
                Surface(
                    color = Color.Black.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                ) {
                    Text(
                        text = "修补前原图",
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }

            if (isRepairing) {
                Surface(
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            color = Color(0xFF2DD4BF),
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("正在智能修补...", color = Color.White, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // Bottom Retouch Tools Panel
        Surface(
            color = Color(0xFF1E293B),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                // Tool Mode Chips + Compare Original
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RetouchToolMode.entries.forEach { mode ->
                            val icon = if (mode == RetouchToolMode.SMART_INPAINT) {
                                Icons.Default.AutoFixHigh
                            } else {
                                Icons.Default.CleaningServices
                            }
                            FilterChip(
                                selected = toolMode == mode,
                                onClick = { toolMode = mode },
                                leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Color(0xFF0D9488),
                                    selectedLabelColor = Color.White,
                                    selectedLeadingIconColor = Color.White,
                                    labelColor = Color(0xFFCBD5E1),
                                    iconColor = Color(0xFFCBD5E1)
                                )
                            )
                        }
                    }

                    // Press-and-hold Compare Original pill
                    if (undoStack.isNotEmpty()) {
                        Surface(
                            color = if (isPeekingOriginal) Color(0xFF0284C7) else Color(0xFF334155),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        isPeekingOriginal = true
                                        tryAwaitRelease()
                                        isPeekingOriginal = false
                                    }
                                )
                            }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Compare,
                                    contentDescription = "长按对比",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("按住对比", color = Color.White, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                Text(
                    text = toolMode.description,
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelSmall
                )

                Spacer(modifier = Modifier.height(6.dp))

                // Brush Size Slider with Visual Indicator Dot
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "画笔大小",
                        color = Color(0xFFCBD5E1),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.width(62.dp)
                    )
                    Slider(
                        value = brushSizeNorm,
                        onValueChange = { brushSizeNorm = it },
                        valueRange = 0.014f..0.075f,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier.size(34.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val dotDp = (8f + (brushSizeNorm - 0.014f) / (0.075f - 0.014f) * 20f).dp
                        Box(
                            modifier = Modifier
                                .size(dotDp)
                                .clip(CircleShape)
                                .background(
                                    if (toolMode == RetouchToolMode.SMART_INPAINT) Color(0xFFF43F5E)
                                    else Color(0xFF2DD4BF)
                                )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = { onSaveRetouched(currentBitmap) },
                    enabled = !isRepairing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                ) {
                    Icon(Icons.Default.Check, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("保存修补结果", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

private fun computeCanvasFitRect(canvasW: Float, canvasH: Float, bmpW: Int, bmpH: Int): Rect {
    val pad = 16f
    val availW = (canvasW - pad * 2f).coerceAtLeast(1f)
    val availH = (canvasH - pad * 2f).coerceAtLeast(1f)
    val scale = min(availW / bmpW.toFloat(), availH / bmpH.toFloat())
    val drawW = bmpW * scale
    val drawH = bmpH * scale
    val left = (canvasW - drawW) * 0.5f
    val top = (canvasH - drawH) * 0.5f
    return Rect(left, top, left + drawW, top + drawH)
}
