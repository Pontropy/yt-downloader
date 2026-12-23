package com.pontropy.ytplayer.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

data class SpotifyTarget(
    val kind: String, // "track" | "album" | "playlist"
    val id: String,
)

data class SpotifyCollection(
    val kind: String,
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val tracks: List<SearchResultEntry>,
)

/**
 * Resolves Spotify track/album/playlist links via public Embed + oEmbed pages, searches official
 * catalog metadata, and matches full-length audio streams on YouTube Music / SoundCloud.
 */
object SpotifyApiClient {
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val spotifyUrlRegex = Regex(
        """(?:open|play)\.spotify\.com/(?:intl-[a-z-]+/)?(track|album|playlist|artist)/([A-Za-z0-9]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val spotifyShortRegex = Regex(
        """https?://spotify\.link/[A-Za-z0-9_-]+""",
        RegexOption.IGNORE_CASE,
    )
    private val spotifyUriRegex = Regex(
        """spotify:(track|album|playlist|artist):([A-Za-z0-9]+)""",
        RegexOption.IGNORE_CASE,
    )
    private val nextDataRegex = Regex(
        """<script[^>]*id="__NEXT_DATA__"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val json = Json { ignoreUnknownKeys = true }

    fun parseSpotifyTarget(rawUrl: String): SpotifyTarget? {
        val cleaned = rawUrl.trim()
        spotifyUrlRegex.find(cleaned)?.let { m ->
            return SpotifyTarget(m.groupValues[1].lowercase(), m.groupValues[2])
        }
        spotifyUriRegex.find(cleaned)?.let { m ->
            return SpotifyTarget(m.groupValues[1].lowercase(), m.groupValues[2])
        }
        return null
    }

    fun resolveShortSpotifyUrl(rawUrl: String): String {
        val cleaned = rawUrl.trim()
        if (!spotifyShortRegex.containsMatchIn(cleaned)) return cleaned
        var current = cleaned
        repeat(3) {
            val conn = runCatching {
                (URL(current).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    setRequestProperty("User-Agent", USER_AGENT)
                }
            }.getOrNull() ?: return current
            try {
                val code = conn.responseCode
                if (code !in 300..399) return current
                val loc = conn.getHeaderField("Location").orEmpty()
                if (loc.isBlank()) return current
                val next = runCatching { URL(URL(current), loc).toString() }.getOrNull() ?: return current
                val nextHost = runCatching { URL(next).host.lowercase() }.getOrDefault("")
                if (nextHost !in setOf("spotify.link", "open.spotify.com", "play.spotify.com", "spotify.app.link")) {
                    return current
                }
                current = next
                if (parseSpotifyTarget(current) != null) return current
            } catch (_: Throwable) {
                return current
            } finally {
                conn.disconnect()
            }
        }
        return current
    }

    fun fetchCollection(rawUrl: String): SpotifyCollection {
        val resolvedUrl = resolveShortSpotifyUrl(rawUrl)
        val target = parseSpotifyTarget(resolvedUrl)
            ?: error("Некорректная ссылка Spotify (нужен трек, альбом или плейлист)")

        val oembedUrl = "https://open.spotify.com/oembed?url=${
            URLEncoder.encode("https://open.spotify.com/${target.kind}/${target.id}", "UTF-8")
        }"
        val oembedCover = httpGet(oembedUrl, 8_000)?.let { body ->
            runCatching { json.parseToJsonElement(body).jsonObject.optStr("thumbnail_url") }.getOrNull()
        }

        val embedUrl = "https://open.spotify.com/embed/${target.kind}/${target.id}"
        val html = httpGet(embedUrl, 12_000)
            ?: error("Spotify недоступен (возможно требуется VPN)")

        return parseSpotifyEmbedHtml(target.kind, target.id, html, oembedCover)
            ?: error("Не удалось прочитать треки Spotify (${target.kind})")
    }

    fun parseSpotifyEmbedHtml(
        kind: String,
        id: String,
        html: String,
        fallbackCover: String?,
    ): SpotifyCollection? {
        val blob = nextDataRegex.find(html)?.groupValues?.getOrNull(1) ?: return null
        val root = runCatching { json.parseToJsonElement(blob).jsonObject }.getOrNull() ?: return null
        val entity = (((root["props"] as? JsonObject)
            ?.get("pageProps") as? JsonObject)
            ?.get("state") as? JsonObject)
            ?.get("data") as? JsonObject
            ?: return null
        val dataEntity = entity["entity"] as? JsonObject ?: return null

        val colTitle = (dataEntity.optStr("name") ?: dataEntity.optStr("title") ?: "Spotify").trim()
        val cover = extractCoverUrl(dataEntity) ?: fallbackCover

        if (kind == "track") {
            val artists = extractArtistsText(dataEntity)
            val durSec = extractDurationSeconds(dataEntity)
            val trackUrl = "https://open.spotify.com/track/$id"
            val entry = SearchResultEntry(
                id = "sp_$id",
                url = trackUrl,
                title = colTitle,
                artist = artists.ifBlank { "Spotify" },
                album = colTitle,
                durationSeconds = durSec,
                thumbnailUrl = cover,
                viewCountText = "Spotify",
                publishedAgo = "",
                isMusic = true,
                source = MediaPlatform.SPOTIFY,
            )
            return SpotifyCollection(
                kind = kind,
                id = id,
                title = colTitle,
                subtitle = artists,
                thumbnailUrl = cover,
                tracks = listOf(entry),
            )
        }

        val trackList = dataEntity["trackList"] as? JsonArray
            ?: (dataEntity["tracks"] as? JsonObject)?.get("items") as? JsonArray
            ?: JsonArray(emptyList())

        val tracks = mutableListOf<SearchResultEntry>()
        trackList.forEachIndexed { idx, elem ->
            val rawItem = elem as? JsonObject ?: return@forEachIndexed
            val item = (rawItem["track"] as? JsonObject) ?: rawItem
            val title = (item.optStr("title") ?: item.optStr("name"))?.trim().orEmpty()
            if (title.isBlank()) return@forEachIndexed

            val artist = item.optStr("subtitle")
                ?.replace('\u00A0', ' ')
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: extractArtistsText(item)

            val durSec = extractDurationSeconds(item)
            val tid = parseSpotifyTarget(item.optStr("uri").orEmpty())?.id
                ?: item.optStr("uid")
                ?: item.optStr("id")
                ?: "${id}_$idx"
            val trackUrl = if (!item.optStr("uri").isNullOrBlank()) {
                val parsed = parseSpotifyTarget(item.optStr("uri").orEmpty())
                if (parsed != null) "https://open.spotify.com/${parsed.kind}/${parsed.id}"
                else "spotify-match://${URLEncoder.encode("$artist - $title", "UTF-8")}"
            } else {
                "spotify-match://${URLEncoder.encode("$artist - $title", "UTF-8")}"
            }

            tracks.add(
                SearchResultEntry(
                    id = "sp_$tid",
                    url = trackUrl,
                    title = title,
                    artist = artist.ifBlank { "Spotify" },
                    album = colTitle,
                    durationSeconds = durSec,
                    thumbnailUrl = extractCoverUrl(item) ?: cover,
                    viewCountText = "Spotify",
                    publishedAgo = "",
                    isMusic = true,
                    source = MediaPlatform.SPOTIFY,
                )
            )
        }

        return SpotifyCollection(
            kind = kind,
            id = id,
            title = colTitle,
            subtitle = (dataEntity.optStr("subtitle") ?: "").trim(),
            thumbnailUrl = cover,
            tracks = tracks,
        )
    }

    fun searchCatalog(query: String): List<SearchResultEntry> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()
        if (parseSpotifyTarget(cleaned) != null) {
            return fetchCollection(cleaned).tracks
        }

        val url = "https://itunes.apple.com/search" +
            "?term=${URLEncoder.encode(cleaned, "UTF-8")}&media=music&entity=song&limit=25"
        val body = httpGet(url, 10_000) ?: error("Не удалось получить каталог музыки")
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val arr = root["results"] as? JsonArray ?: return emptyList()

        return arr.mapNotNull { elem ->
            val item = elem as? JsonObject ?: return@mapNotNull null
            val tid = item["trackId"]?.jsonPrimitive?.longOrNull ?: 0L
            val title = item.optStr("trackName")?.trim().orEmpty()
            val artist = item.optStr("artistName")?.trim().orEmpty()
            if (tid <= 0L || title.isBlank()) return@mapNotNull null
            val album = item.optStr("collectionName")?.trim().orEmpty().ifBlank { "Spotify / Каталог" }
            val durSec = ((item["trackTimeMillis"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L).toInt().coerceAtLeast(0)
            val cover = item.optStr("artworkUrl100")?.replace("100x100bb", "600x600bb")
            val preview = item.optStr("previewUrl")

            SearchResultEntry(
                id = "cat_$tid",
                url = "spotify-match://${URLEncoder.encode("$artist - $title", "UTF-8")}",
                title = title,
                artist = artist,
                album = album,
                durationSeconds = durSec,
                thumbnailUrl = cover,
                viewCountText = "Spotify / Каталог",
                publishedAgo = "",
                isMusic = true,
                source = MediaPlatform.SPOTIFY,
                streamHint = preview,
            )
        }
    }

    /**
     * Resolves a full audio stream match on YouTube Music (primary) or SoundCloud (fallback).
     */
    fun resolveMatchingAudioSource(
        title: String,
        artist: String,
        expectedDurationSec: Int,
    ): SearchResultEntry {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val query = if (cleanArtist.isBlank() || cleanArtist.equals("Spotify", ignoreCase = true)) {
            cleanTitle
        } else {
            "$cleanArtist - $cleanTitle"
        }

        val ytmCandidates = runCatching { YoutubeApiClient.searchYtMusic(query) }.getOrDefault(emptyList())
        pickBestCandidate(ytmCandidates, cleanTitle, expectedDurationSec)?.let { return it }

        val scCandidates = runCatching { SoundCloudApiClient.searchTracks(query) }.getOrDefault(emptyList())
        pickBestCandidate(scCandidates, cleanTitle, expectedDurationSec)?.let { return it }

        error("Не удалось найти полный аудиопоток для «$query» на YT Music / SoundCloud")
    }

    private fun pickBestCandidate(
        candidates: List<SearchResultEntry>,
        cleanTitle: String,
        expectedDurationSec: Int,
    ): SearchResultEntry? {
        if (candidates.isEmpty()) return null
        val targetLow = cleanTitle.lowercase()
        return candidates.minByOrNull { c ->
            val durPenalty = if (expectedDurationSec > 0 && c.durationSeconds > 0) {
                abs(c.durationSeconds - expectedDurationSec)
            } else {
                15
            }
            val titlePenalty = if (c.title.lowercase().contains(targetLow)) 0 else 40
            durPenalty + titlePenalty
        }
    }

    private fun extractArtistsText(obj: JsonObject): String {
        val artists = obj["artists"] as? JsonArray ?: return ""
        return artists.mapNotNull { (it as? JsonObject)?.optStr("name")?.trim() }
            .filter { it.isNotBlank() }
            .joinToString(", ")
    }

    private fun extractDurationSeconds(obj: JsonObject): Int {
        val ms = obj["duration"]?.jsonPrimitive?.longOrNull
            ?: obj["duration_ms"]?.jsonPrimitive?.longOrNull
            ?: 0L
        return (ms / 1000L).toInt().coerceAtLeast(0)
    }

    private fun extractCoverUrl(obj: JsonObject): String? {
        val sources = ((obj["coverArt"] as? JsonObject)?.get("sources") as? JsonArray)
            ?: ((obj["visualIdentity"] as? JsonObject)?.get("image") as? JsonArray)
            ?: ((obj["albumOfTrack"] as? JsonObject)?.get("coverArt") as? JsonObject)?.get("sources") as? JsonArray
        val fromSources = sources?.lastOrNull()?.let { (it as? JsonObject)?.optStr("url") }
        if (!fromSources.isNullOrBlank()) return fromSources
        return ((obj["images"] as? JsonArray)?.firstOrNull() as? JsonObject)?.optStr("url")
    }

    private fun JsonObject.optStr(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun httpGet(urlString: String, timeoutMs: Int): String? {
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "text/html,application/json,*/*")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
            null
        }
    }
}
