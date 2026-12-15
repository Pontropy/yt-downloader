package com.pontropy.ytplayer.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseUpdateInfo(
    val tagName: String,
    val releaseName: String,
    val notes: String,
    val htmlUrl: String,
    val apkUrl: String?,
    val apkName: String?,
    val apkSizeBytes: Long,
    val isNewerThanCurrent: Boolean,
)

sealed interface AppUpdateUiState {
    data object Idle : AppUpdateUiState
    data object Checking : AppUpdateUiState
    data class UpToDate(
        val currentVersion: String,
        val latestRelease: ReleaseUpdateInfo,
    ) : AppUpdateUiState

    data class Available(
        val currentVersion: String,
        val release: ReleaseUpdateInfo,
    ) : AppUpdateUiState

    data class Downloading(
        val release: ReleaseUpdateInfo,
        val percent: Int?,
    ) : AppUpdateUiState

    data class ReadyToInstall(
        val apkFile: File,
        val release: ReleaseUpdateInfo,
    ) : AppUpdateUiState

    data class Error(val message: String) : AppUpdateUiState
}

object VersionComparator {

    data class SemverParts(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val isPreRelease: Boolean,
        val preReleaseLabel: String,
    )

    fun parseSemver(raw: String): SemverParts {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V")
        val withoutFlavor = cleaned.removeSuffix("-demo")
        val dashIdx = withoutFlavor.indexOf('-')
        val corePart = if (dashIdx >= 0) withoutFlavor.substring(0, dashIdx) else withoutFlavor
        val preLabel = if (dashIdx >= 0) withoutFlavor.substring(dashIdx + 1) else ""
        val nums = corePart.split('.').map { it.toIntOrNull() ?: 0 }
        return SemverParts(
            major = nums.getOrElse(0) { 0 },
            minor = nums.getOrElse(1) { 0 },
            patch = nums.getOrElse(2) { 0 },
            isPreRelease = preLabel.isNotBlank(),
            preReleaseLabel = preLabel.lowercase(),
        )
    }

    fun isRemoteNewer(currentVersion: String, remoteTag: String): Boolean {
        val cur = parseSemver(currentVersion)
        val rem = parseSemver(remoteTag)
        if (rem.major != cur.major) return rem.major > cur.major
        if (rem.minor != cur.minor) return rem.minor > cur.minor
        if (rem.patch != cur.patch) return rem.patch > cur.patch
        // Stable release (e.g. 0.2.0) supersedes pre-release (0.2.0-beta)
        if (cur.isPreRelease != rem.isPreRelease) return !rem.isPreRelease
        return rem.preReleaseLabel > cur.preReleaseLabel
    }

    fun extractAndroidVersion(tagName: String, releaseName: String, notes: String): String {
        val re = Regex("""(?i)\bandroid\s+v?(\d+\.\d+\.\d+(?:-[0-9a-zA-Z.-]+)?)""")
        for (src in listOf(releaseName, notes)) {
            val ver = re.find(src)?.groupValues?.getOrNull(1)
            if (!ver.isNullOrBlank()) return "v$ver"
        }
        return tagName
    }

