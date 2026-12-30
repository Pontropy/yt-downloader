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
    val lyricsWarning: String? = null,
    val pendingLyricsBackupPath: String? = null,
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
    val mergedInto: String? = null,
    val genre: String = "",
    val year: String = "",
    val trackNumber: String = "",
    val pendingLyricsPath: String? = null,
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

data class ReorganizeReport(
    val moved: Int,
    val total: Int,
    val errors: List<String> = emptyList(),
)

@Serializable
private data class ReorgJournalEntry(
    val entryId: String,
    val oldFilePath: String,
    val newFilePath: String,
    val newFileName: String,
    val newLyricsPath: String? = null,
    val oldLyricsPath: String? = null,
    val contentSha256: String? = null,
)

class LyricsConflictException(message: String) : IOException(message)

class MediaLibraryRepository internal constructor(
    private val context: Context?,
    storageDirOverride: File? = null,
    publicExporterOverride: PublicFileExporter? = null,
    private val moveStagedFileOverride: ((src: File, dst: File) -> Unit)? = null,
    private val copyFileOverride: ((src: File, dst: File) -> Unit)? = null,
    private val deleteFileOverride: ((file: File) -> Boolean)? = null,
    private val backupLyricsWriteOverride: ((file: File, data: String) -> Unit)? = null,
) {
    constructor(context: Context) : this(context, null, null, null, null, null, null)
    constructor(storageDir: File, publicExporter: PublicFileExporter) : this(null, storageDir, publicExporter, null, null, null, null)

    private val rootDir: File = storageDirOverride ?: requireNotNull(context).filesDir
    private val publicExporter: PublicFileExporter =
        publicExporterOverride ?: AndroidPublicFileExporter(context)

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private val mutex = Mutex()
    private val fileOpMutex = Mutex()
    private val reservedPaths = HashSet<String>()

    val mediaDir: File = File(rootDir, "media").apply { mkdirs() }
    val coversDir: File = File(rootDir, "covers").apply { mkdirs() }
    private val subsDir: File = File(mediaDir, "subs").apply { mkdirs() }
    private val indexFile: File = File(rootDir, "library.json")
    private val playlistsFile: File = File(rootDir, "playlists.json")
    private val reorgJournalFile: File = File(rootDir, "reorg_journal.json")
    private val pendingLyricsDir: File = File(rootDir, "pending_lyrics")

    private val _entries = MutableStateFlow<List<MediaEntry>>(emptyList())
    val entries: StateFlow<List<MediaEntry>> = _entries.asStateFlow()

    private val _playlists = MutableStateFlow<List<UserPlaylist>>(emptyList())
    val playlists: StateFlow<List<UserPlaylist>> = _playlists.asStateFlow()

    init {
        _entries.value = loadFromDisk()
        _playlists.value = loadPlaylistsFromDisk()
    }

    private fun loadFromDisk(): List<MediaEntry> {
        val rawDecoded = if (!indexFile.exists()) {
            emptyList()
        } else {
            try {
                json.decodeFromString<List<MediaEntry>>(indexFile.readText())
            } catch (_: Exception) {
                emptyList()
            }
        }
        val recovered = applyReorgJournalIfPresent(rawDecoded)
        return recovered.filter { File(it.filePath).exists() }
            .sortedByDescending { it.createdAtMillis }
    }

    private fun applyReorgJournalIfPresent(loaded: List<MediaEntry>): List<MediaEntry> {
        if (!reorgJournalFile.isFile) return loaded
        val journalEntries = runCatching {
            json.decodeFromString<List<ReorgJournalEntry>>(reorgJournalFile.readText())
        }.getOrNull().orEmpty()
        if (journalEntries.isEmpty()) {
            runCatching { reorgJournalFile.delete() }
            return loaded
        }
        if (loaded.isEmpty()) return loaded
        val byId = journalEntries.associateBy { it.entryId }
        val indexed = loaded.flatMap { entry ->
            listOfNotNull(entry.filePath, entry.lyricsPath).map { File(it).canonicalPath }
        }.toSet()
        var changed = false
        val patched = loaded.map { entry ->
            val rec = byId[entry.id] ?: return@map entry
            val old = File(rec.oldFilePath).canonicalFile
            val new = File(rec.newFilePath).canonicalFile
            val current = File(entry.filePath).canonicalFile
            val oldOwnedByOther = loaded.any { other ->
                other.id != entry.id && File(other.filePath).canonicalFile == old
            }
            val oldStillOriginal = !oldOwnedByOther && old.isFile &&
                (rec.contentSha256 == null || computeFileSha256(old) == rec.contentSha256)
            // Never unlink an indexed file or quarantine a verified copy when the original was replaced externally.
            if (oldStillOriginal && current == old && new.isFile && new.path !in indexed &&
                new.toPath().startsWith(mediaDir.canonicalFile.toPath())) {
                runCatching {
                    val orphanDir = File(rootDir, "recovery/" + UUID.randomUUID()).apply { mkdirs() }
                    java.nio.file.Files.move(new.toPath(), File(orphanDir, new.name).toPath())
                    val copy = rec.newLyricsPath?.let(::File)?.canonicalFile
                    if (copy != null && copy.isFile && copy.path !in indexed &&
                        copy == LyricsClient.lrcSidecarForAudio(new) && copy != rec.oldLyricsPath?.let(::File)?.canonicalFile) {
                        java.nio.file.Files.move(copy.toPath(), File(orphanDir, copy.name).toPath())
                    }
                }
            }
            if (current != old || current == new || oldStillOriginal || !new.isFile ||
                new.path in indexed || !new.toPath().startsWith(mediaDir.canonicalFile.toPath())) return@map entry
            val newLyrics = rec.newLyricsPath?.let(::File)?.canonicalFile?.takeIf {
                it.isFile && it.path !in indexed && it == LyricsClient.lrcSidecarForAudio(new)
            }
            changed = true
            entry.copy(filePath = new.path, fileName = new.name,
                lyricsPath = newLyrics?.path ?: entry.lyricsPath)
        }
        val savedOk = if (changed) {
            runCatching { saveToDisk(patched) }.isSuccess
        } else {
            true
        }
        if (savedOk) {
            runCatching { reorgJournalFile.delete() }
        }
        return patched
    }

    private fun saveReorgJournal(records: List<ReorgJournalEntry>) {
        if (records.isEmpty()) {
            runCatching { reorgJournalFile.delete() }
            return
        }
        atomicWrite(reorgJournalFile, json.encodeToString(records))
    }

    private fun atomicWrite(target: File, data: String, replace: Boolean = true) {
        val temp = File.createTempFile(".write-", ".tmp", target.parentFile)
        try {
            val bytes = data.toByteArray(Charsets.UTF_8)
            temp.outputStream().use { out -> out.write(bytes); out.fd.sync() }
            if (replace) {
                try {
                    java.nio.file.Files.move(
                        temp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                    java.nio.file.Files.move(
                        temp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                }
            } else {
                try {
                    java.nio.file.Files.createLink(target.toPath(), temp.toPath())
                } catch (_: UnsupportedOperationException) {
                    java.nio.file.Files.newOutputStream(
                        target.toPath(),
                        java.nio.file.StandardOpenOption.CREATE_NEW,
                        java.nio.file.StandardOpenOption.WRITE,
                    ).use { out ->
                        out.write(bytes)
                        out.flush()
                    }
                }
            }
        } finally { temp.delete() }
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
        atomicWrite(indexFile, json.encodeToString(list))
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
        internal val AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "opus", "aac", "ogg", "wav")
        const val ABSENT_LYRICS_REVISION = "absent"

        fun computeLyricsRevision(bytes: ByteArray): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }
            return "sha256:$digest"
        }

        fun computeLyricsRevision(file: File?): String {
            if (file == null || !file.isFile) return ABSENT_LYRICS_REVISION
            return computeLyricsRevision(file.readBytes())
        }

        private fun computeFileSha256(file: File): String? {
            if (!file.isFile) return null
            return runCatching {
                val md = java.security.MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                file.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) md.update(buf, 0, n)
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }

        private fun canonicalPathSafe(file: File): String =
            runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

        private fun pruneEmptyStagingParents(file: File) {
            val stagingDirRegex = Regex("""^dl_[a-zA-Z0-9_-]{1,80}_[a-f0-9]{8}$""")
            var cur = file.parentFile
            val visited = mutableListOf<File>()
            var stagingRoot: File? = null
            while (cur != null) {
                visited.add(cur)
                if (stagingDirRegex.matches(cur.name)) {
                    stagingRoot = cur
                    break
                }
                cur = cur.parentFile
            }
            if (stagingRoot == null) return
            for (dir in visited) {
                val children = dir.listFiles() ?: break
                if (children.isEmpty()) {
                    runCatching { dir.delete() }
                } else {
                    break
                }
            }
        }

        internal fun reservationKey(file: File): String =
            runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
                .lowercase(java.util.Locale.ROOT)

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

    private fun isMediaPairAvailableLocked(
        parentDir: File,
        candidateBase: String,
        ext: String,
        isAudioEntry: Boolean,
    ): Boolean {
        val audioCand = File(parentDir, "$candidateBase.$ext")
        if (audioCand.exists() || reservationKey(audioCand) in reservedPaths) {
            return false
        }
        if (isAudioEntry) {
            val lrcCand = LyricsClient.lrcSidecarForAudio(audioCand)
            if (lrcCand.exists() || reservationKey(lrcCand) in reservedPaths) {
                return false
            }
            for (sibExt in AUDIO_EXTENSIONS) {
                val sib = File(parentDir, "$candidateBase.$sibExt")
                if (sib.exists() || reservationKey(sib) in reservedPaths) {
                    return false
                }
            }
        }
        return true
    }

    private fun pickAvailableMediaFileLocked(
        parentDir: File,
        baseName: String,
        ext: String,
        isAudioEntry: Boolean,
        spaceParenSuffix: Boolean,
    ): File {
        var idx = if (spaceParenSuffix) 2 else 1
        var candidateBase = baseName
        while (!isMediaPairAvailableLocked(parentDir, candidateBase, ext, isAudioEntry)) {
            candidateBase = if (spaceParenSuffix) "$baseName ($idx)" else "${baseName}_$idx"
            idx++
        }
        return File(parentDir, "$candidateBase.$ext")
    }

    private fun moveFileReplacingReserved(src: File, dst: File) {
        val override = moveStagedFileOverride
        if (override != null) {
            override(src, dst)
            return
        }
        val expectedLen = src.length()
        dst.parentFile?.mkdirs()
        val movedAtomically = runCatching {
            java.nio.file.Files.move(
                src.toPath(),
                dst.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            )
        }.isSuccess || runCatching {
            java.nio.file.Files.move(
                src.toPath(),
                dst.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
        }.isSuccess
        if (!movedAtomically) {
            src.copyTo(dst, overwrite = true)
            if (expectedLen > 0L && dst.length() != expectedLen) {
                throw IOException("Неполное копирование файла: ${dst.length()} из $expectedLen байт")
            }
            src.delete()
        } else if (expectedLen > 0L && dst.length() != expectedLen) {
            throw IOException("Неполное перемещение файла: ${dst.length()} из $expectedLen байт")
        }
    }

    private fun copyFileChecked(src: File, dst: File) {
        val override = copyFileOverride
        if (override != null) {
            override(src, dst)
            return
        }
        dst.parentFile?.mkdirs()
        src.copyTo(dst, overwrite = false)
        if (!dst.isFile || dst.length() != src.length()) {
            throw IOException("Неполное копирование файла: ${dst.length()} из ${src.length()} байт")
        }
    }

    private fun deleteFileChecked(file: File): Boolean {
        val override = deleteFileOverride
        if (override != null) {
            return override(file)
        }
        return file.delete()
    }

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
        val reservedKeysForThisImport = mutableListOf<String>()
        val importPlan = mutex.withLock {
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

            val isAudioEntry = preset.isAudioOnly || resolvedExt in AUDIO_EXTENSIONS
            val destParentDir = if (smartFolders && isAudioEntry) {
                smartMusicTargetDir(mediaDir, artist, album).apply { mkdirs() }
            } else {
                mediaDir
            }

            val destFile = pickAvailableMediaFileLocked(
                parentDir = destParentDir,
                baseName = safeBase,
                ext = resolvedExt,
                isAudioEntry = isAudioEntry,
                spaceParenSuffix = false,
            )
            val audioReserveKey = reservationKey(destFile)
            reservedPaths.add(audioReserveKey)
            reservedKeysForThisImport.add(audioReserveKey)
            try {
                // Keep placeholder on disk until replaced atomically; never delete it before moving.
                destFile.createNewFile()
            } catch (t: Throwable) {
                reservedPaths.removeAll(reservedKeysForThisImport.toSet())
                runCatching { destFile.delete() }
                throw t
            }

            val subDest: Pair<File, File>? = if (subtitleFile != null && subtitleFile.exists()) {
                val subExt = subtitleFile.extension.lowercase().takeIf { it in setOf("srt", "vtt") } ?: "srt"
                val langTag = subtitleFile.nameWithoutExtension
                    .substringAfterLast('.', "")
                    .trim()
                    .lowercase(java.util.Locale.ROOT)
                    .takeIf { it.length in 2..8 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }
                val subFileName = if (langTag != null) "$id.$langTag.$subExt" else "$id.$subExt"
                subtitleFile to File(subsDir, subFileName)
            } else null

            val lrcDest: Pair<File, File>? = if (lyricsFile != null && lyricsFile.exists()) {
                val targetLrc = LyricsClient.lrcSidecarForAudio(destFile)
                val lrcReserveKey = reservationKey(targetLrc)
                reservedPaths.add(lrcReserveKey)
                reservedKeysForThisImport.add(lrcReserveKey)
                try {
                    targetLrc.createNewFile()
                } catch (t: Throwable) {
                    reservedPaths.removeAll(reservedKeysForThisImport.toSet())
                    runCatching { destFile.delete() }
                    runCatching { targetLrc.delete() }
                    throw t
                }
                lyricsFile to targetLrc
            } else null

            val existingSidecar = if (lrcDest == null && isAudioEntry) {
                LyricsClient.lrcSidecarForAudio(destFile)
                    .takeIf { it.isFile && it.length() > 0L && reservationKey(it) !in reservedPaths }
                    ?.absolutePath
            } else null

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
                fileSizeBytes = stagedFile.length(),
                createdAtMillis = System.currentTimeMillis(),
                subtitlePath = subDest?.second?.absolutePath,
                lyricsPath = lrcDest?.second?.absolutePath ?: existingSidecar,
                presetId = preset.id,
                genre = genre,
                year = year,
                trackNumber = trackNumber,
            )

            QuadExport(created, destFile, resolvedExt, isAudioEntry, stagedFile, subDest, lrcDest)
        }

        val (entry, targetFile, ext, isAudioTarget, pendingStaged, pendingSub, pendingLrc) = importPlan
        var finalEntry: MediaEntry? = null
        try {
            // Perform heavy file move/copy outside repository mutex without deleting reserved placeholders first.
            val movedSize = try {
                moveFileReplacingReserved(pendingStaged, targetFile)
                targetFile.length()
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                pendingLrc?.second?.let { reservedLrc -> runCatching { reservedLrc.delete() } }
                throw t
            }

            var actualSubPath: String? = null
            if (pendingSub != null) {
                val (srcSub, dstSub) = pendingSub
                runCatching {
                    moveFileReplacingReserved(srcSub, dstSub)
                    actualSubPath = dstSub.absolutePath
                }.onFailure {
                    runCatching { dstSub.delete() }
                }
            }

            var actualLrcPath: String? = entry.lyricsPath
            var lyricsWarning: String? = null
            var pendingLyricsBackupPath: String? = null
            if (pendingLrc != null) {
                val (srcLrc, dstLrc) = pendingLrc
                try {
                    moveFileReplacingReserved(srcLrc, dstLrc)
                    actualLrcPath = dstLrc.absolutePath
                } catch (err: Throwable) {
                    runCatching { dstLrc.delete() }
                    actualLrcPath = null
                    // Preserve original .lrc outside stagingDir so retry works after staging cleanup.
                    val writeBackup: (File, String) -> Unit = backupLyricsWriteOverride ?: { f, txt -> atomicWrite(f, txt) }
                    val preserved = runCatching {
                        pendingLyricsDir.mkdirs()
                        val backup = File(pendingLyricsDir, "${entry.id}.lrc")
                        writeBackup(backup, srcLrc.readText())
                        backup
                    }.getOrNull() ?: runCatching {
                        val fallback = File(rootDir, "pending-" + entry.id + ".lrc")
                        writeBackup(fallback, srcLrc.readText())
                        fallback
                    }.getOrNull() ?: srcLrc.takeIf { it.isFile }
                    pendingLyricsBackupPath = preserved?.absolutePath
                    lyricsWarning = "Текст песни не сохранён (${err.message ?: err.javaClass.simpleName})"
                }
            }

            val committed = entry.copy(
                fileSizeBytes = movedSize,
                subtitlePath = actualSubPath,
                lyricsPath = actualLrcPath,
                pendingLyricsPath = pendingLyricsBackupPath,
            )

            mutex.withLock {
                val updated = listOf(committed) + _entries.value.filter { it.filePath != committed.filePath }
                _entries.value = updated
                saveToDisk(updated)
                finalEntry = committed
            }

            val savedEntry = checkNotNull(finalEntry)
            // Export outside the repository mutex. Never mask custom SAF folder failure with MediaStore.
            val exportResult = exportEntryFile(
                file = targetFile,
                ext = ext,
                isAudio = isAudioTarget,
                exportPublic = exportPublic,
                customTreeUri = customTreeUri,
            )
            return@withContext ImportedMediaResult(
                entry = savedEntry,
                exportResult = exportResult,
                lyricsWarning = lyricsWarning,
                pendingLyricsBackupPath = pendingLyricsBackupPath,
            )
        } finally {
            withContext(kotlinx.coroutines.NonCancellable) {
                mutex.withLock {
                    reservedPaths.removeAll(reservedKeysForThisImport.toSet())
                }
            }
        }
    }

    // Stable across application restarts, queue cleanup and album reorganisation.
    internal fun pendingLyricsFor(entryId: String): File? {
        if (!entryId.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) return null
        val entryFallback = _entries.value.firstOrNull { it.id == entryId }
            ?.pendingLyricsPath?.takeIf { it.isNotBlank() }?.let(::File)
        return listOfNotNull(
            File(pendingLyricsDir, "$entryId.lrc"),
            File(rootDir, "pending-$entryId.lrc"),
            entryFallback,
        ).firstOrNull {
            it.isFile && it.length() > 0L && it.extension.equals("lrc", true) &&
                !java.nio.file.Files.isSymbolicLink(it.toPath())
        }
    }

    suspend fun saveLyricsForEntry(
        entryId: String,
        rawText: String,
        replace: Boolean = true,
        expectedRevision: String? = null,
    ): MediaEntry =
        withContext(Dispatchers.IO) {
            fileOpMutex.withLock {
                mutex.withLock {
                    val live = _entries.value.firstOrNull { it.id == entryId && it.isAudioOnly && !it.isRemoteStream }
                        ?: throw IOException("Трек удалён из медиатеки")
                    val audio = File(live.filePath)
                    if (!audio.isFile) throw IOException("Аудиофайл не найден")
                    val target = LyricsClient.lrcSidecarForAudio(audio)
                    if (_entries.value.any { other -> other.id != entryId && other.isAudioOnly &&
                            (other.lyricsPath == target.absolutePath ||
                                LyricsClient.lrcSidecarForAudio(File(other.filePath)) == target) }) {
                        throw IOException("Файл текста используется другим треком")
                    }
                    val existingForRev = target.takeIf { it.isFile }
                        ?: live.lyricsPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                    val currentRev = computeLyricsRevision(existingForRev)
                    if (expectedRevision != null && currentRev != expectedRevision) {
                        throw LyricsConflictException(
                            "Текст песни был изменён извне с момента открытия редактора. Черновик сохранён."
                        )
                    }
                    if (!replace && target.exists() && target.length() > 0L) {
                        throw java.nio.file.FileAlreadyExistsException(target.absolutePath)
                    }
                    atomicWrite(target, rawText, replace)
                    val updated = live.copy(lyricsPath = target.absolutePath, pendingLyricsPath = null)
                    val entries = _entries.value.map { if (it.id == live.id) updated else it }
                    saveToDisk(entries)
                    _entries.value = entries
                    updated
                }
            }
        }

    suspend fun retryImportLyrics(entryId: String, sourceLrcPath: String): Result<String> = withContext(Dispatchers.IO) {
        val wantedCanon = canonicalPathSafe(File(sourceLrcPath))
        val srcLrc = pendingLyricsFor(entryId)?.takeIf { canonicalPathSafe(it) == wantedCanon }
            ?: return@withContext Result.failure(IOException("Резервный текст не принадлежит этому треку"))
        if (!srcLrc.isFile || srcLrc.length() <= 0L) {
            return@withContext Result.failure(IOException("Исходный файл текста не найден: $sourceLrcPath"))
        }
        fileOpMutex.withLock {
            var reservedLrcKey: String? = null
            try {
                val (entry, dstLrc) = mutex.withLock {
                    val target = _entries.value.firstOrNull { it.id == entryId }
                        ?: return@withLock null
                    val audioFile = File(target.filePath)
                    if (!audioFile.isFile) {
                        return@withContext Result.failure(IOException("Аудиофайл не найден: ${target.filePath}"))
                    }
                    val candLrc = LyricsClient.lrcSidecarForAudio(audioFile)
                    if (candLrc.isFile && candLrc.length() > 0L) {
                        return@withContext Result.failure(IOException("У трека уже есть другой текст. Резервная копия сохранена."))
                    }
                    val key = reservationKey(candLrc)
                    if (key in reservedPaths) {
                        return@withContext Result.failure(IOException("Файл текста сейчас занят другой операцией"))
                    }
                    reservedPaths.add(key)
                    reservedLrcKey = key
                    target to candLrc
                } ?: return@withContext Result.failure(IllegalStateException("Трек не найден в медиатеке"))

                try {
                    // Atomically publish without clobbering a concurrent manual edit.
                    atomicWrite(dstLrc, srcLrc.readText(), replace = false)
                } catch (t: IOException) {
                    return@withContext Result.failure(t)
                }
                val committed = mutex.withLock {
                    val exists = _entries.value.any { it.id == entry.id }
                    if (!exists) return@withLock false
                    val updated = _entries.value.map { cur ->
                        if (cur.id == entry.id) cur.copy(lyricsPath = dstLrc.absolutePath, pendingLyricsPath = null) else cur
                    }
                    _entries.value = updated
                    saveToDisk(updated)
                    true
                }
                if (!committed) {
                    runCatching { dstLrc.delete() }
                    return@withContext Result.failure(IllegalStateException("Трек был удалён во время импорта текста"))
                }
                runCatching { srcLrc.delete() }
                pruneEmptyStagingParents(srcLrc)
                Result.success(dstLrc.absolutePath)
            } finally {
                reservedLrcKey?.let { key ->
                    withContext(kotlinx.coroutines.NonCancellable) {
                        mutex.withLock { reservedPaths.remove(key) }
                    }
                }
            }
        }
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
        val stagedFile: File,
        val subtitlePair: Pair<File, File>?,
        val lyricsPair: Pair<File, File>?,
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
        fileOpMutex.withLock {
            mutex.withLock {
                val updated = _entries.value.map {
                    if (it.id == entryId) it.copy(lyricsPath = lrcPath) else it
                }
                _entries.value = updated
                saveToDisk(updated)
            }
        }
    }

    suspend fun reorganizeMusicLibrary(
        onMovedPaths: suspend (Map<String, String>) -> Unit = {},
    ): Pair<Int, Int> {
        val report = reorganizeMusicLibraryDetailed(onMovedPaths)
        return report.moved to report.total
    }

    suspend fun reorganizeMusicLibraryDetailed(
        onMovedPaths: suspend (Map<String, String>) -> Unit = {},
    ): ReorganizeReport = withContext(Dispatchers.IO) {
        val movedMap = LinkedHashMap<String, String>()
        val errors = mutableListOf<String>()
        val report = fileOpMutex.withLock {
            if (reorgJournalFile.isFile) {
                return@withLock ReorganizeReport(moved = 0, total = 0,
                    errors = listOf("Остался незавершённый перенос. Перезапустите приложение для восстановления."))
            }
            mediaDir.mkdirs()
            val snapshotIds = mutex.withLock { _entries.value.map { it.id } }
            var moved = 0
            var total = 0
            for (entryId in snapshotIds) {
                val item = mutex.withLock { _entries.value.firstOrNull { it.id == entryId } } ?: continue
                if (!item.isAudioOnly || item.isRemoteStream) continue
                val src = File(item.filePath)
                if (!src.isFile) continue
                total++
                val targetDir = smartMusicTargetDir(mediaDir, item.artist, item.album).apply { mkdirs() }
                if (src.parentFile?.canonicalPath == targetDir.canonicalPath) continue

                val oldLrc = item.lyricsPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                    ?: LyricsClient.lrcSidecarForAudio(src).takeIf { it.isFile }

                val reservedKeys = LinkedHashSet<String>()
                val (dest, destLrc) = mutex.withLock {
                    // Keep BOTH the old pair and the new pair reserved until the index is written.
                    val oldAudioKey = reservationKey(src)
                    val oldSidecarKey = reservationKey(LyricsClient.lrcSidecarForAudio(src))
                    reservedPaths.add(oldAudioKey)
                    reservedKeys.add(oldAudioKey)
                    reservedPaths.add(oldSidecarKey)
                    reservedKeys.add(oldSidecarKey)
                    if (oldLrc != null) {
                        val oldLrcKey = reservationKey(oldLrc)
                        reservedPaths.add(oldLrcKey)
                        reservedKeys.add(oldLrcKey)
                    }

                    val chosenAudio = pickAvailableMediaFileLocked(
                        parentDir = targetDir,
                        baseName = src.nameWithoutExtension,
                        ext = src.extension,
                        isAudioEntry = true,
                        spaceParenSuffix = true,
                    )
                    val audioKey = reservationKey(chosenAudio)
                    reservedPaths.add(audioKey)
                    reservedKeys.add(audioKey)
                    val chosenSidecar = LyricsClient.lrcSidecarForAudio(chosenAudio)
                    val chosenSidecarKey = reservationKey(chosenSidecar)
                    reservedPaths.add(chosenSidecarKey)
                    reservedKeys.add(chosenSidecarKey)
                    val chosenLrc = if (oldLrc != null) chosenSidecar else null
                    chosenAudio to chosenLrc
                }

                try {
                    // Phase 1: copy audio WITHOUT deleting source yet.
                    val audioCopied = runCatching {
                        copyFileChecked(src, dest)
                    }.onFailure { err ->
                        runCatching { deleteFileChecked(dest) }
                        errors.add("Не удалось скопировать «${src.name}»: ${err.message ?: err.javaClass.simpleName}")
                    }.isSuccess
                    if (!audioCopied) continue
                    val copiedAudioSha256 = computeFileSha256(dest)

                    // Phase 2: copy .lrc (without overwrite) BEFORE deleting source audio.
                    var copiedLrcSha256: String? = null
                    var oldLrcFileKey: Any? = null
                    if (oldLrc != null && destLrc != null) {
                        oldLrcFileKey = runCatching {
                            java.nio.file.Files.readAttributes(
                                oldLrc.toPath(),
                                java.nio.file.attribute.BasicFileAttributes::class.java,
                            ).fileKey()
                        }.getOrNull()
                        val lrcCopied = runCatching {
                            copyFileChecked(oldLrc, destLrc)
                        }.onFailure { err ->
                            runCatching { deleteFileChecked(destLrc) }
                            val rollbackOk = runCatching { deleteFileChecked(dest) }.getOrDefault(false)
                            if (rollbackOk) {
                                errors.add(
                                    "Не удалось перенести текст «${oldLrc.name}» (${err.message ?: "ошибка"}); " +
                                        "аудио оставлено в ${src.absolutePath}, текст — в ${oldLrc.absolutePath}"
                                )
                            } else {
                                errors.add(
                                    "Не удалось перенести текст «${oldLrc.name}» (${err.message ?: "ошибка"}) и откатить копию аудио: " +
                                        "исходник ${src.absolutePath}, копия ${dest.absolutePath}, текст ${oldLrc.absolutePath}"
                                )
                            }
                        }.isSuccess
                        if (!lrcCopied) continue
                        copiedLrcSha256 = computeLyricsRevision(destLrc)
                    }

                    // Write recovery journal BEFORE deleting source audio so a crash never loses the track.
                    val journalRec = ReorgJournalEntry(
                        entryId = item.id,
                        oldFilePath = src.absolutePath,
                        newFilePath = dest.absolutePath,
                        newFileName = dest.name,
                        newLyricsPath = destLrc?.absolutePath ?: item.lyricsPath,
                        oldLyricsPath = oldLrc?.absolutePath,
                        contentSha256 = copiedAudioSha256,
                    )
                    if (runCatching { saveReorgJournal(listOf(journalRec)) }.isFailure) {
                        errors.add("Оригинал сохранён. Не удалось записать журнал переноса «" + src.name + "»")
                        runCatching { deleteFileChecked(dest) }
                        destLrc?.let { runCatching { deleteFileChecked(it) } }
                        break
                    }

                    // Phase 3: both copies verified — remove source audio without re-checking path existence
                    // as a failure (an external file may immediately occupy the freed path after unlink).
                    val srcDeleted = runCatching { deleteFileChecked(src) }.getOrDefault(false)
                    if (!srcDeleted) {
                        val srcStillOriginal = src.isFile && copiedAudioSha256 != null &&
                            computeFileSha256(src) == copiedAudioSha256
                        if (srcStillOriginal) {
                            runCatching { deleteFileChecked(dest) }
                            destLrc?.let { runCatching { deleteFileChecked(it) } }
                            runCatching { saveReorgJournal(emptyList()) }
                            errors.add(
                                "Не удалось удалить исходный файл ${src.absolutePath}; копии отменены, оригинал и текст оставлены на месте"
                            )
                            continue
                        }
                    }

                    var movedLrcPath: String? = null
                    if (oldLrc != null && destLrc != null) {
                        val liveLrcKey = runCatching {
                            java.nio.file.Files.readAttributes(
                                oldLrc.toPath(),
                                java.nio.file.attribute.BasicFileAttributes::class.java,
                            ).fileKey()
                        }.getOrNull()
                        val lrcKeyMatches = oldLrcFileKey == null || liveLrcKey == null || liveLrcKey == oldLrcFileKey
                        val oldLrcStillOriginal = oldLrc.isFile && lrcKeyMatches &&
                            copiedLrcSha256 != null && computeLyricsRevision(oldLrc) == copiedLrcSha256
                        if (oldLrcStillOriginal) {
                            val oldLrcDeleted = runCatching { deleteFileChecked(oldLrc) }.getOrDefault(false)
                            if (!oldLrcDeleted) {
                                errors.add(
                                    "Файл перенесён в ${dest.absolutePath} (текст ${destLrc.absolutePath}), " +
                                        "но старый файл текста остался в ${oldLrc.absolutePath}"
                                )
                            }
                        }
                        movedLrcPath = destLrc.absolutePath
                    }

                    // Commit per file using LIVE entry state so concurrent favorite/tag/lyrics edits survive!
                    mutex.withLock {
                        val updatedList = _entries.value.map { current ->
                            if (current.id == item.id) {
                                current.copy(
                                    filePath = dest.absolutePath,
                                    fileName = dest.name,
                                    lyricsPath = movedLrcPath ?: current.lyricsPath,
                                )
                            } else {
                                current
                            }
                        }
                        _entries.value = updatedList
                        saveToDisk(updatedList)
                        runCatching { saveReorgJournal(emptyList()) }
                    }
                    movedMap[item.filePath] = dest.absolutePath
                    moved++
                } finally {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        mutex.withLock {
                            reservedPaths.removeAll(reservedKeys.toSet())
                        }
                    }
                }
            }
            ReorganizeReport(moved = moved, total = total, errors = errors)
        }
        if (movedMap.isNotEmpty()) {
            runCatching { onMovedPaths(movedMap) }
        }
        report
    }

    internal suspend fun mergeAudio(primaryId: String, duplicateId: String) = withContext(Dispatchers.IO) {
        fileOpMutex.withLock {
            val current = _entries.value
            val main = current.first { it.id==primaryId && it.mergedInto==null && it.isAudioOnly }
            val dup = current.first { it.id==duplicateId && it.isAudioOnly && it.id!=main.id }
            val app = requireNotNull(context).applicationContext as com.pontropy.ytplayer.YTPlayerApplication
            require(LocalStudio.hash(app, main) == LocalStudio.hash(app, dup)) { "Записи звучат по-разному" }
            mutex.withLock {
                val next = _entries.value.map {
                    when {
                        it.id == main.id -> it.copy(isFavorite = it.isFavorite || dup.isFavorite)
                        it.id == dup.id || it.mergedInto == dup.id -> it.copy(mergedInto = main.id)
                        else -> it
                    }
                }
                val lists = _playlists.value.map { pl ->
                    if (dup.id !in pl.entryIds) pl else pl.copy(entryIds =
                        pl.entryIds.map { if (it==dup.id) main.id else it }.distinct())
                }
                savePlaylistsToDisk(lists)
                _playlists.value = lists
                saveToDisk(next)
                _entries.value = next
            }
        }
    }

    internal suspend fun showCopies() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val next = _entries.value.map { if (it.mergedInto == null) it else it.copy(mergedInto = null) }
            saveToDisk(next)
            _entries.value = next
        }
    }

    suspend fun deleteEntry(entryId: String) = withContext(Dispatchers.IO) {
        fileOpMutex.withLock {
            mutex.withLock {
            val target = _entries.value.firstOrNull { it.id == entryId } ?: return@withContext
            val remaining = _entries.value.filterNot { it.id == entryId }.map { if (it.mergedInto == entryId) it.copy(mergedInto = null) else it }
            File(target.filePath).delete()
            target.subtitlePath?.let { File(it).delete() }
            runCatching {
                pendingLyricsFor(target.id)?.let { pending ->
                    pending.delete()
                    pruneEmptyStagingParents(pending)
                }
            }
            val deleteLrcIfUnreferenced: (File) -> Unit = { lrcFile ->
                val canonLrc = runCatching { lrcFile.canonicalPath }.getOrDefault(lrcFile.absolutePath)
                val stillReferenced = remaining.any { other ->
                    val oPath = other.lyricsPath?.takeIf { it.isNotBlank() }?.let {
                        runCatching { File(it).canonicalPath }.getOrDefault(it)
                    }
                    val oSidecar = if (other.isAudioOnly) {
                        val s = LyricsClient.lrcSidecarForAudio(File(other.filePath))
                        runCatching { s.canonicalPath }.getOrDefault(s.absolutePath)
                    } else null
                    canonLrc == oPath || canonLrc == oSidecar
                }
                if (!stillReferenced && lrcFile.exists()) {
                    lrcFile.delete()
                }
            }
            if (target.isAudioOnly) {
                target.lyricsPath?.takeIf { it.isNotBlank() }?.let { deleteLrcIfUnreferenced(File(it)) }
                deleteLrcIfUnreferenced(LyricsClient.lrcSidecarForAudio(File(target.filePath)))
            }
            target.thumbnailUrl?.takeIf { it.startsWith("file://", ignoreCase = true) }?.let { uriStr ->
                val coverStillUsed = remaining.any { it.thumbnailUrl == uriStr }
                if (!coverStillUsed) {
                    runCatching {
                        val f = Uri.parse(uriStr).path?.let(::File)
                        if (f != null && f.parentFile?.canonicalPath == coversDir.canonicalPath) {
                            f.delete()
                        }
                    }
                }
            }
            _entries.value = remaining
            saveToDisk(remaining)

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
            val target = entry.filePath.takeIf { it.isNotBlank() && !entry.isRemoteStream }
                ?: entry.sourceUrl.takeIf { it.isNotBlank() }
                ?: return@forEach
            val artistPart = entry.artist.ifBlank { "Unknown" }
            sb.append("#EXTINF:${entry.durationSeconds},$artistPart - ${entry.title}\n")
            sb.append("$target\n")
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
