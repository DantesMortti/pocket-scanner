package com.klein.pocketscanner.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class UpdateReleaseInfo(
    val tagName: String,
    val title: String,
    val changelog: String,
    val apkFileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val releaseHtmlUrl: String
)

enum class DownloadRoute(val label: String, val proxyPrefix: String) {
    GITHUB_DIRECT("GitHub 官方直连", ""),
    MIRROR_GHPROXY("国内镜像加速 1", "https://gh-proxy.com/"),
    MIRROR_GHFAST("国内镜像加速 2", "https://ghfast.top/")
}

sealed class UpdateCheckOutcome {
    data class UpdateAvailable(val info: UpdateReleaseInfo) : UpdateCheckOutcome()
    data class UpToDate(val currentVersion: String) : UpdateCheckOutcome()
    data class Failed(val message: String) : UpdateCheckOutcome()
}

/**
 * Pure semantic version comparator (unit-testable on JVM).
 */
object SemVerComparator {
    fun parseVersionParts(raw: String): List<Int> {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
        if (cleaned.isBlank()) return listOf(0, 0, 0)
        return cleaned.split('.').map { part ->
            part.filter { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remote = parseVersionParts(remoteTag)
        val local = parseVersionParts(currentVersion)
        val maxLen = maxOf(remote.size, local.size)
        for (i in 0 until maxLen) {
            val r = remote.getOrElse(i) { 0 }
            val l = local.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }
}

/**
 * In-app updater powered by public GitHub Releases API (DantesMortti/pocket-scanner).
 * Zero third-party SDKs, zero tracking, supports direct GitHub and mainland China mirror acceleration.
 */
class AppUpdateManager(private val context: Context) {

    companion object {
        private const val REPO_OWNER = "DantesMortti"
        private const val REPO_NAME = "pocket-scanner"
        private const val LATEST_RELEASE_API =
            "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    }

    private val updateCacheDir: File
        get() = File(context.cacheDir, "updates").apply { mkdirs() }

    suspend fun checkLatestRelease(currentVersionName: String): UpdateCheckOutcome =
        withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 12_000
                    readTimeout = 12_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "PocketScan-Android/$currentVersionName")
                }

                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        return@runCatching UpdateCheckOutcome.Failed("检查更新失败 (HTTP $code)，请稍后重试")
                    }
                    val bodyText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val json = JSONObject(bodyText)
                    val tagName = json.optString("tag_name", "").trim()
                    if (tagName.isBlank()) {
                        return@runCatching UpdateCheckOutcome.Failed("未获取到有效版本号")
                    }

                    if (!SemVerComparator.isNewerVersion(tagName, currentVersionName)) {
                        return@runCatching UpdateCheckOutcome.UpToDate(currentVersionName)
                    }

                    val assets = json.optJSONArray("assets")
                    var apkUrl = ""
                    var apkName = "PocketScan-$tagName-release.apk"
                    var apkSize = 0L

                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val asset = assets.getJSONObject(i)
                            val name = asset.optString("name", "")
                            if (name.endsWith(".apk", ignoreCase = true)) {
                                apkName = name
                                apkUrl = asset.optString("browser_download_url", "")
                                apkSize = asset.optLong("size", 0L)
                                if (name.contains("release", ignoreCase = true)) break
                            }
                        }
                    }

                    if (apkUrl.isBlank()) {
                        return@runCatching UpdateCheckOutcome.Failed("发现新版本 $tagName，但安装包仍在打包中，请稍后再试")
                    }

                    val info = UpdateReleaseInfo(
                        tagName = tagName,
                        title = json.optString("name", "轻扫 PocketScan $tagName").ifBlank { "轻扫 PocketScan $tagName" },
                        changelog = json.optString("body", "优化扫描体验并修复已知问题").trim(),
                        apkFileName = apkName,
                        downloadUrl = apkUrl,
                        sizeBytes = apkSize,
                        releaseHtmlUrl = json.optString(
                            "html_url",
                            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/tag/$tagName"
                        )
                    )
                    UpdateCheckOutcome.UpdateAvailable(info)
                } finally {
                    conn.disconnect()
                }
            }.getOrElse { e ->
                UpdateCheckOutcome.Failed("网络请求失败：${e.localizedMessage ?: "请检查网络连接"}")
            }
        }

    suspend fun downloadApk(
        info: UpdateReleaseInfo,
        route: DownloadRoute,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        // Clean older cached APKs
        updateCacheDir.listFiles()?.forEach { f ->
            if (f.name != info.apkFileName) f.delete()
        }

        val finalFile = File(updateCacheDir, info.apkFileName)
        if (finalFile.exists() && info.sizeBytes > 0L && finalFile.length() == info.sizeBytes) {
            onProgress(info.sizeBytes, info.sizeBytes)
            return@withContext finalFile
        }

        val targetUrl = if (route.proxyPrefix.isBlank()) {
            info.downloadUrl
        } else {
            route.proxyPrefix + info.downloadUrl
        }

        val tempFile = File(updateCacheDir, "${info.apkFileName}.part")
        if (tempFile.exists()) tempFile.delete()

        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 18_000
            readTimeout = 25_000
            setRequestProperty("User-Agent", "PocketScan-Android")
        }

        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                error("下载失败 (HTTP $code)，可尝试切换下载线路")
            }

            val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: info.sizeBytes
            var downloaded = 0L
            var lastReportMs = 0L

            conn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= 120L || (totalBytes > 0 && downloaded >= totalBytes)) {
                            lastReportMs = now
                            onProgress(downloaded, totalBytes)
                        }
                    }
                    output.flush()
                }
            }

            if (downloaded < 512 * 1024L) {
                tempFile.delete()
                error("下载的安装包不完整，请切换下载线路重试")
            }

            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            onProgress(downloaded, totalBytes.coerceAtLeast(downloaded))
            finalFile
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildInstallPermissionIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildInstallApkIntent(apkFile: File): Intent {
        val authority = "${context.packageName}.fileprovider"
        val apkUri = FileProvider.getUriForFile(context, authority, apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
