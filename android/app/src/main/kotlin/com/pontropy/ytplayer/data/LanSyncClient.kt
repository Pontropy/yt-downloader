package com.pontropy.ytplayer.data

import android.content.Context
import android.net.Uri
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
    val genre: String = "",
    val year: String = "",
    @SerialName("track_number")
    val trackNumber: String = "",
    @SerialName("is_video")
    val isVideo: Boolean = false,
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
    val coversImported: Int = 0,
)

object LanSyncClient {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private fun buildTokenUrl(baseUrl: String, relPath: String, token: String): String {
        val cleanPath = if (relPath.startsWith('/')) relPath else "/$relPath"
        val sep = if ('?' in cleanPath) '&' else '?'
        return "$baseUrl$cleanPath${sep}token=${URLEncoder.encode(token, "UTF-8")}"
    }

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
                    if (idx > 0) {
                        val rawVal = it.substring(idx + 1)
                        val decoded = runCatching { java.net.URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault("")
                        it.substring(0, idx) to decoded
                    } else null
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
                runCatching {
                    val parsedUri = URI(target.baseUrl)
                    val hostIp = parsedUri.host
                    val port = parsedUri.port
                    if (!hostIp.isNullOrBlank() && port > 0) {
                        settingsRepository.upsertSavedLanPeer(hostIp, port, manifest.hostName)
                    }
                }

                val allEntries = libraryRepository.entries.value
                val entriesByLowerName = allEntries
                    .associateBy { it.fileName.lowercase(Locale.ROOT) }
                    .toMutableMap()
                val manifestFilenameToEntry = HashMap<String, MediaEntry>()
                val manifestPathToLocalPath = HashMap<String, String>()

                fun sanitizeLeaf(rawName: String, fallbackIdx: Int): String {
                    val leaf = File(rawName.replace('\\', '/')).name
                        .replace(Regex("""[\\/:*?"<>|]+"""), "_")
                        .trim('.', ' ')
                    return if (leaf.isBlank() || leaf == "." || leaf == "..") "track_$fallbackIdx.mp3" else leaf
                }

                fun findMatchingExisting(tr: LanTrackManifestItem): MediaEntry? {
                    val lowerName = tr.filename.lowercase(Locale.ROOT)
                    val safeLower = sanitizeLeaf(tr.filename, tr.index).lowercase(Locale.ROOT)
                    val remoteArtist = tr.artist.trim().lowercase(Locale.ROOT)
                    val remoteTitle = tr.title.trim().lowercase(Locale.ROOT)
                    val nameCand = entriesByLowerName[lowerName] ?: entriesByLowerName[safeLower]
                    if (nameCand != null) {
                        val localArtist = nameCand.artist.trim().lowercase(Locale.ROOT)
                        val artistConflict = remoteArtist.isNotEmpty() && localArtist.isNotEmpty() && remoteArtist != localArtist
                        val durConflict = tr.durationSeconds > 0 && nameCand.durationSeconds > 0 &&
                            kotlin.math.abs(tr.durationSeconds - nameCand.durationSeconds) > 6
                        if (!artistConflict && !durConflict) return nameCand
                    }
                    if (remoteTitle.isNotEmpty()) {
                        return allEntries.firstOrNull { cand ->
                            val sameTitle = cand.title.trim().lowercase(Locale.ROOT) == remoteTitle
                            val sameArtist = remoteArtist.isEmpty() || cand.artist.trim().lowercase(Locale.ROOT) == remoteArtist
                            val sameDur = tr.durationSeconds <= 0 || cand.durationSeconds <= 0 ||
                                kotlin.math.abs(tr.durationSeconds - cand.durationSeconds) <= 2
                            sameTitle && sameArtist && sameDur
                        }
                    }
                    return null
                }

                val tracksToDownload = manifest.tracks.filter { it.index in selectedIndices }
                var importedCount = 0
                var skippedCount = 0
                var lyricsCount = 0
                var coversCount = 0

                tracksToDownload.forEachIndexed { i, tr ->
                    onProgress(i + 1, tracksToDownload.size.coerceAtLeast(1), tr.title)
                    val lowerName = tr.filename.lowercase(Locale.ROOT)
                    val existing = findMatchingExisting(tr)
                    if (existing != null) {
                        // Backfill missing .lrc and cover on existing tracks!
                        val existingAudio = File(existing.filePath)
                        if (tr.hasLrc && !tr.lrcPath.isNullOrBlank() &&
                            (existing.lyricsPath.isNullOrBlank() || !File(existing.lyricsPath).isFile)
                        ) {
                            val lrcUrl = buildTokenUrl(target.baseUrl, tr.lrcPath, target.token)
                            val destLrc = LyricsClient.lrcSidecarForAudio(existingAudio)
                            val tmpLrc = File(stageDir, "backfill_${tr.index}.lrc.tmp")
                            if (runCatching { downloadToFile(lrcUrl, tmpLrc) }.isSuccess && tmpLrc.length() > 0L) {
                                runCatching {
                                    destLrc.parentFile?.mkdirs()
                                    tmpLrc.copyTo(destLrc, overwrite = true)
                                }.onSuccess {
                                    libraryRepository.attachLyricsFile(existing.id, destLrc.absolutePath)
                                    lyricsCount++
                                }
                            }
                            tmpLrc.delete()
                        }
                        manifestFilenameToEntry[lowerName] = existing
                        manifestPathToLocalPath[lowerName] = existing.filePath
                        val hasExistingThumb = !existing.thumbnailUrl.isNullOrBlank() &&
                            (!existing.thumbnailUrl.startsWith("file://") ||
                                runCatching { Uri.parse(existing.thumbnailUrl).path?.let(::File)?.isFile == true }.getOrDefault(false))
                        if (!hasExistingThumb && tr.hasCover && !tr.coverPath.isNullOrBlank()) {
                            val coverUrl = buildTokenUrl(target.baseUrl, tr.coverPath, target.token)
                            val candCover = File(stageDir, "cover_${tr.index}.jpg")
                            if (runCatching { downloadToFile(coverUrl, candCover) }.isSuccess && candCover.length() > 256L) {
                                if (libraryRepository.attachCoverToEntry(existing.id, candCover, retagAudio = existing.isAudioOnly)) {
                                    coversCount++
                                }
                            }
                        }
                        skippedCount++
                        return@forEachIndexed
                    }

                    val safeName = sanitizeLeaf(tr.filename, tr.index)
                    val stagedAudio = File(stageDir, safeName).also { f ->
                        check(f.canonicalPath.startsWith(stageDir.canonicalPath)) { "Unsafe filename" }
                    }
                    val dlUrl = buildTokenUrl(target.baseUrl, tr.downloadPath, target.token)
                    downloadToFile(dlUrl, stagedAudio)

                    var stagedLrc: File? = null
                    if (tr.hasLrc && !tr.lrcPath.isNullOrBlank()) {
                        val lrcUrl = buildTokenUrl(target.baseUrl, tr.lrcPath, target.token)
                        val candLrc = File(stageDir, "${stagedAudio.nameWithoutExtension}.lrc")
                        if (runCatching { downloadToFile(lrcUrl, candLrc) }.isSuccess && candLrc.length() > 0L) {
                            stagedLrc = candLrc
                            lyricsCount++
                        }
                    }

                    var persistedCoverUri: String? = null
                    var stagedCover: File? = null
                    if (tr.hasCover && !tr.coverPath.isNullOrBlank()) {
                        val coverUrl = buildTokenUrl(target.baseUrl, tr.coverPath, target.token)
                        val candCover = File(stageDir, "cover_${tr.index}.jpg")
                        if (runCatching { downloadToFile(coverUrl, candCover) }.isSuccess && candCover.length() > 256L) {
                            val persisted = libraryRepository.persistCoverFile(candCover, "lan_${tr.id.ifBlank { tr.filename }}")
                            if (persisted != null) {
                                persistedCoverUri = Uri.fromFile(persisted).toString()
                                stagedCover = persisted
                                coversCount++
                            }
                        }
                    }

                    val fmtLow = tr.format.lowercase(Locale.ROOT)
                    val isVideoTrack = tr.isVideo || fmtLow in setOf("mp4", "mkv", "webm", "mov")
                    val preset = when {
                        isVideoTrack -> QualityPreset.VIDEO_1080P
                        fmtLow == "flac" -> QualityPreset.AUDIO_FLAC
                        fmtLow == "m4a" || fmtLow == "aac" -> QualityPreset.AUDIO_M4A
                        fmtLow == "opus" || fmtLow == "ogg" -> QualityPreset.AUDIO_OPUS
                        else -> QualityPreset.AUDIO_MP3
                    }

                    if (!isVideoTrack && stagedCover != null) {
                        AudioTagger.retagAudioFile(
                            context = context,
                            audioFile = stagedAudio,
                            title = tr.title,
                            artist = tr.artist,
                            album = tr.album,
                            coverUrl = persistedCoverUri,
                            genre = tr.genre,
                            year = tr.year,
                            trackNumber = tr.trackNumber,
                            coverLocalPath = stagedCover.absolutePath,
                        )
                    }

                    val stableSourceUrl = "lan://${manifest.hostName.ifBlank { "pc" }}/${URLEncoder.encode(tr.filename, "UTF-8")}"
                    val savedEntry = libraryRepository.importDownloadedFile(
                        stagedFile = stagedAudio,
                        subtitleFile = null,
                        lyricsFile = stagedLrc,
                        title = tr.title,
                        artist = tr.artist,
                        album = tr.album,
                        sourcePlatform = "lan",
                        sourceUrl = stableSourceUrl,
                        thumbnailUrl = persistedCoverUri,
                        durationSeconds = tr.durationSeconds,
                        preset = preset,
                        audioCode = AudioLanguages.ORIGINAL,
                        exportPublic = settings.exportToPublicDownloads,
                        customTreeUri = if (isVideoTrack) settings.videoTreeUri else settings.musicTreeUri,
                        smartFolders = !isVideoTrack && settings.smartMusicFolders,
                        genre = tr.genre,
                        year = tr.year,
                        trackNumber = tr.trackNumber,
                    )
                    entriesByLowerName[savedEntry.fileName.lowercase(Locale.ROOT)] = savedEntry
                    entriesByLowerName[lowerName] = savedEntry
                    manifestFilenameToEntry[lowerName] = savedEntry
                    manifestPathToLocalPath[lowerName] = savedEntry.filePath
                    importedCount++
                }

                var subsAdded = 0
                var playlistsUpdated = 0
                if (importProfile) {
                    val remappedHistory = manifest.profile.downloadHistory.map { h ->
                        val leafKey = File(h.filePath.replace('\\', '/')).name.lowercase(Locale.ROOT)
                        val mappedLocal = manifestPathToLocalPath[leafKey]
                        if (mappedLocal != null) h.copy(filePath = mappedLocal) else h
                    }
                    val profileWithRemapped = manifest.profile.copy(downloadHistory = remappedHistory)
                    val backupArg = if (importPlaylistsAndFavs) {
                        profileWithRemapped
                    } else {
                        profileWithRemapped.copy(playlists = emptyList(), favoriteFilenames = emptyList(), favoritePaths = emptyList())
                    }
                    val res = ProfileBackupManager.applyBackup(
                        backup = backupArg,
                        settingsRepository = settingsRepository,
                        libraryRepository = libraryRepository,
                        historyRepository = historyRepository,
                    )
                    subsAdded = res.subscriptionsAdded
                    playlistsUpdated += res.playlistsAdded
                }
                if (importPlaylistsAndFavs) {
                    val entries = libraryRepository.entries.value
                    val byId = entries.associateBy { it.id }
                    val byName = entries.associateBy { it.fileName.lowercase(Locale.ROOT) }
                    val newlyFavoritedIds = HashSet<String>()
                    for (fav in manifest.favoriteFilenames) {
                        val key = fav.lowercase(Locale.ROOT)
                        val liveHit = manifestFilenameToEntry[key]?.let { byId[it.id] } ?: byName[key]
                        if (liveHit != null && !liveHit.isFavorite && newlyFavoritedIds.add(liveHit.id)) {
                            libraryRepository.toggleFavorite(liveHit.id)
                        }
                    }
                    val currentPls = libraryRepository.playlists.value.toMutableList()
                    for (pl in manifest.playlists) {
                        val plName = pl.name.trim()
                        if (plName.isEmpty()) continue
                        val matchedIds = pl.trackFilenames.mapNotNull { fnm ->
                            val key = fnm.lowercase(Locale.ROOT)
                            (manifestFilenameToEntry[key] ?: byName[key])?.id
                        }.distinct()
                        var targetPl = currentPls.firstOrNull { it.name.equals(plName, ignoreCase = true) }
                        if (targetPl == null && matchedIds.isNotEmpty()) {
                            targetPl = libraryRepository.createPlaylist(plName)
                            if (targetPl != null) {
                                currentPls.add(targetPl)
                                playlistsUpdated++
                            }
                        }
                        if (targetPl != null) {
                            for (eid in matchedIds) {
                                libraryRepository.addEntryToPlaylist(targetPl.id, eid)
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
                    coversImported = coversCount,
                )
            } finally {
                stageDir.deleteRecursively()
            }
        }.onFailure { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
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
