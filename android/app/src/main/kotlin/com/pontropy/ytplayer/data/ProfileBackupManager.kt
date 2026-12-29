package com.pontropy.ytplayer.data

import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Serializable
data class PortableSubscribedChannel(
    @SerialName("channel_id")
    val channelId: String,
    val title: String,
    val handle: String = "",
    @SerialName("subscriber_count_text")
    val subscriberCountText: String = "",
    @SerialName("avatar_url")
    val avatarUrl: String? = null,
    @SerialName("banner_url")
    val bannerUrl: String? = null,
    @SerialName("is_verified")
    val isVerified: Boolean = false,
    @SerialName("last_seen_video_id")
    val lastSeenVideoId: String? = null,
    @SerialName("auto_download")
    val autoDownload: Boolean = false,
) {
    fun toAndroidChannel(): SubscribedChannel = SubscribedChannel(
        channelId = channelId,
        title = title,
        handle = handle,
        subscriberCountText = subscriberCountText,
        avatarUrl = avatarUrl,
        bannerUrl = bannerUrl,
        isVerified = isVerified,
        lastSeenVideoId = lastSeenVideoId,
        autoDownloadNew = autoDownload,
    )

    companion object {
        fun fromAndroid(ch: SubscribedChannel) = PortableSubscribedChannel(
            channelId = ch.channelId,
            title = ch.title,
            handle = ch.handle,
            subscriberCountText = ch.subscriberCountText,
            avatarUrl = ch.avatarUrl,
            bannerUrl = ch.bannerUrl,
            isVerified = ch.isVerified,
            lastSeenVideoId = ch.lastSeenVideoId,
            autoDownload = ch.autoDownloadNew,
        )
    }
}

@Serializable
data class PortablePlaylistBackup(
    val id: String = "",
    val name: String,
    @SerialName("track_filenames")
    val trackFilenames: List<String> = emptyList(),
    @SerialName("track_paths")
    val trackPaths: List<String> = emptyList(),
    @SerialName("online_tracks")
    val onlineTracks: List<OnlineTrackBookmark> = emptyList(),
)

@Serializable
data class PortableProfileBackup(
    @SerialName("schema_version")
    val schemaVersion: Int = 1,
    @SerialName("exported_at")
    val exportedAt: String = "",
    @SerialName("source_platform")
    val sourcePlatform: String = "android",
    val theme: String = "nothing-os",
    @SerialName("video_formats")
    val videoFormats: List<String> = listOf("max"),
    @SerialName("video_audio")
    val videoAudio: String = AudioLanguages.ORIGINAL,
    @SerialName("default_music_format")
    val defaultMusicFormat: String = "audio_mp3",
    @SerialName("max_concurrent")
    val maxConcurrent: Int = 1,
    @SerialName("download_subtitles")
    val downloadSubtitles: Boolean = false,
    @SerialName("sponsorblock_enabled")
    val sponsorBlockEnabled: Boolean = true,
    @SerialName("skip_duplicates")
    val skipDuplicates: Boolean = true,
    @SerialName("auto_fetch_lyrics")
    val autoFetchLyrics: Boolean = true,
    @SerialName("crossfade_seconds")
    val crossfadeSeconds: Int = 0,
    @SerialName("auto_mix_wave")
    val autoMixWave: Boolean = true,
    @SerialName("smart_folders")
    val smartFolders: Boolean = false,
    @SerialName("clipboard_watch")
    val clipboardWatch: Boolean = true,
    @SerialName("auto_check_subscriptions")
    val autoCheckSubscriptions: Boolean = false,
    @SerialName("auto_check_interval_hours")
    val autoCheckIntervalHours: Int = 24,
    @SerialName("auto_download_subscriptions")
    val autoDownloadSubscriptions: Boolean = false,
    @SerialName("custom_search_presets")
    val customSearchPresets: List<String> = DEFAULT_CUSTOM_SEARCH_PRESETS,
    @SerialName("recent_searches")
    val recentSearches: List<String> = emptyList(),
    @SerialName("subscribed_channels")
    val subscribedChannels: List<PortableSubscribedChannel> = emptyList(),
    val playlists: List<PortablePlaylistBackup> = emptyList(),
    @SerialName("favorite_filenames")
    val favoriteFilenames: List<String> = emptyList(),
    @SerialName("favorite_paths")
    val favoritePaths: List<String> = emptyList(),
    @SerialName("download_history")
    val downloadHistory: List<DownloadHistoryEntry> = emptyList(),
    @SerialName("normalize_volume")
    val normalizeVolume: Boolean = false,
    @Serializable(with = FlexibleStringListSerializer::class)
    @SerialName("sponsorblock_categories")
    val sponsorBlockCategories: List<String> = DEFAULT_SPONSORBLOCK_CATEGORIES,
    @SerialName("embed_chapters")
    val embedChapters: Boolean = true,
    @SerialName("split_chapters")
    val splitChapters: Boolean = false,
    @SerialName("po_token")
    val poToken: String = "",
    @SerialName("custom_eq_presets")
    val customEqPresets: List<CustomEqPreset> = emptyList(),
    @SerialName("online_favorites")
    val onlineFavorites: List<OnlineTrackBookmark> = emptyList(),
    @SerialName("play_stats")
    val playStats: List<PlayStatEntry> = emptyList(),
    @SerialName("saved_lan_peers")
    val savedLanPeers: List<SavedLanPeer> = emptyList(),
)

