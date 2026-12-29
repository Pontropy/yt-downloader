package com.pontropy.ytplayer.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs

data class MusicArtistSummary(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val monthlyListenersText: String = "",
    val subscriberCountText: String = "",
    val avatarUrl: String? = null,
    val bannerUrl: String? = null,
    val spotifyUrl: String? = null,
    val source: MediaPlatform = MediaPlatform.YOUTUBE_MUSIC,
) {
    val statsLine: String
        get() = listOf(monthlyListenersText, subscriberCountText)
            .filter { it.isNotBlank() }
            .ifEmpty { listOf(subtitle).filter { it.isNotBlank() } }
            .joinToString(" • ")
}

data class MusicAlbumSummary(
    val id: String,
    val browseId: String,
    val title: String,
    val artist: String = "",
    val yearText: String = "",
    val trackCountText: String = "",
    val thumbnailUrl: String? = null,
    val isSingleOrEp: Boolean = false,
) {
    val url: String
        get() = "https://music.youtube.com/browse/$browseId"
}

data class MusicArtistProfile(
    val summary: MusicArtistSummary,
    val description: String = "",
    val popularTracks: List<SearchResultEntry> = emptyList(),
    val latestTracks: List<SearchResultEntry> = emptyList(),
    val latestReleases: List<MusicAlbumSummary> = emptyList(),
    val albums: List<MusicAlbumSummary> = emptyList(),
    val deezerFansText: String = "",
)

data class MusicAlbumProfile(
    val summary: MusicAlbumSummary,
    val tracks: List<SearchResultEntry> = emptyList(),
)

data class MusicSearchPage(
    val artists: List<MusicArtistSummary> = emptyList(),
    val albums: List<MusicAlbumSummary> = emptyList(),
    val tracks: List<SearchResultEntry> = emptyList(),
)

data class VerifiedTrackSource(
    val platform: MediaPlatform,
    val entry: SearchResultEntry,
    val qualityBadge: String,
    val matchScore: Int,
)

sealed interface MusicArtistUiState {
    data object Closed : MusicArtistUiState
    data class Loading(val summary: MusicArtistSummary) : MusicArtistUiState
    data class Loaded(
        val profile: MusicArtistProfile,
        val selectedAlbum: MusicAlbumProfile? = null,
        val isAlbumLoading: Boolean = false,
        val albumError: String? = null,
        val standaloneAlbum: Boolean = false,
    ) : MusicArtistUiState

    data class Error(val summary: MusicArtistSummary, val message: String) : MusicArtistUiState
}

sealed interface MusicSourceProbeState {
    data object Idle : MusicSourceProbeState
    data class Loading(val anchor: SearchResultEntry) : MusicSourceProbeState
    data class Loaded(
        val anchor: SearchResultEntry,
        val candidates: List<VerifiedTrackSource>,
        val spotifyMetadata: SearchResultEntry? = null,
    ) : MusicSourceProbeState
}

/**
 * Discovers artists (with monthly listeners/subscribers), albums, singles, and cross-platform
 * verified track sources across YouTube Music (`WEB_REMIX`), SoundCloud, Spotify embeds, and Deezer.
 */
object MusicDiscoveryClient {
    private const val YTM_ARTISTS_PARAMS = "EgWKAQIgAWoMEAMQBBAJEAoQBRAV"
    private const val YTM_ALBUMS_PARAMS = "EgWKAQIYAWoMEAMQBBAJEAoQBRAV"
    private val json = Json { ignoreUnknownKeys = true }
    private val nonWordRegex = Regex("""[^\p{L}\p{N}]+""")
    private val yearRegex = Regex("""\b(19\d{2}|20\d{2})\b""")

    suspend fun searchUnified(query: String, mode: SearchSource): MusicSearchPage = coroutineScope {
        val cleaned = query.trim()
        if (cleaned.isBlank()) return@coroutineScope MusicSearchPage()

        when (mode) {
            SearchSource.MUSIC_ARTISTS -> {
                val filteredDef = async(Dispatchers.IO) {
                    runCatching {
                        YoutubeApiClient.postYtMusicInnerTube(
                            endpoint = "search",
                            payload = buildJsonObject {
                                put("query", cleaned)
                                put("params", YTM_ARTISTS_PARAMS)
                            },
                        )
                    }.getOrNull().orEmpty()
                }
                val topCardDef = async(Dispatchers.IO) {
                    runCatching {
                        YoutubeApiClient.postYtMusicInnerTube(
                            endpoint = "search",
                            payload = buildJsonObject { put("query", cleaned) },
                        )
                    }.getOrNull().orEmpty()
                }
                val filteredPage = parseUnifiedMusicSearchJson(filteredDef.await())
                val topPage = parseUnifiedMusicSearchJson(topCardDef.await())
                val mergedArtists = mergeArtists(topPage.artists, filteredPage.artists)
                MusicSearchPage(artists = enrichTopArtistWithDeezerIfNeeded(mergedArtists))
            }

            SearchSource.MUSIC_ALBUMS -> withContext(Dispatchers.IO) {
                val raw = runCatching {
                    YoutubeApiClient.postYtMusicInnerTube(
                        endpoint = "search",
                        payload = buildJsonObject {
                            put("query", cleaned)
                            put("params", YTM_ALBUMS_PARAMS)
                        },
                    )
                }.getOrNull().orEmpty()
                val parsed = parseUnifiedMusicSearchJson(raw)
                MusicSearchPage(albums = parsed.albums)
            }

            SearchSource.MUSIC_TRACKS -> {
                val ytmDef = async(Dispatchers.IO) {
                    runCatching { YoutubeApiClient.searchYtMusic(cleaned, limit = 18) }.getOrDefault(emptyList())
                }
                val scDef = async(Dispatchers.IO) {
                    runCatching { SoundCloudApiClient.searchTracks(cleaned, limit = 18) }.getOrDefault(emptyList())
                }
                val tracks = interleaveTracks(ytmDef.await(), scDef.await())
                MusicSearchPage(tracks = tracks)
            }

            else -> {
                // MUSIC_ALL: fetch unfiltered overview (Artist Card + Albums + Top Tracks) + YTM Songs + SoundCloud in parallel
                val overviewDef = async(Dispatchers.IO) {
                    runCatching {
                        val raw = YoutubeApiClient.postYtMusicInnerTube(
                            endpoint = "search",
                            payload = buildJsonObject { put("query", cleaned) },
                        )
                        parseUnifiedMusicSearchJson(raw)
                    }.getOrDefault(MusicSearchPage())
                }
                val ytmSongsDef = async(Dispatchers.IO) {
                    runCatching { YoutubeApiClient.searchYtMusic(cleaned, limit = 14) }.getOrDefault(emptyList())
                }
                val scSongsDef = async(Dispatchers.IO) {
                    runCatching { SoundCloudApiClient.searchTracks(cleaned, limit = 14) }.getOrDefault(emptyList())
                }
                val overview = overviewDef.await()
                val ytmSongs = ytmSongsDef.await()
                val scSongs = scSongsDef.await()
                val enrichedArtists = enrichTopArtistWithDeezerIfNeeded(overview.artists)
                val mergedTracks = mergeAndInterleaveTracks(overview.tracks, ytmSongs, scSongs)
                MusicSearchPage(
                    artists = enrichedArtists.take(2),
                    albums = overview.albums.take(10),
                    tracks = mergedTracks,
                )
            }
        }
    }

