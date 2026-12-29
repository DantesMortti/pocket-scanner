package com.klein.pocketscanner.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.klein.pocketscanner.data.ProjectRepository
import com.klein.pocketscanner.model.A4CollageLayout
import com.klein.pocketscanner.model.ExportFormat
import com.klein.pocketscanner.model.ExportQuality
import com.klein.pocketscanner.model.ScanFilterType
import com.klein.pocketscanner.model.ScanProject
import com.klein.pocketscanner.model.ScannedPage
import com.klein.pocketscanner.ui.components.ExportBottomSheet
import com.klein.pocketscanner.util.BitmapIoUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentDetailScreen(
    project: ScanProject,
    repository: ProjectRepository,
    onBack: () -> Unit,
    onAddByCamera: () -> Unit,
    onAddFromGallery: (List<Uri>) -> Unit,
    onEditPage: (ScannedPage) -> Unit,
    onRetouchPage: (ScannedPage) -> Unit,
    onBatchApplyFilter: (ScanFilterType, Float) -> Unit,
    onMovePage: (String, Int) -> Unit,
    onDeletePage: (String) -> Unit,
    onRenameProject: (String) -> Unit,
    onSaveExport: (ExportFormat, ExportQuality, A4CollageLayout, Boolean) -> Unit,
    onShareExport: (ExportFormat, ExportQuality, A4CollageLayout, Boolean) -> Unit
) {
    var showExportSheet by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showBatchFilterDialog by remember { mutableStateOf(false) }
    var previewingPage by remember { mutableStateOf<ScannedPage?>(null) }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) onAddFromGallery(uris)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { showRenameDialog = true }
                    ) {
                        Column(modifier = Modifier.weight(1f, fill = false)) {
                            Text(
                                text = project.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "共 ${project.pages.size} 页 · 点击标题可重命名",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = "重命名",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (project.pages.size > 1) {
                        IconButton(onClick = { showBatchFilterDialog = true }) {
                            Icon(Icons.Outlined.AutoFixHigh, contentDescription = "统一滤镜")
                        }
                    }
                    if (project.pages.isNotEmpty()) {
                        IconButton(onClick = { showExportSheet = true }) {
                            Icon(Icons.Outlined.IosShare, contentDescription = "导出")
                        }
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                shadowElevation = 8.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onAddByCamera,
                        modifier = Modifier
                            .weight(0.34f)
                            .height(48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Outlined.AddAPhoto, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("拍新页")
                    }

                    FilledTonalButton(
                        onClick = {
                            galleryPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier
                            .weight(0.32f)
                            .height(48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("导相册")
                    }

                    Button(
                        onClick = { showExportSheet = true },
                        enabled = project.pages.isNotEmpty(),
                        modifier = Modifier
                            .weight(0.38f)
                            .height(48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Outlined.IosShare, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("导出文档", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) { innerPadding ->
        if (project.pages.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text("暂无扫描页，点击下方「拍新页」或「导相册」添加", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(
                    start = 14.dp,
                    end = 14.dp,
                    top = innerPadding.calculateTopPadding() + 8.dp,
                    bottom = innerPadding.calculateBottomPadding() + 16.dp
                ),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                itemsIndexed(project.pages, key = { _, p -> p.id }) { index, page ->
                    DocumentPageCard(
                        projectId = project.id,
                        page = page,
                        pageNumber = index + 1,
                        totalCount = project.pages.size,
                        repository = repository,
                        onPreview = { previewingPage = page },
                        onEdit = { onEditPage(page) },
                        onRetouch = { onRetouchPage(page) },
                        onMovePrev = { onMovePage(page.id, -1) },
                        onMoveNext = { onMovePage(page.id, 1) },
                        onDelete = { onDeletePage(page.id) }
                    )
                }
            }
        }
    }

    if (showExportSheet) {
        ExportBottomSheet(
            project = project,
            onDismiss = { showExportSheet = false },
            onSaveToDevice = onSaveExport,
            onShare = onShareExport
        )
    }

    if (showBatchFilterDialog) {
        var chosenFilter by remember { mutableStateOf(ScanFilterType.SOFT_ENHANCE) }
        var chosenStrength by remember { mutableFloatStateOf(ScanFilterType.SOFT_ENHANCE.defaultStrength) }
        AlertDialog(
            onDismissRequest = { showBatchFilterDialog = false },
            title = { Text("全部页面统一滤镜") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "为当前全部 ${project.pages.size} 页统一应用柔和增强标准：",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ScanFilterType.entries.forEach { f ->
                        FilterChip(
                            selected = chosenFilter == f,
                            onClick = {
                                chosenFilter = f
                                chosenStrength = f.defaultStrength
                            },
                            label = { Text("${f.label} · ${f.subtitle.take(14)}") }
                        )
                    }
                    if (chosenFilter != ScanFilterType.ORIGINAL) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("强度 ${(chosenStrength * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                            Spacer(modifier = Modifier.width(8.dp))
                            Slider(
                                value = chosenStrength,
                                onValueChange = { chosenStrength = it },
                                valueRange = 0.25f..1.0f,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onBatchApplyFilter(chosenFilter, chosenStrength)
                        showBatchFilterDialog = false
                    }
                ) {
                    Text("应用到全部页")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchFilterDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showRenameDialog) {
        var text by remember(project.title) { mutableStateOf(project.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("重命名文档") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("文档名称") }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameProject(text)
                        showRenameDialog = false
                    }
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    previewingPage?.let { page ->
        FullPagePreviewDialog(
            projectId = project.id,
            page = page,
            repository = repository,
            onDismiss = { previewingPage = null },
            onEdit = {
                previewingPage = null
                onEditPage(page)
            },
            onRetouch = {
                previewingPage = null
                onRetouchPage(page)
            }
        )
    }
}

@Composable
private fun DocumentPageCard(
    projectId: String,
    page: ScannedPage,
    pageNumber: Int,
    totalCount: Int,
    repository: ProjectRepository,
    onPreview: () -> Unit,
    onEdit: () -> Unit,
    onRetouch: () -> Unit,
    onMovePrev: () -> Unit,
    onMoveNext: () -> Unit,
    onDelete: () -> Unit
) {
    var thumbnail by remember(page) {
        mutableStateOf<Bitmap?>(null)
    }

    LaunchedEffect(page) {
        val file = repository.getPageProcessedFile(projectId, page)
        thumbnail = withContext(Dispatchers.IO) {
            BitmapIoUtils.decodeFile(file, maxDimension = 640)
        }
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.74f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onPreview() },
                contentAlignment = Alignment.Center
            ) {
                thumbnail?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "第 $pageNumber 页",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(6.dp)
                    )
                }

                Surface(
                    color = Color.Black.copy(alpha = 0.62f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = String.format("%02d", pageNumber),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        text = page.filter.label,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Outlined.Crop, contentDescription = "重裁滤镜", modifier = Modifier.size(17.dp))
                }
                IconButton(onClick = onRetouch, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Outlined.Healing,
                        contentDescription = "智能修补",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(17.dp)
                    )
                }
                if (totalCount > 1) {
                    IconButton(
                        onClick = onMovePrev,
                        enabled = pageNumber > 1,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, contentDescription = "前移", modifier = Modifier.size(17.dp))
                    }
                    IconButton(
                        onClick = onMoveNext,
                        enabled = pageNumber < totalCount,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "后移", modifier = Modifier.size(17.dp))
                    }
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = "删除此页",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FullPagePreviewDialog(
    projectId: String,
    page: ScannedPage,
    repository: ProjectRepository,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onRetouch: () -> Unit
) {
    var fullBitmap by remember(page) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page) {
        val file = repository.getPageProcessedFile(projectId, page)
        fullBitmap = withContext(Dispatchers.IO) {
            BitmapIoUtils.decodeFile(file, maxDimension = 2000)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF0F172A),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.68f)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    fullBitmap?.let { bmp ->
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "高清预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = onEdit) {
                        Text("切边/滤镜", color = Color(0xFF2DD4BF))
                    }
                    TextButton(onClick = onRetouch) {
                        Text("智能修补", color = Color(0xFFFDA4AF))
                    }
                    TextButton(onClick = onDismiss) {
                        Text("关闭", color = Color.White)
                    }
                }
            }
        }
    }
}
