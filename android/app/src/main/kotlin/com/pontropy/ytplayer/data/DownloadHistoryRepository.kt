package com.pontropy.ytplayer.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@Serializable
data class DownloadHistoryEntry(
    val id: String = "",
    @SerialName("media_key")
    val mediaKey: String = "",
    val url: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val section: String = "video",
    val quality: String = "max",
    @SerialName("audio")
    val audioCode: String = "",
    @SerialName("file_path")
    val filePath: String = "",
    @SerialName("file_size_bytes")
    val fileSizeBytes: Long = 0L,
    @SerialName("downloaded_epoch")
    val downloadedEpoch: Long = 0L,
    @SerialName("downloaded_label")
    val downloadedLabel: String = "",
)

object MediaKeyNormalizer {
    private val validYtId = Regex("^[A-Za-z0-9_-]{11}$")

    /**
     * Normalizes YouTube, YT Music, Spotify, and SoundCloud URLs to a canonical media key
     * matching the Desktop Rust implementation for deduplication and history sharing.
     */
    fun extractCanonicalMediaKey(
        rawUrl: String,
        title: String? = null,
        artist: String? = null,
    ): String {
        val trimmed = rawUrl.trim()
        if (trimmed.startsWith("spotify-match://")) {
            val t = title.orEmpty().trim().lowercase(Locale.ROOT)
            val a = artist.orEmpty().trim().lowercase(Locale.ROOT)
            if (t.isNotBlank()) return "match:$a|$t"
        }

        val uri = runCatching { URI(trimmed) }.getOrNull()
        val host = uri?.host?.lowercase(Locale.ROOT).orEmpty()
        val pathSegs = uri?.rawPath
            ?.split('/')
            ?.filter { it.isNotBlank() }
            .orEmpty()

        if (uri != null && host.isNotBlank()) {
            if (host == "youtu.be") {
                val id = pathSegs.firstOrNull()?.takeIf { validYtId.matches(it) }
                if (id != null) return "yt:$id"
            }

            if (host == "music.youtube.com" || host == "youtube.com" || host.endsWith(".youtube.com")) {
                val vParam = parseQueryPairs(uri.rawQuery).firstOrNull { it.first == "v" }?.second
                if (vParam != null && validYtId.matches(vParam)) return "yt:$vParam"
                if (pathSegs.size >= 2 && pathSegs[0] in setOf("shorts", "live", "embed", "v")) {
                    val seg = pathSegs[1]
                    if (validYtId.matches(seg)) return "yt:$seg"
                }
            }

            if (host.endsWith("spotify.com") && pathSegs.size >= 2) {
                val idx = if (pathSegs[0].startsWith("intl-") && pathSegs.size >= 3) 1 else 0
                if (idx + 1 < pathSegs.size) {
                    return "sp:${pathSegs[idx]}:${pathSegs[idx + 1]}"
                }
            }

            if (host.endsWith("soundcloud.com") && pathSegs.isNotEmpty()) {
                return "sc:${pathSegs.joinToString("/").lowercase(Locale.ROOT)}"
            }

            val ignoredParams = setOf("si", "pp", "feature", "utm_source", "utm_medium", "utm_campaign")
            val cleanQuery = parseQueryPairs(uri.rawQuery)
                .filterNot { it.first in ignoredParams }
                .joinToString("&") { "${it.first}=${it.second}" }
            val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
            val base = "$scheme://$host${uri.rawPath.orEmpty()}"
            return if (cleanQuery.isBlank()) "url:$base" else "url:$base?$cleanQuery"
        }

        return "raw:${trimmed.lowercase(Locale.ROOT)}"
    }

    fun normalizeQualityId(qualityId: String): String =
        qualityId.trim().lowercase(Locale.ROOT)

    fun normalizeAudioCode(audioCode: String?): String {
        val cleaned = audioCode.orEmpty().trim().lowercase(Locale.ROOT)
        return if (cleaned.isBlank() || cleaned == "orig") AudioLanguages.ORIGINAL else cleaned
    }

    fun sameHistoryVariant(entry: DownloadHistoryEntry, qualityId: String, audioCode: String?): Boolean =
        normalizeQualityId(entry.quality) == normalizeQualityId(qualityId) &&
            normalizeAudioCode(entry.audioCode) == normalizeAudioCode(audioCode)

    private fun parseQueryPairs(rawQuery: String?): List<Pair<String, String>> {
        if (rawQuery.isNullOrBlank()) return emptyList()
        return rawQuery.split('&').mapNotNull { part ->
            if (part.isBlank()) return@mapNotNull null
            val idx = part.indexOf('=')
            val k = if (idx >= 0) part.substring(0, idx) else part
            val v = if (idx >= 0) part.substring(idx + 1) else ""
            runCatching {
                URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
            }.getOrDefault(k to v)
        }
    }
}

