package com.pontropy.ytplayer.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

enum class PublicExportState {
    INTERNAL_ONLY,
    EXPORTED,
    FAILED,
}

data class PublicExportResult(
    val state: PublicExportState,
    val errorMessage: String? = null,
    val destinationLabel: String? = null,
)

data class ImportedMediaResult(
    val entry: MediaEntry,
    val exportResult: PublicExportResult,
)

interface PublicFileExporter {
    fun exportToSafFolder(file: File, ext: String, treeUriString: String): PublicExportResult
    fun exportToMediaStore(file: File, ext: String, isAudio: Boolean): PublicExportResult
}

internal fun copyVerifiedBytes(source: File, out: OutputStream, expectedBytes: Long): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    source.inputStream().use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) {
                out.write(buffer, 0, read)
                total += read
            }
        }
    }
    out.flush()
    if (expectedBytes > 0L && total != expectedBytes) {
        throw IOException("Неполная запись при экспорте: $total из $expectedBytes байт")
    }
    return total
}

internal fun friendlyExportErrorMessage(err: Throwable, hasPersistedWrite: Boolean? = null): String {
    if (hasPersistedWrite == false || err is SecurityException) {
        return "Доступ к выбранной папке отозван — выберите папку заново или повторите экспорт"
    }
    val low = err.message.orEmpty().lowercase(java.util.Locale.ROOT)
    return when {
        "permission" in low || "security" in low ->
            "Доступ к выбранной папке отозван — выберите папку заново"
        "enospc" in low || "no space" in low ->
            "Недостаточно свободного места для экспорта"
        "неполная запись" in low || "incomplete" in low ->
            err.message.orEmpty()
        else -> err.message?.takeIf { it.isNotBlank() } ?: "Не удалось записать файл при экспорте"
    }
}

private class AndroidPublicFileExporter(private val context: Context?) : PublicFileExporter {

    private fun deleteSafOrphan(uri: Uri) {
        val ctx = context ?: return
        runCatching {
            if (!DocumentsContract.deleteDocument(ctx.contentResolver, uri)) {
                ctx.contentResolver.delete(uri, null, null)
            }
        }.onFailure {
            runCatching { ctx.contentResolver.delete(uri, null, null) }
        }
    }

    override fun exportToSafFolder(file: File, ext: String, treeUriString: String): PublicExportResult {
        val ctx = context ?: return PublicExportResult(
            state = PublicExportState.FAILED,
            errorMessage = "Контекст недоступен для экспорта SAF",
        )
        var newDocUri: Uri? = null
        var hasTreeWrite: Boolean? = null
        return try {
            val expectedBytes = file.length()
            val treeUri = Uri.parse(treeUriString)
            if (treeUri.scheme.equals("content", ignoreCase = true)) {
                hasTreeWrite = ctx.contentResolver.persistedUriPermissions.any { perm ->
                    perm.uri == treeUri && perm.isWritePermission
                }
                if (hasTreeWrite == false) {
                    return PublicExportResult(
                        state = PublicExportState.FAILED,
                        errorMessage = "Доступ к выбранной папке отозван — выберите папку заново",
                    )
                }
            }
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val createdUri = DocumentsContract.createDocument(
                ctx.contentResolver,
                parentDocUri,
                MediaLibraryRepository.mimeTypeForExtension(ext),
                file.name,
            ) ?: return PublicExportResult(
                state = PublicExportState.FAILED,
                errorMessage = "Не удалось создать файл в выбранной папке",
            )
            newDocUri = createdUri
            val stream = runCatching { ctx.contentResolver.openOutputStream(createdUri, "wt") }.getOrNull()
                ?: ctx.contentResolver.openOutputStream(createdUri)
                ?: throw IOException("Не удалось открыть поток записи для выбранной папки")
            stream.use { out ->
                copyVerifiedBytes(file, out, expectedBytes)
            }
            PublicExportResult(
                state = PublicExportState.EXPORTED,
                destinationLabel = "Выбранная папка",
            )
        } catch (t: Throwable) {
            newDocUri?.let { orphan -> deleteSafOrphan(orphan) }
            PublicExportResult(
                state = PublicExportState.FAILED,
                errorMessage = friendlyExportErrorMessage(t, hasTreeWrite),
            )
        }
    }