data class ProfileImportResult(
    val subscriptionsAdded: Int,
    val playlistsAdded: Int,
    val historyAdded: Int,
    val favoritesUpdated: Int,
)

object ProfileBackupManager {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun buildBackup(
        settings: AppSettings,
        entries: List<MediaEntry>,
        playlists: List<UserPlaylist>,
        history: List<DownloadHistoryEntry>,
    ): PortableProfileBackup {
        val byId = entries.associateBy { it.id }
        val portablePlaylists = playlists.map { pl ->
            val resolved = pl.entryIds.mapNotNull { byId[it] }
            PortablePlaylistBackup(
                id = pl.id,
                name = pl.name,
                trackFilenames = resolved.map { it.fileName },
                trackPaths = resolved.map { it.filePath },
                onlineTracks = settings.onlineBookmarks.filter { pl.id in it.playlistIds },
            )
        }
        val favEntries = entries.filter { it.isFavorite }
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        return PortableProfileBackup(
            schemaVersion = 1,
            exportedAt = isoFmt.format(Date()),
            sourcePlatform = "android",
            theme = mapAndroidThemeToDesktop(settings.themeMode),
            videoFormats = listOf(mapAndroidPresetToDesktop(settings.defaultVideoPreset)),
            videoAudio = settings.videoAudioCode,
            defaultMusicFormat = mapAndroidPresetToDesktop(settings.defaultMusicPreset),
            maxConcurrent = settings.maxConcurrentDownloads,
            downloadSubtitles = settings.downloadSubtitles,
            sponsorBlockEnabled = settings.sponsorBlockEnabled,
            skipDuplicates = settings.skipDuplicates,
            autoFetchLyrics = settings.autoFetchLyrics,
            crossfadeSeconds = settings.crossfadeSeconds,
            autoMixWave = settings.autoMixWave,
            smartFolders = settings.smartMusicFolders,
            clipboardWatch = settings.clipboardQuickPrompt,
            autoCheckSubscriptions = settings.autoCheckSubscriptions,
            autoCheckIntervalHours = settings.autoCheckIntervalHours,
            autoDownloadSubscriptions = settings.autoDownloadSubscriptions,
            customSearchPresets = settings.customSearchPresets,
            recentSearches = settings.recentSearchQueries,
            subscribedChannels = settings.subscribedChannels.map { PortableSubscribedChannel.fromAndroid(it) },
            playlists = portablePlaylists,
            favoriteFilenames = favEntries.map { it.fileName },
            favoritePaths = favEntries.map { it.filePath },
            downloadHistory = history,
            normalizeVolume = settings.normalizeVolume,
            sponsorBlockCategories = settings.sponsorBlockCategories,
            embedChapters = settings.embedChapters,
            splitChapters = settings.splitChapters,
            poToken = settings.poToken,
            customEqPresets = settings.customEqPresets,
            onlineFavorites = settings.onlineBookmarks.filter { it.isFavorite },
            playStats = settings.playStats,
            savedLanPeers = settings.savedLanPeers,
        )
    }

    fun encodeBackup(backup: PortableProfileBackup): String = json.encodeToString(backup)

    fun decodeBackup(rawJson: String): PortableProfileBackup = json.decodeFromString(rawJson)