    suspend fun searchArtistFromSpotifyUrl(spotifyArtistUrl: String): MusicSearchPage = withContext(Dispatchers.IO) {
        val spCollection = runCatching { SpotifyApiClient.fetchCollection(spotifyArtistUrl) }.getOrNull()
        val artistName = spCollection?.title?.trim().orEmpty()
        if (artistName.isBlank()) {
            return@withContext MusicSearchPage(tracks = spCollection?.tracks.orEmpty())
        }
        val ytmOverview = searchUnified(artistName, SearchSource.MUSIC_ARTISTS)
        val updatedArtists = ytmOverview.artists.mapIndexed { idx, a ->
            if (idx == 0) {
                a.copy(
                    avatarUrl = a.avatarUrl ?: spCollection?.thumbnailUrl,
                    spotifyUrl = spotifyArtistUrl,
                )
            } else {
                a
            }
        }.ifEmpty {
            listOf(
                MusicArtistSummary(
                    id = artistName,
                    name = artistName,
                    subtitle = spCollection?.subtitle ?: "Артист Spotify",
                    avatarUrl = spCollection?.thumbnailUrl,
                    spotifyUrl = spotifyArtistUrl,
                    source = MediaPlatform.SPOTIFY,
                )
            )
        }
        val deezerEnriched = enrichTopArtistWithDeezerIfNeeded(updatedArtists)
        val ytmTracks = runCatching { YoutubeApiClient.searchYtMusic(artistName, limit = 12) }.getOrDefault(emptyList())
        MusicSearchPage(
            artists = deezerEnriched.take(2),
            tracks = spCollection?.tracks.orEmpty().ifEmpty { ytmTracks },
        )
    }

    suspend fun fetchArtistProfile(summary: MusicArtistSummary): MusicArtistProfile = coroutineScope {
        if (!summary.id.startsWith("UC") && summary.source == MediaPlatform.SPOTIFY) {
            // Try locating a real YouTube Music artist channel by name first
            val searchPage = searchUnified(summary.name, SearchSource.MUSIC_ARTISTS)
            val resolved = searchPage.artists.firstOrNull { it.id.startsWith("UC") }
            if (resolved != null) {
                return@coroutineScope fetchArtistProfile(
                    resolved.copy(
                        avatarUrl = resolved.avatarUrl ?: summary.avatarUrl,
                        spotifyUrl = summary.spotifyUrl,
                    )
                )
            }
        }

        val rawBrowse = YoutubeApiClient.postYtMusicInnerTube(
            endpoint = "browse",
            payload = buildJsonObject { put("browseId", summary.id) },
        )
        val parsed = parseArtistBrowseJson(rawBrowse, summary)

        // Fetch full top songs playlist (VLOLAK...), newest releases (latest singles), and Deezer stats in parallel
        val fullTopDef = async(Dispatchers.IO) {
            val playlistId = parsed.topSongsPlaylistId ?: return@async emptyList()
            runCatching {
                val plRaw = YoutubeApiClient.postYtMusicInnerTube(
                    endpoint = "browse",
                    payload = buildJsonObject { put("browseId", playlistId) },
                )
                parseAlbumOrPlaylistTracksJson(plRaw, fallbackArtist = parsed.profile.summary.name)
            }.getOrDefault(emptyList())
        }
        val latestTracksDef = async(Dispatchers.IO) {
            val topNewReleases = parsed.profile.latestReleases.take(2)
            if (topNewReleases.isEmpty()) return@async emptyList()
            val collected = mutableListOf<SearchResultEntry>()
            for (rel in topNewReleases) {
                val relProfile = runCatching { fetchAlbumProfile(rel) }.getOrNull() ?: continue
                collected += relProfile.tracks.map { tr ->
                    if (tr.publishedAgo == "YT Music" && rel.yearText.isNotBlank()) {
                        tr.copy(publishedAgo = rel.yearText)
                    } else tr
                }
            }
            collected.distinctBy { it.id }
        }
        val deezerDef = async(Dispatchers.IO) {
            fetchDeezerArtistStats(parsed.profile.summary.name)
        }

        val fullTopTracks = fullTopDef.await()
        val playCountById = parsed.profile.popularTracks.associateBy({ it.id }, { it.viewCountText })
        val mergedPopular = if (fullTopTracks.isNotEmpty()) {
            fullTopTracks.map { tr ->
                val richPlays = playCountById[tr.id]
                if (tr.viewCountText.isBlank() && !richPlays.isNullOrBlank()) {
                    tr.copy(viewCountText = richPlays)
                } else {
                    tr
                }
            }
        } else {
            parsed.profile.popularTracks
        }

        val latestTracks = latestTracksDef.await().ifEmpty { parsed.profile.popularTracks.take(5) }
        val deezerInfo = deezerDef.await()
        val updatedSummary = parsed.profile.summary.let { base ->
            base.copy(
                avatarUrl = base.avatarUrl ?: deezerInfo?.avatarUrl,
            )
        }

        parsed.profile.copy(
            summary = updatedSummary,
            popularTracks = mergedPopular,
            latestTracks = latestTracks,
            deezerFansText = deezerInfo?.fansLabel.orEmpty(),
        )
    }

