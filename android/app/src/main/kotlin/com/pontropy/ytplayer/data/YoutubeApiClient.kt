package com.pontropy.ytplayer.data

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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
            setRequestProperty("Cookie", "SOCS=CAI")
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
            setRequestProperty("Cookie", "SOCS=CAI")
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
            setRequestProperty("Cookie", "SOCS=CAI")
        }
        return try {
            if (conn.responseCode !in 200..299) return ""
            conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        } finally {
            conn.disconnect()
        }
    }
}