    suspend fun applyBackup(
        backup: PortableProfileBackup,
        settingsRepository: AppSettingsRepository,
        libraryRepository: MediaLibraryRepository,
        historyRepository: DownloadHistoryRepository,
    ): ProfileImportResult {
        val currentSettings = settingsRepository.settingsFlow.first()

        val mappedVideoPreset = backup.videoFormats.firstOrNull()?.let { mapDesktopPresetToAndroid(it) }
            ?.takeIf { !it.isAudioOnly } ?: currentSettings.defaultVideoPreset
        val mappedMusicPreset = mapDesktopPresetToAndroid(backup.defaultMusicFormat)
            ?.takeIf { it.isAudioOnly } ?: currentSettings.defaultMusicPreset

        val mergedSubs = currentSettings.subscribedChannels.toMutableList()
        var subsAdded = 0
        for (sub in backup.subscribedChannels) {
            if (mergedSubs.none { it.channelId == sub.channelId }) {
                mergedSubs.add(sub.toAndroidChannel())
                subsAdded++
            }
        }
        val mergedTags = (currentSettings.customSearchPresets + backup.customSearchPresets).distinct()
        val mergedRecent = (currentSettings.recentSearchQueries + backup.recentSearches).distinct().take(12)

        settingsRepository.applyPortableProfile(
            themeMode = mapDesktopThemeToAndroid(backup.theme),
            defaultVideoPreset = mappedVideoPreset,
            defaultMusicPreset = mappedMusicPreset,
            videoAudioCode = backup.videoAudio,
            maxConcurrent = backup.maxConcurrent,
            downloadSubtitles = backup.downloadSubtitles,
            sponsorBlockEnabled = backup.sponsorBlockEnabled,
            skipDuplicates = backup.skipDuplicates,
            autoFetchLyrics = backup.autoFetchLyrics,
            crossfadeSeconds = backup.crossfadeSeconds,
            autoMixWave = backup.autoMixWave,
            smartMusicFolders = backup.smartFolders,
            clipboardQuickPrompt = backup.clipboardWatch,
            autoCheckSubscriptions = backup.autoCheckSubscriptions,
            autoCheckIntervalHours = backup.autoCheckIntervalHours,
            autoDownloadSubscriptions = backup.autoDownloadSubscriptions,
            customSearchPresets = mergedTags,
            recentSearchQueries = mergedRecent,
            subscribedChannels = mergedSubs,
            normalizeVolume = backup.normalizeVolume,
            sponsorBlockCategories = backup.sponsorBlockCategories,
            embedChapters = backup.embedChapters,
            splitChapters = backup.splitChapters,
            poToken = backup.poToken,
            customEqPresets = backup.customEqPresets,
        )
        val entries = libraryRepository.entries.value
        var favUpdated = 0
        for (favId in collectFavoriteIdsToEnable(entries, backup.favoriteFilenames)) {
            libraryRepository.toggleFavorite(favId)
            favUpdated++
        }

        val entryLookup = MediaEntryLookup.from(entries)
        var playlistsAdded = 0
        val existingPls = libraryRepository.playlists.value.toMutableList()
        val oldToNewPlaylistId = HashMap<String, String>()
        val remappedOnlineToMerge = mutableListOf<OnlineTrackBookmark>()
        for (pl in backup.playlists) {
            val plName = pl.name.trim()
            if (plName.isEmpty()) continue
            val matchedIds = pl.trackFilenames.mapNotNull { fname ->
                entryLookup.findByFilename(fname)?.id
            }.distinct()
            val safePlOnline = pl.onlineTracks.filter { isAllowedOnlineBookmarkUrl(it.url) }
            var targetPl = existingPls.firstOrNull { it.name.equals(plName, ignoreCase = true) }
            if (targetPl == null && (matchedIds.isNotEmpty() || safePlOnline.isNotEmpty())) {
                targetPl = libraryRepository.createPlaylist(plName)
                if (targetPl != null) {
                    existingPls.add(targetPl)
                    playlistsAdded++
                }
            }
            if (targetPl != null) {
                if (pl.id.isNotBlank()) {
                    oldToNewPlaylistId[pl.id] = targetPl.id
                }
                for (eid in matchedIds) {
                    libraryRepository.addEntryToPlaylist(targetPl.id, eid)
                }
                for (bm in safePlOnline) {
                    val trimmedUrl = bm.url.trim()
                    remappedOnlineToMerge.add(
                        bm.copy(
                            id = bm.id.ifBlank { "bm_${trimmedUrl.hashCode().toUInt()}" },
                            url = trimmedUrl,
                            playlistIds = listOf(targetPl.id),
                        ),
                    )
                }
            }
        }

        val safeOnlineFavs = backup.onlineFavorites
            .filter { isAllowedOnlineBookmarkUrl(it.url) }
            .map {
                val trimmedUrl = it.url.trim()
                it.copy(
                    id = it.id.ifBlank { "bm_${trimmedUrl.hashCode().toUInt()}" },
                    url = trimmedUrl,
                    playlistIds = it.playlistIds.mapNotNull { oldId -> oldToNewPlaylistId[oldId] }.distinct(),
                    isFavorite = true,
                )
            }
        val allOnlineToMerge = safeOnlineFavs + remappedOnlineToMerge
        if (allOnlineToMerge.isNotEmpty()) {
            settingsRepository.mergeOnlineBookmarks(allOnlineToMerge)
        }
        backup.savedLanPeers
            .filter { it.ip.isNotBlank() && it.port in 1..65535 }
            .forEach { peer ->
                settingsRepository.upsertSavedLanPeer(peer.ip, peer.port, peer.name)
            }
        if (backup.playStats.isNotEmpty()) {
            settingsRepository.mergePlayStats(backup.playStats)
        }

        val histAdded = historyRepository.mergeEntries(backup.downloadHistory)
        return ProfileImportResult(
            subscriptionsAdded = subsAdded,
            playlistsAdded = playlistsAdded,
            historyAdded = histAdded,
            favoritesUpdated = favUpdated,
        )
    }