    suspend fun fetchAlbumProfile(album: MusicAlbumSummary): MusicAlbumProfile {
        val rawBrowse = YoutubeApiClient.postYtMusicInnerTube(
            endpoint = "browse",
            payload = buildJsonObject { put("browseId", album.browseId) },
        )
        return parseAlbumBrowseJson(rawBrowse, album)
    }

    /**
     * Queries YouTube Music, SoundCloud, and Spotify/iTunes metadata in parallel for a single track
     * so the user can see which platforms actually host it, preview streams, and choose the download source.
     */
    internal fun prioritizeMeasured(options: List<VerifiedTrackSource>, rates: Map<String,Int>) =
        options.map { item ->
            val rate = rates[item.entry.url]
            item.copy(qualityBadge = when {
                rate==null -> "Совпадение " + item.matchScore + "%"
                rate>0 -> "$rate кбит/с"
                else -> "Аудио доступно"
            })
        }.sortedByDescending { rates[it.entry.url] ?: -1 }

    suspend fun probeTrackSources(anchor: SearchResultEntry): MusicSourceProbeState.Loaded = coroutineScope {
        val searchQuery = buildNormalizedTrackQuery(anchor)

        val ytmDef = async(Dispatchers.IO) {
            if (anchor.source == MediaPlatform.YOUTUBE_MUSIC && anchor.url.contains("watch?v=")) {
                val extra = runCatching { YoutubeApiClient.searchYtMusic(searchQuery, limit = 4) }.getOrDefault(emptyList())
                (listOf(anchor) + extra.filterNot { it.id == anchor.id }).take(3)
            } else {
                runCatching { YoutubeApiClient.searchYtMusic(searchQuery, limit = 6) }.getOrDefault(emptyList())
            }
        }
        val scDef = async(Dispatchers.IO) {
            if (anchor.source == MediaPlatform.SOUNDCLOUD && anchor.url.startsWith("http")) {
                listOf(anchor)
            } else {
                runCatching { SoundCloudApiClient.searchTracks(searchQuery, limit = 6) }.getOrDefault(emptyList())
            }
        }
        val spDef = async(Dispatchers.IO) {
            if (anchor.source == MediaPlatform.SPOTIFY) {
                anchor
            } else {
                val catalog = runCatching { SpotifyApiClient.searchCatalog(searchQuery) }.getOrDefault(emptyList())
                pickBestCatalogMetadata(anchor, catalog)
            }
        }

        val ytmMatches = ytmDef.await()
        val scMatches = scDef.await()
        val spotifyMeta = spDef.await()

        val candidates = mutableListOf<VerifiedTrackSource>()

        val bestYtm = rankCandidates(anchor, ytmMatches, forceKeepAnchor = anchor.source == MediaPlatform.YOUTUBE_MUSIC)
            .distinctBy { (entry, _) -> normalizeDedupKey(entry.title, entry.durationSeconds) }
        bestYtm.take(2).forEach { (entry, score) ->
            candidates += VerifiedTrackSource(
                platform = MediaPlatform.YOUTUBE_MUSIC,
                entry = entry,
                qualityBadge = "AAC / Opus / FLAC",
                matchScore = score,
            )
        }

        val bestSc = rankCandidates(anchor, scMatches, forceKeepAnchor = anchor.source == MediaPlatform.SOUNDCLOUD)
            .distinctBy { (entry, _) -> entry.url }
        bestSc.take(2).forEach { (entry, score) ->
            candidates += VerifiedTrackSource(
                platform = MediaPlatform.SOUNDCLOUD,
                entry = entry,
                qualityBadge = "MP3 / HQ",
                matchScore = score,
            )
        }

        // Guarantee at least the anchor source if it was already directly playable
        if (candidates.isEmpty() && anchor.source != MediaPlatform.SPOTIFY) {
            candidates += VerifiedTrackSource(
                platform = anchor.source,
                entry = anchor,
                qualityBadge = anchor.source.badge,
                matchScore = 100,
            )
        }

        MusicSourceProbeState.Loaded(
            anchor = anchor,
            candidates = candidates.sortedWith(
                compareByDescending<VerifiedTrackSource> { it.matchScore }
                    .thenBy { if (anchor.durationSeconds > 0 && it.entry.durationSeconds > 0)
                        kotlin.math.abs(it.entry.durationSeconds - anchor.durationSeconds) else Int.MAX_VALUE }
                    .thenByDescending { it.entry.url == anchor.url }
            ),
            spotifyMetadata = spotifyMeta,
        )
    }

    internal data class ParsedArtistBrowse(
        val profile: MusicArtistProfile,
        val topSongsPlaylistId: String? = null,
    )