    override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean): PublicExportResult {
        val ctx = context ?: return PublicExportResult(
            state = PublicExportState.FAILED,
            errorMessage = "Контекст недоступен для экспорта MediaStore",
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return PublicExportResult(
                state = PublicExportState.INTERNAL_ONLY,
                destinationLabel = "Внутренняя медиатека",
            )
        }
        val expectedBytes = file.length()
        val mimeType = MediaLibraryRepository.mimeTypeForExtension(ext)
        val collection = if (isAudio) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val relativeDir = if (isAudio) {
            "${Environment.DIRECTORY_MUSIC}/YT Downloader"
        } else {
            "${Environment.DIRECTORY_MOVIES}/YT Downloader"
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        var itemUri: Uri? = null
        return try {
            val resolver = ctx.contentResolver
            itemUri = resolver.insert(collection, values)
                ?: return PublicExportResult(
                    state = PublicExportState.FAILED,
                    errorMessage = "Не удалось создать файл в публичной папке",
                )
            val targetUri = itemUri
            resolver.openOutputStream(targetUri)?.use { out ->
                copyVerifiedBytes(file, out, expectedBytes)
            } ?: throw IOException("Поток записи MediaStore недоступен")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(targetUri, values, null, null)
            PublicExportResult(
                state = PublicExportState.EXPORTED,
                destinationLabel = relativeDir,
            )
        } catch (t: Throwable) {
            itemUri?.let { orphan ->
                runCatching { ctx.contentResolver.delete(orphan, null, null) }
            }
            PublicExportResult(
                state = PublicExportState.FAILED,
                errorMessage = friendlyExportErrorMessage(t),
            )
        }
    }
}

@Serializable
data class MediaEntry(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val sourcePlatform: String = "youtube",
    val sourceUrl: String,
    val filePath: String,
    val fileName: String,
    val thumbnailUrl: String? = null,
    val durationSeconds: Int = 0,
    val qualityLabel: String,
    val audioLabel: String,
    val isAudioOnly: Boolean,
    val fileSizeBytes: Long,
    val createdAtMillis: Long,
    val subtitlePath: String? = null,
    val lyricsPath: String? = null,
    val isFavorite: Boolean = false,
    val lastPositionMs: Long = 0L,
    val presetId: String = "",
    val streamUrl: String? = null,
    val audioStreamUrl: String? = null,
    val streamUserAgent: String? = null,
    val streamHeaders: Map<String, String> = emptyMap(),
    val isRemoteStream: Boolean = false,
    val genre: String = "",
    val year: String = "",
    val trackNumber: String = "",
) {
    val extension: String
        get() = if (isRemoteStream) {
            if (isAudioOnly) "STREAM" else "ONLINE"
        } else {
            File(fileName).extension.uppercase()
        }
}

@Serializable
data class UserPlaylist(
    val id: String,
    val name: String,
    val entryIds: List<String> = emptyList(),
    val createdAtMillis: Long,
)

