package com.pontropy.ytplayer.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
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
    val apkSha256: String? = null,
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
        val re = Regex(
            """(?im)(?:^|[(\[:|•#>*\-&,+])\s*\**\bandroid\b(?:\s*\([^)\r\n]*\))?[:\s*\-`]*v?(\d+\.\d+\.\d+(?:-[0-9a-zA-Z.-]+)?)""",
        )
        for (src in listOf(releaseName, notes)) {
            val ver = re.find(src)?.groupValues?.getOrNull(1)
            if (!ver.isNullOrBlank()) return "v$ver"
        }
        return ""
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
        val effectiveTag = extractAndroidVersion(tagName, releaseName, notes).ifBlank {
            if (htmlUrl.startsWith("https://github.com/Pontropy/yt-downloader-android/releases/")) tagName else ""
        }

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
            apkSha256 = apkAsset?.get("digest")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.matches(Regex("sha256:[0-9a-fA-F]{64}")) }?.substringAfter(':')?.lowercase(),
            isNewerThanCurrent = effectiveTag.isNotBlank() && isRemoteNewer(currentVersion, effectiveTag),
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

class AppUpdateManager internal constructor(
    private val context: Context?,
    private val apkVerifierOverride: ((File) -> Unit)?,
) {
    constructor(context: Context) : this(context, null)

    private data class DownloadCandidate(
        val url: URL,
        val isOfficial: Boolean,
    )

    private fun normalizeExpectedSha256(raw: String?): String? {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return null
        val hex = cleaned.removePrefix("sha256:").removePrefix("SHA256:")
        require(hex.matches(Regex("[a-fA-F0-9]{64}"))) { "Invalid expected SHA-256 digest" }
        return hex.lowercase()
    }

    private fun computeSha256(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                sha.update(buf, 0, n)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun verifyApk(apkFile: File) {
        val override = apkVerifierOverride
        if (override != null) {
            override(apkFile)
        } else {
            verifyPackageAndSigner(apkFile)
        }
    }

    internal fun isTrustedCachedApk(
        file: File,
        expectedSize: Long,
        expectedSha256: String?,
    ): Boolean {
        val digest = runCatching { normalizeExpectedSha256(expectedSha256) }.getOrNull() ?: return false
        if (!file.isFile || expectedSize <= 0L || file.length() != expectedSize) return false
        val actualDigest = runCatching { computeSha256(file) }.getOrNull() ?: return false
        if (actualDigest != digest) return false
        return runCatching { verifyApk(file) }.isSuccess
    }

    suspend fun checkLatestRelease(
        currentVersion: String,
        repoSlug: String,
    ): Result<ReleaseUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val apiResult = fetchViaGitHubApi(currentVersion, repoSlug)
            if (apiResult != null && apiResult.tagName.isNotBlank()) return@runCatching apiResult
            fetchViaGitHubWeb(currentVersion, repoSlug).also {
                require(it.tagName.isNotBlank()) { "Не удалось подтвердить версию Android" }
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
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
            isNewerThanCurrent = effectiveTag.isNotBlank() && VersionComparator.isRemoteNewer(currentVersion, effectiveTag),
        )
    }

    suspend fun downloadApkToCache(
        apkUrl: String,
        fileName: String,
        expectedSize: Long = 0,
        expectedSha256: String? = null,
        onProgress: (Int?) -> Unit,
    ): Result<File> {
        val ctx = checkNotNull(context) { "Android context required" }
        val updatesDir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val official = runCatching { URL(apkUrl) }.getOrElse { return Result.failure(it) }
        val prefix = "/Pontropy/yt-downloader/releases/download/"
        if (!(official.protocol == "https" && official.host.equals("github.com", true) &&
                official.port == -1 && official.userInfo == null &&
                official.path.startsWith(prefix, true))
        ) {
            return Result.failure(IllegalArgumentException("Invalid official APK URL"))
        }
        val suffix = official.path.substring(prefix.length)
        val validSuffix = suffix.matches(Regex("""[A-Za-z0-9._-]+/[A-Za-z0-9._-]+\.apk""", RegexOption.IGNORE_CASE)) &&
            suffix.split('/').none { it == "." || it == ".." }
        val mirrorUrls = if (validSuffix && expectedSize > 0 && !expectedSha256.isNullOrBlank()) {
            listOf("p-node.xyz", "nl.p-node.xyz").map { host ->
                URL("https://$host/updates/ytd/android/releases/$suffix")
            }
        } else {
            emptyList()
        }
        return downloadApkWithSources(
            updatesDir = updatesDir,
            mirrorUrls = mirrorUrls,
            officialUrl = official,
            fileName = fileName,
            expectedSize = expectedSize,
            expectedSha256 = expectedSha256,
            probeTimeoutMs = 1500,
            connectTimeoutMs = 6000,
            readTimeoutMs = 30000,
            allowLoopbackHttp = false,
            onProgress = onProgress,
        )
    }

    private fun isAllowedLoopbackUrl(url: URL): Boolean =
        url.protocol == "http" && url.host.lowercase() in setOf("127.0.0.1", "localhost", "::1")

    internal suspend fun downloadApkWithSources(
        updatesDir: File,
        mirrorUrls: List<URL>,
        officialUrl: URL,
        fileName: String,
        expectedSize: Long = 0,
        expectedSha256: String? = null,
        probeTimeoutMs: Int = 1500,
        connectTimeoutMs: Int = 6000,
        readTimeoutMs: Int = 30000,
        allowLoopbackHttp: Boolean = false,
        onProgress: (Int?) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val digest = normalizeExpectedSha256(expectedSha256)
            if (!updatesDir.exists()) updatesDir.mkdirs()
            val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                .takeIf { it.endsWith(".apk", true) } ?: "YT-Downloader-update.apk"
            val outFile = File(updatesDir, safeName)

            if (outFile.exists()) {
                if (isTrustedCachedApk(outFile, expectedSize, digest)) {
                    onProgress(100)
                    return@runCatching outFile
                } else {
                    outFile.delete()
                }
            }

            val probedMirrors = if (mirrorUrls.isNotEmpty() && digest != null && expectedSize > 0) {
                coroutineScope {
                    mirrorUrls.map { url ->
                        async(Dispatchers.IO) {
                            val before = System.nanoTime()
                            val allowedMirrorProtocol = (url.protocol == "https" && url.port == -1 && url.userInfo == null) ||
                                (allowLoopbackHttp && isAllowedLoopbackUrl(url))
                            if (!allowedMirrorProtocol) return@async url to Long.MAX_VALUE
                            val probe = (url.openConnection() as HttpURLConnection).apply {
                                requestMethod = "HEAD"
                                instanceFollowRedirects = false
                                connectTimeout = probeTimeoutMs
                                readTimeout = probeTimeoutMs
                                setRequestProperty("Accept-Encoding", "identity")
                            }
                            try {
                                if (probe.responseCode == 200 && probe.contentLengthLong == expectedSize) {
                                    url to (System.nanoTime() - before)
                                } else {
                                    url to Long.MAX_VALUE
                                }
                            } catch (_: Exception) {
                                url to Long.MAX_VALUE
                            } finally {
                                probe.disconnect()
                            }
                        }
                    }.awaitAll()
                }.filter { it.second != Long.MAX_VALUE }
                    .sortedBy { it.second }
                    .map { DownloadCandidate(it.first, isOfficial = false) }
            } else {
                emptyList()
            }

            val candidates = probedMirrors + DownloadCandidate(officialUrl, isOfficial = true)
            val tmpFile = File.createTempFile("update-", ".apk", updatesDir)
            var lastError: Exception? = null
            try {
                for (candidate in candidates) {
                    coroutineContext.ensureActive()
                    tmpFile.delete()
                    try {
                        var url = candidate.url
                        var finalConn: HttpURLConnection? = null
                        for (hop in 0..5) {
                            val hostLower = url.host.lowercase()
                            val allowedHost = if (candidate.isOfficial) {
                                hostLower in listOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com") ||
                                    (allowLoopbackHttp && isAllowedLoopbackUrl(url))
                            } else {
                                hostLower == candidate.url.host.lowercase()
                            }
                            val allowedProto = (url.protocol == "https" && url.port == -1 && url.userInfo == null) ||
                                (allowLoopbackHttp && isAllowedLoopbackUrl(url))
                            require(allowedProto && allowedHost) { "Untrusted APK download host" }
                            val opened = (url.openConnection() as HttpURLConnection).apply {
                                instanceFollowRedirects = false
                                connectTimeout = connectTimeoutMs
                                readTimeout = readTimeoutMs
                                setRequestProperty("User-Agent", "YT-Downloader-Android")
                                setRequestProperty("Accept-Encoding", "identity")
                            }
                            try {
                                if (opened.responseCode in 300..399) {
                                    require(candidate.isOfficial) { "Mirror redirect refused" }
                                    url = URL(url, opened.getHeaderField("Location") ?: error("Missing redirect URL"))
                                } else {
                                    finalConn = opened
                                    break
                                }
                            } finally {
                                if (finalConn !== opened) opened.disconnect()
                            }
                        }
                        val conn = finalConn ?: error("Too many redirects")
                        try {
                            require(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
                            val declared = conn.contentLengthLong
                            require(expectedSize <= 0 || declared <= 0 || declared == expectedSize) { "APK size mismatch" }
                            val total = if (expectedSize > 0) expectedSize else declared
                            var count = 0L
                            var lastPct = -1
                            val sha = MessageDigest.getInstance("SHA-256")
                            onProgress(null)
                            conn.inputStream.use { input ->
                                tmpFile.outputStream().buffered().use { output ->
                                    val buf = ByteArray(128 * 1024)
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        count += n
                                        require(total <= 0 || count <= total) { "APK larger than expected" }
                                        sha.update(buf, 0, n)
                                        output.write(buf, 0, n)
                                        if (total > 0) {
                                            val pct = ((count * 100L) / total).toInt().coerceIn(0, 99)
                                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                                        }
                                    }
                                }
                            }
                            require(count > 0 && (total <= 0 || count == total)) { "Incomplete APK" }
                            val actualDigest = sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                            require(digest == null || actualDigest == digest) { "APK SHA-256 mismatch" }
                            try {
                                verifyApk(tmpFile)
                            } catch (verifyErr: Exception) {
                                if (digest != null && actualDigest == digest) {
                                    throw NonRetryableApkVerificationException(verifyErr.message ?: "APK verification failed", verifyErr)
                                }
                                throw verifyErr
                            }
                            if (outFile.exists() && !outFile.delete()) error("Cannot replace cached update")
                            require(tmpFile.renameTo(outFile)) { "Cannot stage update" }
                            onProgress(100)
                            return@runCatching outFile
                        } finally { conn.disconnect() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: NonRetryableApkVerificationException) {
                        tmpFile.delete()
                        throw e
                    } catch (e: Exception) {
                        tmpFile.delete()
                        lastError = e
                    }
                }
                throw lastError ?: IllegalStateException("No update source")
            } finally {
                tmpFile.delete()
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
    }

    private class NonRetryableApkVerificationException(message: String, cause: Throwable? = null) :
        IllegalStateException(message, cause)

    @Suppress("DEPRECATION")
    private fun verifyPackageAndSigner(apkFile: File) {
        val ctx = checkNotNull(context) { "Android context required" }
        val pm = ctx.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } ?: error("Invalid APK")
        val installed = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(ctx.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(ctx.packageName, flags)
        }
        fun code(info: android.content.pm.PackageInfo): Long =
            if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        require(code(archive) > code(installed)) { "APK не новее установленной версии" }
        require(archive.packageName == installed.packageName) { "APK package mismatch" }
        val archiveSigners = if (Build.VERSION.SDK_INT >= 28) {
            archive.signingInfo?.let { info ->
                info.signingCertificateHistory?.takeIf { it.isNotEmpty() }
                    ?: info.apkContentsSigners?.takeIf { it.isNotEmpty() }
            } ?: archive.signatures
        } else {
            archive.signatures
        }
        val installedSigners = if (Build.VERSION.SDK_INT >= 28) {
            installed.signingInfo?.let { info ->
                info.signingCertificateHistory?.takeIf { it.isNotEmpty() }
                    ?: info.apkContentsSigners?.takeIf { it.isNotEmpty() }
            } ?: installed.signatures
        } else {
            installed.signatures
        }
        require(!archiveSigners.isNullOrEmpty() && !installedSigners.isNullOrEmpty() &&
            archiveSigners.toSet() == installedSigners.toSet()) { "APK signing certificate mismatch" }
    }

    internal fun verifyApkForInstall(
        apkFile: File,
        expectedSize: Long = 0L,
        expectedSha256: String? = null,
    ) {
        try {
            require(apkFile.isFile) { "APK file not found" }
            if (expectedSize > 0L) {
                require(apkFile.length() == expectedSize) { "APK size mismatch" }
            }
            val digest = normalizeExpectedSha256(expectedSha256)
            if (digest != null) {
                require(computeSha256(apkFile) == digest) { "APK SHA-256 mismatch" }
            }
            verifyApk(apkFile)
        } catch (e: Exception) {
            if (apkFile.isFile) apkFile.delete()
            throw e
        }
    }

    fun createInstallIntent(
        apkFile: File,
        expectedSize: Long = 0L,
        expectedSha256: String? = null,
    ): Intent {
        val ctx = checkNotNull(context) { "Android context required" }
        verifyApkForInstall(apkFile, expectedSize, expectedSha256)
        val uri = FileProvider.getUriForFile(
            ctx,
            "${ctx.packageName}.fileprovider",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