    internal fun parseUnifiedMusicSearchJson(rawJson: String): MusicSearchPage {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return MusicSearchPage()
        val artists = mutableListOf<MusicArtistSummary>()
        val albums = mutableListOf<MusicAlbumSummary>()
        val tracks = mutableListOf<SearchResultEntry>()
        val seenArtistIds = mutableSetOf<String>()
        val seenAlbumIds = mutableSetOf<String>()
        val seenTrackIds = mutableSetOf<String>()

        fun walk(elem: JsonElement) {
            when (elem) {
                is JsonObject -> {
                    (elem["musicCardShelfRenderer"] as? JsonObject)?.let { card ->
                        parseMusicCardArtist(card)?.let { artist ->
                            if (seenArtistIds.add(artist.id)) artists += artist
                        }
                    }
                    (elem["musicResponsiveListItemRenderer"] as? JsonObject)?.let { item ->
                        val vid = (item["playlistItemData"] as? JsonObject)?.str("videoId")?.trim().orEmpty()
                        val navBrowse = item.nestedObj("navigationEndpoint", "browseEndpoint")
                        val browseId = navBrowse?.str("browseId")?.trim().orEmpty()
                        val pageType = navBrowse?.nestedObj(
                            "browseEndpointContextSupportedConfigs",
                            "browseEndpointContextMusicConfig",
                        )?.str("pageType").orEmpty()

                        if (vid.isNotBlank()) {
                            parseMusicTrackListItem(item, vid)?.let { tr ->
                                if (seenTrackIds.add(tr.id)) tracks += tr
                            }
                        } else if (browseId.startsWith("UC") || pageType == "MUSIC_PAGE_TYPE_ARTIST") {
                            parseMusicArtistListItem(item, browseId)?.let { artist ->
                                if (seenArtistIds.add(artist.id)) artists += artist
                            }
                        } else if (browseId.startsWith("MPREb_") || pageType == "MUSIC_PAGE_TYPE_ALBUM") {
                            parseMusicAlbumListItem(item, browseId)?.let { alb ->
                                if (seenAlbumIds.add(alb.browseId)) albums += alb
                            }
                        }
                    }
                    (elem["musicTwoRowItemRenderer"] as? JsonObject)?.let { twoRow ->
                        val browseId = twoRow.nestedObj("navigationEndpoint", "browseEndpoint")?.str("browseId").orEmpty()
                        if (browseId.startsWith("MPREb_")) {
                            parseMusicAlbumTwoRow(twoRow, browseId)?.let { alb ->
                                if (seenAlbumIds.add(alb.browseId)) albums += alb
                            }
                        } else if (browseId.startsWith("UC")) {
                            val name = extractRunsOrSimpleText(twoRow["title"]).trim()
                            val sub = extractRunsOrSimpleText(twoRow["subtitle"]).cleanSpaces()
                            val thumb = extractYtmThumb(twoRow["thumbnailRenderer"])
                            if (name.isNotBlank() && seenArtistIds.add(browseId)) {
                                artists += MusicArtistSummary(
                                    id = browseId,
                                    name = name,
                                    subtitle = sub,
                                    avatarUrl = thumb,
                                )
                            }
                        }
                    }
                    elem.values.forEach(::walk)
                }

                is JsonArray -> elem.forEach(::walk)
                else -> Unit
            }
        }
        walk(root)
        return MusicSearchPage(artists = artists, albums = albums, tracks = tracks)
    }

