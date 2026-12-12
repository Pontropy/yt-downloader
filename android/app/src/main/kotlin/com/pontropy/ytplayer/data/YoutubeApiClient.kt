package com.pontropy.ytplayer.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

object SubscriptionDiff {
    fun findNewVideosSince(
        latestVideos: List<SearchResultEntry>,
        lastSeenVideoId: String?,
        maxItems: Int = 3,
    ): List<SearchResultEntry> {
        if (latestVideos.isEmpty() || lastSeenVideoId.isNullOrBlank()) return emptyList()
        val collected = mutableListOf<SearchResultEntry>()
        for (video in latestVideos) {
            if (video.id == lastSeenVideoId) break
            collected.add(video)
            if (collected.size >= maxItems) break
        }
        return collected
    }
}

object YoutubeApiClient {
    const val CHANNEL_SEARCH_PARAMS = "EgIQAg=="
    const val CHANNEL_SEARCH_SP = "EgIQAg%3D%3D"
    const val DEFAULT_CHANNEL_VIDEOS_PARAMS = "EgZ2aWRlb3PyBgQKAjoA"
    private const val YOUTUBE_WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @Volatile
    var cookiesFileProvider: (() -> File?)? = null

    @Volatile
    private var cachedCookieSig: String = ""
    @Volatile
    private var cachedCookieHeader: String = "SOCS=CAI"

    private fun resolveCookieHeader(): String {
        val f = cookiesFileProvider?.invoke()
        if (f == null || !f.isFile) {
            cachedCookieSig = ""
            cachedCookieHeader = "SOCS=CAI"
            return "SOCS=CAI"
        }
        val sig = "${f.absolutePath}|${f.lastModified()}|${f.length()}"
        if (sig == cachedCookieSig) return cachedCookieHeader
        val parsed = CookiesParser.parseNetscapeCookiesHeader(f).ifBlank { "SOCS=CAI" }
        cachedCookieSig = sig
        cachedCookieHeader = parsed
        return parsed
    }

    fun cleanPotokSeedQuery(artist: String, title: String): String {
        val junkArtists = setOf(
            "локальная медиатека",
            "загружено с youtube",
            "загружено с soundcloud",
            "unknown artist",
            "unknown",
            "various artists",
            "none",
        )
        var cleanArtist = artist.trim()
        if (cleanArtist.lowercase(Locale.ROOT) in junkArtists) {
            cleanArtist = ""
        }
        var cleanTitle = title.trim()
            .replace(Regex("""\[(?=[^]]*\d)(?=[^]]*[A-Za-z])[A-Za-z0-9_-]{10,12}\]"""), "")
            .replace(Regex("""(?i)\((?:official\s*(?:music\s*)?video|official\s*audio|lyric\s*video|lyrics|audio|hd|4k|visualizer|explicit|clean|feat\.?\s+[^)]+|ft\.?\s+[^)]+)\)"""), "")
            .replace(Regex("""(?i)\[(?:official\s*(?:music\s*)?video|official\s*audio|lyrics|hd|4k|explicit|feat\.?\s+[^]]+|ft\.?\s+[^]]+)\]"""), "")
            .replace(Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+[^(-]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '|')
        if (cleanArtist.isNotEmpty() && cleanTitle.startsWith("$cleanArtist - ", ignoreCase = true)) {
            cleanTitle = cleanTitle.substring(cleanArtist.length + 3).trim()
        }
        if (cleanTitle.length > 72) {
            cleanTitle = cleanTitle.take(72).trim()
        }
        return if (cleanArtist.isNotEmpty()) "$cleanArtist $cleanTitle".trim() else cleanTitle
    }

    fun pickBestPotokCandidate(
        candidates: List<SearchResultEntry>,
        query: String,
    ): SearchResultEntry? {
        if (candidates.isEmpty()) return null
        val tokens = query.lowercase(Locale.ROOT)
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 }
        return candidates.maxByOrNull { item ->
            val hay = "${item.artist} ${item.title}".lowercase(Locale.ROOT)
            val hayWords = hay.split(Regex("""[^\p{L}\p{N}]+""")).toSet()
            var score = tokens.count { tok ->
                if (tok.length <= 3) tok in hayWords else tok in hay
            } * 10
            if (item.source == MediaPlatform.YOUTUBE_MUSIC) score += 6
            if (item.durationSeconds in 75..480) score += 8
            else if (item.durationSeconds in 30..74 || item.durationSeconds in 481..720) score += 2
            else if (item.durationSeconds > 900) score -= 12
            if ("mix" in hay && "remix" !in hay && item.durationSeconds > 720) score -= 10
            if ("cover" in hay && "cover" !in query.lowercase(Locale.ROOT)) score -= 6
            score
        }
    }

