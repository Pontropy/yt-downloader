package com.pontropy.ytplayer.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

@Serializable
data class LanTrackManifestItem(
    val index: Int,
    val id: String,
    val filename: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val format: String = "MP3",
    @SerialName("duration_seconds")
    val durationSeconds: Int = 0,
    @SerialName("size_bytes")
    val sizeBytes: Long = 0L,
    @SerialName("has_lrc")
    val hasLrc: Boolean = false,
    @SerialName("has_cover")
    val hasCover: Boolean = false,
    @SerialName("download_path")
    val downloadPath: String,
    @SerialName("lrc_path")
    val lrcPath: String? = null,
    @SerialName("cover_path")
    val coverPath: String? = null,
)

@Serializable
data class LanPlaylistManifestItem(
    val id: String,
    val name: String,
    @SerialName("track_filenames")
    val trackFilenames: List<String> = emptyList(),
)

@Serializable
data class LanSyncManifest(
    val app: String = "YT Downloader",
    val version: String = "",
    @SerialName("host_name")
    val hostName: String = "",
    val tracks: List<LanTrackManifestItem> = emptyList(),
    val playlists: List<LanPlaylistManifestItem> = emptyList(),
    @SerialName("favorite_filenames")
    val favoriteFilenames: List<String> = emptyList(),
    val profile: PortableProfileBackup = PortableProfileBackup(),
)

data class ParsedLanTarget(
    val baseUrl: String,
    val token: String,
    val hostLabel: String = "",
)

data class LanSyncImportReport(
    val tracksImported: Int,
    val tracksSkippedExisting: Int,
    val lyricsImported: Int,
    val playlistsUpdated: Int,
    val subscriptionsAdded: Int,
)

object LanSyncClient {

    private val json = Json { ignoreUnknownKeys = true }

