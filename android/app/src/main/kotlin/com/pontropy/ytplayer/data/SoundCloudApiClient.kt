package com.pontropy.ytplayer.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.roundToInt

/**
 * SoundCloud public v2 API client (modeled cleanly on LieMusic / yt-tui desktop backend):
 * dynamically scrapes a valid `client_id` from SoundCloud JS chunks, searches tracks,
 * and resolves direct progressive MP3 transcoding stream URLs with zero Python overhead.
 */
object SoundCloudApiClient {
    private const val FALLBACK_CLIENT_ID = "2yeWkbX88QhTzS3OtZp8cLGaJRrOAWwF"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val scriptUrlRegex = Regex("""https://a-v2\.sndcdn\.com/assets/[^"'\s]+\.js""")
    private val clientIdRegex = Regex("""client_id\s*:\s*"([a-zA-Z0-9]{20,40})"""")
    private val trackIdRegex = Regex("""^sc_(\d+)$""")
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedClientId: String? = null

    fun getClientId(forceRefresh: Boolean = false): String {
        if (!forceRefresh) {
            cachedClientId?.let { return it }
        }
        val html = httpGet("https://soundcloud.com", timeoutMs = 10_000).orEmpty()
        if (html.isNotBlank()) {
            val scripts = scriptUrlRegex.findAll(html).map { it.value }.toList()
            for (scriptUrl in scripts.asReversed().take(6)) {
                val js = httpGet(scriptUrl, timeoutMs = 8_000).orEmpty()
                val match = clientIdRegex.find(js)
                if (match != null) {
                    val cid = match.groupValues[1]
                    cachedClientId = cid
                    return cid
                }
            }
        }
        return FALLBACK_CLIENT_ID
    }

    fun searchTracks(query: String, limit: Int = 25): List<SearchResultEntry> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()

        var cid = getClientId(forceRefresh = false)
        repeat(2) { attempt ->
            val url = "https://api-v2.soundcloud.com/search/tracks" +
                "?q=${URLEncoder.encode(cleaned, "UTF-8")}" +
                "&client_id=${URLEncoder.encode(cid, "UTF-8")}" +
                "&limit=$limit"
            val (code, body) = httpGetWithCode(url, timeoutMs = 12_000)
            if ((code == 401 || code == 403) && attempt == 0) {
                cid = getClientId(forceRefresh = true)
                return@repeat
            }
            if (code !in 200..299 || body.isBlank()) {
                error("SoundCloud HTTP $code")
            }
            return parseCollectionJson(body)
        }
        return emptyList()
    }

    fun resolveDirectStreamBundle(
        entryUrl: String,
        trackId: String,
        streamHint: String?,
    ): ResolvedStreamBundle? {
        var cid = getClientId(forceRefresh = false)

        // 1. Direct progressive transcoding URL cached during search
        if (!streamHint.isNullOrBlank() && streamHint.startsWith("sc_transcoding:")) {
            val tcUrl = streamHint.removePrefix("sc_transcoding:")
            val (nextCid, direct) = fetchMediaUrl(tcUrl, cid)
            cid = nextCid
            direct?.let {
                return ResolvedStreamBundle(
                    streamUrl = it,
                    userAgent = USER_AGENT,
                )
            }
        }

        // 2. Numeric track ID lookup on SoundCloud v2 API
        val numericId = trackIdRegex.find(trackId)?.groupValues?.getOrNull(1)
        if (!numericId.isNullOrBlank()) {
            val (nextCid, raw) = fetchWithClientRetry(cid, 10_000) { c ->
                "https://api-v2.soundcloud.com/tracks/$numericId?client_id=${URLEncoder.encode(c, "UTF-8")}"
            }
            cid = nextCid
            if (!raw.isNullOrBlank()) {
                pickTranscodingUrlFromTrackJson(raw)?.let { tcUrl ->
                    val (mediaCid, direct) = fetchMediaUrl(tcUrl, cid)
                    cid = mediaCid
                    direct?.let {
                        return ResolvedStreamBundle(
                            streamUrl = it,
                            userAgent = USER_AGENT,
                        )
                    }
                }
            }
        }

        // 3. Resolve permalink URL
        if (entryUrl.startsWith("http", ignoreCase = true)) {
            val (nextCid, raw) = fetchWithClientRetry(cid, 10_000) { c ->
                "https://api-v2.soundcloud.com/resolve" +
                    "?url=${URLEncoder.encode(entryUrl, "UTF-8")}" +
                    "&client_id=${URLEncoder.encode(c, "UTF-8")}"
            }
            cid = nextCid
            if (!raw.isNullOrBlank()) {
                pickTranscodingUrlFromTrackJson(raw)?.let { tcUrl ->
                    val (_, direct) = fetchMediaUrl(tcUrl, cid)
                    direct?.let {
                        return ResolvedStreamBundle(
                            streamUrl = it,
                            userAgent = USER_AGENT,
                        )
                    }
                }
            }
        }
        return null
    }