    internal fun parseArtistBrowseJson(
        rawJson: String,
        fallback: MusicArtistSummary,
    ): ParsedArtistBrowse {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull()
            ?: return ParsedArtistBrowse(MusicArtistProfile(fallback))

        val rootObj = root as? JsonObject
        val headerObj = rootObj?.get("header") as? JsonObject
        val headerRenderer = headerObj?.get("musicImmersiveHeaderRenderer") as? JsonObject
            ?: headerObj?.get("musicVisualHeaderRenderer") as? JsonObject
            ?: headerObj?.get("musicHeaderRenderer") as? JsonObject

        val artistName = extractRunsOrSimpleText(headerRenderer?.get("title")).trim()
            .ifBlank { fallback.name }
        val monthlyListeners = extractRunsOrSimpleText(headerRenderer?.get("monthlyListenerCount")).cleanSpaces()
            .ifBlank { fallback.monthlyListenersText }
        val subCount = extractRunsOrSimpleText(
            headerRenderer
                ?.nestedObj("subscriptionButton", "subscribeButtonRenderer")
                ?.get("subscriberCountText")
        ).cleanSpaces().ifBlank { fallback.subscriberCountText }
        val description = extractRunsOrSimpleText(headerRenderer?.get("description")).trim()

        val thumbs = extractYtmThumbList(headerRenderer?.get("thumbnail"))
        val bannerUrl = upscaleYtmImage(thumbs.lastOrNull() ?: fallback.bannerUrl)
        val avatarUrl = fallback.avatarUrl ?: thumbs.firstOrNull()?.let { upscaleYtmImage(it) }

        val popularTracks = mutableListOf<SearchResultEntry>()
        val albums = mutableListOf<MusicAlbumSummary>()
        val latestReleases = mutableListOf<MusicAlbumSummary>()
        var topSongsPlaylistId: String? = null

        val shelves = mutableListOf<JsonObject>()
        val carousels = mutableListOf<JsonObject>()
        fun collectShelves(elem: JsonElement) {
            when (elem) {
                is JsonObject -> {
                    (elem["musicShelfRenderer"] as? JsonObject)?.let { shelves += it }
                    (elem["musicCarouselShelfRenderer"] as? JsonObject)?.let { carousels += it }
                    elem.values.forEach(::collectShelves)
                }

                is JsonArray -> elem.forEach(::collectShelves)
                else -> Unit
            }
        }
        collectShelves(root)

        for (shelf in shelves) {
            val shelfTitle = extractRunsOrSimpleText(shelf["title"]).lowercase(Locale.ROOT)
            val isTopSongs = "топ" in shelfTitle || "top" in shelfTitle || "песн" in shelfTitle || "song" in shelfTitle
            if (!isTopSongs && popularTracks.isNotEmpty()) continue

            shelf.nestedObj("bottomEndpoint", "browseEndpoint")?.str("browseId")?.let { bid ->
                if (bid.startsWith("VL") || bid.startsWith("OLAK")) {
                    topSongsPlaylistId = bid
                }
            }
            val contents = (shelf["contents"] as? JsonArray).orEmpty()
            for (c in contents) {
                val item = (c as? JsonObject)?.get("musicResponsiveListItemRenderer") as? JsonObject ?: continue
                val vid = (item["playlistItemData"] as? JsonObject)?.str("videoId")?.trim().orEmpty()
                if (vid.isBlank()) continue
                parseMusicTrackListItem(item, vid, defaultArtist = artistName)?.let { tr ->
                    if (popularTracks.none { it.id == tr.id }) popularTracks += tr
                }
            }
        }

        for (carousel in carousels) {
            val titleText = extractRunsOrSimpleText(
                carousel.nestedObj("header", "musicCarouselShelfBasicHeaderRenderer")?.get("title")
            ).lowercase(Locale.ROOT)
            val isAlbums = "альбом" in titleText || "album" in titleText
            val isSingles = "сингл" in titleText || "single" in titleText || "выпуск" in titleText || "ep" in titleText
            if (!isAlbums && !isSingles) continue

            val contents = (carousel["contents"] as? JsonArray).orEmpty()
            for (c in contents) {
                val twoRow = (c as? JsonObject)?.get("musicTwoRowItemRenderer") as? JsonObject ?: continue
                val browseId = twoRow.nestedObj("navigationEndpoint", "browseEndpoint")?.str("browseId").orEmpty()
                if (!browseId.startsWith("MPREb_")) continue
                val parsedAlbum = parseMusicAlbumTwoRow(twoRow, browseId, fallbackArtist = artistName, forceSingleOrEp = isSingles)
                    ?: continue
                if (isSingles) {
                    if (latestReleases.none { it.browseId == parsedAlbum.browseId }) latestReleases += parsedAlbum
                } else {
                    if (albums.none { it.browseId == parsedAlbum.browseId }) albums += parsedAlbum
                }
            }
        }

        val updatedSummary = fallback.copy(
            name = artistName,
            monthlyListenersText = monthlyListeners,
            subscriberCountText = subCount,
            avatarUrl = avatarUrl,
            bannerUrl = bannerUrl,
        )
        return ParsedArtistBrowse(
            profile = MusicArtistProfile(
                summary = updatedSummary,
                description = description,
                popularTracks = popularTracks,
                latestReleases = latestReleases,
                albums = albums,
            ),
            topSongsPlaylistId = topSongsPlaylistId,
        )
    }

    internal fun parseAlbumBrowseJson(rawJson: String, album: MusicAlbumSummary): MusicAlbumProfile {
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull()
            ?: return MusicAlbumProfile(album)

        var headerRenderer: JsonObject? = null
        fun findHeader(elem: JsonElement) {
            if (headerRenderer != null) return
            when (elem) {
                is JsonObject -> {
                    val found = (elem["musicResponsiveHeaderRenderer"] as? JsonObject)
                        ?: (elem["musicDetailHeaderRenderer"] as? JsonObject)
                    if (found != null) {
                        headerRenderer = found
                        return
                    }
                    elem.values.forEach(::findHeader)
                }

                is JsonArray -> elem.forEach(::findHeader)
                else -> Unit
            }
        }
        findHeader(root)

        val hTitle = extractRunsOrSimpleText(headerRenderer?.get("title")).trim().ifBlank { album.title }
        val hSub = extractRunsOrSimpleText(headerRenderer?.get("subtitle")).cleanSpaces()
        val hSecondSub = extractRunsOrSimpleText(headerRenderer?.get("secondSubtitle")).cleanSpaces()
        val hThumb = extractYtmThumb(headerRenderer?.get("thumbnail")) ?: album.thumbnailUrl
        val extractedYear = yearRegex.find(hSub)?.groupValues?.getOrNull(1) ?: album.yearText

        val parsedArtist = hSub.split('•').map { it.trim() }
            .firstOrNull { token ->
                token.isNotBlank() &&
                    !yearRegex.matches(token) &&
                    !token.equals("Альбом", true) &&
                    !token.equals("Album", true) &&
                    !token.equals("EP", true) &&
                    !token.equals("Сингл", true) &&
                    !token.equals("Single", true)
            }?.ifBlank { album.artist } ?: album.artist

        val tracks = parseAlbumOrPlaylistTracksJson(
            rawJson = rawJson,
            fallbackArtist = parsedArtist,
            fallbackAlbum = hTitle,
            fallbackThumb = hThumb,
        )
        val updatedSummary = album.copy(
            title = hTitle,
            artist = parsedArtist,
            yearText = extractedYear,
            trackCountText = hSecondSub.ifBlank { if (tracks.isNotEmpty()) "${tracks.size} трек." else "" },
            thumbnailUrl = hThumb,
        )
        return MusicAlbumProfile(summary = updatedSummary, tracks = tracks)
    }

    internal fun parseAlbumOrPlaylistTracksJson(
        rawJson: String,
        fallbackArtist: String = "",
        fallbackAlbum: String = "",
        fallbackThumb: String? = null,
    ): List<SearchResultEntry> {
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

        val seen = mutableSetOf<String>()
        val tracks = mutableListOf<SearchResultEntry>()
        for (item in renderers) {
            val vid = (item["playlistItemData"] as? JsonObject)?.str("videoId")?.trim().orEmpty()
            if (vid.isBlank() || !seen.add(vid)) continue
            parseMusicTrackListItem(
                item = item,
                videoId = vid,
                defaultArtist = fallbackArtist,
                defaultAlbum = fallbackAlbum,
                defaultThumb = fallbackThumb,
            )?.let { tracks += it }
        }
        return tracks
    }

