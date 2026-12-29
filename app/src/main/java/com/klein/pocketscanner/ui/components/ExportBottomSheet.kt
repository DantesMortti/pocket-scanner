package com.klein.pocketscanner.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ViewDay
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.klein.pocketscanner.model.A4CollageLayout
import com.klein.pocketscanner.model.ExportFormat
import com.klein.pocketscanner.model.ExportQuality
import com.klein.pocketscanner.model.ProjectType
import com.klein.pocketscanner.model.ScanProject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportBottomSheet(
    project: ScanProject,
    onDismiss: () -> Unit,
    onSaveToDevice: (ExportFormat, ExportQuality, A4CollageLayout, Boolean) -> Unit,
    onShare: (ExportFormat, ExportQuality, A4CollageLayout, Boolean) -> Unit
) {
    val formats = remember(project.type, project.pages.size) {
        if (project.type == ProjectType.ID_CARD) {
            listOf(
                ExportFormat.PDF_A4,
                ExportFormat.JPG,
                ExportFormat.PNG
            )
        } else {
            buildList {
                add(ExportFormat.PDF_A4)
                if (project.pages.size >= 2) {
                    add(ExportFormat.PDF_A4_COLLAGE)
                    add(ExportFormat.A4_COLLAGE_JPG)
                }
                add(ExportFormat.PDF_FIT)
                add(ExportFormat.JPG)
                add(ExportFormat.PNG)
                add(ExportFormat.LONG_IMAGE)
            }
        }
    }

    var selectedFormat by remember { mutableStateOf(formats.first()) }
    var selectedQuality by remember { mutableStateOf(ExportQuality.HIGH_PRINT) }
    var selectedCollageLayout by remember { mutableStateOf(A4CollageLayout.AUTO) }
    var drawCutLines by remember { mutableStateOf(true) }

    val isCollageSelected = selectedFormat == ExportFormat.PDF_A4_COLLAGE ||
        selectedFormat == ExportFormat.A4_COLLAGE_JPG

    ModalBottomSheet(
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                text = "导出与分享「${project.title}」",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (project.type == ProjectType.ID_CARD) {
                    "${project.certTemplate.label} · ${project.certTemplate.sizeDesc} · 全程本地生成"
                } else {
                    "共 ${project.pages.size} 页 · 支持标准 PDF 及多张发票/卡片 A4 拼页"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "清晰度与体积标准",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportQuality.entries.forEach { q ->
                    FilterChip(
                        selected = selectedQuality == q,
                        onClick = { selectedQuality = q },
                        label = { Text(q.label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }
            Text(
                text = selectedQuality.hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            formats.forEach { fmt ->
                val isSelected = selectedFormat == fmt
                val icon = when (fmt) {
                    ExportFormat.PDF_A4 -> Icons.Outlined.PictureAsPdf
                    ExportFormat.PDF_A4_COLLAGE, ExportFormat.A4_COLLAGE_JPG -> Icons.Outlined.GridView
                    ExportFormat.PDF_FIT -> Icons.Outlined.Description
                    ExportFormat.JPG -> Icons.Outlined.Image
                    ExportFormat.PNG -> Icons.Outlined.PhotoLibrary
                    ExportFormat.LONG_IMAGE -> Icons.Outlined.ViewDay
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    },
                    border = if (isSelected) {
                        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .clickable { selectedFormat = fmt }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = fmt.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = fmt.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        RadioButton(
                            selected = isSelected,
                            onClick = { selectedFormat = fmt }
                        )
                    }
                }
            }

            // A4 Collage Grid Options (when A4 Collage PDF or JPG is selected)
            if (isCollageSelected) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "A4 拼页排版网格",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            A4CollageLayout.entries.forEach { layout ->
                                FilterChip(
                                    selected = selectedCollageLayout == layout,
                                    onClick = { selectedCollageLayout = layout },
                                    label = { Text(layout.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                        Text(
                            text = selectedCollageLayout.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("绘制虚线裁剪引导线（方便打印裁剪）", style = MaterialTheme.typography.bodySmall)
                            Switch(checked = drawCutLines, onCheckedChange = { drawCutLines = it })
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        onSaveToDevice(selectedFormat, selectedQuality, selectedCollageLayout, drawCutLines)
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("保存到手机")
                }

                Button(
                    onClick = {
                        onShare(selectedFormat, selectedQuality, selectedCollageLayout, drawCutLines)
                        onDismiss()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("微信 / 分享")
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}