    fun parseTarget(rawInput: String, fallbackPin: String = ""): ParsedLanTarget? {
        val cleaned = rawInput.trim()
        if (cleaned.isBlank()) return null

        if (cleaned.startsWith("ytdl-sync://", ignoreCase = true)) {
            val fakeHttp = "http://${cleaned.substring("ytdl-sync://".length)}"
            val uri = runCatching { URI(fakeHttp) }.getOrNull() ?: return null
            val host = uri.host ?: return null
            val port = uri.port.takeIf { it > 0 } ?: return null
            val pairs = (uri.rawQuery ?: "")
                .split('&')
                .mapNotNull {
                    val idx = it.indexOf('=')
                    if (idx > 0) it.substring(0, idx) to java.net.URLDecoder.decode(it.substring(idx + 1), "UTF-8") else null
                }.toMap()
            val token = pairs["token"].orEmpty().ifBlank { fallbackPin.trim() }
            if (token.isBlank()) return null
            return ParsedLanTarget(
                baseUrl = "http://$host:$port",
                token = token,
                hostLabel = pairs["name"].orEmpty(),
            )
        }

        val withScheme = if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
            cleaned.trimEnd('/')
        } else {
            "http://${cleaned.trimEnd('/')}"
        }
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        val port = uri.port
        val baseUrl = if (port > 0) "http://$host:$port" else withScheme
        val token = fallbackPin.trim()
        if (token.isBlank()) return null
        return ParsedLanTarget(baseUrl = baseUrl, token = token)
    }

    suspend fun fetchManifest(target: ParsedLanTarget): Result<LanSyncManifest> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${target.baseUrl}/api/manifest?token=${URLEncoder.encode(target.token, "UTF-8")}"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 12_000
                setRequestProperty("X-Sync-Token", target.token)
            }
            try {
                val code = conn.responseCode
                if (code == 401) error("Неверный PIN-код подключения")
                if (code !in 200..299) error("ПК вернул ошибку HTTP $code")
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                json.decodeFromString<LanSyncManifest>(body)
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun importFromLan(
        context: Context,
        target: ParsedLanTarget,
        manifest: LanSyncManifest,
        selectedIndices: Set<Int>,
        importPlaylistsAndFavs: Boolean,
        importProfile: Boolean,
        libraryRepository: MediaLibraryRepository,
        settingsRepository: AppSettingsRepository,
        historyRepository: DownloadHistoryRepository,
        settings: AppSettings,
        onProgress: (current: Int, total: Int, label: String) -> Unit,
    ): Result<LanSyncImportReport> = withContext(Dispatchers.IO) {
        runCatching {
            val stageDir = File(context.cacheDir, "lan_sync_${System.currentTimeMillis()}").apply { mkdirs() }
            try {
                val existingFiles = libraryRepository.entries.value
                    .map { it.fileName.lowercase(Locale.ROOT) }
                    .toMutableSet()

                val tracksToDownload = manifest.tracks.filter { it.index in selectedIndices }
                var importedCount = 0
                var skippedCount = 0
                var lyricsCount = 0

                tracksToDownload.forEachIndexed { i, tr ->
                    onProgress(i + 1, tracksToDownload.size.coerceAtLeast(1), tr.title)
                    if (tr.filename.lowercase(Locale.ROOT) in existingFiles) {
                        skippedCount++
                        return@forEachIndexed
                    }

                    val safeName = tr.filename.replace(Regex("""[\\/:*?"<>|]+"""), "_").ifBlank { "track_${tr.index}.mp3" }
                    val stagedAudio = File(stageDir, safeName)
                    val dlUrl = "${target.baseUrl}${tr.downloadPath}?token=${URLEncoder.encode(target.token, "UTF-8")}"
                    downloadToFile(dlUrl, stagedAudio)

                    var stagedLrc: File? = null
                    if (tr.hasLrc && !tr.lrcPath.isNullOrBlank()) {
                        val lrcUrl = "${target.baseUrl}${tr.lrcPath}?token=${URLEncoder.encode(target.token, "UTF-8")}"
                        val candLrc = File(stageDir, "${stagedAudio.nameWithoutExtension}.lrc")
                        if (runCatching { downloadToFile(lrcUrl, candLrc) }.isSuccess && candLrc.length() > 0L) {
                            stagedLrc = candLrc
                            lyricsCount++
                        }
                    }

                    val preset = when (tr.format.lowercase(Locale.ROOT)) {
                        "flac" -> QualityPreset.AUDIO_FLAC
                        "m4a" -> QualityPreset.AUDIO_M4A
                        "opus", "ogg" -> QualityPreset.AUDIO_OPUS
                        else -> QualityPreset.AUDIO_MP3
                    }

                    libraryRepository.importDownloadedFile(
                        stagedFile = stagedAudio,
                        subtitleFile = null,
                        lyricsFile = stagedLrc,
                        title = tr.title,
                        artist = tr.artist,
                        album = tr.album,
                        sourcePlatform = "lan",
                        sourceUrl = dlUrl,
                        thumbnailUrl = null,
                        durationSeconds = tr.durationSeconds,
                        preset = preset,
                        audioCode = AudioLanguages.ORIGINAL,
                        exportPublic = settings.exportToPublicDownloads,
                        customTreeUri = settings.musicTreeUri,
                        smartFolders = settings.smartMusicFolders,
                    )
                    existingFiles.add(tr.filename.lowercase(Locale.ROOT))
                    importedCount++
                }

                var subsAdded = 0
                var playlistsUpdated = 0
                if (importProfile) {
                    val res = ProfileBackupManager.applyBackup(
                        backup = manifest.profile,
                        settingsRepository = settingsRepository,
                        libraryRepository = libraryRepository,
                        historyRepository = historyRepository,
                    )
                    subsAdded = res.subscriptionsAdded
                    playlistsUpdated += res.playlistsAdded
                } else if (importPlaylistsAndFavs) {
                    val entries = libraryRepository.entries.value
                    val byName = entries.associateBy { it.fileName.lowercase(Locale.ROOT) }
                    for (fav in manifest.favoriteFilenames) {
                        val hit = byName[fav.lowercase(Locale.ROOT)]
                        if (hit != null && !hit.isFavorite) {
                            libraryRepository.toggleFavorite(hit.id)
                        }
                    }
                    val currentPls = libraryRepository.playlists.value
                    for (pl in manifest.playlists) {
                        var targetPl = currentPls.firstOrNull { it.name.equals(pl.name, ignoreCase = true) }
                        if (targetPl == null) {
                            targetPl = libraryRepository.createPlaylist(pl.name)
                            if (targetPl != null) playlistsUpdated++
                        }
                        if (targetPl != null) {
                            for (fnm in pl.trackFilenames) {
                                val hit = byName[fnm.lowercase(Locale.ROOT)]
                                if (hit != null) libraryRepository.addEntryToPlaylist(targetPl.id, hit.id)
                            }
                        }
                    }
                }

                LanSyncImportReport(
                    tracksImported = importedCount,
                    tracksSkippedExisting = skippedCount,
                    lyricsImported = lyricsCount,
                    playlistsUpdated = playlistsUpdated,
                    subscriptionsAdded = subsAdded,
                )
            } finally {
                stageDir.deleteRecursively()
            }
        }
    }

    private fun downloadToFile(urlStr: String, dest: File) {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 30_000
        }
        try {
            if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
            conn.inputStream.use { input ->
                dest.outputStream().use { out ->
                    input.copyTo(out)
                }
            }
        } finally {
            conn.disconnect()
        }
    }
}