class DownloadHistoryRepository(
    context: Context?,
    storageDirOverride: File? = null,
) {
    constructor(context: Context) : this(context, null)
    constructor(storageDir: File) : this(null, storageDir)

    private val rootDir: File = storageDirOverride ?: requireNotNull(context).filesDir

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    private val mutex = Mutex()
    private val historyFile = File(rootDir, "download_history.json")

    private val _entries = MutableStateFlow<List<DownloadHistoryEntry>>(emptyList())
    val entries: StateFlow<List<DownloadHistoryEntry>> = _entries.asStateFlow()

    init {
        _entries.value = loadFromDisk()
    }

    private fun loadFromDisk(): List<DownloadHistoryEntry> {
        if (!historyFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<DownloadHistoryEntry>>(historyFile.readText(Charsets.UTF_8))
                .sortedByDescending { it.downloadedEpoch }
                .take(MAX_ENTRIES)
        }.getOrDefault(emptyList())
    }

    private fun saveToDisk(list: List<DownloadHistoryEntry>) {
        val trimmed = list.take(MAX_ENTRIES)
        rootDir.mkdirs()
        val tmp = File(rootDir, "download_history.json.tmp")
        tmp.writeText(json.encodeToString(trimmed), Charsets.UTF_8)
        if (!tmp.renameTo(historyFile)) {
            historyFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
    }

    suspend fun updateMovedPaths(movedMap: Map<String, String>) = withContext(Dispatchers.IO) {
        if (movedMap.isEmpty()) return@withContext
        mutex.withLock {
            var changed = false
            val updated = _entries.value.map { h ->
                val replacement = movedMap[h.filePath]
                if (replacement != null && replacement != h.filePath) {
                    changed = true
                    h.copy(filePath = replacement)
                } else {
                    h
                }
            }
            if (changed) {
                _entries.value = updated
                saveToDisk(updated)
            }
        }
    }

    fun findExistingDuplicate(
        mediaKey: String,
        section: String,
        qualityId: String,
        audioCode: String = AudioLanguages.ORIGINAL,
    ): DownloadHistoryEntry? {
        if (mediaKey.isBlank()) return null
        val normSection = section.trim().lowercase(Locale.ROOT)
        return _entries.value.firstOrNull { entry ->
            entry.mediaKey == mediaKey &&
                entry.section.trim().lowercase(Locale.ROOT) == normSection &&
                MediaKeyNormalizer.sameHistoryVariant(entry, qualityId, audioCode) &&
                entry.filePath.isNotBlank() &&
                File(entry.filePath).isFile
        }
    }

    suspend fun recordCompletedDownload(
        url: String,
        title: String,
        artist: String,
        album: String,
        section: String,
        qualityId: String,
        audioCode: String = AudioLanguages.ORIGINAL,
        file: File,
    ): DownloadHistoryEntry = withContext(Dispatchers.IO) {
        mutex.withLock {
            val mediaKey = MediaKeyNormalizer.extractCanonicalMediaKey(url, title, artist)
            val normAudio = MediaKeyNormalizer.normalizeAudioCode(audioCode)
            val normSection = section.trim().lowercase(Locale.ROOT)
            val nowSec = System.currentTimeMillis() / 1000L
            val label = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date())
            val rec = DownloadHistoryEntry(
                id = "hist_${UUID.randomUUID().toString().take(12)}",
                mediaKey = mediaKey,
                url = url,
                title = title.trim().ifBlank { file.nameWithoutExtension },
                artist = artist.trim(),
                album = album.trim(),
                section = normSection,
                quality = qualityId,
                audioCode = normAudio,
                filePath = file.absolutePath,
                fileSizeBytes = file.length(),
                downloadedEpoch = nowSec,
                downloadedLabel = label,
            )
            // Keep other qualities/formats intact; only replace matching (mediaKey, section, quality, audio) variant.
            val updated = (listOf(rec) + _entries.value.filterNot {
                it.mediaKey == mediaKey &&
                    it.section.trim().lowercase(Locale.ROOT) == normSection &&
                    MediaKeyNormalizer.sameHistoryVariant(it, qualityId, normAudio)
            }).take(MAX_ENTRIES)
            _entries.value = updated
            saveToDisk(updated)
            rec
        }
    }

    suspend fun removeEntry(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val updated = _entries.value.filterNot { it.id == id }
            _entries.value = updated
            saveToDisk(updated)
        }
    }

    /**
     * Clears history records belonging only to [section] without touching any media files on disk.
     */
    suspend fun clearSection(section: String) = withContext(Dispatchers.IO) {
        val targetSection = section.trim().lowercase(Locale.ROOT)
        mutex.withLock {
            val updated = _entries.value.filterNot {
                it.section.trim().lowercase(Locale.ROOT) == targetSection
            }
            _entries.value = updated
            saveToDisk(updated)
        }
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        mutex.withLock {
            _entries.value = emptyList()
            saveToDisk(emptyList())
        }
    }

    suspend fun mergeEntries(incoming: List<DownloadHistoryEntry>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            var added = 0
            val current = _entries.value.toMutableList()
            val seenIds = current.mapNotNull { it.id.takeIf(String::isNotBlank) }.toMutableSet()
            for (item in incoming) {
                if (item.mediaKey.isBlank() || item.url.isBlank()) continue
                val normSection = item.section.trim().lowercase(Locale.ROOT)
                val exists = current.any {
                    it.mediaKey == item.mediaKey &&
                        it.section.trim().lowercase(Locale.ROOT) == normSection &&
                        MediaKeyNormalizer.sameHistoryVariant(it, item.quality, item.audioCode)
                }
                if (!exists) {
                    val safeId = if (item.id.isBlank() || !seenIds.add(item.id)) {
                        var generated: String
                        do {
                            generated = "hist_${UUID.randomUUID().toString().take(12)}"
                        } while (!seenIds.add(generated))
                        generated
                    } else {
                        item.id
                    }
                    current.add(item.copy(id = safeId, section = normSection))
                    added++
                }
            }
            val sorted = current.sortedByDescending { it.downloadedEpoch }.take(MAX_ENTRIES)
            _entries.value = sorted
            saveToDisk(sorted)
            added
        }
    }

    companion object {
        const val MAX_ENTRIES = 2000
    }
}
