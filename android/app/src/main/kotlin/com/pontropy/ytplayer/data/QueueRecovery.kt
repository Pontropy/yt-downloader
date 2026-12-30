package com.pontropy.ytplayer.data

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The queue is private to the installation. Engine tokens, cookies and logs are never stored. */
internal class QueueRecovery(private val dir: File) {
    private val exports = File(dir, "pending-exports.json")
    private val file = File(dir, "pending-v1.json")
    private val json = Json { ignoreUnknownKeys = true }

    fun snapshot(items: List<QueueItem>) = items.mapNotNull { item ->
        if (item.status == QueueItemStatus.EXPORT_FAILED && item.savedInternally &&
            item.pendingExportEntryIds.isNotEmpty() && item.id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) {
            val pending = item.pendingExportEntryIds.distinct().filter { it in item.savedEntryIds }
            if (pending.isEmpty()) return@mapNotNull null
            return@mapNotNull QueueItem(id = item.id, url = "", title = item.title, quality = item.quality,
                audioCode = item.audioCode, section = item.section, status = QueueItemStatus.EXPORT_FAILED,
                stageLabel = "Ожидает экспорта", savedInternally = true, savedEntryIds = item.savedEntryIds,
                pendingExportEntryIds = pending, errorMessage = "Повторите экспорт сохранённых файлов",
                warningMessage = item.warningMessage, pendingLyricsPath = item.pendingLyricsPath)
        }
        if (item.status == QueueItemStatus.DONE && item.savedInternally &&
            !item.pendingLyricsPath.isNullOrBlank() && item.savedEntryIds.isNotEmpty() &&
            item.id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) {
            return@mapNotNull QueueItem(id = item.id, url = "", title = item.title, quality = item.quality,
                audioCode = item.audioCode, section = item.section, status = QueueItemStatus.DONE,
                stageLabel = "Сохранено в приложении", savedInternally = true, savedEntryIds = item.savedEntryIds,
                warningMessage = item.warningMessage, pendingLyricsPath = item.pendingLyricsPath)
        }
        if (item.status !in setOf(QueueItemStatus.PENDING, QueueItemStatus.DOWNLOADING, QueueItemStatus.ERROR)) return@mapNotNull null
        if (!persistent(item)) return@mapNotNull null
        item.copy(status = QueueItemStatus.ERROR, stageLabel = "Прервано · можно продолжить",
            errorMessage = null, progressPercent = null, warningMessage = null, thumbnailUrl = null,
            pendingLyricsPath = null, pendingExportEntryIds = emptyList(), savedEntryIds = emptyList())
    }

    private fun persistent(q: QueueItem): Boolean {
        if (!q.id.matches(Regex("[a-zA-Z0-9_-]{1,80}")) || q.savedInternally || q.savedEntryIds.isNotEmpty()) return false
        if (q.url.startsWith("spotify-match://")) return true
        val uri = runCatching { java.net.URI(q.url) }.getOrNull() ?: return false
        return uri.scheme in listOf("https", "http") && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            !Regex("""(?i)(?:[?&])(?:sig|signature|token|key|auth|access_token|secret_token|x-amz-signature)=""").containsMatchIn(q.url)
    }

    private fun readRows(source: File): List<QueueItem> = runCatching {
        if (!source.isFile || source.length() > 16L * 1024 * 1024) return emptyList()
        snapshot(json.decodeFromString<List<QueueItem>>(source.readText()))
    }.getOrDefault(emptyList())

    fun load(): List<QueueItem> = (readRows(exports) + readRows(file)).distinctBy { it.id }

    fun store(items: List<QueueItem>) {
        dir.mkdirs()
        val (pending, downloads) = snapshot(items).partition {
            it.status == QueueItemStatus.EXPORT_FAILED ||
                (it.status == QueueItemStatus.DONE && !it.pendingLyricsPath.isNullOrBlank())
        }
        writeRows(exports, pending)
        writeRows(file, downloads)
    }

    private fun writeRows(file: File, items: List<QueueItem>) {
        val tmp = File(dir, file.name + ".new")
        val data = json.encodeToString(items).toByteArray()
        tmp.outputStream().use { out -> out.write(data); out.fd.sync() }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

/** Unique attempts keep cancellation isolated. Move only resumable parts, never finished media. */
internal object DownloadParts {
    private fun isPart(f: File) = f.isFile && !Files.isSymbolicLink(f.toPath()) &&
        (f.name.endsWith(".part") || f.name.endsWith(".ytdl") || ".part-Frag" in f.name)

    fun resume(cache: File, id: String, stage: File, activeDirs: Set<File> = emptySet()) {
        if (!id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) return
        val prefix = "dl_"+id+"_"
        val stageCanon = runCatching { stage.canonicalFile }.getOrDefault(stage.absoluteFile)
        val activeCanon = activeDirs.map { runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile) }.toSet()
        val previous = cache.listFiles()?.filter {
            val canon = runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile)
            it.name.startsWith(prefix) &&
                canon != stageCanon &&
                canon !in activeCanon &&
                it.name.removePrefix(prefix).matches(Regex("[a-f0-9]{8}")) &&
                it.isDirectory &&
                !Files.isSymbolicLink(it.toPath())
        }?.maxByOrNull { it.lastModified() } ?: return
        previous.listFiles()?.filter(::isPart)?.forEach { it.renameTo(File(stage, it.name)) }
        cleanup(previous)
    }

    // When both private backup locations are unavailable this may be the only copy (including nested dirs).
    private fun cleanupDir(dir: File, keepParts: Boolean): Boolean {
        if (!dir.exists()) return false
        if (Files.isSymbolicLink(dir.toPath())) {
            dir.delete()
            return false
        }
        if (!dir.isDirectory) {
            val keep = dir.extension.equals("lrc", true) || (keepParts && isPart(dir))
            if (!keep) dir.delete()
            return keep && dir.exists()
        }
        var keptAny = false
        for (child in dir.listFiles().orEmpty()) {
            if (Files.isSymbolicLink(child.toPath())) {
                child.delete()
            } else if (child.isDirectory) {
                if (cleanupDir(child, keepParts)) keptAny = true
            } else {
                val keep = child.extension.equals("lrc", true) || (keepParts && isPart(child))
                if (keep && child.exists()) keptAny = true else child.delete()
            }
        }
        if (!keptAny) dir.delete()
        return keptAny
    }

    fun cleanup(stage: File) {
        cleanupDir(stage, keepParts = false)
    }

    fun retain(stage: File) {
        cleanupDir(stage, keepParts = true)
    }
    fun clear(cache: File, id: String, activeDirs: Set<File> = emptySet()) {
        if (!id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) return
        val prefix = "dl_"+id+"_"
        val activeCanon = activeDirs.map { runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile) }.toSet()
        cache.listFiles()?.filter {
            val canon = runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile)
            it.name.startsWith(prefix) &&
                canon !in activeCanon &&
                it.name.removePrefix(prefix).matches(Regex("[a-f0-9]{8}")) &&
                !Files.isSymbolicLink(it.toPath())
        }?.forEach { cleanup(it) }
    }
}