    private fun parseMusicCardArtist(card: JsonObject): MusicArtistSummary? {
        val browseId = card.nestedObj("onTap", "browseEndpoint")?.str("browseId")
            ?: card.nestedObj("header", "musicCardShelfHeaderBasicRenderer")?.nestedObj("title")
                ?.let { null }
        val targetBrowse = browseId ?: run {
            val runs = (card["title"] as? JsonObject)?.get("runs") as? JsonArray
            (runs?.firstOrNull() as? JsonObject)
                ?.nestedObj("navigationEndpoint", "browseEndpoint")
                ?.str("browseId")
        }.orEmpty()
        if (!targetBrowse.startsWith("UC")) return null

        val name = extractRunsOrSimpleText(card["title"]).trim()
        if (name.isBlank()) return null
        val subtitle = extractRunsOrSimpleText(card["subtitle"]).cleanSpaces()
        val avatar = extractYtmThumb(card["thumbnail"])

        val parts = subtitle.split('•').map { it.trim() }.filter { it.isNotEmpty() }
        val listeners = parts.firstOrNull { "слуш" in it.lowercase() || "listener" in it.lowercase() }.orEmpty()
        val subs = parts.firstOrNull { "подпис" in it.lowercase() || "subscrib" in it.lowercase() }.orEmpty()

        return MusicArtistSummary(
            id = targetBrowse,
            name = name,
            subtitle = subtitle,
            monthlyListenersText = listeners,
            subscriberCountText = subs,
            avatarUrl = avatar,
            bannerUrl = upscaleYtmImage(avatar),
        )
    }

    private fun parseMusicArtistListItem(item: JsonObject, browseId: String): MusicArtistSummary? {
        val cols = (item["flexColumns"] as? JsonArray).orEmpty().map { col ->
            val textObj = (col as? JsonObject)
                ?.nestedObj("musicResponsiveListItemFlexColumnRenderer")
                ?.get("text")
            extractRunsOrSimpleText(textObj).cleanSpaces()
        }
        val name = cols.firstOrNull().orEmpty()
        if (name.isBlank()) return null
        val subtitle = cols.getOrNull(1).orEmpty()
        val thumb = extractYtmThumb(item["thumbnail"])
        val parts = subtitle.split('•').map { it.trim() }.filter { it.isNotEmpty() }
        val listeners = parts.firstOrNull { "слуш" in it.lowercase() || "listener" in it.lowercase() }.orEmpty()
        val subs = parts.firstOrNull { "подпис" in it.lowercase() || "subscrib" in it.lowercase() }.orEmpty()
        return MusicArtistSummary(
            id = browseId,
            name = name,
            subtitle = subtitle,
            monthlyListenersText = listeners,
            subscriberCountText = subs,
            avatarUrl = thumb,
            bannerUrl = upscaleYtmImage(thumb),
        )
    }

    private fun parseMusicAlbumListItem(item: JsonObject, browseId: String): MusicAlbumSummary? {
        val cols = (item["flexColumns"] as? JsonArray).orEmpty().map { col ->
            val textObj = (col as? JsonObject)
                ?.nestedObj("musicResponsiveListItemFlexColumnRenderer")
                ?.get("text")
            extractRunsOrSimpleText(textObj).cleanSpaces()
        }
        val title = cols.firstOrNull().orEmpty()
        if (title.isBlank()) return null
        val meta = cols.getOrNull(1).orEmpty()
        val parts = meta.split('•').map { it.trim() }.filter { it.isNotEmpty() }
        val isSingle = parts.any { it.equals("Сингл", true) || it.equals("Single", true) || it.equals("EP", true) }
        val year = parts.firstOrNull { yearRegex.matches(it) }.orEmpty()
        val artist = parts.firstOrNull { token ->
            !yearRegex.matches(token) &&
                !token.equals("Альбом", true) &&
                !token.equals("Album", true) &&
                !token.equals("EP", true) &&
                !token.equals("Сингл", true) &&
                !token.equals("Single", true)
        }.orEmpty()
        val thumb = extractYtmThumb(item["thumbnail"])
        return MusicAlbumSummary(
            id = browseId,
            browseId = browseId,
            title = title,
            artist = artist,
            yearText = year,
            trackCountText = if (isSingle) parts.firstOrNull().orEmpty() else "",
            thumbnailUrl = thumb,
            isSingleOrEp = isSingle,
        )
    }

    private fun parseMusicAlbumTwoRow(
        twoRow: JsonObject,
        browseId: String,
        fallbackArtist: String = "",
        forceSingleOrEp: Boolean = false,
    ): MusicAlbumSummary? {
        val title = extractRunsOrSimpleText(twoRow["title"]).trim()
        if (title.isBlank()) return null
        val subtitle = extractRunsOrSimpleText(twoRow["subtitle"]).cleanSpaces()
        val parts = subtitle.split('•').map { it.trim() }.filter { it.isNotEmpty() }
        val year = parts.firstOrNull { yearRegex.matches(it) } ?: subtitle.takeIf { it.length <= 6 && it.any(Char::isDigit) }.orEmpty()
        val isSingle = forceSingleOrEp || parts.any {
            it.equals("Сингл", true) || it.equals("Single", true) || it.equals("EP", true)
        }
        val thumb = extractYtmThumb(twoRow["thumbnailRenderer"])
        return MusicAlbumSummary(
            id = browseId,
            browseId = browseId,
            title = title,
            artist = fallbackArtist,
            yearText = year.ifBlank { subtitle },
            thumbnailUrl = thumb,
            isSingleOrEp = isSingle,
        )
    }

