package com.pontropy.ytplayer.data

import android.content.Context
import android.media.MediaMetadataRetriever
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class EngineProcessException(cause: Throwable) : Exception(cause.message, cause)

@kotlinx.serialization.Serializable
enum class QueueItemStatus {
    PENDING,
    DOWNLOADING,
    DONE,
    EXPORT_FAILED,
    ERROR,
    CANCELLED,
}

@kotlinx.serialization.Serializable
data class QueueItem(
    val id: String,
    val url: String,
    val title: String? = null,
    val artist: String = "",
    val album: String = "",
    val thumbnailUrl: String? = null,
    val durationSeconds: Int = 0,
    val quality: QualityPreset,
    val audioCode: String,
    val section: AppSection = if (quality.isAudioOnly) AppSection.MUSIC else AppSection.VIDEO,
    val sourceLabel: String = if (quality.isAudioOnly) "Музыка" else "YouTube",
    val metadataLocked: Boolean = false,
    val downloadSubtitles: Boolean = false,
    val sponsorBlock: Boolean = false,
    val formatSuffix: String? = null,
    val status: QueueItemStatus = QueueItemStatus.PENDING,
    val progressPercent: Float? = null,
    val stageLabel: String = "",
    val errorMessage: String? = null,
    val savedEntryIds: List<String> = emptyList(),
    val pendingExportEntryIds: List<String> = emptyList(),
    val savedInternally: Boolean = false,
    val warningMessage: String? = null,
    val pendingLyricsPath: String? = null,
) {
    val displayTitle: String
        get() = title?.takeIf { it.isNotBlank() } ?: url
}

data class PendingDownloadSpec(
    val url: String,
    val preset: QualityPreset,
    val audioCode: String,
    val title: String? = null,
    val artist: String = "",
    val album: String = "",
    val thumbnailUrl: String? = null,
    val durationSeconds: Int = 0,
    val section: AppSection = if (preset.isAudioOnly) AppSection.MUSIC else AppSection.VIDEO,
    val sourceLabel: String = if (preset.isAudioOnly) "Музыка" else "YouTube",
    val metadataLocked: Boolean = false,
    val downloadSubtitles: Boolean = false,
    val sponsorBlock: Boolean = false,
    val formatSuffix: String? = null,
)

data class PlaylistTrackEntry(
    val id: String,
    val url: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSeconds: Int = 0,
    val thumbnailUrl: String? = null,
)

data class VideoPreview(
    val url: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSeconds: Int,
    val thumbnailUrl: String?,
    val maxHeight: Int?,
    val hasRussianAudio: Boolean,
    val hasOriginalAudio: Boolean,
    val isMusic: Boolean,
    val isPlaylist: Boolean = false,
    val availableAudioTracks: List<AudioTrackOption> = emptyList(),
    val availableVideoPresets: List<QualityPreset> = QualityPreset.videoEntries,
    val availableMusicPresets: List<QualityPreset> = QualityPreset.musicEntries,
    val videoFormatNotes: Map<QualityPreset, String> = emptyMap(),
    val musicFormatNotes: Map<QualityPreset, String> = emptyMap(),
    val formatsProbed: Boolean = false,
    val estimatedMb: Map<QualityPreset, Int> = emptyMap(),
    val sourceKbps: Int = 0,
)

sealed interface PreviewState {
    data object Idle : PreviewState
    data class Loading(val url: String) : PreviewState
    data class Loaded(val preview: VideoPreview) : PreviewState
    data class Error(val url: String, val message: String) : PreviewState
}

sealed interface PlaylistLoadState {
    data object Idle : PlaylistLoadState
    data class Loading(val url: String) : PlaylistLoadState
    data class Loaded(
        val playlistTitle: String,
        val entries: List<PlaylistTrackEntry>,
    ) : PlaylistLoadState
    data class Error(val message: String) : PlaylistLoadState
}

enum class SearchSource(val label: String, val section: AppSection) {
    YOUTUBE("YouTube", AppSection.VIDEO),
    AUTHORS("Авторы", AppSection.VIDEO),
    SUBSCRIPTIONS("Подписки", AppSection.VIDEO),
    MUSIC_ALL("Всё", AppSection.MUSIC),
    MUSIC_TRACKS("Треки", AppSection.MUSIC),
    MUSIC_ARTISTS("Артисты", AppSection.MUSIC),
    MUSIC_ALBUMS("Альбомы", AppSection.MUSIC);

    companion object {
        fun forSection(section: AppSection): List<SearchSource> =
            entries.filter { it.section == section }

        fun defaultFor(section: AppSection): SearchSource =
            if (section == AppSection.MUSIC) MUSIC_ALL else YOUTUBE
    }
}

sealed interface StreamResolveState {
    data object Idle : StreamResolveState
    data class Loading(val entry: SearchResultEntry) : StreamResolveState
    data class Error(val entry: SearchResultEntry, val message: String) : StreamResolveState
}

data class SearchResultEntry(
    val id: String,
    val url: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSeconds: Int = 0,
    val thumbnailUrl: String? = null,
    val viewCountText: String = "",
    val publishedAgo: String = "",
    val isMusic: Boolean = false,
    val source: MediaPlatform = MediaPlatform.YOUTUBE,
    val streamHint: String? = null,
)

data class ChannelSearchEntry(
    val channelId: String,
    val title: String,
    val handle: String = "",
    val subscriberCountText: String = "",
    val description: String = "",
    val avatarUrl: String? = null,
    val bannerUrl: String? = null,
    val isVerified: Boolean = false,
)

enum class ChannelVideoSort(val label: String) {
    LATEST("Новое"),
    POPULAR("Популярное"),
}

data class ChannelProfile(
    val channelId: String,
    val title: String,
    val handle: String = "",
    val subscriberCountText: String = "",
    val videoCountText: String = "",
    val description: String = "",
    val avatarUrl: String? = null,
    val bannerUrl: String? = null,
    val isVerified: Boolean = false,
    val latestVideos: List<SearchResultEntry> = emptyList(),
    val popularVideos: List<SearchResultEntry> = emptyList(),
    val popularToken: String? = null,
    val videosTabParams: String? = null,
    val isPopularLoading: Boolean = false,
    val popularError: String? = null,
)

data class YoutubeSearchPage(
    val videos: List<SearchResultEntry>,
    val channels: List<ChannelSearchEntry>,
)

sealed interface SearchUiState {
    data object Idle : SearchUiState
    data class Loading(val query: String, val source: SearchSource) : SearchUiState
    data class Loaded(
        val query: String,
        val source: SearchSource,
        val results: List<SearchResultEntry>,
        val channels: List<ChannelSearchEntry> = emptyList(),
        val artists: List<MusicArtistSummary> = emptyList(),
        val albums: List<MusicAlbumSummary> = emptyList(),
        val collectionTitle: String? = null,
        val collectionSubtitle: String? = null,
        val collectionCoverUrl: String? = null,
        val collectionUrl: String? = null,
    ) : SearchUiState
    data class Error(val query: String, val source: SearchSource, val message: String) : SearchUiState
}

sealed interface ChannelProfileUiState {
    data object Closed : ChannelProfileUiState
    data class Loading(val preview: ChannelSearchEntry) : ChannelProfileUiState
    data class Loaded(val profile: ChannelProfile) : ChannelProfileUiState
    data class Error(val preview: ChannelSearchEntry, val message: String) : ChannelProfileUiState
}

data class DownloadProgressState(
    val isActive: Boolean = false,
    val activeCount: Int = 0,
    val activeItemTitle: String = "",
    val progressPercent: Float? = null,
    val etaSeconds: Long = -1L,
    val statusText: String = "Готов к загрузке",
    val logs: List<String> = emptyList(),
)

object MetadataJsonParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseSingleVideo(rawJson: String, url: String): VideoPreview? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return null

        val title = (root.str("track") ?: root.str("title"))?.trim().orEmpty()
        if (title.isBlank()) return null

        val artist = (root.str("artist") ?: root.str("channel") ?: root.str("uploader"))
            ?.trim().orEmpty()
        val duration = root["duration"]?.jsonPrimitive?.floatOrNull?.toInt() ?: 0
        val thumb = root.str("thumbnail")

        var hasRu = false
        var hasOrig = false
        var maxH: Int? = null
        var maxFpsAtMaxH = 0
        var hasAnyVideo = false
        var hasAnyAudio = false
        var bestAbr = 0f
        var aacAbr = 0f
        var opusAbr = 0f
        var hasFlac = false
        val tracksByCode = linkedMapOf<String, AudioTrackOption>()
        // preset -> (height, fps, width, note)
        val rates = mutableMapOf<QualityPreset, Float>()
        val bestVideoBucket = mutableMapOf<QualityPreset, Triple<Int, Int, String>>()

        val formats = runCatching { root["formats"]?.jsonArray }.getOrNull()
        formats?.forEach { elem ->
            val fmt = runCatching { elem.jsonObject }.getOrNull() ?: return@forEach
            val acodec = fmt.str("acodec")
            val vcodec = fmt.str("vcodec")
            val ext = fmt.str("ext").orEmpty().lowercase()

            if (!acodec.isNullOrBlank() && acodec != "none") {
                hasAnyAudio = true
                val abrVal = fmt["abr"]?.jsonPrimitive?.floatOrNull
                    ?: fmt["tbr"]?.jsonPrimitive?.floatOrNull
                    ?: 0f
                if (abrVal > bestAbr) bestAbr = abrVal
                val aLow = acodec.lowercase()
                if (ext == "m4a" || "mp4a" in aLow || "aac" in aLow) {
                    if (abrVal > aacAbr) aacAbr = abrVal
                }
                if ("opus" in aLow || ext == "opus") {
                    if (abrVal > opusAbr) opusAbr = abrVal
                }
                if ("flac" in aLow || ext == "flac") {
                    hasFlac = true
                }

                val rawLang = fmt.str("language")
                val normLang = AudioLanguages.isValidCodeOrNull(rawLang)
                val note = fmt.str("format_note").orEmpty()
                val noteLow = note.lowercase()
                val isOrig = "original" in noteLow

                if (normLang != null && normLang.startsWith("ru")) hasRu = true
                if (isOrig) hasOrig = true

                if (normLang != null && normLang != AudioLanguages.ORIGINAL) {
                    val existing = tracksByCode[normLang]
                    if (existing == null || (isOrig && !existing.isOriginal)) {
                        tracksByCode[normLang] = AudioTrackOption(
                            code = normLang,
                            label = AudioLanguages.formatLabel(normLang, note),
                            isOriginal = isOrig,
                        )
                    }
                }
            }

            if (!vcodec.isNullOrBlank() && vcodec != "none") {
                val h = fmt["height"]?.jsonPrimitive?.intOrNull
                val fpsR = fmt["fps"]?.jsonPrimitive?.floatOrNull?.roundToInt()?.coerceAtLeast(0) ?: 0
                val prevMax = maxH
                if (h != null && h > 0) {
                    hasAnyVideo = true
                    val rate = fmt["tbr"]?.jsonPrimitive?.floatOrNull ?: 0f
                    val bitrate = rate + if (fmt.str("acodec") == "none") 160f else 0f
                    fun rememberRate(p: QualityPreset) {
                        if (rate > 0) rates[p] = bitrate
                    }
                    if (prevMax == null || h > prevMax || h == prevMax && fpsR >= maxFpsAtMaxH) rememberRate(QualityPreset.VIDEO_MAX)
                    QualityPreset.codecModes.forEach { (p, mode) ->
                        if (vcodec.startsWith(mode.first) && (if (mode.second == 30) fpsR in 1..30 else fpsR in 48..60)) {
                            val old = bestVideoBucket[p]
                            if (old == null || h > old.first || h == old.first && fpsR > old.second) {
                                bestVideoBucket[p] = Triple(h, fpsR, "$h" + "p")
                                rememberRate(p)
                            }
                        }
                    }
                    if (prevMax == null || h > prevMax) {
                        maxH = h
                        maxFpsAtMaxH = fpsR
                    } else if (h == prevMax && fpsR > maxFpsAtMaxH) {
                        maxFpsAtMaxH = fpsR
                    }

                    val targetBucket = when {
                        h in 240..360 -> QualityPreset.VIDEO_360P
                        h in 481..720 -> QualityPreset.VIDEO_720P
                        h in 721..1080 -> QualityPreset.VIDEO_1080P
                        h in 1081..1440 -> QualityPreset.VIDEO_1440P
                        h in 1441..2160 -> QualityPreset.VIDEO_2160P
                        else -> null
                    }
                    if (targetBucket != null) {
                        val prev = bestVideoBucket[targetBucket]
                        if (prev == null || h > prev.first || (h == prev.first && fpsR > prev.second)) {
                            val noteStr = if (fpsR > 0) "${h}p ${fpsR}fps" else "${h}p"
                            rememberRate(targetBucket)
                            bestVideoBucket[targetBucket] = Triple(h, fpsR, noteStr)
                        }
                    }
                }
            }
        }

        val orderedTracks = buildList {
            if (hasOrig || tracksByCode.isNotEmpty()) {
                add(
                    AudioTrackOption(
                        code = AudioLanguages.ORIGINAL,
                        label = AudioLanguages.formatLabel(AudioLanguages.ORIGINAL),
                        isOriginal = true,
                    )
                )
            }
            tracksByCode.values
                .sortedWith(
                    compareBy<AudioTrackOption>(
                        { if (it.isOriginal) 0 else 1 },
                        { if (it.code == AudioLanguages.RUSSIAN) 0 else 1 },
                        { it.code },
                    )
                )
                .forEach { add(it) }
        }

        val webpageUrl = (root.str("webpage_url") ?: url).lowercase()
        val isMusic = "music.youtube.com" in webpageUrl ||
            "soundcloud.com" in webpageUrl ||
            (!root.str("track").isNullOrBlank() && !root.str("artist").isNullOrBlank() && !hasAnyVideo)

        val formatsProbed = formats != null && formats.isNotEmpty()
        val availVideo = mutableListOf<QualityPreset>()
        val videoNotes = mutableMapOf<QualityPreset, String>()
        val availMusic = mutableListOf<QualityPreset>()
        val musicNotes = mutableMapOf<QualityPreset, String>()

        if (formatsProbed) {
            val h = maxH
            if (hasAnyVideo && h != null) {
                val thresholdSpecs = listOf(
                    Triple(QualityPreset.VIDEO_360P, 144, "до ${minOf(360, h)}p"),
                    Triple(QualityPreset.VIDEO_720P, 720, "HD"),
                    Triple(QualityPreset.VIDEO_1080P, 1080, "FHD"),
                    Triple(QualityPreset.VIDEO_1440P, 1440, "2K"),
                    Triple(QualityPreset.VIDEO_2160P, 2160, "4K"),
                )
                thresholdSpecs.forEach { (preset, minH, fallbackNote) ->
                    if (h >= minH) {
                        availVideo += preset
                        videoNotes[preset] = bestVideoBucket[preset]?.third ?: fallbackNote
                    }
                }
                for (p in QualityPreset.codecModes.keys) bestVideoBucket[p]?.let {
                    availVideo += p
                    videoNotes[p] = it.third
                }
                availVideo += QualityPreset.VIDEO_MAX
                videoNotes[QualityPreset.VIDEO_MAX] = if (maxFpsAtMaxH > 0) {
                    "${h}p ${maxFpsAtMaxH}fps"
                } else {
                    "до ${h}p"
                }
            }
            if (hasAnyAudio) {
                val srcKbps = if (bestAbr > 0f) "${bestAbr.toInt()}k" else "лучш."
                availMusic += QualityPreset.musicEntries
                musicNotes[QualityPreset.AUDIO_SOURCE] = srcKbps
                rates[QualityPreset.AUDIO_SOURCE] = bestAbr
                rates[QualityPreset.AUDIO_MP3] = 245f
                rates[QualityPreset.AUDIO_FLAC] = 900f
                rates[QualityPreset.AUDIO_M4A] = aacAbr.takeIf { it > 0 } ?: 192f
                rates[QualityPreset.AUDIO_OPUS] = opusAbr.takeIf { it > 0 } ?: 160f
                musicNotes[QualityPreset.AUDIO_MP3] = "~V0 ($srcKbps)"
                musicNotes[QualityPreset.AUDIO_FLAC] = if (hasFlac) "натив" else "из $srcKbps"
                musicNotes[QualityPreset.AUDIO_M4A] = if (aacAbr > 0f) "AAC ${aacAbr.toInt()}k" else "AAC"
                musicNotes[QualityPreset.AUDIO_OPUS] = if (opusAbr > 0f) "${opusAbr.toInt()}k" else "конверт."
            }
        } else {
            if (!isMusic) availVideo += QualityPreset.videoEntries
            availMusic += QualityPreset.musicEntries
        }

        val estimatedMb = mutableMapOf<QualityPreset, Int>()
        rates.forEach { (p, kbps) ->
            if (duration > 0 && kbps > 0 && kbps.isFinite()) {
                val size = (duration.toDouble() * kbps / 8000).roundToInt().coerceAtLeast(1)
                estimatedMb[p] = size
            }
        }
        return VideoPreview(
            url = url,
            title = title,
            artist = artist,
            durationSeconds = duration,
            thumbnailUrl = thumb,
            maxHeight = maxH,
            hasRussianAudio = hasRu,
            hasOriginalAudio = hasOrig,
            isMusic = isMusic,
            isPlaylist = UrlValidator.isPlaylistUrl(url),
            availableAudioTracks = orderedTracks,
            availableVideoPresets = availVideo,
            availableMusicPresets = availMusic,
            videoFormatNotes = videoNotes,
            musicFormatNotes = musicNotes,
            formatsProbed = formatsProbed,
            estimatedMb = estimatedMb,
            sourceKbps = bestAbr.toInt(),
        )
    }

    fun parsePlaylist(rawJson: String): Pair<String, List<PlaylistTrackEntry>>? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return null
        val plTitle = root.str("title")?.trim()?.ifBlank { "Плейлист" } ?: "Плейлист"
        val entriesJson = runCatching { root["entries"]?.jsonArray }.getOrNull() ?: return null

        val list = entriesJson.mapIndexedNotNull { idx, elem ->
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapIndexedNotNull null
            val rawTitle = obj.str("title")?.trim().orEmpty()
            if (rawTitle == "[Private video]" || rawTitle == "[Deleted video]" || rawTitle == "[Unavailable video]") {
                return@mapIndexedNotNull null
            }
            val id = obj.str("id") ?: "item_$idx"
            val rawEntryUrl = obj.str("webpage_url") ?: obj.str("url")
            val entryUrl = when {
                rawEntryUrl != null && rawEntryUrl.startsWith("http", ignoreCase = true) -> rawEntryUrl
                id.isNotBlank() -> "https://www.youtube.com/watch?v=$id"
                else -> null
            } ?: return@mapIndexedNotNull null

            val title = rawTitle.ifBlank { entryUrl }
            val artist = (obj.str("uploader") ?: obj.str("channel") ?: obj.str("artist")).orEmpty()
            val duration = obj["duration"]?.jsonPrimitive?.floatOrNull?.toInt() ?: 0
            val thumb = obj.str("thumbnail") ?: runCatching {
                obj["thumbnails"]?.jsonArray?.lastOrNull()?.jsonObject?.str("url")
            }.getOrNull()

            PlaylistTrackEntry(
                id = id,
                url = entryUrl,
                title = title,
                artist = artist,
                durationSeconds = duration,
                thumbnailUrl = thumb,
            )
        }
        return plTitle to list
    }

    fun parseSearchResults(
        rawJson: String,
        isMusicSource: Boolean,
        overrideSource: MediaPlatform? = null,
    ): List<SearchResultEntry> {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val entriesJson = runCatching { root["entries"]?.jsonArray }.getOrNull() ?: return emptyList()

        return entriesJson.mapNotNull { elem ->
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
            val ieKey = obj.str("ie_key").orEmpty()
            if (ieKey.equals("YoutubeTab", ignoreCase = true)) {
                return@mapNotNull null
            }

            val id = obj.str("id").orEmpty()
            val rawUrl = obj.str("webpage_url") ?: obj.str("url") ?: ""
            if (rawUrl.contains("/browse/", ignoreCase = true) ||
                rawUrl.contains("/channel/", ignoreCase = true) ||
                rawUrl.contains("/@", ignoreCase = true)
            ) {
                return@mapNotNull null
            }

            val entryUrl = when {
                rawUrl.startsWith("http", ignoreCase = true) -> rawUrl
                id.isNotBlank() && id.length >= 6 -> {
                    if (isMusicSource) "https://music.youtube.com/watch?v=$id"
                    else "https://www.youtube.com/watch?v=$id"
                }
                else -> return@mapNotNull null
            }

            val title = obj.str("title")?.trim().orEmpty()
            if (title.isBlank() ||
                title == "[Private video]" ||
                title == "[Deleted video]" ||
                title == "[Unavailable video]"
            ) {
                return@mapNotNull null
            }

            val artist = (obj.str("uploader")
                ?: obj.str("channel")
                ?: obj.str("artist")
                ?: "").trim()
            val duration = obj["duration"]?.jsonPrimitive?.floatOrNull?.toInt() ?: 0
            val thumb = obj.str("thumbnail") ?: runCatching {
                obj["thumbnails"]?.jsonArray?.lastOrNull()?.jsonObject?.str("url")
            }.getOrNull() ?: id.takeIf { it.length == 11 }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }

            val viewsRaw = obj["view_count"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
            val viewText = formatCompactViews(viewsRaw)
            val isLive = obj.str("live_status")?.contains("is_live", ignoreCase = true) == true
            val publishedAgo = RelativeDateFormatter.formatFromRaw(
                publishedText = obj.str("published_time"),
                timestampSeconds = obj["timestamp"]?.jsonPrimitive?.longOrNull,
                uploadDateYyyyMmDd = obj.str("upload_date"),
                releaseYear = obj["release_year"]?.jsonPrimitive?.intOrNull,
                isLive = isLive,
            )

            val platform = overrideSource ?: when (UrlValidator.classifyUrl(entryUrl)) {
                UrlKind.SOUNDCLOUD -> MediaPlatform.SOUNDCLOUD
                UrlKind.SPOTIFY -> MediaPlatform.SPOTIFY
                UrlKind.YOUTUBE_MUSIC -> MediaPlatform.YOUTUBE_MUSIC
                else -> if (isMusicSource) MediaPlatform.YOUTUBE_MUSIC else MediaPlatform.YOUTUBE
            }

            SearchResultEntry(
                id = id.ifBlank { entryUrl },
                url = entryUrl,
                title = title,
                artist = artist,
                durationSeconds = duration,
                thumbnailUrl = thumb,
                viewCountText = viewText,
                publishedAgo = publishedAgo,
                isMusic = isMusicSource,
                source = platform,
            )
        }
    }

    fun parseYtMusicInnerTubeJson(rawJson: String, limit: Int = 25): List<SearchResultEntry> {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        val renderers = mutableListOf<JsonObject>()
        fun walk(elem: JsonElement) {
            when (elem) {
                is JsonObject -> {
                    (elem["musicResponsiveListItemRenderer"] as? JsonObject)?.let { renderers += it }
                    elem.values.forEach(::walk)
                }
                is JsonArray -> elem.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)

        val seenIds = mutableSetOf<String>()
        val out = mutableListOf<SearchResultEntry>()
        for (item in renderers) {
            val vid = (item["playlistItemData"] as? JsonObject)?.str("videoId")?.trim().orEmpty()
            if (vid.isBlank() || !seenIds.add(vid)) continue

            val cols = (item["flexColumns"] as? JsonArray).orEmpty()
            val texts = cols.map { col ->
                val textObj = (col as? JsonObject)
                    ?.get("musicResponsiveListItemFlexColumnRenderer")?.let { it as? JsonObject }
                    ?.get("text")
                extractRunsOrSimpleText(textObj).trim()
            }
            val title = texts.firstOrNull().orEmpty()
            if (title.isBlank()) continue

            val metaLine = texts.getOrNull(1).orEmpty()
            var durSec = 0
            var artist = ""
            metaLine.split('•').map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
                val d = RelativeDateFormatter.parseDurationText(part)
                if (d > 0 && durSec == 0) {
                    durSec = d
                } else if (artist.isBlank() &&
                    !part.equals("song", ignoreCase = true) &&
                    !part.equals("трек", ignoreCase = true) &&
                    !part.equals("песня", ignoreCase = true) &&
                    !part.equals("video", ignoreCase = true) &&
                    !part.equals("видео", ignoreCase = true)
                ) {
                    artist = part
                }
            }
            val plays = texts.getOrNull(2).orEmpty()
                .replace('\u00A0', ' ')
                .replace("plays", "просл.", ignoreCase = true)
                .replace("прослушиваний", "просл.", ignoreCase = true)
                .trim()
            val thumb = RelativeDateFormatter.normalizeYouTubeImageUrl(
                item["thumbnail"]?.objOrNull
                    ?.get("musicThumbnailRenderer")?.objOrNull
                    ?.get("thumbnail")?.objOrNull
                    ?.get("thumbnails")?.arrOrNull
                    ?.lastOrNull()?.objOrNull?.str("url")
            ) ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"

            out.add(
                SearchResultEntry(
                    id = vid,
                    url = "https://music.youtube.com/watch?v=$vid",
                    title = title,
                    artist = artist,
                    album = "YouTube Music",
                    durationSeconds = durSec,
                    thumbnailUrl = thumb,
                    viewCountText = plays,
                    publishedAgo = "YT Music",
                    isMusic = true,
                    source = MediaPlatform.YOUTUBE_MUSIC,
                )
            )
            if (out.size >= limit) break
        }
        return out
    }

    fun extractYouTubeVideoId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val idRegex = Regex("""^[A-Za-z0-9_-]{11}$""")
        if (idRegex.matches(trimmed)) return trimmed
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        val qv = uri.rawQuery?.split('&')
            ?.firstNotNullOfOrNull { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0 && pair.substring(0, eq) == "v") pair.substring(eq + 1) else null
            }?.takeIf { idRegex.matches(it) }
        if (qv != null) return qv
        val segs = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        if (segs.size == 1 && (uri.host.orEmpty().contains("youtu.be")) && idRegex.matches(segs[0])) {
            return segs[0]
        }
        if (segs.size >= 2 && segs[0] in setOf("shorts", "embed", "live") && idRegex.matches(segs[1])) {
            return segs[1]
        }
        return null
    }

    fun parseYtMusicRadioJson(rawJson: String, excludeVideoId: String = "", limit: Int = 20): List<SearchResultEntry> {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        val renderers = mutableListOf<JsonObject>()
        fun walk(elem: JsonElement) {
            when (elem) {
                is JsonObject -> {
                    (elem["playlistPanelVideoRenderer"] as? JsonObject)?.let { renderers += it }
                    elem.values.forEach(::walk)
                }
                is JsonArray -> elem.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)

        val seenIds = mutableSetOf<String>()
        if (excludeVideoId.isNotBlank()) seenIds.add(excludeVideoId.trim())
        val out = mutableListOf<SearchResultEntry>()
        for (item in renderers) {
            val vid = item.str("videoId")?.trim().orEmpty()
            if (vid.isBlank() || !seenIds.add(vid)) continue
            val title = extractRunsOrSimpleText(item["title"]).trim()
            if (title.isBlank()) continue
            val byline = extractRunsOrSimpleText(item["longBylineText"] ?: item["shortBylineText"]).trim()
            var artist = ""
            var album = "YouTube Music"
            byline.split('•').map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
                if (RelativeDateFormatter.parseDurationText(part) > 0) return@forEach
                if (part.length == 4 && part.all { it.isDigit() }) return@forEach
                if (artist.isBlank()) artist = part else if (album == "YouTube Music") album = part
            }
            val durSec = RelativeDateFormatter.parseDurationText(extractRunsOrSimpleText(item["lengthText"]))
            val thumb = RelativeDateFormatter.normalizeYouTubeImageUrl(
                item["thumbnail"]?.objOrNull
                    ?.get("thumbnails")?.arrOrNull
                    ?.lastOrNull()?.objOrNull?.str("url")
            ) ?: "https://i.ytimg.com/vi/$vid/hqdefault.jpg"

            out.add(
                SearchResultEntry(
                    id = vid,
                    url = "https://music.youtube.com/watch?v=$vid",
                    title = title,
                    artist = artist,
                    album = album,
                    durationSeconds = durSec,
                    thumbnailUrl = thumb,
                    viewCountText = "Поток (Beta)",
                    publishedAgo = "YT Music",
                    isMusic = true,
                    source = MediaPlatform.YOUTUBE_MUSIC,
                )
            )
            if (out.size >= limit) break
        }
        return out
    }

    private val initialDataRegex = Regex("""ytInitialData\s*=\s*\{""")
    private val plainNumericTokenRegex = Regex("""^\d[\d.,]*[KkMmBb]?\s*$""")

    fun parseYoutubeWebSearchHtml(html: String): List<SearchResultEntry> =
        parseYoutubeWebSearchPayloadHtml(html).videos

    fun parseYoutubeSearchJson(
        rawJson: String,
        defaultArtist: String = "",
        limit: Int = 20,
    ): List<SearchResultEntry> {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return emptyList()
        return parseYoutubeSearchPayloadElement(root, defaultArtist = defaultArtist, videoLimit = limit).videos
    }

    fun parseYoutubeWebSearchPayloadHtml(html: String): YoutubeSearchPage {
        val jsonBlob = extractInitialDataJson(html) ?: return YoutubeSearchPage(emptyList(), emptyList())
        return parseYoutubeSearchPayloadJson(jsonBlob)
    }

    fun parseYoutubeSearchPayloadJson(rawJson: String): YoutubeSearchPage {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull()
            ?: return YoutubeSearchPage(emptyList(), emptyList())
        return parseYoutubeSearchPayloadElement(root)
    }

    fun parseChannelBrowseJson(
        rawJson: String,
        fallback: ChannelSearchEntry,
    ): ChannelProfile? {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return null
        return parseChannelBrowseElement(root, fallback)
    }

    fun parseChannelBrowseHtml(
        html: String,
        fallback: ChannelSearchEntry,
    ): ChannelProfile? {
        val jsonBlob = extractInitialDataJson(html) ?: return null
        return parseChannelBrowseJson(jsonBlob, fallback)
    }

    private sealed interface YoutubeSearchNode {
        data class VideoRenderer(val obj: JsonObject) : YoutubeSearchNode
        data class GridVideoRenderer(val obj: JsonObject) : YoutubeSearchNode
        data class LockupVideo(val obj: JsonObject) : YoutubeSearchNode
        data class ChannelRenderer(val obj: JsonObject) : YoutubeSearchNode
    }

    fun parseYoutubeSearchElement(
        root: JsonElement,
        defaultArtist: String = "",
        limit: Int = 20,
    ): List<SearchResultEntry> = parseYoutubeSearchPayloadElement(root, defaultArtist, limit).videos

    private fun parseYoutubeSearchPayloadElement(
        root: JsonElement,
        defaultArtist: String = "",
        videoLimit: Int = 20,
    ): YoutubeSearchPage {
        val nodes = mutableListOf<YoutubeSearchNode>()
        collectYoutubeSearchNodes(root, nodes)

        val seenVideoIds = mutableSetOf<String>()
        val seenChannelIds = mutableSetOf<String>()
        val videos = mutableListOf<SearchResultEntry>()
        val channels = mutableListOf<ChannelSearchEntry>()

        for (node in nodes) {
            when (node) {
                is YoutubeSearchNode.VideoRenderer -> if (videos.size < videoLimit) {
                    parseVideoRendererNode(node.obj, seenVideoIds, defaultArtist)?.let { videos.add(it) }
                }
                is YoutubeSearchNode.GridVideoRenderer -> if (videos.size < videoLimit) {
                    parseVideoRendererNode(node.obj, seenVideoIds, defaultArtist)?.let { videos.add(it) }
                }
                is YoutubeSearchNode.LockupVideo -> {
                    val cType = node.obj.str("contentType").orEmpty()
                    if (cType == "LOCKUP_CONTENT_TYPE_CHANNEL") {
                        if (channels.size < 20) {
                            parseLockupChannelNode(node.obj, seenChannelIds)?.let { channels.add(it) }
                        }
                    } else if (videos.size < videoLimit) {
                        parseLockupVideoNode(node.obj, seenVideoIds, defaultArtist)?.let { videos.add(it) }
                    }
                }
                is YoutubeSearchNode.ChannelRenderer -> if (channels.size < 20) {
                    parseChannelRendererNode(node.obj, seenChannelIds)?.let { channels.add(it) }
                }
            }
        }
        return YoutubeSearchPage(videos = videos, channels = channels)
    }

    private fun parseChannelRendererNode(
        cr: JsonObject,
        seenIds: MutableSet<String>,
    ): ChannelSearchEntry? {
        val id = cr.str("channelId")?.trim().orEmpty()
        if (id.isBlank()) return null

        val title = extractRunsOrSimpleText(cr["title"]).trim()
        if (title.isBlank() || !seenIds.add(id)) return null

        val subRaw = extractRunsOrSimpleText(cr["subscriberCountText"]).trim()
        val vidRaw = extractRunsOrSimpleText(cr["videoCountText"]).trim()
        val canonicalHandle = cr["navigationEndpoint"]?.objOrNull
            ?.get("browseEndpoint")?.objOrNull
            ?.str("canonicalBaseUrl")?.trim()
            ?.takeIf { it.startsWith("/@") }
            ?.removePrefix("/")
            .orEmpty()

        val handle = listOf(subRaw, vidRaw, canonicalHandle)
            .firstOrNull { it.startsWith("@") }
            .orEmpty()
        val subsRaw = listOf(vidRaw, subRaw)
            .firstOrNull { "subscriber" in it.lowercase(Locale.ROOT) || "подписч" in it.lowercase(Locale.ROOT) }
            .orEmpty()
        val subsText = RelativeDateFormatter.formatSubscribersLabel(subsRaw)
        val description = extractRunsOrSimpleText(cr["descriptionSnippet"]).trim()
        val avatar = RelativeDateFormatter.normalizeYouTubeImageUrl(
            cr["thumbnail"]?.objOrNull?.get("thumbnails")?.arrOrNull
                ?.lastOrNull()?.objOrNull?.str("url")
        )
        val isVerified = cr["ownerBadges"]?.toString()?.contains("VERIFIED", ignoreCase = true) == true

        return ChannelSearchEntry(
            channelId = id,
            title = title,
            handle = handle,
            subscriberCountText = subsText,
            description = description,
            avatarUrl = avatar,
            isVerified = isVerified,
        )
    }

    private fun parseLockupChannelNode(
        lv: JsonObject,
        seenIds: MutableSet<String>,
    ): ChannelSearchEntry? {
        val id = lv.str("contentId")?.trim().orEmpty()
        if (id.isBlank()) return null

        val lockupMeta = lv["metadata"]?.objOrNull?.get("lockupMetadataViewModel")?.objOrNull
            ?: return null
        val titleObj = lockupMeta["title"]?.objOrNull
        val title = (titleObj?.str("content") ?: titleObj?.let { extractRunsOrSimpleText(it) })?.trim().orEmpty()
        if (title.isBlank() || !seenIds.add(id)) return null

        val isVerified = titleObj?.get("attachmentRuns")?.toString()
            ?.contains("CHECK_CIRCLE", ignoreCase = true) == true
        val avatar = RelativeDateFormatter.normalizeYouTubeImageUrl(
            lv["contentImage"]?.objOrNull
                ?.get("decoratedAvatarViewModel")?.objOrNull
                ?.get("avatar")?.objOrNull
                ?.get("avatarViewModel")?.objOrNull
                ?.get("image")?.objOrNull
                ?.get("sources")?.arrOrNull
                ?.lastOrNull()?.objOrNull?.str("url")
        )

        var handle = ""
        var subs = ""
        var desc = ""
        val rows = lockupMeta["metadata"]?.objOrNull
            ?.get("contentMetadataViewModel")?.objOrNull
            ?.get("metadataRows")?.arrOrNull
        rows?.forEach { rowElem ->
            val rowObj = rowElem as? JsonObject ?: return@forEach
            val extType = rowObj["lockupContentMetadataRowExtension"]?.objOrNull?.str("contentType")
            val parts = rowObj["metadataParts"]?.arrOrNull ?: return@forEach
            parts.forEach { pElem ->
                val text = (pElem as? JsonObject)?.get("text")?.objOrNull?.str("content")?.trim().orEmpty()
                if (text.isBlank()) return@forEach
                val low = text.lowercase(Locale.ROOT)
                when {
                    extType == "METADATA_ROW_CONTENT_TYPE_DESCRIPTION" -> {
                        if (desc.isBlank()) desc = text
                    }
                    text.startsWith("@") -> {
                        if (handle.isBlank()) handle = text
                    }
                    "subscriber" in low || "подписч" in low -> {
                        if (subs.isBlank()) subs = RelativeDateFormatter.formatSubscribersLabel(text)
                    }
                }
            }
        }

        return ChannelSearchEntry(
            channelId = id,
            title = title,
            handle = handle,
            subscriberCountText = subs,
            description = desc,
            avatarUrl = avatar,
            isVerified = isVerified,
        )
    }

    private fun parseChannelBrowseElement(
        root: JsonElement,
        fallback: ChannelSearchEntry,
    ): ChannelProfile {
        val phVm = findFirstObjectNamed(root, "pageHeaderViewModel")
        val c4 = if (phVm == null) findFirstObjectNamed(root, "c4TabbedHeaderRenderer") else null

        var title = fallback.title
        var handle = fallback.handle
        var subs = fallback.subscriberCountText
        var videosCount = ""
        var description = fallback.description
        var avatarUrl = fallback.avatarUrl
        var bannerUrl = fallback.bannerUrl
        var isVerified = fallback.isVerified

        if (phVm != null) {
            val titleObj = phVm["title"]?.objOrNull?.get("dynamicTextViewModel")?.objOrNull?.get("text")?.objOrNull
            titleObj?.str("content")?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
            if (titleObj?.get("attachmentRuns")?.toString()?.contains("CHECK_CIRCLE", ignoreCase = true) == true) {
                isVerified = true
            }
            val bannerSources = phVm["banner"]?.objOrNull
                ?.get("imageBannerViewModel")?.objOrNull
                ?.get("image")?.objOrNull
                ?.get("sources")?.arrOrNull
            val pickedBanner = bannerSources?.getOrNull(2)?.objOrNull?.str("url")
                ?: bannerSources?.lastOrNull()?.objOrNull?.str("url")
            RelativeDateFormatter.normalizeYouTubeImageUrl(pickedBanner)?.let { bannerUrl = it }

            val avatarSources = phVm["image"]?.objOrNull
                ?.get("decoratedAvatarViewModel")?.objOrNull
                ?.get("avatar")?.objOrNull
                ?.get("avatarViewModel")?.objOrNull
                ?.get("image")?.objOrNull
                ?.get("sources")?.arrOrNull
            val pickedAvatar = avatarSources?.lastOrNull()?.objOrNull?.str("url")
            RelativeDateFormatter.normalizeYouTubeImageUrl(pickedAvatar)?.let { avatarUrl = it }

            val rows = phVm["metadata"]?.objOrNull
                ?.get("contentMetadataViewModel")?.objOrNull
                ?.get("metadataRows")?.arrOrNull
            rows?.forEach { rElem ->
                val parts = (rElem as? JsonObject)?.get("metadataParts")?.arrOrNull ?: return@forEach
                parts.forEach { pElem ->
                    val text = (pElem as? JsonObject)?.get("text")?.objOrNull?.str("content")?.trim().orEmpty()
                    if (text.isBlank()) return@forEach
                    val low = text.lowercase(Locale.ROOT)
                    when {
                        text.startsWith("@") -> handle = text
                        "subscriber" in low || "подписч" in low ->
                            subs = RelativeDateFormatter.formatSubscribersLabel(text)
                        "video" in low || "видео" in low ->
                            videosCount = RelativeDateFormatter.formatVideosCountLabel(text)
                    }
                }
            }

            phVm["description"]?.objOrNull
                ?.get("descriptionPreviewViewModel")?.objOrNull
                ?.get("description")?.objOrNull
                ?.str("content")?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { description = it }
        } else if (c4 != null) {
            c4.str("title")?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
            val h = extractRunsOrSimpleText(c4["channelHandleText"]).trim()
            if (h.isNotBlank()) handle = h
            val s = extractRunsOrSimpleText(c4["subscriberCountText"]).trim()
            if (s.isNotBlank()) subs = RelativeDateFormatter.formatSubscribersLabel(s)
            val vc = extractRunsOrSimpleText(c4["videosCountText"]).trim()
            if (vc.isNotBlank()) videosCount = RelativeDateFormatter.formatVideosCountLabel(vc)
            RelativeDateFormatter.normalizeYouTubeImageUrl(
                c4["banner"]?.objOrNull?.get("thumbnails")?.arrOrNull?.lastOrNull()?.objOrNull?.str("url")
            )?.let { bannerUrl = it }
            RelativeDateFormatter.normalizeYouTubeImageUrl(
                c4["avatar"]?.objOrNull?.get("thumbnails")?.arrOrNull?.lastOrNull()?.objOrNull?.str("url")
            )?.let { avatarUrl = it }
        }

        val videos = parseYoutubeSearchElement(root, defaultArtist = title, limit = 30)
        val popularToken = extractPopularContinuationToken(root)
        val videosTabParams = extractVideosTabParams(root)

        return ChannelProfile(
            channelId = fallback.channelId,
            title = title,
            handle = handle,
            subscriberCountText = subs,
            videoCountText = videosCount,
            description = description,
            avatarUrl = avatarUrl,
            bannerUrl = bannerUrl,
            isVerified = isVerified,
            latestVideos = videos,
            popularToken = popularToken,
            videosTabParams = videosTabParams,
        )
    }

    private fun extractPopularContinuationToken(root: JsonElement): String? {
        val chipViewModels = mutableListOf<JsonObject>()
        val legacyChips = mutableListOf<JsonObject>()
        fun collectChips(elem: JsonElement) {
            when (elem) {
                is JsonObject -> {
                    (elem["chipViewModel"] as? JsonObject)?.let { chipViewModels.add(it) }
                    (elem["chipCloudChipRenderer"] as? JsonObject)?.let { legacyChips.add(it) }
                    for (v in elem.values) collectChips(v)
                }
                is JsonArray -> for (item in elem) collectChips(item)
                else -> Unit
            }
        }
        collectChips(root)

        val matchedModern = chipViewModels.firstOrNull { chip ->
            val label = chip.str("text")?.trim().orEmpty()
            label.equals("Popular", ignoreCase = true) || label.equals("Популярные", ignoreCase = true)
        } ?: chipViewModels.getOrNull(1)
        matchedModern?.let { chip ->
            val token = chip["tapCommand"]?.objOrNull
                ?.get("innertubeCommand")?.objOrNull
                ?.get("continuationCommand")?.objOrNull
                ?.str("token")
            if (!token.isNullOrBlank()) return token
        }

        val matchedLegacy = legacyChips.firstOrNull { chip ->
            val label = extractRunsOrSimpleText(chip["text"]).trim()
            label.equals("Popular", ignoreCase = true) || label.equals("Популярные", ignoreCase = true)
        } ?: legacyChips.getOrNull(1)
        return matchedLegacy?.get("navigationEndpoint")?.objOrNull
            ?.get("continuationCommand")?.objOrNull
            ?.str("token")
            ?.takeIf { it.isNotBlank() }
    }

    private fun extractVideosTabParams(root: JsonElement): String? {
        val tabs = mutableListOf<JsonObject>()
        fun collectTabs(elem: JsonElement) {
            when (elem) {
                is JsonObject -> {
                    (elem["tabRenderer"] as? JsonObject)?.let { tabs.add(it) }
                    for (v in elem.values) collectTabs(v)
                }
                is JsonArray -> for (item in elem) collectTabs(item)
                else -> Unit
            }
        }
        collectTabs(root)
        val vidTab = tabs.firstOrNull { tab ->
            val t = tab.str("title")?.trim().orEmpty()
            t.equals("Videos", ignoreCase = true) || t.equals("Видео", ignoreCase = true)
        } ?: return null
        return vidTab["endpoint"]?.objOrNull
            ?.get("browseEndpoint")?.objOrNull
            ?.str("params")
            ?.takeIf { it.isNotBlank() }
    }

    private fun findFirstObjectNamed(root: JsonElement, key: String): JsonObject? {
        when (root) {
            is JsonObject -> {
                (root[key] as? JsonObject)?.let { return it }
                for (v in root.values) {
                    findFirstObjectNamed(v, key)?.let { return it }
                }
            }
            is JsonArray -> {
                for (item in root) {
                    findFirstObjectNamed(item, key)?.let { return it }
                }
            }
            else -> Unit
        }
        return null
    }

    private fun parseVideoRendererNode(
        vr: JsonObject,
        seenIds: MutableSet<String>,
        defaultArtist: String = "",
    ): SearchResultEntry? {
        val id = vr.str("videoId")?.trim().orEmpty()
        if (id.length != 11) return null

        val title = extractRunsOrSimpleText(vr["title"]).trim()
        if (title.isBlank() || !seenIds.add(id)) return null

        val artist = extractRunsOrSimpleText(vr["ownerText"])
            .ifBlank { extractRunsOrSimpleText(vr["longBylineText"]) }
            .ifBlank { extractRunsOrSimpleText(vr["shortBylineText"]) }
            .ifBlank { defaultArtist }
            .trim()

        val lengthRaw = extractRunsOrSimpleText(vr["lengthText"])
            .ifBlank { extractOverlayLengthText(vr["thumbnailOverlays"]) }
        val durationSeconds = RelativeDateFormatter.parseDurationText(lengthRaw)

        val rawPub = extractRunsOrSimpleText(vr["publishedTimeText"])
        val isLive = rawPub.isBlank() && durationSeconds == 0 && (
            extractRunsOrSimpleText(vr["viewCountText"]).contains("watching", ignoreCase = true) ||
                vr["badges"]?.toString()?.contains("LIVE", ignoreCase = true) == true ||
                vr["thumbnailOverlays"]?.toString()?.contains("LIVE", ignoreCase = true) == true
            )
        val publishedAgo = RelativeDateFormatter.formatFromRaw(
            publishedText = rawPub,
            isLive = isLive,
        )

        val rawViews = extractRunsOrSimpleText(vr["shortViewCountText"])
            .ifBlank { extractRunsOrSimpleText(vr["viewCountText"]) }
        val viewText = RelativeDateFormatter.formatViewCountLabel(rawViews)

        val thumb = RelativeDateFormatter.normalizeYouTubeImageUrl(
            vr["thumbnail"]?.objOrNull?.get("thumbnails")?.arrOrNull
                ?.lastOrNull()?.objOrNull?.str("url")
        ) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"

        return SearchResultEntry(
            id = id,
            url = "https://www.youtube.com/watch?v=$id",
            title = title,
            artist = artist,
            durationSeconds = durationSeconds,
            thumbnailUrl = thumb,
            viewCountText = viewText,
            publishedAgo = publishedAgo,
            isMusic = false,
        )
    }

    private fun extractOverlayLengthText(overlaysElem: JsonElement?): String {
        val arr = overlaysElem as? JsonArray ?: return ""
        for (item in arr) {
            val timeObj = (item as? JsonObject)
                ?.get("thumbnailOverlayTimeStatusRenderer") as? JsonObject ?: continue
            val text = extractRunsOrSimpleText(timeObj["text"]).trim()
            if (text.isNotBlank()) return text
        }
        return ""
    }

    private fun parseLockupVideoNode(
        lv: JsonObject,
        seenIds: MutableSet<String>,
        defaultArtist: String = "",
    ): SearchResultEntry? {
        val id = lv.str("contentId")?.trim().orEmpty()
        if (id.length != 11) return null

        val contentType = lv.str("contentType").orEmpty()
        if (contentType.isNotBlank() && contentType != "LOCKUP_CONTENT_TYPE_VIDEO") {
            return null
        }
        if (contentType.isBlank() &&
            lv["rendererContext"]?.toString()?.contains("watch?v=", ignoreCase = true) != true
        ) {
            return null
        }

        val lockupMeta = lv["metadata"]?.objOrNull?.get("lockupMetadataViewModel")?.objOrNull
            ?: return null
        val title = lockupMeta["title"]?.objOrNull?.str("content")?.trim().orEmpty()
        if (title.isBlank() || !seenIds.add(id)) return null

        val thumbVm = lv["contentImage"]?.objOrNull?.get("thumbnailViewModel")?.objOrNull
        val thumb = RelativeDateFormatter.normalizeYouTubeImageUrl(
            thumbVm?.get("image")?.objOrNull?.get("sources")?.arrOrNull
                ?.lastOrNull()?.objOrNull?.str("url")
        ) ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"

        var durationSeconds = 0
        var isLive = false
        val overlays = thumbVm?.get("overlays") as? JsonArray
        overlays?.forEach { overlayElem ->
            val bottom = (overlayElem as? JsonObject)
                ?.get("thumbnailBottomOverlayViewModel") as? JsonObject ?: return@forEach
            val badges = bottom["badges"] as? JsonArray ?: return@forEach
            badges.forEach { badgeElem ->
                val tb = (badgeElem as? JsonObject)?.get("thumbnailBadgeViewModel") as? JsonObject
                    ?: return@forEach
                val badgeText = tb.str("text")?.trim().orEmpty()
                val badgeStyle = tb.str("badgeStyle").orEmpty()
                if (badgeText.equals("LIVE", ignoreCase = true) ||
                    badgeStyle.contains("LIVE", ignoreCase = true)
                ) {
                    isLive = true
                } else if (durationSeconds == 0 && badgeText.isNotBlank()) {
                    val parsed = RelativeDateFormatter.parseDurationText(badgeText)
                    if (parsed > 0) durationSeconds = parsed
                }
            }
        }

        var artist = ""
        var viewText = ""
        var rawPub = ""
        val rows = lockupMeta["metadata"]?.objOrNull
            ?.get("contentMetadataViewModel")?.objOrNull
            ?.get("metadataRows")?.arrOrNull

        rows?.forEach { rowElem ->
            val rowObj = rowElem as? JsonObject ?: return@forEach
            if (rowObj["isSpacerRow"]?.jsonPrimitive?.booleanOrNull == true) return@forEach
            val extType = rowObj["lockupContentMetadataRowExtension"]?.objOrNull?.str("contentType")
            if (extType == "METADATA_ROW_CONTENT_TYPE_DESCRIPTION") return@forEach

            val parts = rowObj["metadataParts"]?.arrOrNull ?: return@forEach
            parts.forEachIndexed { partIndex, partElem ->
                val partObj = partElem as? JsonObject ?: return@forEach
                val textObj = partObj["text"]?.objOrNull
                val avatarTextObj = partObj["avatarStack"]?.objOrNull
                    ?.get("avatarStackViewModel")?.objOrNull
                    ?.get("text")?.objOrNull
                val textContent = (textObj?.str("content") ?: avatarTextObj?.str("content"))
                    ?.trim().orEmpty()
                val a11y = partObj.str("accessibilityLabel")?.trim().orEmpty()
                val hint = a11y.ifBlank { textContent }
                if (hint.isBlank()) return@forEach
                val lowerHint = hint.lowercase(Locale.ROOT)
                val hasChannelLink = partObj["avatarStack"] != null ||
                    textObj?.get("commandRuns")?.toString()?.contains("WEB_PAGE_TYPE_CHANNEL") == true
                val iconName = partObj["leadingIcon"]?.objOrNull?.str("name").orEmpty()

                when {
                    hasChannelLink -> {
                        if (artist.isBlank() && textContent.isNotBlank()) artist = textContent
                    }
                    "watching" in lowerHint || "смотрят" in lowerHint -> {
                        isLive = true
                        if (viewText.isBlank()) {
                            viewText = RelativeDateFormatter.formatViewCountLabel(textContent.ifBlank { hint })
                        }
                    }
                    iconName == "PLAY_ARROW_OUTLINED" ||
                        "view" in lowerHint ||
                        "просмотр" in lowerHint -> {
                        if (viewText.isBlank()) {
                            viewText = RelativeDateFormatter.formatViewCountLabel(textContent.ifBlank { hint })
                        }
                    }
                    RelativeDateFormatter.looksLikeRelativeDate(textContent) ||
                        RelativeDateFormatter.looksLikeRelativeDate(a11y) -> {
                        if (rawPub.isBlank()) {
                            rawPub = textContent.ifBlank { a11y }
                        }
                    }
                    artist.isBlank() &&
                        partIndex == 0 &&
                        textContent.isNotBlank() &&
                        !plainNumericTokenRegex.matches(textContent) -> {
                        artist = textContent
                    }
                }
            }
        }

        val publishedAgo = RelativeDateFormatter.formatFromRaw(
            publishedText = rawPub,
            isLive = isLive,
        )

        return SearchResultEntry(
            id = id,
            url = "https://www.youtube.com/watch?v=$id",
            title = title,
            artist = artist.ifBlank { defaultArtist },
            durationSeconds = durationSeconds,
            thumbnailUrl = thumb,
            viewCountText = viewText,
            publishedAgo = publishedAgo,
            isMusic = false,
        )
    }

    private fun extractInitialDataJson(html: String): String? {
        val matches = initialDataRegex.findAll(html)
        for (match in matches) {
            val jsonStart = match.range.last
            var depth = 0
            var inString = false
            var escaped = false
            for (i in jsonStart until html.length) {
                val c = html[i]
                if (escaped) {
                    escaped = false
                } else if (c == '\\' && inString) {
                    escaped = true
                } else if (c == '"') {
                    inString = !inString
                } else if (!inString) {
                    if (c == '{') depth++
                    else if (c == '}') {
                        depth--
                        if (depth == 0) {
                            return html.substring(jsonStart, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun collectYoutubeSearchNodes(
        element: JsonElement,
        out: MutableList<YoutubeSearchNode>,
    ) {
        when (element) {
            is JsonObject -> {
                (element["videoRenderer"] as? JsonObject)?.let {
                    out.add(YoutubeSearchNode.VideoRenderer(it))
                }
                (element["gridVideoRenderer"] as? JsonObject)?.let {
                    out.add(YoutubeSearchNode.GridVideoRenderer(it))
                }
                (element["lockupViewModel"] as? JsonObject)?.let {
                    out.add(YoutubeSearchNode.LockupVideo(it))
                }
                (element["channelRenderer"] as? JsonObject)?.let {
                    out.add(YoutubeSearchNode.ChannelRenderer(it))
                }
                for (value in element.values) {
                    collectYoutubeSearchNodes(value, out)
                }
            }
            is JsonArray -> {
                for (item in element) {
                    collectYoutubeSearchNodes(item, out)
                }
            }
            else -> Unit
        }
    }

    private fun extractRunsOrSimpleText(element: JsonElement?): String {
        val obj = element as? JsonObject ?: return ""
        obj.str("simpleText")?.let { return it }
        val runs = obj["runs"] as? JsonArray ?: return ""
        return runs.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("")
    }

    private fun formatCompactViews(views: Long?): String {
        if (views == null || views <= 0L) return ""
        return when {
            views >= 1_000_000_000L -> String.format(java.util.Locale.US, "%.1fB просмотров", views / 1_000_000_000.0)
            views >= 1_000_000L -> String.format(java.util.Locale.US, "%.1fM просмотров", views / 1_000_000.0)
            views >= 1_000L -> "${views / 1_000L}K просмотров"
            else -> "$views просмотров"
        }
    }

    fun parseDirectStreamUrl(rawJson: String, isAudioOnly: Boolean): String? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val topUrl = root.str("url")?.trim()?.takeIf { it.isPlayableHttpUrl() }
        if (topUrl != null) return topUrl

        val formats = runCatching { root["formats"]?.jsonArray }.getOrNull() ?: return null
        return formats.mapNotNull { elem -> elem as? JsonObject }
            .filter { fmt ->
                val url = fmt.str("url")?.takeIf { it.isPlayableHttpUrl() }
                val acodec = fmt.str("acodec")
                val vcodec = fmt.str("vcodec")
                url != null &&
                    !acodec.isNullOrBlank() &&
                    acodec != "none" &&
                    (isAudioOnly || (!vcodec.isNullOrBlank() && vcodec != "none"))
            }
            .lastOrNull()
            ?.str("url")
    }

    fun parseDirectStreamBundle(rawJson: String, isAudioOnly: Boolean): ResolvedStreamBundle? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val rootUa = extractUserAgent(root)

        val requestedFormats = runCatching { root["requested_formats"]?.jsonArray }.getOrNull()
            ?.mapNotNull { it as? JsonObject }
            .orEmpty()

        if (requestedFormats.isNotEmpty()) {
            if (isAudioOnly) {
                val audioFmt = requestedFormats.lastOrNull { fmt ->
                    val url = fmt.str("url")?.takeIf { it.isPlayableHttpUrl() }
                    val acodec = fmt.str("acodec")
                    url != null && !acodec.isNullOrBlank() && acodec != "none"
                } ?: requestedFormats.lastOrNull { it.str("url")?.isPlayableHttpUrl() == true }
                val audioUrl = audioFmt?.str("url")?.trim()
                if (!audioUrl.isNullOrBlank()) {
                    return ResolvedStreamBundle(
                        streamUrl = audioUrl,
                        audioStreamUrl = null,
                        userAgent = extractUserAgent(audioFmt) ?: rootUa,
                        headers = mergeStreamHeaders(root, audioFmt),
                    )
                }
            } else {
                val videoFmt = requestedFormats.firstOrNull { fmt ->
                    val url = fmt.str("url")?.takeIf { it.isPlayableHttpUrl() }
                    val vcodec = fmt.str("vcodec")
                    url != null && !vcodec.isNullOrBlank() && vcodec != "none"
                }
                val audioFmt = requestedFormats.firstOrNull { fmt ->
                    val url = fmt.str("url")?.takeIf { it.isPlayableHttpUrl() }
                    val acodec = fmt.str("acodec")
                    val vcodec = fmt.str("vcodec")
                    url != null &&
                        !acodec.isNullOrBlank() &&
                        acodec != "none" &&
                        (vcodec.isNullOrBlank() || vcodec == "none" || url != videoFmt?.str("url"))
                }
                val videoUrl = videoFmt?.str("url")?.trim()
                if (!videoUrl.isNullOrBlank()) {
                    val audioUrl = audioFmt?.str("url")?.trim()?.takeIf { it != videoUrl }
                    return ResolvedStreamBundle(
                        streamUrl = videoUrl,
                        audioStreamUrl = audioUrl,
                        userAgent = extractUserAgent(videoFmt) ?: extractUserAgent(audioFmt) ?: rootUa,
                        height = videoFmt.numInt("height"),
                        fps = videoFmt.numFloat("fps"),
                        headers = mergeStreamHeaders(root, videoFmt, audioFmt),
                    )
                }
            }
        }

        val topUrl = root.str("url")?.trim()?.takeIf { it.isPlayableHttpUrl() }
        if (topUrl != null) {
            return ResolvedStreamBundle(
                streamUrl = topUrl,
                audioStreamUrl = null,
                userAgent = rootUa,
                height = root.numInt("height"),
                fps = root.numFloat("fps"),
                headers = mergeStreamHeaders(root),
            )
        }

        val singleUrl = parseDirectStreamUrl(rawJson, isAudioOnly)
        if (singleUrl != null) {
            val matchedFmt = runCatching { root["formats"]?.jsonArray }.getOrNull()
                ?.mapNotNull { it as? JsonObject }
                ?.lastOrNull { it.str("url") == singleUrl }
            return ResolvedStreamBundle(
                streamUrl = singleUrl,
                audioStreamUrl = null,
                userAgent = matchedFmt?.let { extractUserAgent(it) } ?: rootUa,
                height = matchedFmt?.numInt("height"),
                fps = matchedFmt?.numFloat("fps"),
                headers = mergeStreamHeaders(root, matchedFmt),
            )
        }

        if (!isAudioOnly) {
            val formats = runCatching { root["formats"]?.jsonArray }.getOrNull()
                ?.mapNotNull { it as? JsonObject }
                .orEmpty()
            val bestVideo = formats.filter { fmt ->
                val url = fmt.str("url")?.takeIf { it.isPlayableHttpUrl() }
                val vcodec = fmt.str("vcodec").orEmpty()
                val proto = fmt.str("protocol").orEmpty()
                val h = fmt.numInt("height") ?: 0
                url != null &&
                    vcodec.isNotBlank() &&
                    vcodec != "none" &&
                    !vcodec.startsWith("av01") &&
                    !proto.contains("m3u8", ignoreCase = true) &&
                    h <= 1080
            }.maxWithOrNull(compareBy<JsonObject>({ it.numInt("height") ?: 0 }, { it.numFloat("fps") ?: 0f }))
            val bestAudio = formats.lastOrNull { fmt ->
                val url = fmt.str("url")?.takeIf { it.isPlayableHttpUrl() }
                val acodec = fmt.str("acodec").orEmpty()
                val vcodec = fmt.str("vcodec").orEmpty()
                val proto = fmt.str("protocol").orEmpty()
                url != null &&
                    acodec.isNotBlank() &&
                    acodec != "none" &&
                    (vcodec.isBlank() || vcodec == "none") &&
                    !proto.contains("m3u8", ignoreCase = true)
            }
            val videoUrl = bestVideo?.str("url")?.trim()
            val audioUrl = bestAudio?.str("url")?.trim()
            if (!videoUrl.isNullOrBlank() && !audioUrl.isNullOrBlank()) {
                return ResolvedStreamBundle(
                    streamUrl = videoUrl,
                    audioStreamUrl = audioUrl,
                    userAgent = extractUserAgent(bestVideo) ?: extractUserAgent(bestAudio) ?: rootUa,
                    height = bestVideo.numInt("height"),
                    fps = bestVideo.numFloat("fps"),
                    headers = mergeStreamHeaders(root, bestVideo, bestAudio),
                )
            }
        }
        return null
    }

    private val skippedStreamHeaders = setOf(
        "host",
        "connection",
        "range",
        "content-length",
        "accept-encoding",
        "transfer-encoding",
        "te",
        "keep-alive",
    )

    private fun mergeStreamHeaders(vararg objects: JsonObject?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (obj in objects) {
            val headers = obj?.get("http_headers") as? JsonObject ?: continue
            for ((k, v) in headers) {
                val trimmedKey = k.trim()
                val lowKey = trimmedKey.lowercase(Locale.ROOT)
                if (lowKey.isEmpty() || lowKey in skippedStreamHeaders) continue
                val vs = runCatching { v.jsonPrimitive.contentOrNull }.getOrNull()?.trim()
                if (!vs.isNullOrEmpty() && !vs.any { it == '\r' || it == '\n' }) {
                    out[trimmedKey] = vs
                }
            }
        }
        return out
    }

    private fun extractUserAgent(obj: JsonObject?): String? {
        val headers = obj?.get("http_headers") as? JsonObject ?: return null
        return (headers.str("User-Agent") ?: headers.str("user-agent"))
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    private fun String.isPlayableHttpUrl(): Boolean =
        startsWith("http", ignoreCase = true)

    private val JsonElement?.objOrNull: JsonObject?
        get() = this as? JsonObject

    private val JsonElement?.arrOrNull: JsonArray?
        get() = this as? JsonArray

    private fun JsonObject.str(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun JsonObject.numInt(key: String): Int? =
        runCatching { this[key]?.jsonPrimitive?.intOrNull ?: this[key]?.jsonPrimitive?.floatOrNull?.roundToInt() }.getOrNull()

    private fun JsonObject.numFloat(key: String): Float? =
        runCatching { this[key]?.jsonPrimitive?.floatOrNull }.getOrNull()

    fun shouldRetryYouTubeFallbackClient(
        url: String,
        poToken: String,
        errorMessage: String?,
    ): Boolean {
        if (poToken.isNotBlank()) return false
        val lowUrl = url.lowercase(Locale.ROOT)
        if ("youtube.com" !in lowUrl && "youtu.be" !in lowUrl) return false
        val lowErr = errorMessage.orEmpty().lowercase(Locale.ROOT)
        return "not a bot" in lowErr ||
            "sign in to confirm" in lowErr ||
            "needs to be reloaded" in lowErr ||
            "http error 403" in lowErr
    }
}

data class ResolvedStreamBundle(
    val streamUrl: String,
    val audioStreamUrl: String? = null,
    val userAgent: String? = null,
    val height: Int? = null,
    val fps: Float? = null,
    val headers: Map<String, String> = emptyMap(),
)

data class ProcessExecResult(val out: String = "")

class DownloadController(
    private val context: Context?,
    private val settingsRepository: AppSettingsRepository?,
    private val libraryRepository: MediaLibraryRepository,
    private val appScope: CoroutineScope,
    private val historyRepository: DownloadHistoryRepository = DownloadHistoryRepository(requireNotNull(context)),
    private val engineErrorReasonProvider: () -> String? = { null },
    private val stopForegroundServiceCallback: () -> Unit = {
        context?.let { DownloadForegroundService.dismissNotificationIfIdle(it) }
    },
    private val ytdlpExecutor: suspend (YoutubeDLRequest, String, ((Float, Long, String) -> Unit)?) -> ProcessExecResult = { req, pid, cb ->
        val resp = if (cb != null) {
            YoutubeDL.getInstance().execute(req, pid, cb)
        } else {
            YoutubeDL.getInstance().execute(req, pid)
        }
        ProcessExecResult(out = resp.out.orEmpty())
    },
    private val customSettingsFlow: kotlinx.coroutines.flow.Flow<AppSettings>? = null,
    private val storageDirOverride: File? = null,
) {
    private val effectiveSettingsFlow: kotlinx.coroutines.flow.Flow<AppSettings>
        get() = customSettingsFlow ?: requireNotNull(settingsRepository).settingsFlow

    private val filesDirSafe: File
        get() = storageDirOverride ?: requireNotNull(context).filesDir

    private val cacheDirSafe: File
        get() = storageDirOverride?.let { File(it, "cache").apply { mkdirs() } }
            ?: requireNotNull(context).cacheDir

    private val recovery = (storageDirOverride ?: context?.noBackupFilesDir)?.let(::QueueRecovery)
    private val _queue = MutableStateFlow(recovery?.load().orEmpty())
    private fun checkpointQueue() {
        recovery?.let { disk ->
            synchronized(disk) {
                runCatching { disk.store(_queue.value) }
                    .onFailure { appendLog("Не удалось сохранить очередь: " + it.message) }
            }
        }
    }
    init {
        recovery?.let { disk ->
            appScope.launch(Dispatchers.IO) {
                _queue.map { disk.snapshot(it) }.distinctUntilChanged().collect { checkpointQueue() }
            }
        }
    }
    val queue: StateFlow<List<QueueItem>> = _queue.asStateFlow()

    private val _enqueueNotice = MutableStateFlow<Pair<Long, String>?>(null)
    val enqueueNotice: StateFlow<Pair<Long, String>?> = _enqueueNotice.asStateFlow()

    private val _retryingExportIds = MutableStateFlow<Set<String>>(emptySet())
    val retryingExportIds: StateFlow<Set<String>> = _retryingExportIds.asStateFlow()
    private val _retryingLyricsIds = MutableStateFlow<Set<String>>(emptySet())
    val retryingLyricsIds: StateFlow<Set<String>> = _retryingLyricsIds.asStateFlow()

    fun clearEnqueueNotice() {
        _enqueueNotice.value = null
    }

    @Volatile
    private var cachedSkipDuplicates: Boolean = true

    init {
        appScope.launch {
            effectiveSettingsFlow.collect { s ->
                cachedSkipDuplicates = s.skipDuplicates
            }
        }
    }

    private val _progress = MutableStateFlow(DownloadProgressState())
    val progress: StateFlow<DownloadProgressState> = _progress.asStateFlow()

    private val _isDispatcherActive = MutableStateFlow(false)

    private val _preview = MutableStateFlow<PreviewState>(PreviewState.Idle)
    val preview: StateFlow<PreviewState> = _preview.asStateFlow()

    private val _playlistState = MutableStateFlow<PlaylistLoadState>(PlaylistLoadState.Idle)
    val playlistState: StateFlow<PlaylistLoadState> = _playlistState.asStateFlow()

    private val _searchState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    private val _channelProfileState = MutableStateFlow<ChannelProfileUiState>(ChannelProfileUiState.Closed)
    val channelProfileState: StateFlow<ChannelProfileUiState> = _channelProfileState.asStateFlow()

    private val _musicArtistState = MutableStateFlow<MusicArtistUiState>(MusicArtistUiState.Closed)
    val musicArtistState: StateFlow<MusicArtistUiState> = _musicArtistState.asStateFlow()

    private val _musicSourceProbeState = MutableStateFlow<MusicSourceProbeState>(MusicSourceProbeState.Idle)
    val musicSourceProbeState: StateFlow<MusicSourceProbeState> = _musicSourceProbeState.asStateFlow()

    private val _streamResolveState = MutableStateFlow<StreamResolveState>(StreamResolveState.Idle)
    val streamResolveState: StateFlow<StreamResolveState> = _streamResolveState.asStateFlow()

    private val _isCheckingSubscriptions = MutableStateFlow(false)
    val isCheckingSubscriptions: StateFlow<Boolean> = _isCheckingSubscriptions.asStateFlow()

    private var previewJob: Job? = null
    private var playlistJob: Job? = null
    private var searchJob: Job? = null
    private var channelJob: Job? = null
    private var channelPopularJob: Job? = null
    private var musicArtistJob: Job? = null
    private var musicAlbumJob: Job? = null
    private var sourceProbeJob: Job? = null
    private var streamResolveJob: Job? = null
    private var dispatcherJob: Job? = null
    private val queueLock = Any()
    private val queueWakeSignal = Channel<Unit>(Channel.CONFLATED)
    private val activeProcessIds = ConcurrentHashMap.newKeySet<String>()
    private val activeStagingDirs = ConcurrentHashMap<String, File>()
    private val activeSubJobs = ConcurrentHashMap<String, Job>()

    private fun activeStagingSet(): Set<File> =
        activeStagingDirs.values.map { runCatching { it.canonicalFile }.getOrDefault(it.absoluteFile) }.toSet()
    private val activeAttemptTokens = ConcurrentHashMap<String, String>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val cachedChannelProfiles = ConcurrentHashMap<String, ChannelProfile>()
    private val cachedMusicArtists = ConcurrentHashMap<String, MusicArtistProfile>()
    private val cachedMusicAlbums = ConcurrentHashMap<String, MusicAlbumProfile>()
    private var batchItemIds: Set<String> = emptySet()
    private var batchFloorPercent: Float = 0f

    @Volatile
    private var lastEnsureReady: (suspend () -> Boolean)? = null

    fun clearPreview() {
        previewJob?.cancel()
        _preview.value = PreviewState.Idle
    }

    fun clearPlaylistState() {
        playlistJob?.cancel()
        _playlistState.value = PlaylistLoadState.Idle
    }

    fun clearSearch() {
        searchJob?.cancel()
        _searchState.value = SearchUiState.Idle
    }

    fun clearStreamResolveState() {
        streamResolveJob?.cancel()
        _streamResolveState.value = StreamResolveState.Idle
    }

    fun cacheFetchedChannelProfile(profile: ChannelProfile) {
        cachedChannelProfiles[profile.channelId] = profile
    }

    fun closeChannelProfile() {
        channelJob?.cancel()
        channelPopularJob?.cancel()
        _channelProfileState.value = ChannelProfileUiState.Closed
    }

    fun closeMusicArtistProfile() {
        musicArtistJob?.cancel()
        musicAlbumJob?.cancel()
        _musicArtistState.value = MusicArtistUiState.Closed
    }

    fun closeMusicAlbum() {
        musicAlbumJob?.cancel()
        val cur = _musicArtistState.value
        if (cur is MusicArtistUiState.Loaded) {
            if (cur.standaloneAlbum) {
                _musicArtistState.value = MusicArtistUiState.Closed
            } else {
                _musicArtistState.value = cur.copy(selectedAlbum = null, isAlbumLoading = false, albumError = null)
            }
        }
    }

    fun openMusicArtistProfile(summary: MusicArtistSummary) {
        musicArtistJob?.cancel()
        musicAlbumJob?.cancel()
        val cached = cachedMusicArtists[summary.id]
        if (cached != null) {
            _musicArtistState.value = MusicArtistUiState.Loaded(profile = cached)
            return
        }
        musicArtistJob = appScope.launch {
            _musicArtistState.value = MusicArtistUiState.Loading(summary)
            val result = withContext(Dispatchers.IO) {
                runCatching { MusicDiscoveryClient.fetchArtistProfile(summary) }
            }
            result.onSuccess { profile ->
                cachedMusicArtists[summary.id] = profile
                cachedMusicArtists[profile.summary.id] = profile
                _musicArtistState.value = MusicArtistUiState.Loaded(profile = profile)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _musicArtistState.value = MusicArtistUiState.Error(
                    summary = summary,
                    message = mapFriendlyError(err.message ?: "Не удалось загрузить профиль артиста"),
                )
            }
        }
    }

    fun openMusicAlbum(album: MusicAlbumSummary) {
        musicAlbumJob?.cancel()
        val existingLoaded = _musicArtistState.value as? MusicArtistUiState.Loaded
        val isStandalone = existingLoaded == null || existingLoaded.standaloneAlbum
        val curLoaded = existingLoaded
            ?: MusicArtistUiState.Loaded(
                profile = MusicArtistProfile(
                    summary = MusicArtistSummary(
                        id = album.artist.ifBlank { album.browseId },
                        name = album.artist.ifBlank { album.title },
                        avatarUrl = album.thumbnailUrl,
                    ),
                ),
                standaloneAlbum = true,
            )
        val cached = cachedMusicAlbums[album.browseId]
        if (cached != null && cached.tracks.isNotEmpty()) {
            _musicArtistState.value = curLoaded.copy(
                selectedAlbum = cached,
                isAlbumLoading = false,
                albumError = null,
                standaloneAlbum = isStandalone,
            )
            return
        }
        musicAlbumJob = appScope.launch {
            _musicArtistState.value = curLoaded.copy(
                selectedAlbum = MusicAlbumProfile(summary = album),
                isAlbumLoading = true,
                albumError = null,
                standaloneAlbum = isStandalone,
            )
            val result = withContext(Dispatchers.IO) {
                runCatching { MusicDiscoveryClient.fetchAlbumProfile(album) }
            }
            result.onSuccess { fullAlbum ->
                cachedMusicAlbums[album.browseId] = fullAlbum
                val latestState = (_musicArtistState.value as? MusicArtistUiState.Loaded) ?: curLoaded
                _musicArtistState.value = latestState.copy(
                    selectedAlbum = fullAlbum,
                    isAlbumLoading = false,
                    albumError = null,
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                val latestState = (_musicArtistState.value as? MusicArtistUiState.Loaded) ?: curLoaded
                _musicArtistState.value = latestState.copy(
                    selectedAlbum = MusicAlbumProfile(summary = album),
                    isAlbumLoading = false,
                    albumError = mapFriendlyError(err.message ?: "Не удалось загрузить треклист альбома"),
                )
            }
        }
    }

    fun probeTrackSourcesForDownload(anchor: SearchResultEntry) {
        sourceProbeJob?.cancel()
        sourceProbeJob = appScope.launch {
            _musicSourceProbeState.value = MusicSourceProbeState.Loading(anchor)
            val probed = withContext(Dispatchers.IO) {
                runCancellableCatching { MusicDiscoveryClient.probeTrackSources(anchor) }
                    ?: MusicSourceProbeState.Loaded(
                        anchor = anchor,
                        candidates = if (anchor.source != MediaPlatform.SPOTIFY) {
                            listOf(
                                VerifiedTrackSource(
                                    platform = anchor.source,
                                    entry = anchor,
                                    qualityBadge = anchor.source.badge,
                                    matchScore = 100,
                                )
                            )
                        } else emptyList(),
                    )
            }
            val options = probed.candidates
            val top = options.maxOfOrNull { it.matchScore } ?: 0
            val shortlist = options.filter {
                it.matchScore >= maxOf(65,top-8) && SmartLists.canWatch(it.entry.url) &&
                    (anchor.durationSeconds<=0 || it.entry.durationSeconds<=0 ||
                        kotlin.math.abs(anchor.durationSeconds-it.entry.durationSeconds)<=10)
            }.distinctBy { it.platform }.take(2)
            val measured = if (shortlist.size < 2) emptyMap() else coroutineScope {
                shortlist.map { candidate ->
                    async(Dispatchers.IO) {
                        val url = candidate.entry.url
                        val kbps = withTimeoutOrNull(9000L) {
                            runCancellableCatching {
                                val req = YoutubeDLRequest(url).apply {
                                    addOption("--dump-single-json")
                                    addOption("--skip-download")
                                    addOption("--no-playlist")
                                    addOption("--socket-timeout","5")
                                    addOption("--retries","0")
                                    addOption("--extractor-retries","0")
                                    addOption("--no-warnings")
                                    applyCookiesIfPresent(this)
                                }
                                val json = executeCancellable(req,"match_" + UUID.randomUUID()).out
                                val meta = MetadataJsonParser.parseSingleVideo(json,url)
                                meta?.takeIf { it.formatsProbed && it.availableMusicPresets.isNotEmpty() }?.sourceKbps
                            }
                        }
                        url to kbps
                    }
                }.mapNotNull { val (url,rate)=it.await(); rate?.let { url to it } }.toMap()
            }
            _musicSourceProbeState.value = probed.copy(candidates=MusicDiscoveryClient.prioritizeMeasured(options,measured))
        }
    }

    fun clearSourceProbe() {
        sourceProbeJob?.cancel()
        _musicSourceProbeState.value = MusicSourceProbeState.Idle
    }

    fun openChannelProfile(preview: ChannelSearchEntry) {
        channelJob?.cancel()
        channelPopularJob?.cancel()

        val cached = cachedChannelProfiles[preview.channelId]
        if (cached != null && cached.latestVideos.isNotEmpty()) {
            _channelProfileState.value = ChannelProfileUiState.Loaded(cached)
            appScope.launch {
                settingsRepository?.updateChannelSnapshot(
                    channelId = cached.channelId,
                    lastSeenVideoId = cached.latestVideos.firstOrNull()?.id,
                    bannerUrl = cached.bannerUrl,
                    avatarUrl = cached.avatarUrl,
                    subscriberCountText = cached.subscriberCountText,
                )
            }
            if (cached.popularVideos.isEmpty() && cached.popularToken != null && !cached.isPopularLoading) {
                loadChannelPopular(cached.channelId)
            }
            return
        }

        channelJob = appScope.launch {
            _channelProfileState.value = ChannelProfileUiState.Loading(preview)
            val result = withContext(Dispatchers.IO) {
                runCatching { YoutubeApiClient.fetchChannelProfile(preview) }
            }
            result.onSuccess { profile ->
                cachedChannelProfiles[profile.channelId] = profile
                _channelProfileState.value = ChannelProfileUiState.Loaded(profile)
                settingsRepository?.updateChannelSnapshot(
                    channelId = profile.channelId,
                    lastSeenVideoId = profile.latestVideos.firstOrNull()?.id,
                    bannerUrl = profile.bannerUrl,
                    avatarUrl = profile.avatarUrl,
                    subscriberCountText = profile.subscriberCountText,
                )
                if (profile.popularToken != null && profile.popularVideos.isEmpty()) {
                    loadChannelPopular(profile.channelId)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _channelProfileState.value = ChannelProfileUiState.Error(
                    preview = preview,
                    message = mapFriendlyError(err.message ?: "Не удалось загрузить профиль автора"),
                )
            }
        }
    }

    fun loadChannelPopular(targetChannelId: String? = null) {
        val loaded = (_channelProfileState.value as? ChannelProfileUiState.Loaded)?.profile ?: return
        if (targetChannelId != null && loaded.channelId != targetChannelId) return
        if (loaded.popularVideos.isNotEmpty() || loaded.isPopularLoading) return
        val token = loaded.popularToken ?: return

        channelPopularJob?.cancel()
        channelPopularJob = appScope.launch {
            _channelProfileState.update { state ->
                val cur = (state as? ChannelProfileUiState.Loaded)?.profile
                if (cur?.channelId == loaded.channelId) {
                    ChannelProfileUiState.Loaded(cur.copy(isPopularLoading = true, popularError = null))
                } else state
            }
            val result = withContext(Dispatchers.IO) {
                runCatching { YoutubeApiClient.fetchChannelPopularVideos(token, loaded.title) }
            }
            result.onSuccess { popular ->
                val updated = ((_channelProfileState.value as? ChannelProfileUiState.Loaded)?.profile ?: loaded)
                    .takeIf { it.channelId == loaded.channelId } ?: return@onSuccess
                val finalProfile = updated.copy(
                    popularVideos = popular,
                    isPopularLoading = false,
                    popularError = null,
                )
                cachedChannelProfiles[finalProfile.channelId] = finalProfile
                _channelProfileState.value = ChannelProfileUiState.Loaded(finalProfile)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _channelProfileState.update { state ->
                    val cur = (state as? ChannelProfileUiState.Loaded)?.profile
                    if (cur?.channelId == loaded.channelId) {
                        ChannelProfileUiState.Loaded(
                            cur.copy(
                                isPopularLoading = false,
                                popularError = mapFriendlyError(err.message ?: "Не удалось загрузить популярное"),
                            )
                        )
                    } else state
                }
            }
        }
    }

    fun loadSubscriptionsFeed() {
        closeChannelProfile()
        searchJob?.cancel()
        searchJob = appScope.launch {
            _searchState.value = SearchUiState.Loading("", SearchSource.SUBSCRIPTIONS)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val subs = effectiveSettingsFlow.first().subscribedChannels
                    if (subs.isEmpty()) {
                        return@runCatching YoutubeSearchPage(emptyList(), emptyList())
                    }
                    val profiles = subs.chunked(3).flatMap { batch ->
                        coroutineScope {
                            batch.map { sub ->
                                async(Dispatchers.IO) {
                                    runCancellableCatching {
                                        YoutubeApiClient.fetchChannelProfile(sub.toSearchEntry())
                                    }?.also { prof ->
                                        cachedChannelProfiles[prof.channelId] = prof
                                    }
                                }
                            }.mapNotNull { runCancellableCatching { it.await() } }
                        }
                    }

                    profiles.forEach { prof ->
                        settingsRepository?.updateChannelSnapshot(
                            channelId = prof.channelId,
                            lastSeenVideoId = prof.latestVideos.firstOrNull()?.id,
                            bannerUrl = prof.bannerUrl,
                            avatarUrl = prof.avatarUrl,
                            subscriberCountText = prof.subscriberCountText,
                        )
                    }

                    val profileMap = profiles.associateBy { it.channelId }
                    val channelEntries = subs.map { sub ->
                        val prof = profileMap[sub.channelId]
                        if (prof != null) {
                            ChannelSearchEntry(
                                channelId = prof.channelId,
                                title = prof.title,
                                handle = prof.handle,
                                subscriberCountText = prof.subscriberCountText,
                                description = prof.description,
                                avatarUrl = prof.avatarUrl,
                                bannerUrl = prof.bannerUrl,
                                isVerified = prof.isVerified,
                            )
                        } else {
                            sub.toSearchEntry()
                        }
                    }

                    val interleaved = buildList {
                        val maxPerChannel = 4
                        val seen = mutableSetOf<String>()
                        for (idx in 0 until maxPerChannel) {
                            profiles.forEach { prof ->
                                val item = prof.latestVideos.getOrNull(idx)
                                if (item != null && seen.add(item.id)) {
                                    add(item)
                                }
                            }
                        }
                    }

                    YoutubeSearchPage(videos = interleaved, channels = channelEntries)
                }
            }
            result.onSuccess { page ->
                _searchState.value = SearchUiState.Loaded(
                    query = "",
                    source = SearchSource.SUBSCRIPTIONS,
                    results = page.videos,
                    channels = page.channels,
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _searchState.value = SearchUiState.Error(
                    "",
                    SearchSource.SUBSCRIPTIONS,
                    mapFriendlyError(err.message ?: "Не удалось загрузить ленту подписок"),
                )
            }
        }
    }

    suspend fun checkSubscriptionsNow(): Result<SubscriptionCheckSummary> {
        if (_isCheckingSubscriptions.value) {
            return Result.success(SubscriptionCheckSummary(0, 0, 0, emptyList()))
        }
        _isCheckingSubscriptions.value = true
        return try {
            val ctx = requireNotNull(context) { "Context is required for subscription sync" }
            val app = ctx.applicationContext as com.pontropy.ytplayer.YTPlayerApplication
            runCatching {
                ChannelSubscriptionWorker.runSubscriptionSync(
                    context = ctx,
                    app = app,
                    isBackgroundWorker = false,
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
            }
        } finally {
            _isCheckingSubscriptions.value = false
        }
    }

    suspend fun resolveSearchEntryToMediaEntry(
        entry: SearchResultEntry,
        ensureReady: suspend () -> Boolean,
    ): MediaEntry = withContext(Dispatchers.IO) {
        // 1. Direct SoundCloud progressive HTTP stream (no Python / yt-dlp wait!)
        if (entry.source == MediaPlatform.SOUNDCLOUD || UrlValidator.isSoundCloudUrl(entry.url)) {
            val scBundle = SoundCloudApiClient.resolveDirectStreamBundle(
                entryUrl = entry.url,
                trackId = entry.id,
                streamHint = entry.streamHint,
            )
            if (scBundle != null) {
                return@withContext MediaEntry(
                    id = "stream_${entry.id}",
                    title = entry.title,
                    artist = entry.artist,
                    album = entry.album.ifBlank { "SoundCloud" },
                    sourcePlatform = MediaPlatform.SOUNDCLOUD.id,
                    sourceUrl = entry.url,
                    filePath = "",
                    streamUrl = scBundle.streamUrl,
                    audioStreamUrl = null,
                    streamUserAgent = scBundle.userAgent,
                    fileName = "SOUNDCLOUD.mp3",
                    thumbnailUrl = entry.thumbnailUrl,
                    durationSeconds = entry.durationSeconds,
                    qualityLabel = "SoundCloud",
                    audioLabel = "Онлайн",
                    isAudioOnly = true,
                    fileSizeBytes = 0L,
                    createdAtMillis = System.currentTimeMillis(),
                    isRemoteStream = true,
                )
            }
        }

        // 2. Spotify / Catalog track -> resolve full YT Music or SoundCloud audio source
        var targetEntry = entry
        val isSpotify = entry.source == MediaPlatform.SPOTIFY || UrlValidator.isSpotifyUrl(entry.url)
        if (isSpotify) {
            val matched = SpotifyApiClient.resolveMatchingAudioSource(
                title = entry.title,
                artist = entry.artist,
                expectedDurationSec = entry.durationSeconds,
            )
            if (matched.source == MediaPlatform.SOUNDCLOUD) {
                val scBundle = SoundCloudApiClient.resolveDirectStreamBundle(
                    entryUrl = matched.url,
                    trackId = matched.id,
                    streamHint = matched.streamHint,
                )
                if (scBundle != null) {
                    return@withContext MediaEntry(
                        id = "stream_${entry.id}",
                        title = entry.title,
                        artist = entry.artist,
                        album = entry.album,
                        sourcePlatform = MediaPlatform.SPOTIFY.id,
                        sourceUrl = entry.url,
                        filePath = "",
                        streamUrl = scBundle.streamUrl,
                        audioStreamUrl = null,
                        streamUserAgent = scBundle.userAgent,
                        fileName = "SPOTIFY_SC.mp3",
                        thumbnailUrl = entry.thumbnailUrl ?: matched.thumbnailUrl,
                        durationSeconds = if (entry.durationSeconds > 0) entry.durationSeconds else matched.durationSeconds,
                        qualityLabel = "Spotify · SC",
                        audioLabel = "Онлайн",
                        isAudioOnly = true,
                        fileSizeBytes = 0L,
                        createdAtMillis = System.currentTimeMillis(),
                        isRemoteStream = true,
                    )
                }
            }
            targetEntry = matched
        }

        if (!ensureReady()) {
            error("Движок yt-dlp ещё не готов")
        }

        val audioMode = targetEntry.isMusic || entry.isMusic
        val formatExpr = if (audioMode) {
            "bestaudio[ext=m4a][protocol!*=m3u8]/bestaudio[protocol!*=m3u8]/bestaudio/best"
        } else {
            "bv*[height<=1080][fps<=60][vcodec^=avc1][protocol!*=m3u8]+ba[ext=m4a][protocol!*=m3u8]/" +
                "bv*[height<=1080][fps<=60][vcodec!*=av01][protocol!*=m3u8]+ba[protocol!*=m3u8]/" +
                "best[ext=mp4][height<=1080][vcodec!*=av01][protocol!*=m3u8]/" +
                "best[ext=mp4][protocol!*=m3u8]/best"
        }
        val itemSettings = effectiveSettingsFlow.first()
        fun buildStreamReq(fallbackClientArgs: String? = null): YoutubeDLRequest = YoutubeDLRequest(targetEntry.url).apply {
            addOption("-f", formatExpr)
            addOption("--no-playlist")
            addOption("--dump-single-json")
            addOption("--skip-download")
            addOption("--no-warnings")
            addOption("--retries", "1")
            addOption("--extractor-retries", "1")
            addOption("--socket-timeout", "10")
            if (itemSettings.poToken.isNotBlank()) {
                addOption("--extractor-args", "youtube:po_token=${itemSettings.poToken.trim()}")
            } else if (!fallbackClientArgs.isNullOrBlank()) {
                addOption("--extractor-args", fallbackClientArgs)
            }
            applyCookiesIfPresent(this)
        }
        val resp = try {
            executeCancellable(buildStreamReq(), "stream_${UUID.randomUUID()}")
        } catch (err: Throwable) {
            if (err is CancellationException) throw err
            if (MetadataJsonParser.shouldRetryYouTubeFallbackClient(targetEntry.url, itemSettings.poToken, err.message)) {
                executeCancellable(
                    buildStreamReq("youtube:player_client=tv_simply,web_embedded,web"),
                    "stream_${UUID.randomUUID()}",
                )
            } else {
                throw err
            }
        }
        val streamBundle = MetadataJsonParser.parseDirectStreamBundle(
            rawJson = resp.out,
            isAudioOnly = audioMode,
        ) ?: error("Не удалось получить прямой поток для просмотра")
        val parsedMeta = MetadataJsonParser.parseSingleVideo(resp.out, targetEntry.url)
        val qualityLabel = if (audioMode) {
            if (isSpotify) "Spotify · YTM" else "Онлайн аудио"
        } else {
            val heightPart = streamBundle.height?.takeIf { it > 0 }?.let { "${it}p" }
            val fpsRounded = streamBundle.fps?.roundToInt()?.takeIf { it > 0 }
            val fpsPart = fpsRounded?.takeIf { it > 30 }?.let { "${it}fps" }
            listOfNotNull(heightPart, fpsPart).joinToString(" ").ifBlank { "Онлайн видео" }
        }

        MediaEntry(
            id = "stream_${entry.id}",
            title = if (isSpotify) entry.title else (parsedMeta?.title?.takeIf { it.isNotBlank() } ?: entry.title),
            artist = if (isSpotify) entry.artist else (parsedMeta?.artist?.takeIf { it.isNotBlank() } ?: entry.artist),
            album = entry.album,
            sourcePlatform = entry.source.id,
            sourceUrl = entry.url,
            filePath = "",
            streamUrl = streamBundle.streamUrl,
            audioStreamUrl = streamBundle.audioStreamUrl,
            streamUserAgent = streamBundle.userAgent,
            streamHeaders = streamBundle.headers,
            fileName = if (audioMode) "STREAM_AUDIO.m4a" else "STREAM_ONLINE.mp4",
            thumbnailUrl = (if (isSpotify) entry.thumbnailUrl else parsedMeta?.thumbnailUrl) ?: entry.thumbnailUrl,
            durationSeconds = parsedMeta?.durationSeconds?.takeIf { it > 0 } ?: entry.durationSeconds,
            qualityLabel = qualityLabel,
            audioLabel = if (streamBundle.audioStreamUrl != null) "DASH" else "Поток",
            isAudioOnly = audioMode,
            fileSizeBytes = 0L,
            createdAtMillis = System.currentTimeMillis(),
            isRemoteStream = true,
        )
    }

    suspend fun fetchRadioWaveEntries(
        seedEntry: MediaEntry,
        moodQuery: String = "",
        excludeVideoIds: Set<String> = emptySet(),
        ensureReady: suspend () -> Boolean,
    ): List<MediaEntry> = withContext(Dispatchers.IO) {
        var seedId = MetadataJsonParser.extractYouTubeVideoId(seedEntry.sourceUrl)
        if (seedId == null) {
            val cleanedQuery = listOfNotNull(
                YoutubeApiClient.cleanPotokSeedQuery(seedEntry.artist, seedEntry.title).takeIf { it.isNotBlank() },
                moodQuery.trim().takeIf { it.isNotBlank() },
            ).joinToString(" ")
            if (cleanedQuery.isNotBlank()) {
                val found = YoutubeApiClient.searchYtMusic(cleanedQuery, limit = 6)
                val best = YoutubeApiClient.pickBestPotokCandidate(found, cleanedQuery)
                seedId = best?.let { MetadataJsonParser.extractYouTubeVideoId(it.url) ?: it.id }
            }
        }
        val cleanSeed = seedId ?: return@withContext emptyList()
        val radioList = YoutubeApiClient.fetchYtMusicRadio(cleanSeed, limit = 16)
        if (radioList.isEmpty()) return@withContext emptyList()
        resolvePotokCandidateList(radioList, excludeVideoIds, ensureReady)
    }

    suspend fun fetchPotokSeedlessEntries(
        moodQuery: String = "",
        excludeVideoIds: Set<String> = emptySet(),
        ensureReady: suspend () -> Boolean,
    ): List<MediaEntry> = withContext(Dispatchers.IO) {
        val libTracks = libraryRepository.entries.value.filter { it.isAudioOnly && !it.isRemoteStream }
        if (moodQuery.isBlank() && libTracks.isNotEmpty()) {
            val favOrRandom = libTracks.filter { it.isFavorite }.ifEmpty { libTracks }.random()
            val fromSeed = fetchRadioWaveEntries(favOrRandom, moodQuery = "", excludeVideoIds = excludeVideoIds, ensureReady = ensureReady)
            if (fromSeed.isNotEmpty()) return@withContext fromSeed
        }
        val effectiveQuery = when (moodQuery.trim().lowercase()) {
            "focus", "фокус" -> "lofi instrumental beats focus"
            "energy", "энергия" -> "electronic workout phonk energy music"
            "chill", "спокойно" -> "chill indie ambient relax music"
            "hits", "новинки" -> "new pop music hits 2026"
            else -> moodQuery.trim().ifBlank { "popular music mix" }
        }
        val searchHits = YoutubeApiClient.searchYtMusic(effectiveQuery, limit = 10)
        val anchor = searchHits.firstOrNull { (MetadataJsonParser.extractYouTubeVideoId(it.url) ?: it.id) !in excludeVideoIds }
            ?: searchHits.firstOrNull()
            ?: return@withContext emptyList()
        val anchorId = MetadataJsonParser.extractYouTubeVideoId(anchor.url) ?: anchor.id
        val radioList = YoutubeApiClient.fetchYtMusicRadio(anchorId, limit = 16).ifEmpty { searchHits }
        resolvePotokCandidateList(radioList, excludeVideoIds, ensureReady)
    }

    private suspend fun resolvePotokCandidateList(
        rawCandidates: List<SearchResultEntry>,
        excludeVideoIds: Set<String>,
        ensureReady: suspend () -> Boolean,
    ): List<MediaEntry> = coroutineScope {
        val picked = mutableListOf<SearchResultEntry>()
        val artistCounts = HashMap<String, Int>()
        for (item in rawCandidates) {
            val vid = MetadataJsonParser.extractYouTubeVideoId(item.url) ?: item.id
            if (vid in excludeVideoIds) continue
            val artistKey = item.artist.trim().lowercase()
            if (artistKey.isNotEmpty()) {
                val c = artistCounts[artistKey] ?: 0
                if (c >= 2) continue
                artistCounts[artistKey] = c + 1
            }
            picked.add(item)
            if (picked.size >= 5) break
        }
        if (picked.isEmpty()) {
            val fresh = rawCandidates.filter { (MetadataJsonParser.extractYouTubeVideoId(it.url) ?: it.id) !in excludeVideoIds }
            picked.addAll(fresh.ifEmpty { rawCandidates }.take(5))
        }
        picked.map { item ->
            async(Dispatchers.IO) {
                runCancellableCatching { resolveSearchEntryToMediaEntry(item, ensureReady) }
                    ?.copy(qualityLabel = "Поток (Beta)")
            }
        }.mapNotNull { it.await() }
    }

    fun resolveAndPlayOnline(
        entry: SearchResultEntry,
        ensureReady: suspend () -> Boolean,
        onReadyToPlay: (MediaEntry) -> Unit,
    ) {
        streamResolveJob?.cancel()
        streamResolveJob = appScope.launch {
            _streamResolveState.value = StreamResolveState.Loading(entry)
            val result = runCatching { resolveSearchEntryToMediaEntry(entry, ensureReady) }
            result.onSuccess { remoteEntry ->
                _streamResolveState.value = StreamResolveState.Idle
                onReadyToPlay(remoteEntry)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _streamResolveState.value = StreamResolveState.Error(
                    entry = entry,
                    message = mapFriendlyError(err.message ?: "Не удалось открыть онлайн-просмотр"),
                )
            }
        }
    }

    fun searchCatalog(
        rawQuery: String,
        source: SearchSource,
        ensureReady: suspend () -> Boolean,
    ) {
        if (source == SearchSource.SUBSCRIPTIONS) {
            loadSubscriptionsFeed()
            return
        }
        val query = rawQuery.trim()
        if (query.isBlank()) {
            clearSearch()
            return
        }

        closeChannelProfile()
        closeMusicArtistProfile()
        searchJob?.cancel()
        searchJob = appScope.launch {
            _searchState.value = SearchUiState.Loading(query, source)
            var spCollection: SpotifyCollection? = null
            var musicArtists: List<MusicArtistSummary> = emptyList()
            var musicAlbums: List<MusicAlbumSummary> = emptyList()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // Direct Spotify URL pasted in music search
                    val maybeSpotifyResolved = if (source.section == AppSection.MUSIC && UrlValidator.isSpotifyUrl(query)) {
                        SpotifyApiClient.resolveShortSpotifyUrl(query)
                    } else query
                    val spTarget = if (source.section == AppSection.MUSIC) SpotifyApiClient.parseSpotifyTarget(maybeSpotifyResolved) else null
                    if (spTarget != null) {
                        if (spTarget.kind == "artist") {
                            val spArtistPage = MusicDiscoveryClient.searchArtistFromSpotifyUrl(maybeSpotifyResolved)
                            musicArtists = spArtistPage.artists
                            musicAlbums = spArtistPage.albums
                            return@runCatching YoutubeSearchPage(videos = spArtistPage.tracks, channels = emptyList())
                        }
                        val col = SpotifyApiClient.fetchCollection(maybeSpotifyResolved)
                        spCollection = col
                        return@runCatching YoutubeSearchPage(videos = col.tracks, channels = emptyList())
                    }

                    when (source) {
                        SearchSource.SUBSCRIPTIONS -> YoutubeSearchPage(emptyList(), emptyList())
                        SearchSource.AUTHORS -> {
                            val page = YoutubeApiClient.fetchSearchPage(
                                query = query,
                                innerTubeParams = YoutubeApiClient.CHANNEL_SEARCH_PARAMS,
                                webSp = YoutubeApiClient.CHANNEL_SEARCH_SP,
                            )
                            val enriched = enrichChannelsWithBanners(page.channels, maxEnrich = 4)
                            YoutubeSearchPage(videos = emptyList(), channels = enriched)
                        }
                        SearchSource.YOUTUBE -> {
                            val page = YoutubeApiClient.fetchSearchPage(query = query)
                            if (page.videos.isNotEmpty() || page.channels.isNotEmpty()) {
                                val enriched = enrichChannelsWithBanners(page.channels, maxEnrich = 1)
                                return@runCatching YoutubeSearchPage(videos = page.videos, channels = enriched)
                            }
                            if (!ensureReady()) {
                                error("Движок yt-dlp ещё не готов")
                            }
                            val req = YoutubeDLRequest("ytsearch15:$query").apply {
                                addOption("--flat-playlist")
                                addOption("--dump-single-json")
                                addOption("--skip-download")
                                addOption("--no-warnings")
                                applyCookiesIfPresent(this)
                            }
                            val resp = executeCancellable(req, "search_${UUID.randomUUID()}")
                            val parsed = MetadataJsonParser.parseSearchResults(
                                rawJson = resp.out,
                                isMusicSource = false,
                            )
                            YoutubeSearchPage(videos = parsed, channels = emptyList())
                        }
                        SearchSource.MUSIC_ALL,
                        SearchSource.MUSIC_TRACKS,
                        SearchSource.MUSIC_ARTISTS,
                        SearchSource.MUSIC_ALBUMS -> {
                            val page = MusicDiscoveryClient.searchUnified(query, source)
                            musicArtists = page.artists
                            musicAlbums = page.albums
                            if (page.tracks.isNotEmpty() || page.artists.isNotEmpty() || page.albums.isNotEmpty()) {
                                return@runCatching YoutubeSearchPage(videos = page.tracks, channels = emptyList())
                            }
                            if ((source == SearchSource.MUSIC_ALL || source == SearchSource.MUSIC_TRACKS) && ensureReady()) {
                                val req = YoutubeDLRequest(
                                    "https://music.youtube.com/search?q=${URLEncoder.encode(query, "UTF-8")}"
                                ).apply {
                                    addOption("--flat-playlist")
                                    addOption("--playlist-end", "18")
                                    addOption("--dump-single-json")
                                    addOption("--skip-download")
                                    addOption("--no-warnings")
                                    applyCookiesIfPresent(this)
                                }
                                val resp = executeCancellable(req, "search_${UUID.randomUUID()}")
                                val parsed = MetadataJsonParser.parseSearchResults(
                                    rawJson = resp.out,
                                    isMusicSource = true,
                                )
                                YoutubeSearchPage(videos = parsed, channels = emptyList())
                            } else {
                                YoutubeSearchPage(videos = emptyList(), channels = emptyList())
                            }
                        }
                    }
                }
            }
            result.onSuccess { page ->
                if (page.videos.isEmpty() && page.channels.isEmpty() && musicArtists.isEmpty() && musicAlbums.isEmpty()) {
                    _searchState.value = SearchUiState.Error(query, source, "По запросу ничего не найдено")
                } else {
                    val col = spCollection
                    _searchState.value = SearchUiState.Loaded(
                        query = query,
                        source = source,
                        results = page.videos,
                        channels = page.channels,
                        artists = musicArtists,
                        albums = musicAlbums,
                        collectionTitle = col?.title,
                        collectionSubtitle = col?.subtitle,
                        collectionCoverUrl = col?.thumbnailUrl,
                        collectionUrl = col?.takeIf { it.tracks.size > 1 }?.let { query },
                    )
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _searchState.value = SearchUiState.Error(
                    query,
                    source,
                    mapFriendlyError(err.message ?: "Не удалось выполнить поиск"),
                )
            }
        }
    }

    private suspend fun enrichChannelsWithBanners(
        channels: List<ChannelSearchEntry>,
        maxEnrich: Int,
    ): List<ChannelSearchEntry> {
        if (channels.isEmpty() || maxEnrich <= 0) return channels
        val toEnrich = channels.take(maxEnrich)
        val enrichedMap = withTimeoutOrNull(2_800L) {
            coroutineScope {
                toEnrich.map { ch ->
                    async(Dispatchers.IO) {
                        val profile = cachedChannelProfiles[ch.channelId]
                            ?: runCancellableCatching { YoutubeApiClient.fetchChannelProfile(ch) }?.also {
                                cachedChannelProfiles[ch.channelId] = it
                            }
                        ch.channelId to profile
                    }
                }.mapNotNull { def ->
                    runCancellableCatching { def.await() }
                }.toMap()
            }
        }.orEmpty()

        return channels.map { ch ->
            val p = enrichedMap[ch.channelId] ?: return@map ch
            ch.copy(
                title = p.title.ifBlank { ch.title },
                handle = p.handle.ifBlank { ch.handle },
                subscriberCountText = p.subscriberCountText.ifBlank { ch.subscriberCountText },
                description = p.description.ifBlank { ch.description },
                avatarUrl = p.avatarUrl ?: ch.avatarUrl,
                bannerUrl = p.bannerUrl ?: ch.bannerUrl,
                isVerified = ch.isVerified || p.isVerified,
            )
        }
    }

    fun fetchPreview(url: String, ensureReady: suspend () -> Boolean) {
        val cleaned = UrlValidator.normalizeSpotifyUriToUrl(url)
        if (!UrlValidator.isValidHttpUrl(cleaned)) {
            clearPreview()
            return
        }
        val current = _preview.value
        if ((current is PreviewState.Loaded && current.preview.url == cleaned) ||
            (current is PreviewState.Loading && current.url == cleaned)
        ) return

        previewJob?.cancel()
        previewJob = appScope.launch {
            _preview.value = PreviewState.Loading(cleaned)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // Direct Spotify URL or catalog match resolution without yt-dlp
                    if (UrlValidator.isSpotifyUrl(cleaned) || SpotifyApiClient.parseSpotifyTarget(cleaned) != null) {
                        val resolvedSp = SpotifyApiClient.resolveShortSpotifyUrl(cleaned)
                        if (resolvedSp.startsWith("spotify-match://", ignoreCase = true)) {
                            val rawPair = runCatching {
                                java.net.URLDecoder.decode(resolvedSp.removePrefix("spotify-match://"), "UTF-8")
                            }.getOrDefault("")
                            val parts = rawPair.split(" - ", limit = 2)
                            val artistPart = if (parts.size == 2) parts[0].trim() else "Spotify"
                            val titlePart = if (parts.size == 2) parts[1].trim() else rawPair.ifBlank { "Трек" }
                            return@runCatching VideoPreview(
                                url = cleaned,
                                title = titlePart,
                                artist = artistPart,
                                album = "Spotify Match",
                                durationSeconds = 0,
                                thumbnailUrl = null,
                                maxHeight = null,
                                hasRussianAudio = false,
                                hasOriginalAudio = true,
                                isMusic = true,
                                isPlaylist = false,
                                availableVideoPresets = emptyList(),
                                availableMusicPresets = QualityPreset.musicEntries,
                                formatsProbed = true,
                            )
                        }
                        val col = SpotifyApiClient.fetchCollection(resolvedSp)
                        if (col.kind != "track" || col.tracks.size > 1) {
                            val plEntries = col.tracks.map { t ->
                                PlaylistTrackEntry(
                                    id = t.id,
                                    url = t.url,
                                    title = t.title,
                                    artist = t.artist,
                                    album = t.album,
                                    durationSeconds = t.durationSeconds,
                                    thumbnailUrl = t.thumbnailUrl,
                                )
                            }
                            if (_playlistState.value is PlaylistLoadState.Idle) {
                                _playlistState.value = PlaylistLoadState.Loaded(col.title, plEntries)
                            }
                            return@runCatching VideoPreview(
                                url = cleaned,
                                title = "${col.title} (${plEntries.size})",
                                artist = col.subtitle.ifBlank { "Spotify ${col.kind}" },
                                album = col.title,
                                durationSeconds = 0,
                                thumbnailUrl = col.thumbnailUrl,
                                maxHeight = null,
                                hasRussianAudio = false,
                                hasOriginalAudio = true,
                                isMusic = true,
                                isPlaylist = true,
                                availableVideoPresets = emptyList(),
                                availableMusicPresets = QualityPreset.musicEntries,
                                formatsProbed = true,
                            )
                        } else {
                            val tr = col.tracks.first()
                            return@runCatching VideoPreview(
                                url = cleaned,
                                title = tr.title,
                                artist = tr.artist,
                                album = tr.album,
                                durationSeconds = tr.durationSeconds,
                                thumbnailUrl = tr.thumbnailUrl,
                                maxHeight = null,
                                hasRussianAudio = false,
                                hasOriginalAudio = true,
                                isMusic = true,
                                isPlaylist = false,
                                availableVideoPresets = emptyList(),
                                availableMusicPresets = QualityPreset.musicEntries,
                                formatsProbed = true,
                            )
                        }
                    }

                    if (!ensureReady()) {
                        error("Движок yt-dlp ещё не готов")
                    }
                    if (UrlValidator.isPurePlaylistUrl(cleaned)) {
                        val req = YoutubeDLRequest(cleaned).apply {
                            addOption("--flat-playlist")
                            addOption("--dump-single-json")
                            addOption("--skip-download")
                            addOption("--no-warnings")
                            applyCookiesIfPresent(this)
                        }
                        val resp = executeCancellable(req, "preview_pl_${UUID.randomUUID()}")
                        val parsedPl = MetadataJsonParser.parsePlaylist(resp.out)
                        if (parsedPl != null) {
                            val (plTitle, entries) = parsedPl
                            if (_playlistState.value is PlaylistLoadState.Idle) {
                                _playlistState.value = PlaylistLoadState.Loaded(plTitle, entries)
                            }
                            return@runCatching VideoPreview(
                                url = cleaned,
                                title = "$plTitle (${entries.size})",
                                artist = "Плейлист / альбом",
                                durationSeconds = 0,
                                thumbnailUrl = entries.firstOrNull()?.thumbnailUrl,
                                maxHeight = null,
                                hasRussianAudio = false,
                                hasOriginalAudio = false,
                                isMusic = cleaned.contains("music.youtube.com", ignoreCase = true),
                                isPlaylist = true,
                            )
                        }
                    }

                    val req = YoutubeDLRequest(cleaned).apply {
                        addOption("--dump-single-json")
                        addOption("--no-playlist")
                        addOption("--skip-download")
                        addOption("--no-warnings")
                        applyCookiesIfPresent(this)
                    }
                    val resp = executeCancellable(req, "preview_${UUID.randomUUID()}")
                    val parsed = MetadataJsonParser.parseSingleVideo(resp.out, cleaned)
                    if (parsed != null) return@runCatching parsed

                    // Fallback to mapper getInfo if JSON output was empty
                    val infoReq = YoutubeDLRequest(cleaned).apply {
                        addOption("--no-playlist")
                        addOption("--no-warnings")
                        applyCookiesIfPresent(this)
                    }
                    val info = YoutubeDL.getInstance().getInfo(infoReq)
                    val formats = info.formats.orEmpty()
                    val hasRu = formats.any { fmt ->
                        val acodec = fmt.acodec
                        acodec != null && acodec != "none" &&
                            (fmt.formatNote?.contains("Russian", ignoreCase = true) == true ||
                                fmt.formatId?.contains("ru", ignoreCase = true) == true)
                    }
                    val hasOrig = formats.any { fmt ->
                        fmt.formatNote?.contains("original", ignoreCase = true) == true
                    }
                    val maxH = formats.mapNotNull { fmt ->
                        if (fmt.vcodec != null && fmt.vcodec != "none" && fmt.height > 0) fmt.height else null
                    }.maxOrNull()
                    VideoPreview(
                        url = cleaned,
                        title = info.title?.takeIf { it.isNotBlank() } ?: cleaned,
                        artist = info.uploader?.takeIf { it.isNotBlank() } ?: "",
                        durationSeconds = info.duration,
                        thumbnailUrl = info.thumbnail,
                        maxHeight = maxH,
                        hasRussianAudio = hasRu,
                        hasOriginalAudio = hasOrig,
                        isMusic = cleaned.contains("music.youtube.com", ignoreCase = true),
                        isPlaylist = UrlValidator.isPlaylistUrl(cleaned),
                    )
                }
            }

            result.onSuccess { meta ->
                _preview.value = PreviewState.Loaded(meta)
                _queue.update { list ->
                    list.map { item ->
                        if (item.url == cleaned && item.title == null) {
                            item.copy(
                                title = meta.title,
                                artist = meta.artist,
                                thumbnailUrl = meta.thumbnailUrl,
                                durationSeconds = meta.durationSeconds,
                            )
                        } else {
                            item
                        }
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _preview.value = PreviewState.Error(
                    cleaned,
                    mapFriendlyError(err.message ?: "Не удалось получить превью"),
                )
            }
        }
    }

    internal suspend fun inspectPlaylist(cleaned: String, ensureReady: suspend () -> Boolean): Pair<String, List<PlaylistTrackEntry>> =
        withContext(Dispatchers.IO) {
                runCatching {
                    val resolvedSp = if (UrlValidator.isSpotifyUrl(cleaned)) {
                        SpotifyApiClient.resolveShortSpotifyUrl(cleaned)
                    } else cleaned
                    if (SpotifyApiClient.parseSpotifyTarget(resolvedSp) != null) {
                        val col = SpotifyApiClient.fetchCollection(resolvedSp)
                        val plEntries = col.tracks.map { t ->
                            PlaylistTrackEntry(
                                id = t.id,
                                url = t.url,
                                title = t.title,
                                artist = t.artist,
                                album = t.album,
                                durationSeconds = t.durationSeconds,
                                thumbnailUrl = t.thumbnailUrl,
                            )
                        }
                        if (plEntries.isEmpty()) throw IllegalStateException("Список треков Spotify пуст")
                        return@runCatching col.title to plEntries
                    }

                    if (!ensureReady()) {
                        error("Движок yt-dlp ещё не готов")
                    }
                    val req = YoutubeDLRequest(cleaned).apply {
                        addOption("--flat-playlist")
                        addOption("--dump-single-json")
                        addOption("--skip-download")
                        addOption("--no-warnings")
                        applyCookiesIfPresent(this)
                    }
                    val resp = executeCancellable(req, "pl_${UUID.randomUUID()}")
                    MetadataJsonParser.parsePlaylist(resp.out)
                        ?: throw IllegalStateException("Плейлист пуст или не распознан")
                }.getOrThrow()
        }

    fun loadPlaylistEntries(url: String, ensureReady: suspend () -> Boolean) {
        val cleaned = UrlValidator.normalizeSpotifyUriToUrl(url)
        playlistJob?.cancel()
        playlistJob = appScope.launch {
            _playlistState.value = PlaylistLoadState.Loading(cleaned)
            val result = runCatching { inspectPlaylist(cleaned, ensureReady) }
            result.onSuccess { (title, entries) ->
                _playlistState.value = PlaylistLoadState.Loaded(title, entries)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                _playlistState.value = PlaylistLoadState.Error(
                    mapFriendlyError(err.message ?: "Не удалось загрузить список плейлиста"),
                )
            }
        }
    }

    fun enqueueSpecs(
        specs: List<PendingDownloadSpec>,
        startForegroundService: Boolean = true,
        forceRedownload: Boolean = false,
        ensureReady: suspend () -> Boolean,
    ): Int {
        if (specs.isEmpty()) return 0
        val loadedMeta = (_preview.value as? PreviewState.Loaded)?.preview

        val candidateItems = specs.map { spec ->
            val matchedMeta = loadedMeta?.takeIf { it.url == spec.url }
            val derivedSource = when (UrlValidator.classifyUrl(spec.url)) {
                UrlKind.SPOTIFY -> "Spotify"
                UrlKind.SOUNDCLOUD -> "SoundCloud"
                UrlKind.YOUTUBE_MUSIC -> "YT Music"
                else -> spec.sourceLabel
            }
            QueueItem(
                id = UUID.randomUUID().toString(),
                url = spec.url,
                title = spec.title ?: matchedMeta?.title,
                artist = spec.artist.ifBlank { matchedMeta?.artist.orEmpty() },
                album = spec.album.ifBlank { matchedMeta?.album.orEmpty() },
                thumbnailUrl = spec.thumbnailUrl ?: matchedMeta?.thumbnailUrl,
                durationSeconds = if (spec.durationSeconds > 0) spec.durationSeconds else (matchedMeta?.durationSeconds ?: 0),
                quality = spec.preset,
                audioCode = spec.audioCode,
                section = spec.section,
                sourceLabel = derivedSource,
                metadataLocked = spec.metadataLocked || UrlValidator.isSpotifyUrl(spec.url),
                downloadSubtitles = spec.downloadSubtitles,
                sponsorBlock = spec.sponsorBlock,
                formatSuffix = spec.formatSuffix,
            )
        }

        lastEnsureReady = ensureReady
        var skippedDups = 0
        var newItems: List<QueueItem> = emptyList()
        synchronized(queueLock) {
            val currentQueue = _queue.value
            val seenBatchKeys = HashSet<String>()
            newItems = candidateItems.filter { item ->
                val mkey = MediaKeyNormalizer.extractCanonicalMediaKey(item.url, item.title, item.artist)
                val normAudio = MediaKeyNormalizer.normalizeAudioCode(item.audioCode)
                val batchDupKey = "${item.section.id}|${item.quality.id}|$normAudio|$mkey"
                if (!seenBatchKeys.add(batchDupKey)) {
                    skippedDups++
                    return@filter false
                }
                val dupActive = currentQueue.any { q ->
                    (q.status == QueueItemStatus.PENDING || q.status == QueueItemStatus.DOWNLOADING) &&
                        q.section == item.section &&
                        q.quality == item.quality &&
                        MediaKeyNormalizer.normalizeAudioCode(q.audioCode) == normAudio &&
                        MediaKeyNormalizer.extractCanonicalMediaKey(q.url, q.title, q.artist) == mkey
                }
                if (dupActive) {
                    skippedDups++
                    return@filter false
                }
                if (!forceRedownload && cachedSkipDuplicates) {
                    val existing = historyRepository.findExistingDuplicate(
                        mediaKey = mkey,
                        section = item.section.id,
                        qualityId = item.quality.id,
                        audioCode = normAudio,
                    )
                    if (existing != null) {
                        skippedDups++
                        appendLog("⏭ Пропущено (уже скачано): ${item.displayTitle}")
                        return@filter false
                    }
                }
                true
            }
            if (newItems.isNotEmpty()) {
                val wasRunning = _progress.value.isActive
                _queue.update { it + newItems }
                batchItemIds = if (wasRunning) {
                    batchItemIds + newItems.map { it.id }
                } else {
                    batchFloorPercent = 0f
                    newItems.map { it.id }.toSet()
                }
            }
        }

        if (skippedDups > 0 && newItems.isEmpty()) {
            _enqueueNotice.value = System.currentTimeMillis() to "Уже скачано (пропущено по анти-дубликату)"
            return 0
        }
        if (skippedDups > 0) {
            _enqueueNotice.value = System.currentTimeMillis() to "Добавлено: ${newItems.size}, пропущено дубликатов: $skippedDups"
        }
        if (newItems.isEmpty()) return 0

        val fmtSummary = newItems.map { it.quality.shortLabel }.distinct().take(4).joinToString(", ")
        appendLog("В очередь: ${newItems.size} задач ($fmtSummary)")

        if (startForegroundService) {
            context?.let { DownloadForegroundService.ensureStarted(it) }
        }

        synchronized(queueLock) {
            queueWakeSignal.trySend(Unit)
            if (dispatcherJob?.isActive != true) {
                _isDispatcherActive.value = true
                dispatcherJob = appScope.launch {
                    runQueuePool(ensureReady)
                }
            }
        }
        return newItems.size
    }

    suspend fun awaitIdleQueue() {
        _queue.first { list ->
            list.none { it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING }
        }
        _isDispatcherActive.first { !it }
    }

    fun retryHistoryEntry(entry: DownloadHistoryEntry, ensureReady: suspend () -> Boolean) {
        val normSection = entry.section.trim().lowercase(Locale.ROOT)
        val section = if (normSection == AppSection.MUSIC.id) AppSection.MUSIC else AppSection.VIDEO
        val normQuality = MediaKeyNormalizer.normalizeQualityId(entry.quality)
        val preset = when (normQuality) {
            "640x480", "480p" -> QualityPreset.VIDEO_720P
            else -> QualityPreset.fromIdOrNull(normQuality)
        } ?: if (section == AppSection.MUSIC) QualityPreset.AUDIO_MP3 else QualityPreset.VIDEO_MAX
        val spec = PendingDownloadSpec(
            url = entry.url,
            preset = preset,
            audioCode = MediaKeyNormalizer.normalizeAudioCode(entry.audioCode),
            title = entry.title,
            artist = entry.artist,
            album = entry.album,
            section = section,
            sourceLabel = "История",
            metadataLocked = preset.isAudioOnly,
        )
        enqueueSpecs(listOf(spec), forceRedownload = true, ensureReady = ensureReady)
    }

    fun retryQueueItem(
        itemId: String,
        startForegroundService: Boolean = true,
        ensureReady: (suspend () -> Boolean)? = lastEnsureReady,
    ) {
        val readyCheck = ensureReady ?: return
        lastEnsureReady = readyCheck
        var retriedItem: QueueItem? = null
        synchronized(queueLock) {
            _queue.update { list ->
                retriedItem = null
                val requested = list.firstOrNull { it.id==itemId } ?: return@update list
                if (list.any { q -> q.id!=itemId && q.status in listOf(QueueItemStatus.PENDING, QueueItemStatus.DOWNLOADING) &&
                        q.section==requested.section && q.url==requested.url && q.quality==requested.quality && q.audioCode==requested.audioCode }) {
                    return@update list
                }
                list.map { item ->
                    if (item.id == itemId && item.status in setOf(QueueItemStatus.ERROR, QueueItemStatus.CANCELLED)) {
                        val nextItem = item.copy(
                            status = QueueItemStatus.PENDING,
                            progressPercent = 0f,
                            stageLabel = "В очереди",
                            errorMessage = null,
                        )
                        retriedItem = nextItem
                        nextItem
                    } else {
                        item
                    }
                }
            }
            if (retriedItem != null) {
                cancelledIds.remove(itemId)
                // Invalidate any dying previous attempt so it cannot overwrite this retried item with ERROR/DONE.
                activeAttemptTokens.remove(itemId)
                if (!_progress.value.isActive) {
                    batchFloorPercent = 0f
                    batchItemIds = setOf(itemId)
                } else {
                    batchItemIds = batchItemIds + itemId
                }
            }
        }
        val target = retriedItem ?: return
        appendLog("Повтор загрузки: ${target.displayTitle}")
        if (startForegroundService) {
            context?.let { DownloadForegroundService.ensureStarted(it) }
        }
        synchronized(queueLock) {
            queueWakeSignal.trySend(Unit)
            if (dispatcherJob?.isActive != true) {
                _isDispatcherActive.value = true
                dispatcherJob = appScope.launch {
                    runQueuePool(readyCheck)
                }
            }
        }
    }

    internal var onBeforeRecordErrorForTest: ((String) -> Unit)? = null

    private fun canonicalPathSafe(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.absolutePath }

    suspend fun retryExportSuspend(itemId: String): PublicExportResult {
        var claimed = false
        _retryingExportIds.update { cur ->
            if (itemId in cur) {
                claimed = false
                cur
            } else {
                claimed = true
                cur + itemId
            }
        }
        if (!claimed) {
            return PublicExportResult(PublicExportState.FAILED, "Экспорт уже выполняется...")
        }
        try {
            val item = _queue.value.firstOrNull { it.id == itemId }
                ?: return PublicExportResult(PublicExportState.FAILED, "Задача не найдена")
            val targetIds = item.pendingExportEntryIds.ifEmpty { item.savedEntryIds }
            if (targetIds.isEmpty()) {
                return PublicExportResult(PublicExportState.FAILED, "Нет сохранённой внутренней копии для экспорта")
            }
            val entriesById = libraryRepository.entries.value.associateBy { it.id }
            val missingIds = targetIds.filter { it !in entriesById }
            val entriesToExport = targetIds.mapNotNull { entriesById[it] }
            if (entriesToExport.isEmpty()) {
                val missingText = "Отсутствуют внутренние файлы: ${missingIds.joinToString(", ")}"
                _queue.update { list ->
                    list.map { q ->
                        if (q.id == itemId) {
                            q.copy(
                                status = QueueItemStatus.EXPORT_FAILED,
                                stageLabel = "Файлы отсутствуют",
                                errorMessage = missingText,
                                pendingExportEntryIds = missingIds,
                            )
                        } else {
                            q
                        }
                    }
                }
                appendLog("Повторный экспорт невозможен: $missingText")
                return PublicExportResult(PublicExportState.FAILED, missingText)
            }

            val dlSettings = effectiveSettingsFlow.first()
            val customTreeUri = if (item.quality.isAudioOnly) {
                dlSettings.musicTreeUri
            } else {
                dlSettings.videoTreeUri
            }
            val failedPresentIds = mutableListOf<String>()
            val failureMessages = mutableListOf<String>()
            val remainingPendingIds = targetIds.toMutableList()
            var exportedCount = 0
            var lastResult = PublicExportResult(PublicExportState.INTERNAL_ONLY)
            for (entry in entriesToExport) {
                val res = libraryRepository.retryExportEntry(
                    entry = entry,
                    exportPublic = dlSettings.exportToPublicDownloads,
                    customTreeUri = customTreeUri,
                )
                if (res.state == PublicExportState.FAILED) {
                    failedPresentIds.add(entry.id)
                    failureMessages.add("${entry.fileName}: ${res.errorMessage ?: "ошибка экспорта"}")
                } else {
                    exportedCount++
                    lastResult = res
                    remainingPendingIds.remove(entry.id)
                    val remainingSnapshot = remainingPendingIds.toList()
                    val allCleared = remainingSnapshot.isEmpty()
                    _queue.update { list ->
                        list.map { q ->
                            if (q.id == itemId) {
                                q.copy(
                                    status = if (allCleared) QueueItemStatus.DONE else QueueItemStatus.EXPORT_FAILED,
                                    stageLabel = if (allCleared) "Готово" else "Частичный экспорт",
                                    errorMessage = if (allCleared) null else q.errorMessage,
                                    pendingExportEntryIds = remainingSnapshot,
                                    savedInternally = true,
                                )
                            } else {
                                q
                            }
                        }
                    }
                    withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { checkpointQueue() }
                }
            }

            if (failedPresentIds.isNotEmpty() || missingIds.isNotEmpty()) {
                val remaining = failedPresentIds + missingIds
                val parts = buildList {
                    if (exportedCount > 0) {
                        add("Экспортировано: $exportedCount из ${targetIds.size}")
                    }
                    if (missingIds.isNotEmpty()) {
                        add("отсутствуют файлы (${missingIds.size}): ${missingIds.joinToString(", ")}")
                    }
                    if (failureMessages.isNotEmpty()) {
                        add("ошибки: ${failureMessages.joinToString("; ")}")
                    }
                }
                val errText = parts.joinToString(". ")
                val stage = if (exportedCount > 0) "Частичный экспорт" else "Сохранено в приложении"
                _queue.update { list ->
                    list.map { q ->
                        if (q.id == itemId) {
                            q.copy(
                                status = QueueItemStatus.EXPORT_FAILED,
                                stageLabel = stage,
                                errorMessage = errText,
                                pendingExportEntryIds = remaining,
                                savedInternally = true,
                            )
                        } else {
                            q
                        }
                    }
                }
                appendLog("$stage: $errText")
                return PublicExportResult(
                    state = PublicExportState.FAILED,
                    errorMessage = errText,
                    destinationLabel = lastResult.destinationLabel,
                )
            }

            _queue.update { list ->
                list.map { q ->
                    if (q.id == itemId) {
                        q.copy(
                            status = QueueItemStatus.DONE,
                            progressPercent = 100f,
                            stageLabel = "Готово",
                            errorMessage = null,
                            pendingExportEntryIds = emptyList(),
                            savedInternally = true,
                        )
                    } else {
                        q
                    }
                }
            }
            appendLog("Экспорт завершён: ${entriesToExport.last().fileName}")
            return lastResult
        } finally {
            _retryingExportIds.update { it - itemId }
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { checkpointQueue() }
        }
    }

    fun retryExport(itemId: String) {
        if (itemId in _retryingExportIds.value) return
        appScope.launch {
            val res = retryExportSuspend(itemId)
            val notice = if (res.state == PublicExportState.EXPORTED) {
                "Экспорт завершён"
            } else {
                res.errorMessage ?: "Экспорт не удался"
            }
            _enqueueNotice.value = System.currentTimeMillis() to notice
        }
    }

    suspend fun retryLyricsImportSuspend(itemId: String): Result<String> {
        var addedGuard = false
        _retryingLyricsIds.update { cur ->
            if (itemId in cur) cur else { addedGuard = true; cur + itemId }
        }
        if (!addedGuard) {
            return Result.failure(IllegalStateException("Импорт текста уже выполняется"))
        }
        try {
            val item = _queue.value.firstOrNull { it.id == itemId }
                ?: return Result.failure(IllegalStateException("Задача не найдена"))
            val lrcSrc = item.pendingLyricsPath
                ?: return Result.failure(IllegalStateException("Нет сохранённого текста для повтора"))
            val lrcSrcCanon = canonicalPathSafe(File(lrcSrc))
            val targetEntryId = item.savedEntryIds.firstOrNull { id ->
                libraryRepository.pendingLyricsFor(id)?.let(::canonicalPathSafe) == lrcSrcCanon
            } ?: return Result.failure(IllegalStateException("Резервный текст для этого трека не найден"))
            val res = libraryRepository.retryImportLyrics(targetEntryId, lrcSrc)
            res.onSuccess {
                _queue.update { list ->
                    list.map { q ->
                        if (q.id == itemId) {
                            q.copy(warningMessage = null, pendingLyricsPath = null)
                        } else {
                            q
                        }
                    }
                }
                appendLog("Текст песни сохранён для ${item.displayTitle}")
            }.onFailure { err ->
                val msg = "Текст песни не сохранён: ${err.message ?: err.javaClass.simpleName}"
                _queue.update { list ->
                    list.map { q ->
                        if (q.id == itemId && q.pendingLyricsPath != null) q.copy(warningMessage = msg) else q
                    }
                }
                appendLog("⚠ $msg")
            }
            return res
        } finally {
            _retryingLyricsIds.update { it - itemId }
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { checkpointQueue() }
        }
    }

    fun retryLyricsImport(itemId: String) {
        if (itemId in _retryingLyricsIds.value) return
        appScope.launch {
            val res = retryLyricsImportSuspend(itemId)
            val note = res.fold(
                onSuccess = { "Текст песни сохранён" },
                onFailure = { err -> "Текст не сохранён: ${err.message ?: "ошибка"}" },
            )
            _enqueueNotice.value = System.currentTimeMillis() to note
        }
    }

    fun removeItem(itemId: String) {
        // A pending LRC belongs to its library entry, not to the temporary queue card.
        val removed = synchronized(queueLock) {
            val current = _queue.value
            val shouldRemove = current.any { it.id == itemId && it.status != QueueItemStatus.DOWNLOADING }
            if (shouldRemove) _queue.update { list ->
                list.filterNot { it.id == itemId && it.status != QueueItemStatus.DOWNLOADING }
            }
            shouldRemove
        }
        if (removed) DownloadParts.clear(cacheDirSafe, itemId, activeStagingSet())
    }

    fun clearFinished(section: AppSection) {
        val cleared = mutableSetOf<String>()
        val clearableStatuses = setOf(
            QueueItemStatus.DONE,
            QueueItemStatus.EXPORT_FAILED,
            QueueItemStatus.ERROR,
            QueueItemStatus.CANCELLED,
        )
        synchronized(queueLock) {
            _queue.update { list ->
                val updated = list.filterNot {
                    val drop = it.section == section && it.status in clearableStatuses
                    if (drop) cleared.add(it.id)
                    drop
                }
                val remainingIds = updated.map { it.id }.toSet()
                batchItemIds = batchItemIds.intersect(remainingIds)
                if (updated.none { it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING }) {
                    batchFloorPercent = 0f
                }
                updated
            }
        }
        cleared.forEach { DownloadParts.clear(cacheDirSafe, it, activeStagingSet()) }
    }

    suspend fun clearHistory(section: AppSection) {
        historyRepository.clearSection(section.id)
    }

    fun cancelAllActive() {
        val activeSnapshot: List<String>
        val subJobsSnapshot: List<Job>
        val cancelledPending = mutableSetOf<String>()
        synchronized(queueLock) {
            _queue.update { list ->
                list.map {
                    if (it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING) {
                        if (it.status==QueueItemStatus.PENDING) cancelledPending.add(it.id)
                        cancelledIds.add(it.id)
                        it.copy(
                            status = QueueItemStatus.CANCELLED,
                            stageLabel = "Отменено",
                            errorMessage = null,
                        )
                    } else {
                        it
                    }
                }
            }
            activeSnapshot = activeProcessIds.toList()
            cancelledIds.addAll(activeSnapshot)
            subJobsSnapshot = activeSubJobs.values.toList()
            _progress.update {
                it.copy(
                    isActive = false,
                    activeCount = 0,
                    etaSeconds = -1L,
                    statusText = "Загрузка отменена",
                )
            }
        }
        subJobsSnapshot.forEach { it.cancel() }
        stopForegroundServiceCallback()
        if (activeSnapshot.isEmpty() && cancelledPending.isEmpty()) return
        appScope.launch(Dispatchers.IO) {
            cancelledPending.forEach { id ->
                val stillCancelled = synchronized(queueLock) {
                    _queue.value.firstOrNull { it.id == id }?.status == QueueItemStatus.CANCELLED
                }
                if (stillCancelled) {
                    DownloadParts.clear(cacheDirSafe, id, activeStagingSet())
                }
            }
            activeSnapshot.forEach { pid ->
                runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
            }
        }
    }

    suspend fun updateYtDlp(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            check(queue.value.none { it.status == QueueItemStatus.DOWNLOADING || it.status == QueueItemStatus.PENDING }) {
                "Сначала дождитесь завершения загрузок"
            }
            EngineUpdate.stable(requireNotNull(context))
        }
    }

    private suspend fun runQueuePool(ensureReady: suspend () -> Boolean) {
        val myJob = kotlin.coroutines.coroutineContext[Job]
        var fatalLaunchErrorReason: String? = null
        var fatalIncludeDownloading = false
        lastEnsureReady = ensureReady
        _isDispatcherActive.value = true
        try {
            val readyOutcome = runCatching { ensureReady() }
            val isReady = readyOutcome.getOrElse { err ->
                if (err is CancellationException) throw err
                val reason = buildLaunchFailureReason(err.message ?: engineErrorReasonProvider())
                appendLog("Ошибка запуска: $reason")
                fatalLaunchErrorReason = reason
                fatalIncludeDownloading = true
                return
            }
            if (!isReady) {
                val reason = buildLaunchFailureReason(engineErrorReasonProvider())
                appendLog("Ошибка запуска: $reason")
                fatalLaunchErrorReason = reason
                fatalIncludeDownloading = true
                return
            }

            val maxWorkers = effectiveSettingsFlow.first().maxConcurrentDownloads.coerceIn(1, 3)

            while (true) {
                val fatalLaunchError = AtomicReference<String?>(null)
                val activeWorkers = AtomicInteger(0)
                val hasPending = synchronized(queueLock) {
                    _queue.value.any { it.status == QueueItemStatus.PENDING }
                }
                if (!hasPending) break

                coroutineScope {
                    val workerJobs = (0 until maxWorkers).map {
                        launch(Dispatchers.IO) {
                            while (fatalLaunchError.get() == null) {
                                val claimed = claimNextPendingItemAndMarkActive(activeWorkers)
                                if (claimed == null) {
                                    val shouldExit = synchronized(queueLock) {
                                        activeWorkers.get() == 0 &&
                                            _queue.value.none { it.status == QueueItemStatus.PENDING }
                                    }
                                    if (shouldExit || fatalLaunchError.get() != null) {
                                        queueWakeSignal.trySend(Unit)
                                        break
                                    }
                                    withTimeoutOrNull(150L) {
                                        queueWakeSignal.receiveCatching()
                                    }
                                    continue
                                }
                                val launchErr = try {
                                    processSingleItem(claimed)
                                } finally {
                                    activeWorkers.decrementAndGet()
                                    queueWakeSignal.trySend(Unit)
                                }
                                if (launchErr != null) {
                                    fatalLaunchError.compareAndSet(null, launchErr)
                                    queueWakeSignal.trySend(Unit)
                                }
                            }
                        }
                    }
                    workerJobs.joinAll()
                }

                val pendingLaunchError = fatalLaunchError.get()
                if (pendingLaunchError != null) {
                    fatalLaunchErrorReason = pendingLaunchError
                    fatalIncludeDownloading = false
                    break
                }
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            val reason = buildLaunchFailureReason(t.message)
            appendLog("Ошибка запуска очереди: $reason")
            fatalLaunchErrorReason = reason
            fatalIncludeDownloading = true
        } finally {
            var shouldStopNotification = false
            var launchErrToDisplay: String? = null
            var markDispatcherInactive = false
            synchronized(queueLock) {
                val fErr = fatalLaunchErrorReason
                if (fErr != null) {
                    failAffectedTasksOnLaunchErrorLocked(fErr, includeDownloading = fatalIncludeDownloading)
                    launchErrToDisplay = fErr
                }
                val hasPending = _queue.value.any { it.status == QueueItemStatus.PENDING }
                if (hasPending && fErr == null) {
                    if (dispatcherJob === myJob || dispatcherJob?.isActive != true) {
                        _isDispatcherActive.value = true
                        dispatcherJob = appScope.launch {
                            runQueuePool(lastEnsureReady ?: ensureReady)
                        }
                    }
                } else {
                    shouldStopNotification = true
                    _progress.update {
                        val hasDoneInBatch = _queue.value.any {
                            it.id in batchItemIds &&
                                (it.status == QueueItemStatus.DONE || it.status == QueueItemStatus.EXPORT_FAILED)
                        }
                        it.copy(
                            isActive = false,
                            activeCount = 0,
                            progressPercent = if (hasDoneInBatch && it.progressPercent == 100f) 100f else null,
                            etaSeconds = -1L,
                        )
                    }
                    if (dispatcherJob === myJob) {
                        dispatcherJob = null
                        markDispatcherInactive = true
                    }
                }
            }
            if (launchErrToDisplay != null) {
                refreshAggregateProgress("Ошибка запуска: $launchErrToDisplay", -1L)
            }
            if (shouldStopNotification) {
                val stillIdle = synchronized(queueLock) {
                    _queue.value.none {
                        it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING
                    }
                }
                if (stillIdle) {
                    stopForegroundServiceCallback()
                }
            }
            if (markDispatcherInactive) {
                synchronized(queueLock) {
                    if (dispatcherJob == null) {
                        _isDispatcherActive.value = false
                    }
                }
            }
        }
    }

    private fun failAffectedTasksOnLaunchErrorLocked(reason: String, includeDownloading: Boolean) {
        _queue.update { list ->
            list.map { item ->
                val affected = item.status == QueueItemStatus.PENDING ||
                    (includeDownloading && item.status == QueueItemStatus.DOWNLOADING && item.id !in activeProcessIds)
                if (affected) {
                    item.copy(
                        status = QueueItemStatus.ERROR,
                        errorMessage = reason,
                        stageLabel = "Ошибка запуска",
                    )
                } else {
                    item
                }
            }
        }
    }

    private fun buildLaunchFailureReason(raw: String?): String {
        val cleaned = raw?.trim()?.takeIf { it.isNotBlank() }
        return when {
            cleaned == null -> "Не удалось запустить yt-dlp или ffmpeg"
            "yt-dlp" in cleaned.lowercase(Locale.ROOT) ||
                "ffmpeg" in cleaned.lowercase(Locale.ROOT) ||
                "не удалось запустить" in cleaned.lowercase(Locale.ROOT) -> cleaned.take(200)
            else -> "Не удалось запустить yt-dlp/ffmpeg: ${cleaned.take(180)}"
        }
    }

    private fun isEngineLaunchFailure(err: Throwable): Boolean {
        val chain = generateSequence(err) { it.cause }
        return chain.any { t ->
            val msg = t.message.orEmpty().lowercase(Locale.ROOT)
            "cannot run program" in msg ||
                "not initialized" in msg ||
                "не инициализирован" in msg ||
                "не удалось запустить" in msg ||
                "failed to launch" in msg ||
                "exec format error" in msg ||
                "error=2," in msg ||
                "error=13," in msg ||
                (("no such file or directory" in msg || "permission denied" in msg) &&
                    ("yt-dlp" in msg || "ffmpeg" in msg || "python" in msg))
        }
    }

    private fun claimNextPendingItemAndMarkActive(activeWorkers: AtomicInteger): QueueItem? =
        synchronized(queueLock) {
            var claimed: QueueItem
            do {
                val list = _queue.value
                val idx = list.indexOfFirst { it.status == QueueItemStatus.PENDING }
                if (idx < 0) return@synchronized null
                claimed = list[idx].copy(status = QueueItemStatus.DOWNLOADING, stageLabel = "Подготовка...")
                val updated = list.toMutableList()
                updated[idx] = claimed
            } while (!_queue.compareAndSet(list, updated))
            activeProcessIds.add(claimed.id)
            activeWorkers.incrementAndGet()
            claimed
        }

    private suspend fun processSingleItem(next: QueueItem): String? = withContext(Dispatchers.IO) {
        processSingleItemInternal(next)
    }

    private suspend fun processSingleItemInternal(next: QueueItem): String? {
        val attemptToken = UUID.randomUUID().toString().take(8)
        val procId = "${next.id}_$attemptToken"
        synchronized(queueLock) {
            if (next.id in cancelledIds) {
                activeProcessIds.remove(next.id)
                cancelledIds.remove(next.id)
                updateItemStatus(next.id, QueueItemStatus.CANCELLED, stage = "Отменено")
                refreshAggregateProgress("Загрузка отменена", -1L)
                return null
            }
            activeAttemptTokens[next.id] = attemptToken
            activeProcessIds.add(procId)
        }
        fun isAttemptStaleOrCancelled(): Boolean =
            next.id in cancelledIds || procId in cancelledIds || activeAttemptTokens[next.id] != attemptToken
        refreshAggregateProgress("Подготовка: ${next.displayTitle}", -1L)
        appendLog(
            "Старт [${next.quality.shortLabel} / ${AudioLanguages.shortLabel(next.audioCode)}]: ${next.displayTitle}"
        )

        val stagingDir = File(cacheDirSafe, "dl_${next.id}_$attemptToken").apply {
            deleteRecursively()
            mkdirs()
        }

        var retainPartial = false
        val subPid = "${procId}_subs"
        fun checkCancelState(): Pair<Boolean, Boolean> = synchronized(queueLock) {
            val superseded = activeAttemptTokens[next.id] != attemptToken
            val userCancelled = !superseded && (next.id in cancelledIds || procId in cancelledIds || subPid in cancelledIds)
            userCancelled to superseded
        }
        fun handleEarlyCancel(): Boolean {
            val (userCancelled, superseded) = checkCancelState()
            if (!userCancelled && !superseded) return false
            if (userCancelled) {
                updateItemStatusIfActive(next.id, attemptToken, QueueItemStatus.CANCELLED, stage = "Отменено")
                refreshAggregateProgress("Загрузка отменена", -1L)
                appendLog("Отменено: ${next.displayTitle}")
            }
            return true
        }
        activeStagingDirs[procId] = stagingDir
        DownloadParts.resume(cacheDirSafe, next.id, stagingDir, activeStagingSet())
        val subStagingDir = File(stagingDir, "subs").apply { mkdirs() }

        try {
            var itemTitle = next.title.orEmpty()
            var itemArtist = next.artist
            var itemAlbum = next.album
            var itemThumb = next.thumbnailUrl
            var itemDuration = next.durationSeconds

            val sourcePlatform = when (UrlValidator.classifyUrl(next.url)) {
                UrlKind.SPOTIFY -> "spotify"
                UrlKind.SOUNDCLOUD -> "soundcloud"
                UrlKind.YOUTUBE_MUSIC -> "ytmusic"
                else -> if (next.quality.isAudioOnly) "ytmusic" else "youtube"
            }

            var effectiveDownloadUrl = next.url
            if (UrlValidator.isSpotifyUrl(next.url)) {
                if (itemTitle.isBlank() || itemTitle == next.url) {
                    if (SpotifyApiClient.parseSpotifyTarget(next.url) != null) {
                        val spCol = runCatching { SpotifyApiClient.fetchCollection(next.url) }.getOrNull()
                        val spTrack = spCol?.tracks?.firstOrNull()
                        if (spTrack != null) {
                            itemTitle = spTrack.title
                            if (itemArtist.isBlank()) itemArtist = spTrack.artist
                            if (itemAlbum.isBlank()) itemAlbum = spTrack.album
                            if (itemThumb.isNullOrBlank()) itemThumb = spTrack.thumbnailUrl
                            if (itemDuration <= 0) itemDuration = spTrack.durationSeconds
                        }
                    } else if (next.url.startsWith("spotify-match://", ignoreCase = true)) {
                        val rawPair = runCatching {
                            java.net.URLDecoder.decode(next.url.removePrefix("spotify-match://"), "UTF-8")
                        }.getOrDefault("")
                        val parts = rawPair.split(" - ", limit = 2)
                        if (parts.size == 2) {
                            if (itemArtist.isBlank()) itemArtist = parts[0].trim()
                            itemTitle = parts[1].trim()
                        } else if (rawPair.isNotBlank()) {
                            itemTitle = rawPair
                        }
                    }
                }
                appendLog("[Spotify] Подбор чистого аудио: $itemArtist - $itemTitle")
                val matched = SpotifyApiClient.resolveMatchingAudioSource(
                    title = itemTitle,
                    artist = itemArtist,
                    expectedDurationSec = itemDuration,
                )
                effectiveDownloadUrl = matched.url
                if (itemThumb.isNullOrBlank()) itemThumb = matched.thumbnailUrl
                if (itemDuration <= 0) itemDuration = matched.durationSeconds
            }

            val dlSettings = effectiveSettingsFlow.first()
            val splitChaptersSnapshot = dlSettings.splitChapters
            val autoFetchLyricsSnapshot = dlSettings.autoFetchLyrics
            val exportPublicSnapshot = dlSettings.exportToPublicDownloads
            val smartFoldersSnapshot = dlSettings.smartMusicFolders
            val customTreeUriSnapshot = if (next.quality.isAudioOnly) {
                dlSettings.musicTreeUri
            } else {
                dlSettings.videoTreeUri
            }
            fun buildMainRequest(fallbackClientArgs: String? = null) = YoutubeDLRequest(effectiveDownloadUrl).apply {
                addOption("--continue")
                addOption("--retries", "4")
                addOption("--fragment-retries", "5")
                PresetFlagBuilder.buildArgs(
                    quality = next.quality,
                    audioCode = next.audioCode,
                    downloadSubtitles = false,
                    sponsorBlockRemoveSponsor = next.sponsorBlock,
                    sponsorBlockCategories = dlSettings.sponsorBlockCategories,
                    embedChapters = dlSettings.embedChapters,
                    splitChapters = splitChaptersSnapshot,
                    poToken = dlSettings.poToken,
                ).forEach { (flag, value) ->
                    if (value != null) addOption(flag, value) else addOption(flag)
                }
                if (!fallbackClientArgs.isNullOrBlank() && dlSettings.poToken.isBlank()) {
                    addOption("--extractor-args", fallbackClientArgs)
                }
                if (!next.quality.isAudioOnly) {
                    addOption("--remux-video", "mp4")
                }
                addOption("--newline")
                addOption("--no-playlist")
                addOption("--no-mtime")
                applyCookiesIfPresent(this)
                if (itemTitle.isBlank()) {
                    addOption("--write-info-json")
                }
                addOption("-P", stagingDir.absolutePath)
                addOption("-o", "%(title)s [%(id)s].%(ext)s")
            }

            if (handleEarlyCancel()) {
                return null
            }

            withContext(Dispatchers.IO) {
                coroutineScope {
                    val subJob = if (next.downloadSubtitles && !next.quality.isAudioOnly && !isAttemptStaleOrCancelled()) {
                        val lazyJob = async(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                            try {
                                if (isAttemptStaleOrCancelled()) return@async
                                runCatching {
                                    val normAudio = AudioLanguages.normalizeCode(next.audioCode)
                                    val subLangs = if (normAudio != AudioLanguages.ORIGINAL && normAudio != AudioLanguages.RUSSIAN) {
                                        "$normAudio,ru,en"
                                    } else {
                                        "ru,en"
                                    }
                                    val subReq = YoutubeDLRequest(effectiveDownloadUrl).apply {
                                        addOption("--skip-download")
                                        addOption("--ignore-errors")
                                        addOption("--retries", "1")
                                        addOption("--extractor-retries", "1")
                                        addOption("--no-playlist")
                                        addOption("--no-warnings")
                                        addOption("--write-subs")
                                        addOption("--write-auto-subs")
                                        addOption("--sub-langs", subLangs)
                                        addOption("--convert-subs", "srt")
                                        applyCookiesIfPresent(this)
                                        addOption("-P", subStagingDir.absolutePath)
                                        addOption("-o", "%(title)s [%(id)s].%(ext)s")
                                    }
                                    executeCancellable(subReq, subPid)
                                }.onFailure { err ->
                                    if (err is CancellationException) throw err
                                    if (!isAttemptStaleOrCancelled() && subPid !in cancelledIds) {
                                        appendLog("[${next.quality.shortLabel}] Субтитры недоступны — продолжаю без .srt")
                                    }
                                }
                            } finally {
                                activeSubJobs.remove(subPid)
                            }
                        }
                        val started = synchronized(queueLock) {
                            if (isAttemptStaleOrCancelled()) {
                                false
                            } else {
                                activeProcessIds.add(subPid)
                                activeSubJobs[subPid] = lazyJob
                                true
                            }
                        }
                        if (started) {
                            lazyJob.start()
                            lazyJob
                        } else {
                            lazyJob.cancel()
                            null
                        }
                    } else {
                        null
                    }

                    var streamIndex = 0
                    var highestItemPercent = 0f
                    val progressCallback: (Float, Long, String) -> Unit = { progress: Float, etaInSeconds: Long, line: String ->
                        if (!isAttemptStaleOrCancelled() && subPid !in cancelledIds) {
                            if (line.contains("[download] Destination:", ignoreCase = true)) {
                                streamIndex += 1
                            }
                            val cleanedPercent = progress.takeIf { it >= 0f }
                            val mappedPct: Float? = when {
                                line.contains("[Merger]", ignoreCase = true) ||
                                    line.contains("[ExtractAudio]", ignoreCase = true) ||
                                    line.contains("Metadata", ignoreCase = true) -> 99f
                                cleanedPercent == null -> null
                                next.quality.isAudioOnly -> (cleanedPercent * 0.96f).coerceIn(0f, 96f)
                                streamIndex <= 1 -> (cleanedPercent * 0.85f).coerceIn(0f, 85f)
                                else -> (85f + cleanedPercent * 0.13f).coerceIn(85f, 98f)
                            }
                            val monotonicPct = mappedPct?.let {
                                highestItemPercent = maxOf(highestItemPercent, it)
                                highestItemPercent
                            }
                            val stageLabel = when {
                                line.contains("[Merger]", ignoreCase = true) -> "Склейка MP4..."
                                line.contains("[ExtractAudio]", ignoreCase = true) -> "Конвертация аудио..."
                                line.contains("Metadata", ignoreCase = true) -> "Запись тегов..."
                                line.contains("Thumbnail", ignoreCase = true) -> "Встраивание обложки..."
                                monotonicPct != null -> "${"%.0f".format(monotonicPct)}%"
                                else -> "Обработка..."
                            }
                            _queue.update { list ->
                                list.map {
                                    if (it.id == next.id && it.status == QueueItemStatus.DOWNLOADING) {
                                        it.copy(
                                            title = itemTitle.ifBlank { it.title },
                                            progressPercent = monotonicPct ?: it.progressPercent,
                                            stageLabel = stageLabel,
                                        )
                                    } else {
                                        it
                                    }
                                }
                            }
                            if (!isAttemptStaleOrCancelled()) {
                                refreshAggregateProgress(
                                    fallbackStatus = "${next.quality.shortLabel}: $stageLabel",
                                    etaSeconds = etaInSeconds,
                                )
                            }
                            if (line.isNotBlank() && !line.startsWith("[download]  ")) {
                                appendLog("[${next.quality.shortLabel}] ${line.trim()}")
                            }
                        }
                    }
                    try {
                        executeCancellable(buildMainRequest(), procId, progressCallback)
                    } catch (err: Throwable) {
                        if (err is CancellationException || isAttemptStaleOrCancelled()) throw err
                        if (MetadataJsonParser.shouldRetryYouTubeFallbackClient(effectiveDownloadUrl, dlSettings.poToken, err.message)) {
                            appendLog("Повтор загрузки через альтернативный YouTube-клиент...")
                            streamIndex = 0
                            try {
                                executeCancellable(
                                    buildMainRequest("youtube:player_client=tv_simply,web_embedded,web"),
                                    procId,
                                    progressCallback,
                                )
                            } catch (retryErr: Throwable) {
                                if (retryErr is CancellationException || isAttemptStaleOrCancelled()) throw retryErr
                                throw EngineProcessException(retryErr)
                            }
                        } else {
                            throw EngineProcessException(err)
                        }
                    }

                    if (subJob != null) {
                        try {
                            if (next.id in cancelledIds || subPid in cancelledIds) {
                                runCatching { YoutubeDL.getInstance().destroyProcessById(subPid) }
                                subJob.cancel()
                            } else {
                                val completedSubs = withTimeoutOrNull(15_000L) {
                                    subJob.await()
                                    true
                                }
                                if (completedSubs == null) {
                                    runCatching { YoutubeDL.getInstance().destroyProcessById(subPid) }
                                    subJob.cancel()
                                }
                            }
                        } catch (ce: CancellationException) {
                            runCatching { YoutubeDL.getInstance().destroyProcessById(subPid) }
                            subJob.cancel()
                            if (next.id !in cancelledIds && subPid !in cancelledIds) {
                                throw ce
                            }
                        }
                    }
                }
            }

            if (handleEarlyCancel()) {
                return null
            }

            if (itemTitle.isBlank()) {
                stagingDir.listFiles()
                    ?.firstOrNull { it.isFile && it.name.endsWith(".info.json", ignoreCase = true) }
                    ?.let { infoFile ->
                        runCatching {
                            MetadataJsonParser.parseSingleVideo(infoFile.readText(), effectiveDownloadUrl)
                        }.getOrNull()?.let { parsed ->
                            itemTitle = parsed.title
                            if (itemArtist.isBlank()) itemArtist = parsed.artist
                            if (itemThumb.isNullOrBlank()) itemThumb = parsed.thumbnailUrl
                            if (itemDuration <= 0) itemDuration = parsed.durationSeconds
                        }
                    }
            }

            val outputFiles = findFinalOutputFiles(stagingDir, next.quality, splitChaptersSnapshot)
            if (outputFiles.isEmpty()) {
                throw IllegalStateException("Итоговый файл не найден после завершения yt-dlp")
            }
            val subFile = if (!next.quality.isAudioOnly && outputFiles.size == 1) findSubtitleFile(subStagingDir) else null
            val customTreeUri = customTreeUriSnapshot

            var lastEntry: com.pontropy.ytplayer.data.MediaEntry? = null
            val importedIds = mutableListOf<String>()
            val failedExportEntryIds = mutableListOf<String>()
            var anyExported = false
            var failedExport: PublicExportResult? = null
            val lyricsWarnings = mutableListOf<String>()
            var pendingLyricsBackupPath: String? = null
            for (partFile in outputFiles) {
                val baseTitle = if (outputFiles.size > 1) {
                    partFile.nameWithoutExtension
                } else {
                    itemTitle.ifBlank { partFile.nameWithoutExtension }
                }
                val partDuration = if (outputFiles.size > 1) {
                    readMediaDurationSeconds(partFile) ?: itemDuration
                } else {
                    itemDuration
                }

                if (handleEarlyCancel()) {
                    return null
                }

                if (next.quality.isAudioOnly && (next.metadataLocked || sourcePlatform == "spotify" || itemAlbum.isNotBlank())) {
                    if (handleEarlyCancel()) {
                        return null
                    }

                    withContext(Dispatchers.IO) {
                        context?.let { ctx ->
                            AudioTagger.retagAudioFile(
                                context = ctx,
                                audioFile = partFile,
                                title = baseTitle,
                                artist = itemArtist,
                                album = itemAlbum,
                                coverUrl = itemThumb,
                            )
                        }
                    }
                }

                var lrcFile: File? = null
                if (next.quality.isAudioOnly && autoFetchLyricsSnapshot && outputFiles.size == 1) {
                    withTimeoutOrNull(6_000L) {
                        LyricsClient.resolveForTrack(
                            title = baseTitle,
                            artist = itemArtist,
                            album = itemAlbum,
                            durationSeconds = partDuration,
                            localAudioFile = partFile,
                            saveToFile = true,
                            forceRefresh = false,
                        )
                    }?.onSuccess { res ->
                        res.lrcPath?.let { p ->
                            File(p).takeIf { it.isFile }?.let { lrcFile = it }
                        }
                    }
                }

                if (handleEarlyCancel()) {
                    return null
                }

                val importRes = libraryRepository.importDownloadedFileWithExportStatus(
                    stagedFile = partFile,
                    subtitleFile = subFile,
                    lyricsFile = lrcFile,
                    title = baseTitle,
                    artist = itemArtist,
                    album = itemAlbum,
                    sourcePlatform = sourcePlatform,
                    sourceUrl = next.url,
                    thumbnailUrl = itemThumb,
                    durationSeconds = partDuration,
                    preset = next.quality,
                    audioCode = next.audioCode,
                    exportPublic = exportPublicSnapshot,
                    customTreeUri = customTreeUri,
                    formatSuffix = next.formatSuffix,
                    smartFolders = smartFoldersSnapshot,
                )
                val entry = importRes.entry
                val (userCancelledAfterImport, supersededAfterImport) = checkCancelState()
                if (userCancelledAfterImport || supersededAfterImport) {
                    importedIds.forEach { id -> runCatching { libraryRepository.deleteEntry(id) } }
                    runCatching { libraryRepository.deleteEntry(entry.id) }
                    if (userCancelledAfterImport) {
                        updateItemStatusIfActive(next.id, attemptToken, QueueItemStatus.CANCELLED, stage = "Отменено")
                        refreshAggregateProgress("Загрузка отменена", -1L)
                        appendLog("Отменено: ${next.displayTitle}")
                    }
                    return null
                }
                lastEntry = entry
                importedIds.add(entry.id)
                importRes.lyricsWarning?.let { warn ->
                    lyricsWarnings.add(warn)
                    appendLog("⚠ $warn")
                }
                if (pendingLyricsBackupPath == null && !importRes.pendingLyricsBackupPath.isNullOrBlank()) {
                    pendingLyricsBackupPath = importRes.pendingLyricsBackupPath
                }
                when (importRes.exportResult.state) {
                    PublicExportState.EXPORTED -> anyExported = true
                    PublicExportState.FAILED -> {
                        failedExportEntryIds.add(entry.id)
                        if (failedExport == null) {
                            failedExport = importRes.exportResult
                        }
                    }
                    PublicExportState.INTERNAL_ONLY -> Unit
                }
            }
            val entry = requireNotNull(lastEntry)
            val errMsg = failedExport?.let { it.errorMessage ?: "Не удалось экспортировать в выбранную папку" }
            val label = when {
                errMsg != null -> "Сохранено в приложении"
                anyExported -> "Готово"
                else -> "Сохранено в приложении"
            }
            val committed = synchronized(queueLock) {
                val (cancelled, stale) = checkCancelState()
                if (cancelled || stale || _queue.value.none { it.id == next.id && it.status == QueueItemStatus.DOWNLOADING }) {
                    false
                } else {
                    _queue.update { list ->
                        list.map { q ->
                            if (q.id != next.id) q else q.copy(
                                title = entry.title, artist = entry.artist, thumbnailUrl = entry.thumbnailUrl,
                                durationSeconds = entry.durationSeconds,
                                status = if (errMsg == null) QueueItemStatus.DONE else QueueItemStatus.EXPORT_FAILED,
                                progressPercent = 100f, stageLabel = label, errorMessage = errMsg,
                                savedEntryIds = importedIds.toList(), pendingExportEntryIds = failedExportEntryIds.toList(),
                                savedInternally = true, warningMessage = lyricsWarnings.takeIf { it.isNotEmpty() }?.joinToString("; "),
                                pendingLyricsPath = pendingLyricsBackupPath,
                            )
                        }
                    }
                    true
                }
            }
            if (!committed) {
                importedIds.forEach { id -> runCatching { libraryRepository.deleteEntry(id) } }
                return null
            }
            if (errMsg != null || pendingLyricsBackupPath != null) checkpointQueue()
            // Only a completed attempt can make the source appear in download history.
            runCatching {
                historyRepository.recordCompletedDownload(
                    url = next.url, title = entry.title, artist = entry.artist, album = entry.album,
                    section = next.section.id, qualityId = next.quality.id, audioCode = next.audioCode,
                    file = File(entry.filePath),
                )
            }.onFailure { appendLog("История не сохранена: " + it.message) }
            DownloadParts.clear(cacheDirSafe, next.id, activeStagingSet())
            val message = if (errMsg == null) "$label: ${entry.fileName}" else "$label · Экспорт не удался: $errMsg"
            refreshAggregateProgress(message, 0L, completedPercent = 100f)
            appendLog(message)
            return null
        } catch (t: Throwable) {
            val (userCancelled, superseded) = checkCancelState()
            if (t is CancellationException) {
                if (!userCancelled && !superseded) throw t
                retainPartial = false
                if (userCancelled) {
                    updateItemStatusIfActive(next.id, attemptToken, QueueItemStatus.CANCELLED, stage = "Отменено")
                    refreshAggregateProgress("Загрузка отменена", -1L)
                    appendLog("Отменено: ${next.displayTitle}")
                }
                return null
            }
            retainPartial = !userCancelled && !superseded
            if (retainPartial) DownloadParts.retain(stagingDir) else DownloadParts.cleanup(stagingDir)
            if (superseded) {
                // Superseded by a newer retryQueueItem() attempt — never overwrite its PENDING/DOWNLOADING state!
                return null
            }
            if (userCancelled) {
                updateItemStatusIfActive(next.id, attemptToken, QueueItemStatus.CANCELLED, stage = "Отменено")
                refreshAggregateProgress("Загрузка отменена", -1L)
                appendLog("Отменено: ${next.displayTitle}")
                return null
            } else {
                val innerErr = if (t is EngineProcessException) (t.cause ?: t) else t
                val nonBlankLines = innerErr.message.orEmpty()
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toList()
                val rawErr = (
                    nonBlankLines.lastOrNull { it.contains("ERROR", ignoreCase = true) }
                        ?: nonBlankLines.lastOrNull()
                        ?: innerErr.javaClass.simpleName
                    ).take(200)
                onBeforeRecordErrorForTest?.invoke(next.id)
                if (t is EngineProcessException && isEngineLaunchFailure(innerErr)) {
                    val launchErr = buildLaunchFailureReason(rawErr)
                    val recorded = updateItemStatusIfActive(
                        itemId = next.id,
                        attemptToken = attemptToken,
                        status = QueueItemStatus.ERROR,
                        stage = "Ошибка запуска",
                        error = launchErr,
                    )
                    if (!recorded) {
                        val (lateCancel, lateSuperseded) = checkCancelState()
                        if (lateCancel || lateSuperseded) {
                            retainPartial = false
                            DownloadParts.cleanup(stagingDir)
                        }
                        return null
                    }
                    refreshAggregateProgress("Ошибка запуска: $launchErr", -1L)
                    appendLog("Ошибка запуска [${next.quality.shortLabel}]: $launchErr")
                    return launchErr
                }
                val errText = mapFriendlyError(rawErr)
                val recorded = updateItemStatusIfActive(
                    itemId = next.id,
                    attemptToken = attemptToken,
                    status = QueueItemStatus.ERROR,
                    stage = "Ошибка",
                    error = errText,
                )
                if (!recorded) {
                    val (lateCancel, lateSuperseded) = checkCancelState()
                    if (lateCancel || lateSuperseded) {
                        retainPartial = false
                        DownloadParts.cleanup(stagingDir)
                    }
                    return null
                }
                refreshAggregateProgress("Ошибка: $errText", -1L)
                appendLog("Ошибка [${next.quality.shortLabel}]: $errText")
                return null
            }
        } finally {
            synchronized(queueLock) {
                val superseded = activeAttemptTokens[next.id] != attemptToken
                cancelledIds.remove(procId)
                cancelledIds.remove(subPid)
                activeProcessIds.remove(procId)
                activeProcessIds.remove(subPid)
                if (!superseded) {
                    activeProcessIds.remove(next.id)
                    cancelledIds.remove(next.id)
                    activeAttemptTokens.remove(next.id, attemptToken)
                }
            }
            activeStagingDirs.remove(procId)
            if (!retainPartial) DownloadParts.cleanup(stagingDir)
        }
    }

    private fun updateItemStatusIfActive(
        itemId: String,
        attemptToken: String,
        status: QueueItemStatus,
        stage: String,
        error: String? = null,
        allowCancelled: Boolean = false,
    ): Boolean {
        synchronized(queueLock) {
            if (activeAttemptTokens[itemId] != attemptToken) return false
            if (!allowCancelled && status != QueueItemStatus.CANCELLED && itemId in cancelledIds) return false
            var updated = false
            _queue.update { list ->
                list.map { item ->
                    if (item.id == itemId &&
                        (item.status == QueueItemStatus.PENDING || item.status == QueueItemStatus.DOWNLOADING)
                    ) {
                        updated = true
                        item.copy(status = status, stageLabel = stage, errorMessage = error)
                    } else {
                        item
                    }
                }
            }
            return updated
        }
    }

    private fun applyCookiesIfPresent(request: YoutubeDLRequest) {
        val cookieFile = File(filesDirSafe, "cookies.txt")
        if (cookieFile.isFile && cookieFile.length() > 0L) {
            request.addOption("--cookies", cookieFile.absolutePath)
        }
    }

    private fun mapFriendlyError(raw: String): String {
        val low = raw.lowercase()
        return when {
            "drm" in low ->
                "Трек защищён DRM (SoundCloud Go+) — выберите другой источник (например YT Music)"
            "not a bot" in low || "sign in to confirm" in low || "login_required" in low ->
                "$raw | Войдите в YouTube в Настройках или укажите PO-Token"
            "http error 403" in low || "forbidden" in low ->
                "$raw | Поток отклонил 403 — обновите yt-dlp, cookies или PO-Token в Настройках"
            "age" in low && ("confirm" in low || "restricted" in low) ->
                "$raw | Видео 18+ — войдите в YouTube через WebView в Настройках"
            else -> raw
        }
    }

    private fun refreshAggregateProgress(
        fallbackStatus: String,
        etaSeconds: Long,
        completedPercent: Float? = null,
    ) {
        val currentQueue = _queue.value
        val active = currentQueue.filter { it.status == QueueItemStatus.DOWNLOADING }
        val pendingCount = currentQueue.count { it.status == QueueItemStatus.PENDING }
        val (batchSnapshot, floorSnapshot) = synchronized(queueLock) {
            batchItemIds to batchFloorPercent
        }
        if (active.isEmpty()) {
            val doneInBatch = currentQueue.count {
                it.id in batchSnapshot &&
                    (it.status == QueueItemStatus.DONE || it.status == QueueItemStatus.EXPORT_FAILED)
            }
            val finishedPct = when {
                pendingCount > 0 -> floorSnapshot
                doneInBatch > 0 && completedPercent == 100f -> 100f
                else -> completedPercent ?: floorSnapshot
            }
            if (pendingCount == 0) {
                synchronized(queueLock) { batchFloorPercent = 0f }
            }
            _progress.update {
                it.copy(
                    isActive = pendingCount > 0,
                    activeCount = 0,
                    progressPercent = finishedPct,
                    etaSeconds = etaSeconds,
                    statusText = fallbackStatus,
                )
            }
            return
        }

        val batch = currentQueue.filter { it.id in batchSnapshot }.ifEmpty { active }
        val doneCount = batch.count {
            it.status == QueueItemStatus.DONE || it.status == QueueItemStatus.EXPORT_FAILED
        }
        val abandonedCount = batch.count {
            it.status == QueueItemStatus.ERROR || it.status == QueueItemStatus.CANCELLED
        }
        val effectiveTotal = (batch.size - abandonedCount).coerceAtLeast(active.size)
        val activeKnown = active.mapNotNull { it.progressPercent }
        val rawBatchPct = if (effectiveTotal > 0 && (doneCount > 0 || activeKnown.isNotEmpty())) {
            val activeSum = active.sumOf { (it.progressPercent ?: 0f).toDouble() }.toFloat()
            ((doneCount * 100f + activeSum) / effectiveTotal).coerceIn(0f, 99.9f)
        } else {
            null
        }
        val smoothPct = rawBatchPct?.let {
            synchronized(queueLock) {
                batchFloorPercent = maxOf(batchFloorPercent, it)
                batchFloorPercent
            }
        }
        val summaryTitle = if (active.size == 1) {
            active.first().displayTitle
        } else {
            "Загружается потоков: ${active.size}"
        }
        val status = if (active.size == 1) {
            val only = active.first()
            "${only.quality.shortLabel}: ${only.stageLabel.ifBlank { fallbackStatus }}"
        } else {
            val pctStr = smoothPct?.let { "${"%.0f".format(it)}%" } ?: "..."
            "Параллельно: ${active.size} • в очереди: $pendingCount • $pctStr"
        }

        _progress.update {
            it.copy(
                isActive = true,
                activeCount = active.size,
                activeItemTitle = summaryTitle,
                progressPercent = smoothPct,
                etaSeconds = if (active.size == 1) etaSeconds else -1L,
                statusText = status,
            )
        }
    }

    private fun findFinalOutputFile(dir: File, preset: QualityPreset): File? =
        findFinalOutputFiles(dir, preset, splitChapters = false).firstOrNull()

    private fun findFinalOutputFiles(dir: File, preset: QualityPreset, splitChapters: Boolean): List<File> {
        val preferredExts = when (preset) {
            QualityPreset.AUDIO_MP3 -> listOf("mp3", "m4a", "opus")
            QualityPreset.AUDIO_FLAC -> listOf("flac", "m4a", "opus")
            QualityPreset.AUDIO_M4A -> listOf("m4a", "aac", "mp3")
            QualityPreset.AUDIO_SOURCE -> listOf("opus", "m4a", "flac", "mp3", "ogg", "aac", "wav", "webm")
            QualityPreset.AUDIO_OPUS -> listOf("opus", "ogg", "m4a")
            else -> listOf("mp4", "mkv", "webm")
        }
        val files = dir.listFiles()?.filter {
            val name = it.name
            val lowName = name.lowercase(Locale.ROOT)
            val lowExt = it.extension.lowercase(Locale.ROOT)
            it.isFile &&
                !lowName.endsWith(".part") &&
                !lowName.endsWith(".ytdl") &&
                ".temp." !in lowName &&
                ".part-" !in lowName &&
                lowExt !in setOf("srt", "vtt", "ass", "lrc", "jpg", "jpeg", "png", "webp", "json", "description", "txt")
        }.orEmpty()
        if (splitChapters && files.size > 1) {
            val matched = files.filter { it.extension.lowercase(Locale.ROOT) in preferredExts }.ifEmpty { files }
            val infoBase = dir.listFiles()?.firstOrNull {
                it.isFile && it.name.endsWith(".info.json", ignoreCase = true)
            }?.name?.removeSuffix(".info.json")
            val filtered = if (matched.size > 2) {
                val unsplitParent = if (infoBase != null) {
                    matched.firstOrNull { it.nameWithoutExtension == infoBase }
                } else {
                    val strippedBases = matched.associateWith { f ->
                        f.nameWithoutExtension.replace(Regex("""\s+\[[A-Za-z0-9_-]{6,15}]$"""), "")
                    }
                    matched.firstOrNull { cand ->
                        val candBase = strippedBases[cand].orEmpty()
                        candBase.isNotBlank() && matched.count { other ->
                            other != cand && strippedBases[other].orEmpty().startsWith("$candBase - ")
                        } >= 2
                    }
                }
                if (unsplitParent != null) matched.filterNot { it == unsplitParent } else matched
            } else {
                matched
            }
            return filtered.sortedBy { it.name.lowercase(Locale.ROOT) }
        }
        for (ext in preferredExts) {
            files.firstOrNull { it.extension.equals(ext, ignoreCase = true) }?.let { return listOf(it) }
        }
        return listOfNotNull(files.maxByOrNull { it.length() })
    }

    private fun readMediaDurationSeconds(file: File): Int? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            (ms / 1000L).toInt().takeIf { it > 0 }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private suspend inline fun <T> runCancellableCatching(crossinline block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    private fun findSubtitleFile(dir: File): File? {
        val subs = dir.listFiles()?.filter {
            it.isFile && (it.extension.equals("srt", ignoreCase = true) || it.extension.equals("vtt", ignoreCase = true))
        }.orEmpty()
        return subs.firstOrNull { it.name.contains(".ru.", ignoreCase = true) } ?: subs.firstOrNull()
    }

    private fun updateItemStatus(
        itemId: String,
        status: QueueItemStatus,
        error: String? = null,
        stage: String = "",
    ) {
        _queue.update { list ->
            list.map {
                if (it.id == itemId) {
                    it.copy(status = status, errorMessage = error, stageLabel = stage)
                } else {
                    it
                }
            }
        }
    }

    private suspend fun executeCancellable(
        request: YoutubeDLRequest,
        processId: String,
        callback: ((Float, Long, String) -> Unit)? = null,
    ): ProcessExecResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        if (processId in cancelledIds) {
            throw CancellationException("Cancelled before launch: $processId")
        }
        val reg = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                appScope.launch(Dispatchers.IO) {
                    runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
                }
            }
        }
        try {
            ytdlpExecutor(request, processId, callback)
        } finally {
            reg?.dispose()
        }
    }

    private fun appendLog(line: String) {
        _progress.update {
            it.copy(logs = (it.logs + line).takeLast(80))
        }
    }
}