    fun testConnection(): Result<String> = runCatching {
        val start = System.currentTimeMillis()
        val conn = (URL("https://music.youtube.com/generate_204").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6_000
            readTimeout = 6_000
            setRequestProperty("User-Agent", YOUTUBE_WEB_USER_AGENT)
            setRequestProperty("Cookie", resolveCookieHeader())
        }
        try {
            val code = conn.responseCode
            val ms = System.currentTimeMillis() - start
            if (code in 200..399) {
                "YouTube Music доступен ($code, ${ms} мс)"
            } else {
                error("HTTP $code (${ms} мс)")
            }
        } finally {
            conn.disconnect()
        }
    }

    fun fetchSearchPage(
        query: String,
        innerTubeParams: String? = null,
        webSp: String? = null,
    ): YoutubeSearchPage {
        val innerTubePage = runCatching {
            val respJson = postInnerTube(
                endpoint = "search",
                payload = buildJsonObject {
                    put("query", query)
                    if (!innerTubeParams.isNullOrBlank()) put("params", innerTubeParams)
                },
            )
            if (respJson.isBlank()) YoutubeSearchPage(emptyList(), emptyList())
            else MetadataJsonParser.parseYoutubeSearchPayloadJson(respJson)
        }.getOrNull()
        if (innerTubePage != null && (innerTubePage.videos.isNotEmpty() || innerTubePage.channels.isNotEmpty())) {
            return innerTubePage
        }
        return runCatching { fetchYoutubeWebSearchPayload(query, webSp) }
            .getOrDefault(YoutubeSearchPage(emptyList(), emptyList()))
    }

    fun fetchChannelProfile(preview: ChannelSearchEntry): ChannelProfile {
        val primaryJson = runCatching {
            postInnerTube(
                endpoint = "browse",
                payload = buildJsonObject {
                    put("browseId", preview.channelId)
                    put("params", DEFAULT_CHANNEL_VIDEOS_PARAMS)
                },
            )
        }.getOrNull().orEmpty()

        var profile = if (primaryJson.isNotBlank()) {
            MetadataJsonParser.parseChannelBrowseJson(primaryJson, preview)
        } else null

        if (profile == null || (profile.latestVideos.isEmpty() && profile.videosTabParams != null)) {
            val altParams = profile?.videosTabParams
            if (!altParams.isNullOrBlank() && altParams != DEFAULT_CHANNEL_VIDEOS_PARAMS) {
                val altJson = runCatching {
                    postInnerTube(
                        endpoint = "browse",
                        payload = buildJsonObject {
                            put("browseId", preview.channelId)
                            put("params", altParams)
                        },
                    )
                }.getOrNull().orEmpty()
                if (altJson.isNotBlank()) {
                    MetadataJsonParser.parseChannelBrowseJson(altJson, preview)?.let { profile = it }
                }
            }
        }

        if (profile == null) {
            val html = fetchYoutubeHtml("https://www.youtube.com/channel/${preview.channelId}/videos?hl=en")
            if (html.isNotBlank()) {
                profile = MetadataJsonParser.parseChannelBrowseHtml(html, preview)
            }
        }

        return profile ?: error("Не удалось получить данные канала")
    }

    fun fetchChannelPopularVideos(token: String, channelTitle: String): List<SearchResultEntry> {
        val respJson = postInnerTube(
            endpoint = "browse",
            payload = buildJsonObject { put("continuation", token) },
        )
        if (respJson.isBlank()) return emptyList()
        return MetadataJsonParser.parseYoutubeSearchJson(
            rawJson = respJson,
            defaultArtist = channelTitle,
            limit = 30,
        )
    }

