package com.pontropy.ytplayer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class LyricLine(
    val timeMs: Long,
    val text: String,
)

data class LyricsResult(
    val source: String,
    val synced: Boolean,
    val lines: List<LyricLine>,
    val plainText: String,
    val rawLrc: String?,
    val lrcPath: String?,
    val savedToFile: Boolean,
    val trackName: String,
    val artistName: String,
)

@Serializable
private data class LrcLibApiRecord(
    val trackName: String? = null,
    val artistName: String? = null,
    val duration: Double? = null,
    val plainLyrics: String? = null,
    val syncedLyrics: String? = null,
)

object LyricsClient {

    private val json = Json { ignoreUnknownKeys = true }
    private val tagRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val offsetRegex = Regex("""^\[offset:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    private val bracketNoiseRegex = Regex(
        """\s*[\(\[](?:official\s*(?:music\s*)?(?:video|audio|lyric\s*video|visualizer)|lyrics?|audio|hd|4k|explicit|remastered(?:\s+\d{4})?|clip|клип|премьера)[^\)\]]*[\)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val featRegex = Regex(
        """\s*(?:[\(\[]\s*(?:feat|ft)\.?\s+[^\)\]]*[\)\]]|\b(?:feat|ft)\.?\s+[^\-]+$)""",
        RegexOption.IGNORE_CASE,
    )

    fun lrcSidecarForAudio(audioFile: File): File {
        val parent = audioFile.parentFile ?: return File("${audioFile.absolutePath}.lrc")
        return File(parent, "${audioFile.nameWithoutExtension}.lrc")
    }

    fun formatLrcTimestamp(timeMs: Long): String {
        val safe = timeMs.coerceAtLeast(0L)
        val mins = (safe / 60_000L)
        val secs = (safe % 60_000L) / 1_000L
        val centis = (safe % 1_000L) / 10L
        return "[%02d:%02d.%02d]".format(java.util.Locale.US, mins, secs, centis)
    }

    fun parseLrc(raw: String): List<LyricLine> {
        var offsetMs = 0L
        val parsed = ArrayList<LyricLine>()

        for (rawLine in raw.lines()) {
            val line = rawLine.trim().removePrefix("\uFEFF")
            if (line.isBlank()) continue
            val offMatch = offsetRegex.matchEntire(line)
            if (offMatch != null) {
                offsetMs = offMatch.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            val tags = tagRegex.findAll(line).toList()
            if (tags.isEmpty()) continue
            val text = tagRegex.replace(line, "").trim()
            for (cap in tags) {
                val mins = cap.groupValues[1].toLongOrNull() ?: 0L
                val secs = cap.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = cap.groupValues[3]
                val msPart = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val timeMs = (mins * 60_000L + secs * 1_000L + msPart - offsetMs).coerceAtLeast(0L)
                parsed.add(LyricLine(timeMs = timeMs, text = text))
            }
        }
        return parsed.sortedBy { it.timeMs }
    }

    fun toSubtitleCues(lines: List<LyricLine>): List<SubtitleCue> {
        if (lines.isEmpty()) return emptyList()
        return lines.mapIndexed { idx, line ->
            val nextStart = lines.getOrNull(idx + 1)?.timeMs
            val endMs = if (nextStart != null && nextStart > line.timeMs) {
                nextStart - 1L
            } else {
                line.timeMs + 5_000L
            }
            SubtitleCue(
                startMs = line.timeMs,
                endMs = endMs.coerceAtLeast(line.timeMs + 400L),
                text = line.text.ifBlank { "♪" },
            )
        }
    }

    fun normalizeTrackQuery(rawTitle: String, rawArtist: String): Pair<String, String> {
        var title = bracketNoiseRegex.replace(rawTitle.trim(), "").trim()
        title = featRegex.replace(title, "").trim()

        var artist = rawArtist.trim()
        if (artist.equals("Локальная медиатека", ignoreCase = true) ||
            artist.equals("YouTube Music", ignoreCase = true) ||
            artist.equals("SoundCloud", ignoreCase = true) ||
            artist.equals("Spotify", ignoreCase = true)
        ) {
            artist = ""
        }
        if (artist.endsWith(" - Topic")) {
            artist = artist.removeSuffix(" - Topic").trim()
        }
        if (artist.endsWith("VEVO") && artist.length > 4) {
            artist = artist.removeSuffix("VEVO").trim()
        }

        if (artist.isBlank()) {
            val parts = title.split(" - ", limit = 2)
            if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
                artist = parts[0].trim()
                title = parts[1].trim()
            }
        }
        return title to artist
    }

    fun parseLocalLrc(
        raw: String,
        lrcPath: String,
        fallbackTitle: String = "",
        fallbackArtist: String = "",
    ): LyricsResult? {
        if (raw.isBlank()) return null
        val synced = parseLrc(raw)
        return if (synced.isNotEmpty()) {
            val plain = synced.mapNotNull { it.text.takeIf(String::isNotBlank) }.joinToString("\n")
            LyricsResult(
                source = "local",
                synced = true,
                lines = synced,
                plainText = plain,
                rawLrc = raw,
                lrcPath = lrcPath,
                savedToFile = true,
                trackName = fallbackTitle,
                artistName = fallbackArtist,
            )
        } else {
            val metaTagRegex = Regex("""^\[(?:ar|ti|al|au|by|offset|length|re|ve):[^]]*]$""", RegexOption.IGNORE_CASE)
            val plainLines = raw.lines()
                .map(String::trim)
                .filter { it.isNotBlank() && !metaTagRegex.matches(it) }
                .map { LyricLine(0L, it) }
            if (plainLines.isEmpty()) return null
            LyricsResult(
                source = "local",
                synced = false,
                lines = plainLines,
                plainText = plainLines.joinToString("\n") { it.text },
                rawLrc = null,
                lrcPath = lrcPath,
                savedToFile = true,
                trackName = fallbackTitle,
                artistName = fallbackArtist,
            )
        }
    }

    fun readLocalLrc(audioFile: File, fallbackTitle: String = "", fallbackArtist: String = ""): LyricsResult? {
        val sidecar = lrcSidecarForAudio(audioFile)
        if (!sidecar.isFile) return null
        val bytes = runCatching { sidecar.readBytes() }.getOrNull() ?: return null
        val raw = bytes.toString(Charsets.UTF_8)
        return parseLocalLrc(
            raw = raw,
            lrcPath = sidecar.absolutePath,
            fallbackTitle = fallbackTitle.ifBlank { audioFile.nameWithoutExtension },
            fallbackArtist = fallbackArtist,
        )
    }

    fun saveLocalLrc(audioFile: File, content: String): File {
        val sidecar = lrcSidecarForAudio(audioFile)
        sidecar.parentFile?.mkdirs()
        sidecar.writeText(content, Charsets.UTF_8)
        return sidecar
    }

    suspend fun resolveForTrack(
        title: String,
        artist: String,
        album: String = "",
        durationSeconds: Int = 0,
        localAudioFile: File? = null,
        saveToFile: Boolean = false,
        forceRefresh: Boolean = false,
    ): Result<LyricsResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (!forceRefresh && localAudioFile != null) {
                readLocalLrc(localAudioFile, title, artist)?.let { return@runCatching it }
            }

            val fetched = fetchFromLrclib(title, artist, album, durationSeconds)
            if (saveToFile && localAudioFile != null && localAudioFile.isFile) {
                val payload = fetched.rawLrc ?: fetched.plainText
                val saved = saveLocalLrc(localAudioFile, payload)
                fetched.copy(lrcPath = saved.absolutePath, savedToFile = true)
            } else {
                fetched
            }
        }
    }

    private fun fetchFromLrclib(
        rawTitle: String,
        rawArtist: String,
        album: String,
        durationSeconds: Int,
    ): LyricsResult {
        val (title, artist) = normalizeTrackQuery(rawTitle, rawArtist)
        if (title.isBlank()) error("Недостаточно данных о треке для поиска текста")

        var best: LrcLibApiRecord? = null
        if (artist.isNotBlank()) {
            val urlStr = buildString {
                append("https://lrclib.net/api/get?track_name=")
                append(URLEncoder.encode(title, "UTF-8"))
                append("&artist_name=")
                append(URLEncoder.encode(artist, "UTF-8"))
                if (album.isNotBlank()) {
                    append("&album_name=").append(URLEncoder.encode(album.trim(), "UTF-8"))
                }
                if (durationSeconds > 0) {
                    append("&duration=").append(durationSeconds)
                }
            }
            val body = httpGetJson(urlStr)
            if (body != null) {
                val rec = runCatching { json.decodeFromString<LrcLibApiRecord>(body) }.getOrNull()
                if (rec != null && (!rec.syncedLyrics.isNullOrBlank() || !rec.plainLyrics.isNullOrBlank())) {
                    best = rec
                }
            }
        }

        if (best == null || best.syncedLyrics.isNullOrBlank()) {
            val q = if (artist.isBlank()) title else "$artist $title"
            val searchUrl = "https://lrclib.net/api/search?q=${URLEncoder.encode(q, "UTF-8")}"
            val searchBody = httpGetJson(searchUrl)
            if (searchBody != null) {
                val list = runCatching { json.decodeFromString<List<LrcLibApiRecord>>(searchBody) }.getOrDefault(emptyList())
                val candidate = list
                    .map { it to scoreCandidate(it, title, artist, durationSeconds) }
                    .filter { it.second > 10 }
                    .maxByOrNull { it.second }
                    ?.first
                if (candidate != null && (best == null || !candidate.syncedLyrics.isNullOrBlank())) {
                    best = candidate
                }
            }
        }

        val rec = best ?: error("Текст для «$title» на LRCLIB не найден")
        val rawSynced = rec.syncedLyrics.orEmpty()
        val rawPlain = rec.plainLyrics.orEmpty()
        val parsed = parseLrc(rawSynced)

        return if (parsed.isNotEmpty()) {
            val plain = rawPlain.trim().ifBlank {
                parsed.mapNotNull { it.text.takeIf(String::isNotBlank) }.joinToString("\n")
            }
            LyricsResult(
                source = "lrclib",
                synced = true,
                lines = parsed,
                plainText = plain,
                rawLrc = rawSynced,
                lrcPath = null,
                savedToFile = false,
                trackName = rec.trackName ?: title,
                artistName = rec.artistName ?: artist,
            )
        } else {
            val plainLines = rawPlain.lines().map(String::trim).filter(String::isNotBlank).map { LyricLine(0L, it) }
            if (plainLines.isEmpty()) error("Текст песни пуст")
            LyricsResult(
                source = "lrclib",
                synced = false,
                lines = plainLines,
                plainText = rawPlain.trim(),
                rawLrc = null,
                lrcPath = null,
                savedToFile = false,
                trackName = rec.trackName ?: title,
                artistName = rec.artistName ?: artist,
            )
        }
    }

    private fun tokenSet(s: String): Set<String> =
        s.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{Nd}]+"))
            .filter { it.length >= 2 }
            .toSet()

    private fun scoreCandidate(rec: LrcLibApiRecord, targetTitle: String, targetArtist: String, durSec: Int): Int {
        val hasSynced = !rec.syncedLyrics.isNullOrBlank()
        val hasPlain = !rec.plainLyrics.isNullOrBlank()
        if (!hasSynced && !hasPlain) return -10_000

        var score = if (hasSynced) 60 else 15
        val tWant = tokenSet(targetTitle)
        val tHave = tokenSet(rec.trackName.orEmpty())
        if (tWant.isNotEmpty()) {
            val overlap = tWant.intersect(tHave).size
            score += if (overlap == 0) -80 else ((overlap * 45) / tWant.size).coerceAtMost(45)
        }
        val aWant = tokenSet(targetArtist)
        val aHave = tokenSet(rec.artistName.orEmpty())
        if (aWant.isNotEmpty() && aHave.isNotEmpty()) {
            score += if (aWant.intersect(aHave).isEmpty()) -35 else 30
        }
        if (durSec > 0 && rec.duration != null) {
            val diff = kotlin.math.abs(rec.duration - durSec)
            score += when {
                diff <= 3.0 -> 25
                diff <= 10.0 -> 10
                diff > 25.0 -> -35
                else -> 0
            }
        }
        return score
    }

    private fun httpGetJson(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 7_000
                setRequestProperty("User-Agent", "YT-Downloader-Android/0.5.0 (https://github.com/Pontropy/yt-downloader)")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
