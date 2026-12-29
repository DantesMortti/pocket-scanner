package com.klein.pocketscanner.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.klein.pocketscanner.data.ProjectRepository
import com.klein.pocketscanner.model.A4CollageLayout
import com.klein.pocketscanner.model.CertTemplateType
import com.klein.pocketscanner.model.ExportFormat
import com.klein.pocketscanner.model.ExportQuality
import com.klein.pocketscanner.model.IdCardLayoutMode
import com.klein.pocketscanner.model.IdCardSide
import com.klein.pocketscanner.model.ScanProject
import com.klein.pocketscanner.model.ScannedPage
import com.klein.pocketscanner.model.WatermarkConfig
import com.klein.pocketscanner.ui.components.ExportBottomSheet

private val WATERMARK_PRESETS = listOf(
    "仅供办理入职手续使用 再次复印无效",
    "仅供办理银行业务使用 他用无效",
    "仅供房屋租赁备案使用 再次复印无效",
    "仅供实名认证核验使用 他用无效"
)

private val WATERMARK_COLORS = listOf(
    "警示红" to 0xFFD32F2F,
    "防伪灰" to 0xFF475569,
    "公文蓝" to 0xFF1D4ED8
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdCardStudioScreen(
    project: ScanProject,
    repository: ProjectRepository,
    onBack: () -> Unit,
    onCaptureSide: (IdCardSide) -> Unit,
    onPickSideFromGallery: (IdCardSide, Uri) -> Unit,
    onEditExistingSide: (ScannedPage) -> Unit,
    onRetouchExistingSide: (ScannedPage) -> Unit,
    onUpdateCertTemplate: (CertTemplateType) -> Unit,
    onUpdateLayoutMode: (IdCardLayoutMode) -> Unit,
    onUpdateWatermark: (WatermarkConfig) -> Unit,
    onRenameProject: (String) -> Unit,
    onSaveExport: (ExportFormat, ExportQuality, A4CollageLayout, Boolean) -> Unit,
    onShareExport: (ExportFormat, ExportQuality, A4CollageLayout, Boolean) -> Unit
) {
    var compositePreview by remember { mutableStateOf<Bitmap?>(null) }
    var showZoomPreview by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }

    val frontPage = project.pages.find { it.role == IdCardSide.FRONT.roleKey }
    val backPage = project.pages.find { it.role == IdCardSide.BACK.roleKey }

    val frontGalleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onPickSideFromGallery(IdCardSide.FRONT, uri)
    }

    val backGalleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onPickSideFromGallery(IdCardSide.BACK, uri)
    }

    LaunchedEffect(project.pages, project.certTemplate, project.idLayoutMode, project.watermarkConfig, project.updatedAt) {
        compositePreview = repository.renderIdCardCompositeBitmap(project, previewScale = true)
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
                                text = "${project.certTemplate.label} · ${project.certTemplate.sizeDesc}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(Icons.Outlined.Edit, contentDescription = "重命名", modifier = Modifier.size(16.dp))
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, shadowElevation = 8.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Button(
                        onClick = { showExportSheet = true },
                        enabled = project.pages.isNotEmpty(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        Icon(Icons.Outlined.IosShare, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (project.pages.isEmpty()) "请先拍摄或导入证件正反面" else "导出 A4 PDF / 高清扫描件",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "排版实时预览（点击放大检查）",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = project.idLayoutMode.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Box(
                        modifier = Modifier
                            .height(270.dp)
                            .aspectRatio(210f / 297f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White)
                            .border(1.dp, Color(0xFFCBD5E1), RoundedCornerShape(8.dp))
                            .clickable { showZoomPreview = true },
                        contentAlignment = Alignment.Center
                    ) {
                        compositePreview?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "A4 身份证排版预览",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                IdSideSlotCard(
                    modifier = Modifier.weight(1f),
                    title = project.certTemplate.slot1Title,
                    page = frontPage,
                    onCamera = { onCaptureSide(IdCardSide.FRONT) },
                    onGallery = {
                        frontGalleryPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onEdit = { frontPage?.let(onEditExistingSide) },
                    onRetouch = { frontPage?.let(onRetouchExistingSide) }
                )

                IdSideSlotCard(
                    modifier = Modifier.weight(1f),
                    title = project.certTemplate.slot2Title,
                    page = backPage,
                    onCamera = { onCaptureSide(IdCardSide.BACK) },
                    onGallery = {
                        backGalleryPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onEdit = { backPage?.let(onEditExistingSide) },
                    onRetouch = { backPage?.let(onRetouchExistingSide) }
                )
            }

            // Certificate Physical Template Switcher (ID Card / Hukou / Driver's License / Bank Card / Passport)
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("证件物理尺寸模板（1:1 毫米级对齐）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CertTemplateType.entries.forEach { tpl ->
                            FilterChip(
                                selected = project.certTemplate == tpl,
                                onClick = { onUpdateCertTemplate(tpl) },
                                label = { Text(tpl.shortLabel) }
                            )
                        }
                    }
                    Text(
                        text = "${project.certTemplate.label}：${project.certTemplate.sizeDesc}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text("证件排版尺寸", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        IdCardLayoutMode.entries.forEach { mode ->
                            FilterChip(
                                selected = project.idLayoutMode == mode,
                                onClick = { onUpdateLayoutMode(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    Text(
                        text = project.idLayoutMode.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            val wm = project.watermarkConfig
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Outlined.Shield,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("防盗用安全水印", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        }
                        Switch(
                            checked = wm.enabled,
                            onCheckedChange = { onUpdateWatermark(wm.copy(enabled = it)) }
                        )
                    }

                    if (wm.enabled) {
                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedTextField(
                            value = wm.text,
                            onValueChange = { onUpdateWatermark(wm.copy(text = it)) },
                            label = { Text("水印文字（可自由修改用途）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            WATERMARK_PRESETS.forEach { preset ->
                                SuggestionChip(
                                    onClick = { onUpdateWatermark(wm.copy(text = preset)) },
                                    label = { Text(preset, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("水印颜色", style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                WATERMARK_COLORS.forEach { (name, hex) ->
                                    val selected = wm.colorHex == hex
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        border = BorderStroke(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.primary else Color(0xFFCBD5E1)
                                        ),
                                        modifier = Modifier.clickable {
                                            onUpdateWatermark(wm.copy(colorHex = hex))
                                        }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(hex or 0xFF000000))
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(name, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("水印浓度", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(60.dp))
                            Slider(
                                value = wm.opacity,
                                onValueChange = { onUpdateWatermark(wm.copy(opacity = it)) },
                                valueRange = 0.08f..0.52f,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("附带当天日期", style = MaterialTheme.typography.bodySmall)
                                Spacer(modifier = Modifier.width(6.dp))
                                Switch(
                                    checked = wm.includeDate,
                                    onCheckedChange = { onUpdateWatermark(wm.copy(includeDate = it)) }
                                )
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("整页满铺", style = MaterialTheme.typography.bodySmall)
                                Spacer(modifier = Modifier.width(6.dp))
                                Switch(
                                    checked = wm.fullPageTiled,
                                    onCheckedChange = { onUpdateWatermark(wm.copy(fullPageTiled = it)) }
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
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

    if (showZoomPreview && compositePreview != null) {
        Dialog(onDismissRequest = { showZoomPreview = false }) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color.White,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(210f / 297f)
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Image(
                        bitmap = compositePreview!!.asImageBitmap(),
                        contentDescription = "高清大图预览",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable { showZoomPreview = false }
                    )
                }
            }
        }
    }

    if (showRenameDialog) {
        var text by remember(project.title) { mutableStateOf(project.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("重命名证件项目") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("项目名称") }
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
}

@Composable
private fun IdSideSlotCard(
    modifier: Modifier = Modifier,
    title: String,
    page: ScannedPage?,
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onEdit: () -> Unit,
    onRetouch: () -> Unit
) {
    val hasCaptured = page != null
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (hasCaptured) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (hasCaptured) "已录入 · ${page!!.filter.label}" else "未录入",
                style = MaterialTheme.typography.labelSmall,
                color = if (hasCaptured) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onCamera,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Outlined.AddAPhoto, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(if (hasCaptured) "重拍" else "拍照", style = MaterialTheme.typography.labelMedium)
                }

                OutlinedButton(
                    onClick = onGallery,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(3.dp))
                    Text("相册", style = MaterialTheme.typography.labelMedium)
                }
            }

            if (hasCaptured) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    TextButton(
                        onClick = onEdit,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Outlined.Crop, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("切边", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(
                        onClick = onRetouch,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Outlined.Healing, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(3.dp))
                        Text("修补", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