    fun parseGitHubReleaseJson(
        rawJson: String,
        currentVersion: String,
    ): ReleaseUpdateInfo? {
        val json = Json { ignoreUnknownKeys = true }
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (tagName.isBlank()) return null

        val releaseName = root["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { tagName }
        val notes = root["body"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val effectiveTag = extractAndroidVersion(tagName, releaseName, notes)

        val assets = runCatching { root["assets"]?.jsonArray }.getOrNull()
        val assetObjs = assets
            ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
            .orEmpty()
        val apkAsset = assetObjs.firstOrNull { obj ->
            obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().equals("YT-Downloader.apk", ignoreCase = true)
        } ?: assetObjs.firstOrNull { obj ->
            obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().endsWith(".apk", ignoreCase = true)
        }

        val apkUrl = apkAsset?.get("browser_download_url")?.jsonPrimitive?.contentOrNull
        val apkName = apkAsset?.get("name")?.jsonPrimitive?.contentOrNull
        val apkSize = apkAsset?.get("size")?.jsonPrimitive?.longOrNull ?: 0L

        return ReleaseUpdateInfo(
            tagName = effectiveTag,
            releaseName = releaseName,
            notes = notes,
            htmlUrl = htmlUrl,
            apkUrl = apkUrl,
            apkName = apkName,
            apkSizeBytes = apkSize,
            isNewerThanCurrent = isRemoteNewer(currentVersion, effectiveTag),
        )
    }

    fun extractTagFromReleaseUrl(locationUrl: String): String? {
        val marker = "/releases/tag/"
        val idx = locationUrl.indexOf(marker, ignoreCase = true)
        if (idx < 0) return null
        val tail = locationUrl.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim('/')
        return tail.takeIf { it.isNotBlank() }
    }

    fun extractApkUrlFromAssetsHtml(html: String, tagName: String): String? {
        val apkHrefRegex = Regex("""href="([^"]+/releases/download/[^"]+\.apk)"""", RegexOption.IGNORE_CASE)
        val matches = apkHrefRegex.findAll(html).mapNotNull { it.groupValues.getOrNull(1) }.toList()
        val match = matches.firstOrNull {
            it.endsWith("/YT-Downloader.apk", ignoreCase = true) ||
                it.endsWith("YT-Downloader.apk", ignoreCase = true)
        } ?: matches.firstOrNull() ?: return null
        return if (match.startsWith("http", ignoreCase = true)) {
            match
        } else {
            "https://github.com$match"
        }
    }
}

class AppUpdateManager(private val context: Context) {

    suspend fun checkLatestRelease(
        currentVersion: String,
        repoSlug: String,
    ): Result<ReleaseUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val apiResult = fetchViaGitHubApi(currentVersion, repoSlug)
            if (apiResult != null) return@runCatching apiResult
            fetchViaGitHubWeb(currentVersion, repoSlug)
        }
    }

    private fun fetchViaGitHubApi(
        currentVersion: String,
        repoSlug: String,
    ): ReleaseUpdateInfo? {
        val endpoint = URL("https://api.github.com/repos/$repoSlug/releases/latest")
        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "YT-Downloader-Android/$currentVersion")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val body = conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            VersionComparator.parseGitHubReleaseJson(body, currentVersion)
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchViaGitHubWeb(
        currentVersion: String,
        repoSlug: String,
    ): ReleaseUpdateInfo {
        val latestUrl = URL("https://github.com/$repoSlug/releases/latest")
        val conn = (latestUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "HEAD"
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "YT-Downloader-Android/$currentVersion")
        }
        val tagName = try {
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location").orEmpty()
            val extracted = VersionComparator.extractTagFromReleaseUrl(loc)
            if (extracted == null && code !in 200..399) {
                error("Не удалось получить релиз (HTTP $code)")
            }
            extracted ?: error("На GitHub пока нет опубликованных релизов")
        } finally {
            conn.disconnect()
        }

        val assetsUrl = URL("https://github.com/$repoSlug/releases/expanded_assets/$tagName")
        val assetsConn = (assetsUrl.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("User-Agent", "YT-Downloader-Android/$currentVersion")
        }
        val apkUrl = try {
            if (assetsConn.responseCode in 200..299) {
                val html = assetsConn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                VersionComparator.extractApkUrlFromAssetsHtml(html, tagName)
            } else {
                null
            }
        } finally {
            assetsConn.disconnect()
        }

        val pageTitle = runCatching {
            val tagConn = (URL("https://github.com/$repoSlug/releases/tag/$tagName").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "YT-Downloader-Android/$currentVersion")
            }
            try {
                if (tagConn.responseCode in 200..299) {
                    val pageHtml = tagConn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                    Regex("""<title>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                        .find(pageHtml)?.groupValues?.getOrNull(1)
                        ?.replace("&amp;", "&")
                        ?.replace("&quot;", "\"")
                        ?.trim()
                        ?.removeSuffix(" · $repoSlug · GitHub")
                        ?.trim()
                        .orEmpty()
                } else ""
            } finally {
                tagConn.disconnect()
            }
        }.getOrDefault("")

        val effectiveTag = VersionComparator.extractAndroidVersion(tagName, pageTitle, "")
        return ReleaseUpdateInfo(
            tagName = effectiveTag,
            releaseName = pageTitle.ifBlank { "YT Downloader $effectiveTag" },
            notes = "",
            htmlUrl = "https://github.com/$repoSlug/releases/tag/$tagName",
            apkUrl = apkUrl,
            apkName = apkUrl?.substringAfterLast('/') ?: "YT-Downloader.apk",
            apkSizeBytes = 0L,
            isNewerThanCurrent = VersionComparator.isRemoteNewer(currentVersion, effectiveTag),
        )
    }

    suspend fun downloadApkToCache(
        apkUrl: String,
        fileName: String,
        onProgress: (Int?) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val safeName = fileName.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
                .ifBlank { "YT-Downloader-update.apk" }
            val outFile = File(updatesDir, safeName)
            val tmpFile = File(updatesDir, "$safeName.part")

            var currentUrl = apkUrl
            var conn: HttpURLConnection? = null
            // Follow GitHub release CDN redirects manually across hosts safely.
            for (hop in 0..5) {
                val urlObj = URL(currentUrl)
                val opened = (urlObj.openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "YT-Downloader-Android")
                }
                val code = try {
                    opened.responseCode
                } catch (t: Throwable) {
                    runCatching { opened.disconnect() }
                    throw t
                }
                if (code in 300..399) {
                    val next = opened.getHeaderField("Location")
                    opened.disconnect()
                    if (next.isNullOrBlank()) error("Пустой редирект загрузки APK")
                    currentUrl = URL(urlObj, next).toString()
                } else {
                    conn = opened
                    break
                }
            }

            val finalConn = conn ?: error("Слишком много редиректов при загрузке APK")
            try {
                val code = finalConn.responseCode
                if (code !in 200..299) error("Ошибка скачивания APK: HTTP $code")
                val total = finalConn.contentLengthLong
                var downloaded = 0L
                var lastPct = -1
                finalConn.inputStream.use { input ->
                    tmpFile.outputStream().use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (total > 0L) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            } else if (lastPct == -1) {
                                lastPct = -2
                                onProgress(null)
                            }
                        }
                    }
                }
                if (downloaded <= 0L) error("Получен пустой APK-файл")
                if (total > 0L && downloaded != total) {
                    error("Загрузка APK прервана ($downloaded из $total Б)")
                }
                if (outFile.exists()) outFile.delete()
                if (!tmpFile.renameTo(outFile)) {
                    tmpFile.copyTo(outFile, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(100)
                outFile
            } finally {
                if (tmpFile.exists()) tmpFile.delete()
                finalConn.disconnect()
            }
        }
    }

    fun createInstallIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