    fun parseCollectionJson(rawJson: String): List<SearchResultEntry> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return emptyList()
        val collection = root["collection"] as? JsonArray ?: return emptyList()
        val out = mutableListOf<SearchResultEntry>()

        for (elem in collection) {
            val item = elem as? JsonObject ?: continue
            val permalink = item.optStr("permalink_url")?.trim().orEmpty()
            val title = item.optStr("title")?.trim().orEmpty()
            if (permalink.isEmpty() || title.isEmpty()) continue

            val idVal = item["id"]?.jsonPrimitive?.longOrNull ?: 0L
            val policy = item.optStr("policy").orEmpty().uppercase()
            if (policy == "BLOCK") continue
            val openTranscoding = pickProgressiveTranscodingUrl(item) ?: continue

            val userObj = item["user"] as? JsonObject
            val artist = (userObj?.optStr("username") ?: userObj?.optStr("permalink") ?: "SoundCloud").trim()

            val durMs = item["duration"]?.jsonPrimitive?.longOrNull
                ?: item["full_duration"]?.jsonPrimitive?.longOrNull
                ?: 0L
            val durSec = (durMs / 1000L).toInt().coerceAtLeast(0)

            val rawThumb = item.optStr("artwork_url") ?: userObj?.optStr("avatar_url")
            val thumb = rawThumb?.replace("-large.", "-t500x500.")

            val plays = item["playback_count"]?.jsonPrimitive?.longOrNull ?: 0L
            val playsText = formatPlays(plays)
            val streamHint = "sc_transcoding:$openTranscoding"

            out.add(
                SearchResultEntry(
                    id = "sc_$idVal",
                    url = permalink,
                    title = title,
                    artist = artist,
                    album = "SoundCloud",
                    durationSeconds = durSec,
                    thumbnailUrl = thumb,
                    viewCountText = playsText,
                    publishedAgo = "SoundCloud",
                    isMusic = true,
                    source = MediaPlatform.SOUNDCLOUD,
                    streamHint = streamHint,
                )
            )
        }
        return out
    }

    private fun pickTranscodingUrlFromTrackJson(rawJson: String): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        return pickProgressiveTranscodingUrl(root)
    }

    private fun pickProgressiveTranscodingUrl(trackObj: JsonObject): String? {
        val media = trackObj["media"] as? JsonObject ?: return null
        val transcodings = media["transcodings"] as? JsonArray ?: return null
        var progressiveUrl: String? = null
        var openHlsUrl: String? = null
        for (tElem in transcodings) {
            val t = tElem as? JsonObject ?: continue
            val url = t.optStr("url")?.takeIf { it.startsWith("http") } ?: continue
            val isSnipped = runCatching { t["snipped"]?.jsonPrimitive?.contentOrNull == "true" }.getOrDefault(false)
            if (isSnipped) continue
            val proto = (t["format"] as? JsonObject)?.optStr("protocol").orEmpty().lowercase()
            if ("encrypted" in proto || "drm" in proto) continue
            if (proto == "progressive") {
                progressiveUrl = url
                break
            } else if (proto == "hls" && openHlsUrl == null) {
                openHlsUrl = url
            }
        }
        return progressiveUrl ?: openHlsUrl
    }

    private fun fetchMediaUrl(transcodingUrl: String, clientId: String): Pair<String, String?> {
        val sep = if ('?' in transcodingUrl) "&" else "?"
        val (nextCid, raw) = fetchWithClientRetry(clientId, 8_000) { cid ->
            "${transcodingUrl}${sep}client_id=${URLEncoder.encode(cid, "UTF-8")}"
        }
        if (raw.isNullOrBlank()) return nextCid to null
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        val url = obj?.optStr("url")?.takeIf { it.startsWith("http") && ".m3u8" !in it }
        return nextCid to url
    }

    private fun fetchWithClientRetry(
        clientId: String,
        timeoutMs: Int,
        buildUrl: (String) -> String,
    ): Pair<String, String?> {
        var cid = clientId
        repeat(2) { attempt ->
            val (code, body) = httpGetWithCode(buildUrl(cid), timeoutMs = timeoutMs)
            if ((code == 401 || code == 403) && attempt == 0) {
                cid = getClientId(forceRefresh = true)
                return@repeat
            }
            return cid to if (code in 200..299 && body.isNotBlank()) body else null
        }
        return cid to null
    }

    private fun formatPlays(plays: Long): String = when {
        plays <= 0L -> ""
        plays >= 1_000_000L -> "${((plays / 100_000.0).roundToInt() / 10.0)}M просл."
        plays >= 1_000L -> "${plays / 1_000L}K просл."
        else -> "$plays просл."
    }

    private fun JsonObject.optStr(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun httpGet(urlString: String, timeoutMs: Int): String? {
        val (code, body) = httpGetWithCode(urlString, timeoutMs)
        return if (code in 200..299) body else null
    }

    private fun httpGetWithCode(urlString: String, timeoutMs: Int): Pair<Int, String> {
        return try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json, text/html, */*")
            }
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                code to text
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
            0 to ""
        }
    }
}