class MediaLibraryRepository(
    private val context: Context?,
    storageDirOverride: File? = null,
    publicExporterOverride: PublicFileExporter? = null,
) {
    constructor(context: Context) : this(context, null, null)
    constructor(storageDir: File, publicExporter: PublicFileExporter) : this(null, storageDir, publicExporter)

    private val rootDir: File = storageDirOverride ?: requireNotNull(context).filesDir
    private val publicExporter: PublicFileExporter =
        publicExporterOverride ?: AndroidPublicFileExporter(context)

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private val mutex = Mutex()
    private val fileOpMutex = Mutex()

    val mediaDir: File = File(rootDir, "media").apply { mkdirs() }
    val coversDir: File = File(rootDir, "covers").apply { mkdirs() }
    private val subsDir: File = File(mediaDir, "subs").apply { mkdirs() }
    private val indexFile: File = File(rootDir, "library.json")
    private val playlistsFile: File = File(rootDir, "playlists.json")

    private val _entries = MutableStateFlow<List<MediaEntry>>(emptyList())
    val entries: StateFlow<List<MediaEntry>> = _entries.asStateFlow()

    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    init {
        _entries.value = loadFromDisk()
        _playlists.value = loadPlaylistsFromDisk()
    }

    private fun loadFromDisk(): List<MediaEntry> {
        if (!indexFile.exists()) return emptyList()
        return try {
            val decoded = json.decodeFromString<List<MediaEntry>>(indexFile.readText())
            decoded.filter { File(it.filePath).exists() }
                .sortedByDescending { it.createdAtMillis }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadPlaylistsFromDisk(): List<UserPlaylist> {
        if (!playlistsFile.exists()) return emptyList()
        return try {
            json.decodeFromString<List<UserPlaylist>>(playlistsFile.readText())
                .sortedByDescending { it.createdAtMillis }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveToDisk(list: List<MediaEntry>) {
        val tmp = File(indexFile.parentFile, ".library.json.tmp")
        tmp.writeText(json.encodeToString(list))
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun savePlaylistsToDisk(list: List<UserPlaylist>) {
        val tmp = File(playlistsFile.parentFile, ".playlists.json.tmp")
        tmp.writeText(json.encodeToString(list))
        if (!tmp.renameTo(playlistsFile)) {
            playlistsFile.writeText(tmp.readText())
            tmp.delete()
        }
    }

    fun persistCoverFile(sourceFile: File, key: String): File? {
        if (!sourceFile.isFile || sourceFile.length() < 256L) return null
        coversDir.mkdirs()
        val digestHex = runCatching {
            java.security.MessageDigest.getInstance("SHA-256")
                .digest(key.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .take(10)
        }.getOrDefault("0000000000")
        val safeBase = key.replace(Regex("""[^A-Za-z0-9_-]"""), "_").take(44).ifBlank { "cover" }
        val safeKey = "${safeBase}_${digestHex}"
        val ext = sourceFile.extension.lowercase().takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
        coversDir.listFiles()?.filter { it.isFile && (it.name.startsWith("${safeKey}_") || it.nameWithoutExtension == safeKey) }
            ?.forEach { if (it.absolutePath != sourceFile.absolutePath) it.delete() }
        val dest = File(coversDir, "${safeKey}_${System.currentTimeMillis()}.$ext")
        return runCatching {
            sourceFile.copyTo(dest, overwrite = true)
            dest
        }.getOrNull()
    }

    fun persistCoverUri(uri: Uri, key: String): File? {
        val ctx = context ?: return null
        coversDir.mkdirs()
        val safeKey = key.replace(Regex("""[^A-Za-z0-9_-]"""), "_").take(64).ifBlank { "cover_${System.currentTimeMillis()}" }
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty().lowercase(java.util.Locale.ROOT)
        val ext = when {
            "png" in mime -> "png"
            "webp" in mime -> "webp"
            else -> "jpg"
        }
        val dest = File(coversDir, "${safeKey}_${System.currentTimeMillis()}.$ext")
        return runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            }
            if (dest.isFile && dest.length() > 256L) dest else {
                dest.delete()
                null
            }
        }.getOrNull()
    }

    companion object {
        fun sanitizeFolderSegment(raw: String, fallback: String): String {
            val cleaned = raw.trim()
                .replace(Regex("""[<>:"/\\|?*\u0000-\u001F]"""), "_")
                .replace(Regex("""\s+"""), " ")
                .trim('.', ' ')
                .take(80)
                .trim('.', ' ')
            return cleaned.ifBlank { fallback }
        }

        fun smartMusicTargetDir(musicRoot: File, artist: String, album: String): File {
            val artistDir = sanitizeFolderSegment(artist, "Неизвестный исполнитель")
            val albumDir = sanitizeFolderSegment(album, "Синглы")
            return File(File(musicRoot, artistDir), albumDir)
        }

        fun mimeTypeForExtension(ext: String): String = when (ext.lowercase(java.util.Locale.ROOT)) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            else -> "application/octet-stream"
        }
    }

    suspend fun importDownloadedFile(
        stagedFile: File,
        subtitleFile: File? = null,
        lyricsFile: File? = null,
        title: String,
        artist: String,
        album: String = "",
        sourcePlatform: String = "youtube",
        sourceUrl: String,
        thumbnailUrl: String?,
        durationSeconds: Int,
        preset: QualityPreset,
        audioCode: String,
        exportPublic: Boolean,
        customTreeUri: String? = null,
        formatSuffix: String? = null,
        smartFolders: Boolean = false,
        genre: String = "",
        year: String = "",
        trackNumber: String = "",
    ): MediaEntry = importDownloadedFileWithExportStatus(
        stagedFile = stagedFile,
        subtitleFile = subtitleFile,
        lyricsFile = lyricsFile,
        title = title,
        artist = artist,
        album = album,
        sourcePlatform = sourcePlatform,
        sourceUrl = sourceUrl,
        thumbnailUrl = thumbnailUrl,
        durationSeconds = durationSeconds,
        preset = preset,
        audioCode = audioCode,
        exportPublic = exportPublic,
        customTreeUri = customTreeUri,
        formatSuffix = formatSuffix,
        smartFolders = smartFolders,
        genre = genre,
        year = year,
        trackNumber = trackNumber,
    ).entry

    suspend fun importDownloadedFileWithExportStatus(
        stagedFile: File,
        subtitleFile: File? = null,
        lyricsFile: File? = null,
        title: String,
        artist: String,
        album: String = "",
        sourcePlatform: String = "youtube",
        sourceUrl: String,
        thumbnailUrl: String?,
        durationSeconds: Int,
        preset: QualityPreset,
        audioCode: String,
        exportPublic: Boolean,
        customTreeUri: String? = null,
        formatSuffix: String? = null,
        smartFolders: Boolean = false,
        genre: String = "",
        year: String = "",
        trackNumber: String = "",
    ): ImportedMediaResult = withContext(Dispatchers.IO) {
        val (entry, targetFile, ext, isAudioTarget) = mutex.withLock {
            mediaDir.mkdirs()
            subsDir.mkdirs()
            val id = UUID.randomUUID().toString()
            val cleanTitleBase = stagedFile.nameWithoutExtension
                .replace(Regex("""[\\/:*?"<>|]+"""), "_")
                .take(75)
                .ifBlank { "media_${System.currentTimeMillis()}" }
            val safeBase = if (!formatSuffix.isNullOrBlank()) {
                "${cleanTitleBase} [$formatSuffix]"
            } else {
                cleanTitleBase
            }
            val resolvedExt = stagedFile.extension.lowercase().ifBlank {
                when (preset) {
                    QualityPreset.AUDIO_MP3 -> "mp3"
                    QualityPreset.AUDIO_FLAC -> "flac"
                    QualityPreset.AUDIO_M4A -> "m4a"
                    QualityPreset.AUDIO_OPUS -> "opus"
                    else -> "mp4"
                }
            }

            val isAudioEntry = preset.isAudioOnly || resolvedExt in setOf("mp3", "flac", "m4a", "opus", "aac", "ogg", "wav")
            val destParentDir = if (smartFolders && isAudioEntry) {
                smartMusicTargetDir(mediaDir, artist, album).apply { mkdirs() }
            } else {
                mediaDir
            }

            var destFile = File(destParentDir, "$safeBase.$resolvedExt")
            var counter = 1
            while (destFile.exists()) {
                destFile = File(destParentDir, "${safeBase}_$counter.$resolvedExt")
                counter++
            }

            stagedFile.copyTo(destFile, overwrite = true)
            stagedFile.delete()

            var importedSubPath: String? = null
            if (subtitleFile != null && subtitleFile.exists()) {
                val subExt = subtitleFile.extension.lowercase().takeIf { it in setOf("srt", "vtt") } ?: "srt"
                val langTag = subtitleFile.nameWithoutExtension
                    .substringAfterLast('.', "")
                    .trim()
                    .lowercase(java.util.Locale.ROOT)
                    .takeIf { it.length in 2..8 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }
                val subFileName = if (langTag != null) "$id.$langTag.$subExt" else "$id.$subExt"
                val targetSub = File(subsDir, subFileName)
                runCatching {
                    subtitleFile.copyTo(targetSub, overwrite = true)
                    subtitleFile.delete()
                    importedSubPath = targetSub.absolutePath
                }
            }

            var importedLyricsPath: String? = null
            if (lyricsFile != null && lyricsFile.exists()) {
                val targetLrc = LyricsClient.lrcSidecarForAudio(destFile)
                runCatching {
                    lyricsFile.copyTo(targetLrc, overwrite = true)
                    lyricsFile.delete()
                    importedLyricsPath = targetLrc.absolutePath
                }
            } else {
                val existingSidecar = LyricsClient.lrcSidecarForAudio(destFile)
                if (existingSidecar.isFile) importedLyricsPath = existingSidecar.absolutePath
            }

            val created = MediaEntry(
                id = id,
                title = title.ifBlank { cleanTitleBase },
                artist = artist,
                album = album,
                sourcePlatform = sourcePlatform,
                sourceUrl = sourceUrl,
                filePath = destFile.absolutePath,
                fileName = destFile.name,
                thumbnailUrl = thumbnailUrl,
                durationSeconds = durationSeconds,
                qualityLabel = preset.shortLabel,
                audioLabel = AudioLanguages.shortLabel(audioCode),
                isAudioOnly = isAudioEntry,
                fileSizeBytes = destFile.length(),
                createdAtMillis = System.currentTimeMillis(),
                subtitlePath = importedSubPath,
                lyricsPath = importedLyricsPath,
                presetId = preset.id,
                genre = genre,
                year = year,
                trackNumber = trackNumber,
            )

            val updated = listOf(created) + _entries.value.filter { it.filePath != created.filePath }
            _entries.value = updated
            saveToDisk(updated)
            QuadExport(created, destFile, resolvedExt, isAudioEntry)
        }

        // Export outside the repository mutex. Never mask custom SAF folder failure with MediaStore.
        val exportResult = exportEntryFile(
            file = targetFile,
            ext = ext,
            isAudio = isAudioTarget,
            exportPublic = exportPublic,
            customTreeUri = customTreeUri,
        )
        ImportedMediaResult(entry = entry, exportResult = exportResult)
    }

    suspend fun retryExportEntry(
        entry: MediaEntry,
        exportPublic: Boolean,
        customTreeUri: String? = null,
    ): PublicExportResult {
        val file = File(entry.filePath)
        val ext = file.extension.lowercase(java.util.Locale.ROOT).ifBlank {
            if (entry.isAudioOnly) "mp3" else "mp4"
        }
        return exportEntryFile(
            file = file,
            ext = ext,
            isAudio = entry.isAudioOnly,
            exportPublic = exportPublic,
            customTreeUri = customTreeUri,
            requireExplicitTarget = true,
        )
    }

    private suspend fun exportEntryFile(
        file: File,
        ext: String,
        isAudio: Boolean,
        exportPublic: Boolean,
        customTreeUri: String?,
        requireExplicitTarget: Boolean = false,
    ): PublicExportResult = withContext(Dispatchers.IO) {
        if (!file.isFile || file.length() <= 0L) {
            return@withContext PublicExportResult(
                state = PublicExportState.FAILED,
                errorMessage = "Внутренний файл медиатеки не найден",
            )
        }
        if (!customTreeUri.isNullOrBlank()) {
            return@withContext publicExporter.exportToSafFolder(file, ext, customTreeUri)
        }
        if (exportPublic) {
            val res = publicExporter.exportToMediaStore(file, ext, isAudio)
            if (requireExplicitTarget && res.state == PublicExportState.INTERNAL_ONLY) {
                return@withContext PublicExportResult(
                    state = PublicExportState.FAILED,
                    errorMessage = "На Android 8–9 выберите папку для сохранения в Настройках",
                )
            }
            return@withContext res
        }
        if (requireExplicitTarget) {
            return@withContext PublicExportResult(
                state = PublicExportState.FAILED,
                errorMessage = "Выберите папку или включите экспорт в Галерею / Музыку в Настройках",
            )
        }
        PublicExportResult(
            state = PublicExportState.INTERNAL_ONLY,
            destinationLabel = "Внутренняя медиатека",
        )
    }

    private data class QuadExport(
        val entry: MediaEntry,
        val file: File,
        val ext: String,
        val isAudio: Boolean,
    )

    suspend fun updateEntryMetadata(
        entryId: String,
        title: String,
        artist: String,
        album: String,
        genre: String = "",
        year: String = "",
        trackNumber: String = "",
        coverUrl: String? = null,
        coverLocalPath: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val exists = mutex.withLock { _entries.value.any { it.id == entryId } }
        if (!exists) return@withContext false

        val persistedCoverFile = coverLocalPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }?.let { src ->
            persistCoverFile(src, "edit_$entryId")
        }
        val nextThumb = when {
            persistedCoverFile != null -> Uri.fromFile(persistedCoverFile).toString()
            !coverUrl.isNullOrBlank() -> coverUrl.trim()
            else -> null
        }

        fileOpMutex.withLock {
            val updatedEntry = mutex.withLock {
                val target = _entries.value.firstOrNull { it.id == entryId } ?: return@withContext false
                val next = target.copy(
                    title = title.trim().ifBlank { target.title },
                    artist = artist.trim(),
                    album = album.trim(),
                    genre = genre.trim(),
                    year = year.trim(),
                    trackNumber = trackNumber.trim(),
                    thumbnailUrl = nextThumb ?: target.thumbnailUrl,
                )
                val updated = _entries.value.map { if (it.id == entryId) next else it }
                _entries.value = updated
                saveToDisk(updated)
                next
            }
            if (updatedEntry.isAudioOnly) {
                val retagged = context?.let { ctx ->
                    AudioTagger.retagAudioFile(
                        context = ctx,
                        audioFile = File(updatedEntry.filePath),
                        title = updatedEntry.title,
                        artist = updatedEntry.artist,
                        album = updatedEntry.album,
                        coverUrl = nextThumb ?: updatedEntry.thumbnailUrl,
                        genre = updatedEntry.genre,
                        year = updatedEntry.year,
                        trackNumber = updatedEntry.trackNumber,
                        coverLocalPath = persistedCoverFile?.absolutePath,
                        clearEmptyOptional = true,
                    )
                } ?: false
                if (retagged) {
                    val newSize = File(updatedEntry.filePath).length()
                    if (newSize > 0L) {
                        mutex.withLock {
                            val updated = _entries.value.map {
                                if (it.id == entryId) it.copy(fileSizeBytes = newSize) else it
                            }
                            _entries.value = updated
                            saveToDisk(updated)
                        }
                    }
                }
                retagged
            } else {
                true
            }
        }
    }

    suspend fun attachCoverToEntry(
        entryId: String,
        coverFile: File,
        retagAudio: Boolean = true,
    ): Boolean = withContext(Dispatchers.IO) {
        val exists = mutex.withLock { _entries.value.any { it.id == entryId } }
        if (!exists) return@withContext false
        val persisted = persistCoverFile(coverFile, "lan_$entryId") ?: return@withContext false
        val thumbUri = Uri.fromFile(persisted).toString()
        fileOpMutex.withLock {
            val target = mutex.withLock {
                val existing = _entries.value.firstOrNull { it.id == entryId } ?: return@withContext false
                val updated = _entries.value.map {
                    if (it.id == entryId) it.copy(thumbnailUrl = thumbUri) else it
                }
                _entries.value = updated
                saveToDisk(updated)
                existing.copy(thumbnailUrl = thumbUri)
            }
            if (retagAudio && target.isAudioOnly) {
                val retagged = context?.let { ctx ->
                    AudioTagger.retagAudioFile(
                        context = ctx,
                        audioFile = File(target.filePath),
                        title = target.title,
                        artist = target.artist,
                        album = target.album,
                        coverUrl = thumbUri,
                        genre = target.genre,
                        year = target.year,
                        trackNumber = target.trackNumber,
                        coverLocalPath = persisted.absolutePath,
                    )
                } ?: false
                if (retagged) {
                    val newSize = File(target.filePath).length()
                    if (newSize > 0L) {
                        mutex.withLock {
                            val updated = _entries.value.map {
                                if (it.id == entryId) it.copy(fileSizeBytes = newSize) else it
                            }
                            _entries.value = updated
                            saveToDisk(updated)
                        }
                    }
                }
            }
            true
        }
    }

    suspend fun toggleFavorite(entryId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _entries.value.map {
                if (it.id == entryId) it.copy(isFavorite = !it.isFavorite) else it
            }
            _entries.value = updated
            saveToDisk(updated)
        }
    }

    suspend fun updatePlaybackPosition(entryId: String, positionMs: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = _entries.value.firstOrNull { it.id == entryId } ?: return@withContext
            if (kotlin.math.abs(target.lastPositionMs - positionMs) < 1500L && positionMs > 0L) {
                return@withContext
            }
            val updated = _entries.value.map {
                if (it.id == entryId) it.copy(lastPositionMs = positionMs.coerceAtLeast(0L)) else it
            }
            _entries.value = updated
            saveToDisk(updated)
        }
    }

    suspend fun attachLyricsFile(entryId: String, lrcPath: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _entries.value.map {
                if (it.id == entryId) it.copy(lyricsPath = lrcPath) else it
            }
            _entries.value = updated
            saveToDisk(updated)
        }
    }

    suspend fun reorganizeMusicLibrary(
        onMovedPaths: suspend (Map<String, String>) -> Unit = {},
    ): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val movedMap = LinkedHashMap<String, String>()
        val result = fileOpMutex.withLock {
            mutex.withLock {
            mediaDir.mkdirs()
            val list = _entries.value.toMutableList()
            var moved = 0
            var total = 0
            for (i in list.indices) {
                val item = list[i]
                if (!item.isAudioOnly || item.isRemoteStream) continue
                val src = File(item.filePath)
                if (!src.isFile) continue
                total++
                val targetDir = smartMusicTargetDir(mediaDir, item.artist, item.album).apply { mkdirs() }
                if (src.parentFile?.canonicalPath == targetDir.canonicalPath) continue

                var dest = File(targetDir, src.name)
                var c = 2
                while (dest.exists()) {
                    dest = File(targetDir, "${src.nameWithoutExtension} ($c).${src.extension}")
                    c++
                }
                val copied = runCatching {
                    src.copyTo(dest, overwrite = false)
                    check(dest.isFile && dest.length() == src.length()) { "Copy size mismatch" }
                    check(src.delete()) { "Source delete failed" }
                }.isSuccess
                if (!copied) {
                    runCatching { dest.delete() }
                    continue
                }

                var newLrcPath = item.lyricsPath
                val oldLrc = item.lyricsPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                    ?: LyricsClient.lrcSidecarForAudio(src).takeIf { it.isFile }
                if (oldLrc != null) {
                    val destLrc = LyricsClient.lrcSidecarForAudio(dest)
                    runCatching {
                        oldLrc.copyTo(destLrc, overwrite = true)
                        if (destLrc.isFile) oldLrc.delete()
                        newLrcPath = destLrc.absolutePath
                    }
                }
                movedMap[item.filePath] = dest.absolutePath
                list[i] = item.copy(filePath = dest.absolutePath, fileName = dest.name, lyricsPath = newLrcPath)
                moved++
            }
            if (moved > 0) {
                _entries.value = list
                saveToDisk(list)
            }
            moved to total
            }
        }
        if (movedMap.isNotEmpty()) {
            runCatching { onMovedPaths(movedMap) }
        }
        result
    }

    suspend fun deleteEntry(entryId: String) = withContext(Dispatchers.IO) {
        fileOpMutex.withLock {
            mutex.withLock {
            val target = _entries.value.firstOrNull { it.id == entryId } ?: return@withContext
            File(target.filePath).delete()
            target.subtitlePath?.let { File(it).delete() }
            target.lyricsPath?.let { File(it).delete() }
            LyricsClient.lrcSidecarForAudio(File(target.filePath)).takeIf { it.exists() }?.delete()
            target.thumbnailUrl?.takeIf { it.startsWith("file://", ignoreCase = true) }?.let { uriStr ->
                runCatching {
                    val f = Uri.parse(uriStr).path?.let(::File)
                    if (f != null && f.parentFile?.canonicalPath == coversDir.canonicalPath) {
                        f.delete()
                    }
                }
            }
            val updated = _entries.value.filterNot { it.id == entryId }
            _entries.value = updated
            saveToDisk(updated)

            val updatedPlaylists = _playlists.value.map { pl ->
                if (entryId in pl.entryIds) pl.copy(entryIds = pl.entryIds.filterNot { it == entryId }) else pl
            }
            _playlists.value = updatedPlaylists
            savePlaylistsToDisk(updatedPlaylists)
            }
        }
    }

    suspend fun createPlaylist(name: String): UserPlaylist? = withContext(Dispatchers.IO) {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return@withContext null
        mutex.withLock {
            val pl = UserPlaylist(
                id = UUID.randomUUID().toString(),
                name = cleaned,
                entryIds = emptyList(),
                createdAtMillis = System.currentTimeMillis(),
            )
            val updated = listOf(pl) + _playlists.value
            _playlists.value = updated
            savePlaylistsToDisk(updated)
            pl
        }
    }

    suspend fun deletePlaylist(playlistId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _playlists.value.filterNot { it.id == playlistId }
            _playlists.value = updated
            savePlaylistsToDisk(updated)
        }
    }

    suspend fun renamePlaylist(playlistId: String, newName: String): Boolean = withContext(Dispatchers.IO) {
        val cleaned = newName.trim()
        if (cleaned.isEmpty()) return@withContext false
        mutex.withLock {
            val updated = _playlists.value.map { pl ->
                if (pl.id == playlistId) pl.copy(name = cleaned) else pl
            }
            _playlists.value = updated
            savePlaylistsToDisk(updated)
            true
        }
    }

    suspend fun reorderPlaylistEntry(playlistId: String, fromIndex: Int, toIndex: Int) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _playlists.value.map { pl ->
                if (pl.id == playlistId && fromIndex in pl.entryIds.indices && toIndex in pl.entryIds.indices && fromIndex != toIndex) {
                    val list = pl.entryIds.toMutableList()
                    val moved = list.removeAt(fromIndex)
                    list.add(toIndex, moved)
                    pl.copy(entryIds = list)
                } else {
                    pl
                }
            }
            _playlists.value = updated
            savePlaylistsToDisk(updated)
        }
    }

    fun exportM3uPlaylist(playlistId: String): String {
        val pl = _playlists.value.firstOrNull { it.id == playlistId } ?: return ""
        val byId = _entries.value.associateBy { it.id }
        val sb = StringBuilder("#EXTM3U\n#PLAYLIST:${pl.name}\n")
        pl.entryIds.mapNotNull { byId[it] }.forEach { entry ->
            val artistPart = entry.artist.ifBlank { "Unknown" }
            sb.append("#EXTINF:${entry.durationSeconds},$artistPart - ${entry.title}\n")
            sb.append("${entry.filePath}\n")
        }
        return sb.toString()
    }

    suspend fun importM3uPlaylist(playlistName: String, rawContent: String): Pair<UserPlaylist?, Int> = withContext(Dispatchers.IO) {
        val lines = rawContent.lineSequence()
            .map { it.trimStart('\uFEFF').trim() }
            .filter { it.isNotEmpty() }
            .toList()
        var resolvedName = playlistName.trim()
        val targets = mutableListOf<String>()
        for (line in lines) {
            if (line.startsWith("#PLAYLIST:", ignoreCase = true) && resolvedName.isBlank()) {
                resolvedName = line.substringAfter(':').trim()
            } else if (!line.startsWith("#")) {
                targets.add(line)
            }
        }
        val finalName = resolvedName.ifBlank { "Импорт M3U" }
        val entries = _entries.value
        val byPath = entries.associateBy { it.filePath.lowercase() }
        val byFileName = entries.associateBy { it.fileName.lowercase() }
        val byStem = entries.associateBy { File(it.fileName).nameWithoutExtension.lowercase() }
        val matchedIds = targets.mapNotNull { t ->
            val cleanUri = if (t.startsWith("file://", ignoreCase = true)) {
                runCatching { Uri.parse(t).path }.getOrNull()
                    ?: t.substringAfter("file://").replace("%20", " ")
            } else {
                t
            }
            val cleanTarget = cleanUri.replace('\\', '/')
            val baseName = cleanTarget.substringAfterLast('/').lowercase()
            val stem = File(baseName).nameWithoutExtension.lowercase()
            (byPath[cleanUri.lowercase()] ?: byPath[t.lowercase()] ?: byFileName[baseName] ?: byStem[stem])?.id
        }.distinct()
        if (matchedIds.isEmpty()) return@withContext null to 0
        mutex.withLock {
            val pl = UserPlaylist(
                id = UUID.randomUUID().toString(),
                name = finalName,
                entryIds = matchedIds,
                createdAtMillis = System.currentTimeMillis(),
            )
            val updated = listOf(pl) + _playlists.value
            _playlists.value = updated
            savePlaylistsToDisk(updated)
            pl to matchedIds.size
        }
    }

    suspend fun addEntryToPlaylist(playlistId: String, entryId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _playlists.value.map { pl ->
                if (pl.id == playlistId && entryId !in pl.entryIds) {
                    pl.copy(entryIds = pl.entryIds + entryId)
                } else {
                    pl
                }
            }
            _playlists.value = updated
            savePlaylistsToDisk(updated)
        }
    }

    suspend fun removeEntryFromPlaylist(playlistId: String, entryId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _playlists.value.map { pl ->
                if (pl.id == playlistId) {
                    pl.copy(entryIds = pl.entryIds.filterNot { it == entryId })
                } else {
                    pl
                }
            }
            _playlists.value = updated
            savePlaylistsToDisk(updated)
        }
    }

    fun getShareUri(entry: MediaEntry): Uri {
        val ctx = requireNotNull(context) { "Context is required to build share FileProvider Uri" }
        return FileProvider.getUriForFile(
            ctx,
            "${ctx.packageName}.fileprovider",
            File(entry.filePath),
        )
    }

    private fun mimeTypeFor(ext: String): String = mimeTypeForExtension(ext)
}