    internal fun isAllowedOnlineBookmarkUrl(raw: String): Boolean {
        val u = raw.trim()
        return u.startsWith("http://", ignoreCase = true) ||
            u.startsWith("https://", ignoreCase = true) ||
            u.startsWith("spotify-match://", ignoreCase = true)
    }

    private class MediaEntryLookup(
        private val byFileName: Map<String, MediaEntry>,
        private val byStem: Map<String, MediaEntry>,
        private val byTitle: Map<String, MediaEntry>,
    ) {
        fun findByFilename(fname: String): MediaEntry? {
            val stem = File(fname).nameWithoutExtension.lowercase(Locale.ROOT)
            return byFileName[fname.lowercase(Locale.ROOT)] ?: byStem[stem] ?: byTitle[stem]
        }

        companion object {
            fun from(entries: List<MediaEntry>): MediaEntryLookup = MediaEntryLookup(
                byFileName = entries.associateBy { it.fileName.lowercase(Locale.ROOT) },
                byStem = entries.associateBy { File(it.fileName).nameWithoutExtension.lowercase(Locale.ROOT) },
                byTitle = entries.associateBy { it.title.lowercase(Locale.ROOT) },
            )
        }
    }

    internal fun collectFavoriteIdsToEnable(
        entries: List<MediaEntry>,
        favoriteFilenames: List<String>,
    ): List<String> {
        val lookup = MediaEntryLookup.from(entries)
        val seenIds = HashSet<String>()
        val result = mutableListOf<String>()
        for (fname in favoriteFilenames) {
            val match = lookup.findByFilename(fname)
            if (match != null && !match.isFavorite && seenIds.add(match.id)) {
                result += match.id
            }
        }
        return result
    }

    private fun mapAndroidThemeToDesktop(theme: AppThemeMode): String = when (theme) {
        AppThemeMode.NOTHING_OS -> "nothing-os"
        AppThemeMode.TOKYO_NIGHT -> "tokyo-night"
        AppThemeMode.CRIMSON_BLACK -> "crimson-black"
        AppThemeMode.MATERIAL_3_DARK -> "material-3"
        AppThemeMode.MATERIAL_3_DYNAMIC -> "material-3"
        AppThemeMode.MATERIAL_3_LIGHT -> "material-3-light"
        AppThemeMode.MATRIX -> "matrix-cyber"
    }

    private fun mapDesktopThemeToAndroid(id: String): AppThemeMode? = when (id) {
        "nothing-os" -> AppThemeMode.NOTHING_OS
        "tokyo-night" -> AppThemeMode.TOKYO_NIGHT
        "crimson-black" -> AppThemeMode.CRIMSON_BLACK
        "material-3" -> AppThemeMode.MATERIAL_3_DARK
        "material-3-light" -> AppThemeMode.MATERIAL_3_LIGHT
        "matrix-cyber" -> AppThemeMode.MATRIX
        else -> null
    }

    private fun mapAndroidPresetToDesktop(p: QualityPreset): String = p.id

    private fun mapDesktopPresetToAndroid(id: String): QualityPreset? =
        if (id == "640x480") QualityPreset.VIDEO_720P else QualityPreset.fromIdOrNull(id)
}
