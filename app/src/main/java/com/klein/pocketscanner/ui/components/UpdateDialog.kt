package com.klein.pocketscanner.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.klein.pocketscanner.ui.UpdateDialogState
import com.klein.pocketscanner.update.DownloadRoute
import java.io.File

@Composable
fun UpdateDialog(
    currentVersion: String,
    state: UpdateDialogState,
    canInstallPackages: Boolean,
    onStartDownload: (DownloadRoute) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallApk: (File) -> Unit,
    onRequestInstallPermission: () -> Unit,
    onOpenInBrowser: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val info = when (state) {
        is UpdateDialogState.Available -> state.info
        is UpdateDialogState.Downloading -> state.info
        is UpdateDialogState.ReadyToInstall -> state.info
        is UpdateDialogState.DownloadError -> state.info
        else -> return
    }

    var selectedRoute by remember { mutableStateOf(DownloadRoute.GITHUB_DIRECT) }
    val sizeMb = if (info.sizeBytes > 0L) String.format("%.1f MB", info.sizeBytes / (1024f * 1024f)) else "未知大小"

    AlertDialog(
        onDismissRequest = {
            if (state !is UpdateDialogState.Downloading) onDismiss()
        },
        icon = {
            Icon(
                Icons.Outlined.SystemUpdate,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "发现新版本 ${info.tagName}",
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "当前 v$currentVersion → ${info.tagName}  ·  约 $sizeMb",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Scrollable Release Notes
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp, max = 180.dp)
                ) {
                    Text(
                        text = info.changelog.ifBlank { "包含体验优化与功能升级，推荐更新。" },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                when (state) {
                    is UpdateDialogState.Available,
                    is UpdateDialogState.DownloadError -> {
                        if (state is UpdateDialogState.DownloadError) {
                            Text(
                                text = state.message,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                        Text(
                            text = "下载线路（若直连较慢可切换国内镜像）：",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DownloadRoute.entries.forEach { route ->
                                FilterChip(
                                    selected = selectedRoute == route,
                                    onClick = { selectedRoute = route },
                                    label = { Text(route.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }

                        TextButton(
                            onClick = { onOpenInBrowser(info.releaseHtmlUrl) },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Icon(Icons.Outlined.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("去浏览器查看 Release", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    is UpdateDialogState.Downloading -> {
                        val progress = if (state.totalBytes > 0L) {
                            (state.downloadedBytes.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val dlMb = String.format("%.1f MB", state.downloadedBytes / (1024f * 1024f))
                        val totMb = if (state.totalBytes > 0L) {
                            String.format("%.1f MB", state.totalBytes / (1024f * 1024f))
                        } else {
                            sizeMb
                        }
                        Text(
                            text = "正在通过「${state.route.label}」下载：$dlMb / $totMb (${(progress * 100).toInt()}%)",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        if (state.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }

                    is UpdateDialogState.ReadyToInstall -> {
                        Text(
                            text = if (canInstallPackages) {
                                "新版本安装包已下载完成，点击下方按钮即可直接覆盖安装升级（保留全部扫描记录）。"
                            } else {
                                "安装包已就绪！首次应用内升级需先在系统设置中开启「允许安装未知应用」，返回后点击安装即可。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateDialogState.Available,
                is UpdateDialogState.DownloadError -> {
                    Button(onClick = { onStartDownload(selectedRoute) }) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("立即下载更新")
                    }
                }

                is UpdateDialogState.Downloading -> {
                    TextButton(onClick = onCancelDownload) {
                        Text("取消下载", color = MaterialTheme.colorScheme.error)
                    }
                }

                is UpdateDialogState.ReadyToInstall -> {
                    if (canInstallPackages) {
                        Button(onClick = { onInstallApk(state.apkFile) }) {
                            Text("立即安装升级", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(onClick = onRequestInstallPermission) {
                            Text("前往开启安装权限")
                        }
                    }
                }

                else -> Unit
            }
        },
        dismissButton = {
            if (state !is UpdateDialogState.Downloading) {
                TextButton(onClick = onDismiss) {
                    Text("稍后再说")
                }
            }
        }
    )
}