    fun searchYtMusic(query: String, limit: Int = 25): List<SearchResultEntry> {
        val cleaned = query.trim()
        if (cleaned.isBlank()) return emptyList()
        val respJson = runCatching {
            postYtMusicInnerTube(
                endpoint = "search",
                payload = buildJsonObject {
                    put("query", cleaned)
                    put("params", "EgWKAQIIAWoMEAMQBBAJEAoQBRAV")
                },
            )
        }.getOrNull().orEmpty()
        if (respJson.isBlank()) return emptyList()
        return MetadataJsonParser.parseYtMusicInnerTubeJson(respJson, limit = limit)
    }

    fun fetchYtMusicRadio(videoIdOrUrl: String, limit: Int = 20): List<SearchResultEntry> {
        val cleanId = MetadataJsonParser.extractYouTubeVideoId(videoIdOrUrl) ?: return emptyList()
        val radioJson = runCatching {
            postYtMusicInnerTube(
                endpoint = "next",
                payload = buildJsonObject {
                    put("videoId", cleanId)
                    put("playlistId", "RDAMVM$cleanId")
                    put("isAudioOnly", true)
                },
            )
        }.getOrNull().orEmpty()
        val firstPass = if (radioJson.isNotBlank()) {
            MetadataJsonParser.parseYtMusicRadioJson(radioJson, excludeVideoId = cleanId, limit = limit)
        } else {
            emptyList()
        }
        if (firstPass.isNotEmpty()) return firstPass

        val fallbackJson = runCatching {
            postYtMusicInnerTube(
                endpoint = "next",
                payload = buildJsonObject {
                    put("videoId", cleanId)
                    put("isAudioOnly", true)
                },
            )
        }.getOrNull().orEmpty()
        if (fallbackJson.isBlank()) return emptyList()
        return MetadataJsonParser.parseYtMusicRadioJson(fallbackJson, excludeVideoId = cleanId, limit = limit)
    }

    internal fun postYtMusicInnerTube(
        endpoint: String = "search",
        payload: JsonObject,
        hl: String = "ru",
        gl: String = "RU",
    ): String {
        val url = URL("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
        val fullBody = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", "1.20261125.01.00")
                    put("hl", hl)
                    put("gl", gl)
                }
            }
            payload.forEach { (k, v) -> put(k, v) }
        }.toString()
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 9_000
            readTimeout = 9_000
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("User-Agent", YOUTUBE_WEB_USER_AGENT)
            setRequestProperty("Origin", "https://music.youtube.com")
            setRequestProperty("Cookie", resolveCookieHeader())
        }
        return try {
            conn.outputStream.use { it.write(fullBody.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return ""
            conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }

    private fun postInnerTube(endpoint: String, payload: JsonObject): String {
        val url = URL("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false")
        val fullBody = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20261125.00.00")
                    put("hl", "en")
                    put("gl", "US")
                }
            }
            payload.forEach { (k, v) -> put(k, v) }
        }.toString()
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("User-Agent", YOUTUBE_WEB_USER_AGENT)
            setRequestProperty("Cookie", resolveCookieHeader())
        }
        return try {
            conn.outputStream.use { it.write(fullBody.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return ""
            conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchYoutubeWebSearchPayload(query: String, sp: String? = null): YoutubeSearchPage {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val spSuffix = if (!sp.isNullOrBlank()) "&sp=$sp" else ""
        val html = fetchYoutubeHtml("https://www.youtube.com/results?search_query=$encoded&hl=en$spSuffix")
        return if (html.isBlank()) YoutubeSearchPage(emptyList(), emptyList())
        else MetadataJsonParser.parseYoutubeWebSearchPayloadHtml(html)
    }

    private fun fetchYoutubeHtml(urlString: String): String {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", YOUTUBE_WEB_USER_AGENT)
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            setRequestProperty("Cookie", resolveCookieHeader())
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }
}