    private fun parseMusicTrackListItem(
        item: JsonObject,
        videoId: String,
        defaultArtist: String = "",
        defaultAlbum: String = "YouTube Music",
        defaultThumb: String? = null,
    ): SearchResultEntry? {
        val cols = (item["flexColumns"] as? JsonArray).orEmpty().map { col ->
            val textObj = (col as? JsonObject)
                ?.nestedObj("musicResponsiveListItemFlexColumnRenderer")
                ?.get("text")
            extractRunsOrSimpleText(textObj).cleanSpaces()
        }
        val title = cols.firstOrNull().orEmpty()
        if (title.isBlank()) return null

        val fixedDuration = ((item["fixedColumns"] as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.nestedObj("musicResponsiveListItemFixedColumnRenderer")
            ?.get("text")
            ?.let { extractRunsOrSimpleText(it).cleanSpaces() }
            .orEmpty()

        var durSec = RelativeDateFormatter.parseDurationText(fixedDuration)
        var artist = defaultArtist
        var album = defaultAlbum
        var plays = ""

        for (colIdx in 1 until cols.size) {
            val colText = cols[colIdx]
            if (colText.isBlank()) continue
            colText.split('•').map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
                val d = RelativeDateFormatter.parseDurationText(part)
                when {
                    d > 0 && durSec == 0 -> durSec = d
                    "просл" in part.lowercase() || "plays" in part.lowercase() || "views" in part.lowercase() || "просм" in part.lowercase() -> {
                        if (plays.isBlank()) {
                            plays = part.replace("plays", "просл.", ignoreCase = true)
                                .replace("прослушиваний", "просл.", ignoreCase = true)
                        }
                    }
                    part.equals("song", true) || part.equals("трек", true) || part.equals("песня", true) || part.equals("video", true) || part.equals("видео", true) -> Unit
                    artist.isBlank() -> artist = part
                    album == "YouTube Music" || album.isBlank() -> if (part != artist) album = part
                }
            }
        }

        val thumb = extractYtmThumb(item["thumbnail"]) ?: defaultThumb ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
        return SearchResultEntry(
            id = videoId,
            url = "https://music.youtube.com/watch?v=$videoId",
            title = title,
            artist = artist,
            album = album,
            durationSeconds = durSec,
            thumbnailUrl = thumb,
            viewCountText = plays,
            publishedAgo = "YT Music",
            isMusic = true,
            source = MediaPlatform.YOUTUBE_MUSIC,
        )
    }

    internal fun rankCandidates(
        anchor: SearchResultEntry,
        pool: List<SearchResultEntry>,
        forceKeepAnchor: Boolean = false,
    ): List<Pair<SearchResultEntry, Int>> {
        if (pool.isEmpty()) return emptyList()
        val anchorTitleTokens = tokenize(anchor.title)
        val anchorArtistTokens = tokenize(anchor.artist)

        val scored = pool.mapNotNull { candidate ->
            if (forceKeepAnchor && candidate.url == anchor.url) {
                return@mapNotNull candidate to 100
            }
            val candTitleTokens = tokenize(candidate.title)
            val candArtistTokens = tokenize(candidate.artist)
            val candAllTokens = candTitleTokens + candArtistTokens

            val titleHits = anchorTitleTokens.count { it in candAllTokens }
            if (anchorTitleTokens.isNotEmpty() && titleHits == 0) {
                return@mapNotNull null
            }
            val titleScore = if (anchorTitleTokens.isEmpty()) 0 else (titleHits * 60) / anchorTitleTokens.size

            val artistHits = anchorArtistTokens.count { it in candAllTokens }
            val artistScore = if (anchorArtistTokens.isEmpty()) 20 else (artistHits * 30) / anchorArtistTokens.size

            val durPenalty = if (anchor.durationSeconds > 0 && candidate.durationSeconds > 0) {
                val diff = abs(anchor.durationSeconds - candidate.durationSeconds)
                when {
                    diff <= 4 -> 15
                    diff <= 15 -> 8
                    diff <= 45 -> 0
                    diff <= 90 -> -20
                    else -> -45
                }
            } else 0

            val candLow = candidate.title.lowercase(Locale.ROOT)
            val anchorLow = anchor.title.lowercase(Locale.ROOT)
            val junkPenalty = listOf("karaoke", "караоке", "8d", "slowed", "nightcore", "cover", "кавер", "instrumental", "mashup")
                .count { kw -> (kw in candLow) && (kw !in anchorLow) } * 25
            val mixPenalty = if ((" x " in candLow || " vs " in candLow || "remix" in candLow) &&
                (" x " !in anchorLow && " vs " !in anchorLow && "remix" !in anchorLow)
            ) 18 else 0

            val total = (titleScore + artistScore + durPenalty - junkPenalty - mixPenalty).coerceIn(0, 100)
            if (total < 45) null else candidate to total
        }

        return scored.sortedByDescending { it.second }.distinctBy { it.first.url }
    }

    private fun normalizeDedupKey(title: String, durationSeconds: Int): String =
        tokenize(title).sorted().joinToString("_") + "_" + (durationSeconds / 5)

    internal fun pickBestCatalogMetadata(anchor: SearchResultEntry, catalog: List<SearchResultEntry>): SearchResultEntry? {
        val anchorTitleTokens = tokenize(anchor.title)
        val anchorArtistTokens = tokenize(anchor.artist)
        val verifiedCatalog = catalog.filter { cand ->
            val candTitleToks = tokenize(cand.title)
            val candArtistToks = tokenize(cand.artist)
            val titleMatch = anchorTitleTokens.isEmpty() || anchorTitleTokens.any { it in candTitleToks }
            val artistMatch = anchorArtistTokens.isEmpty() || anchorArtistTokens.any { it in candArtistToks }
            titleMatch && artistMatch
        }
        return rankCandidates(anchor, verifiedCatalog)
            .firstOrNull { (_, score) -> score >= 65 }
            ?.first
    }

    private fun buildNormalizedTrackQuery(entry: SearchResultEntry): String {
        val cleanTitle = entry.title.trim()
        val cleanArtist = entry.artist.trim()
        return if (cleanArtist.isNotBlank() && !cleanTitle.contains(cleanArtist, ignoreCase = true)) {
            "$cleanArtist $cleanTitle"
        } else {
            cleanTitle
        }
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase(Locale.ROOT)
            .split(nonWordRegex)
            .filter { it.length >= 2 }
            .toSet()

    private fun mergeArtists(primary: List<MusicArtistSummary>, secondary: List<MusicArtistSummary>): List<MusicArtistSummary> {
        val out = LinkedHashMap<String, MusicArtistSummary>()
        for (item in primary + secondary) {
            val prev = out[item.id]
            if (prev == null) {
                out[item.id] = item
            } else {
                out[item.id] = prev.copy(
                    monthlyListenersText = prev.monthlyListenersText.ifBlank { item.monthlyListenersText },
                    subscriberCountText = prev.subscriberCountText.ifBlank { item.subscriberCountText },
                    avatarUrl = prev.avatarUrl ?: item.avatarUrl,
                    bannerUrl = prev.bannerUrl ?: item.bannerUrl,
                )
            }
        }
        return out.values.toList()
    }

    private fun interleaveTracks(a: List<SearchResultEntry>, b: List<SearchResultEntry>): List<SearchResultEntry> {
        val out = mutableListOf<SearchResultEntry>()
        val maxLen = maxOf(a.size, b.size)
        for (i in 0 until maxLen) {
            if (i < a.size) out += a[i]
            if (i < b.size) out += b[i]
        }
        return out.distinctBy { it.url }
    }

    private fun mergeAndInterleaveTracks(
        overviewTracks: List<SearchResultEntry>,
        ytmSongs: List<SearchResultEntry>,
        scSongs: List<SearchResultEntry>,
    ): List<SearchResultEntry> {
        val mergedYtm = (overviewTracks + ytmSongs).distinctBy { it.id }
        return interleaveTracks(mergedYtm, scSongs)
    }

    private data class DeezerArtistInfo(val avatarUrl: String?, val fansLabel: String)

    private suspend fun enrichTopArtistWithDeezerIfNeeded(artists: List<MusicArtistSummary>): List<MusicArtistSummary> {
        val first = artists.firstOrNull() ?: return artists
        if (first.monthlyListenersText.isNotBlank() && !first.avatarUrl.isNullOrBlank()) return artists
        val dz = fetchDeezerArtistStats(first.name) ?: return artists
        val enrichedFirst = first.copy(
            avatarUrl = first.avatarUrl ?: dz.avatarUrl,
            bannerUrl = first.bannerUrl ?: dz.avatarUrl,
            subscriberCountText = first.subscriberCountText.ifBlank { dz.fansLabel },
        )
        return listOf(enrichedFirst) + artists.drop(1)
    }

    private fun fetchDeezerArtistStats(name: String): DeezerArtistInfo? {
        val cleaned = name.trim()
        if (cleaned.isBlank()) return null
        return runCatching {
            val encoded = URLEncoder.encode(cleaned, "UTF-8")
            val url = URL("https://api.deezer.com/search/artist?q=$encoded&limit=3")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            try {
                if (conn.responseCode !in 200..299) return null
                val raw = conn.inputStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                val root = json.parseToJsonElement(raw).jsonObject
                val first = (root["data"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return null
                val fans = first["nb_fan"]?.jsonPrimitive?.longOrNull ?: 0L
                val pic = first.str("picture_xl") ?: first.str("picture_big") ?: first.str("picture_medium")
                val fansText = formatCompactFansRu(fans)
                DeezerArtistInfo(avatarUrl = pic, fansLabel = fansText)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun formatCompactFansRu(fans: Long): String {
        if (fans <= 0L) return ""
        return when {
            fans >= 1_000_000L -> String.format(Locale.forLanguageTag("ru"), "%.1f млн в Deezer", fans / 1_000_000.0)
            fans >= 1_000L -> "${fans / 1_000L} тыс. в Deezer"
            else -> "$fans в Deezer"
        }
    }

    private fun extractYtmThumbList(thumbElem: JsonElement?): List<String> {
        val obj = thumbElem as? JsonObject ?: return emptyList()
        val arr = (obj.nestedObj("musicThumbnailRenderer", "thumbnail")?.get("thumbnails") as? JsonArray)
            ?: (obj["thumbnails"] as? JsonArray)
            ?: return emptyList()
        return arr.mapNotNull { item ->
            RelativeDateFormatter.normalizeYouTubeImageUrl((item as? JsonObject)?.str("url"))
        }
    }

    private fun extractYtmThumb(thumbElem: JsonElement?): String? =
        extractYtmThumbList(thumbElem).lastOrNull()?.let(::upscaleYtmImage)

    private fun upscaleYtmImage(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url.replace(Regex("=w\\d+-h\\d+"), "=w720-h720")
            .replace("=s120", "=s720")
    }

    private fun extractRunsOrSimpleText(element: JsonElement?): String {
        val obj = element as? JsonObject ?: return ""
        obj.str("simpleText")?.let { if (it.isNotBlank()) return it }
        val runs = obj["runs"] as? JsonArray ?: return ""
        return buildString {
            for (r in runs) {
                val txt = (r as? JsonObject)?.str("text")
                if (!txt.isNullOrEmpty()) append(txt)
            }
        }
    }

    private fun JsonObject.nestedObj(vararg keys: String): JsonObject? {
        var cur: JsonObject? = this
        for (k in keys) {
            cur = cur?.get(k) as? JsonObject ?: return null
        }
        return cur
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun String.cleanSpaces(): String = replace('\u00A0', ' ').trim()
}
