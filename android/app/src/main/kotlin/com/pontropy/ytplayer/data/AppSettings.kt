package com.pontropy.ytplayer.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class SubscribedChannel(
    val channelId: String,
    val title: String,
    val handle: String = "",
    val subscriberCountText: String = "",
    val avatarUrl: String? = null,
    val bannerUrl: String? = null,
    val isVerified: Boolean = false,
    val lastSeenVideoId: String? = null,
    val autoDownloadNew: Boolean = false,
) {
    fun toSearchEntry(): ChannelSearchEntry = ChannelSearchEntry(
        channelId = channelId,
        title = title,
        handle = handle,
        subscriberCountText = subscriberCountText,
        avatarUrl = avatarUrl,
        bannerUrl = bannerUrl,
        isVerified = isVerified,
    )
}

val DEFAULT_CUSTOM_SEARCH_PRESETS: List<String> = listOf(
    "Музыка",
    "Подкасты",
    "Lo-Fi",
    "Игры",
    "Новинки",
)

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "yt_player_settings"
)

data class AppSettings(
    val activeSection: AppSection = AppSection.VIDEO,
    val defaultVideoPresetId: String = QualityPreset.VIDEO_MAX.id,
    val defaultMusicPresetId: String = QualityPreset.AUDIO_MP3.id,
    val videoAudioCode: String = AudioLanguages.ORIGINAL,
    val musicAudioCode: String = AudioLanguages.ORIGINAL,
    val maxConcurrentDownloads: Int = 1,
    val downloadSubtitles: Boolean = false,
    val sponsorBlockEnabled: Boolean = true,
    val videoTreeUri: String? = null,
    val musicTreeUri: String? = null,
    val themeMode: AppThemeMode = AppThemeMode.NOTHING_OS,
    val exportToPublicDownloads: Boolean = true,
    val hasCookiesFile: Boolean = false,
    val recentSearchQueries: List<String> = emptyList(),
    val customSearchPresets: List<String> = DEFAULT_CUSTOM_SEARCH_PRESETS,
    val subscribedChannels: List<SubscribedChannel> = emptyList(),
    val autoCheckSubscriptions: Boolean = false,
    val autoCheckIntervalHours: Int = 24,
    val autoCheckWifiOnly: Boolean = true,
    val autoDownloadSubscriptions: Boolean = false,
    val skipDuplicates: Boolean = true,
    val autoFetchLyrics: Boolean = true,
    val crossfadeSeconds: Int = 0,
    val autoMixWave: Boolean = true,
    val smartMusicFolders: Boolean = false,
    val clipboardQuickPrompt: Boolean = true,
    val autoCheckAppUpdates: Boolean = true,
    val dismissedUpdateTag: String? = null,
) {
    val defaultVideoPreset: QualityPreset
        get() = QualityPreset.fromIdOrNull(defaultVideoPresetId)?.takeIf { !it.isAudioOnly } ?: QualityPreset.VIDEO_MAX

    val defaultMusicPreset: QualityPreset
        get() = QualityPreset.fromIdOrNull(defaultMusicPresetId)?.takeIf { it.isAudioOnly } ?: QualityPreset.AUDIO_MP3

    fun audioCodeFor(preset: QualityPreset): String =
        if (preset.isAudioOnly) AudioLanguages.ORIGINAL else videoAudioCode
}

class AppSettingsRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private object Keys {
        val ACTIVE_SECTION = stringPreferencesKey("active_section")
        val DEFAULT_VIDEO_PRESET = stringPreferencesKey("default_video_preset")
        val DEFAULT_MUSIC_PRESET = stringPreferencesKey("default_music_preset")
        val LEGACY_AUDIO = stringPreferencesKey("audio_track")
        val VIDEO_AUDIO = stringPreferencesKey("video_audio_code")
        val MUSIC_AUDIO = stringPreferencesKey("music_audio_code")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent_downloads")
        val DOWNLOAD_SUBS = booleanPreferencesKey("download_subtitles")
        val SPONSOR_BLOCK = booleanPreferencesKey("sponsor_block_enabled")
        val VIDEO_TREE_URI = stringPreferencesKey("video_tree_uri")
        val MUSIC_TREE_URI = stringPreferencesKey("music_tree_uri")
        val THEME = stringPreferencesKey("theme_mode")
        val EXPORT_PUBLIC = booleanPreferencesKey("export_to_public_downloads")
        val HAS_COOKIES_FILE = booleanPreferencesKey("has_cookies_file")
        val RECENT_SEARCHES = stringPreferencesKey("recent_search_queries")
        val CUSTOM_SEARCH_PRESETS = stringPreferencesKey("custom_search_presets")
        val SUBSCRIBED_CHANNELS = stringPreferencesKey("subscribed_channels")
        val AUTO_CHECK_SUBS = booleanPreferencesKey("auto_check_subscriptions")
        val AUTO_CHECK_INTERVAL_HOURS = intPreferencesKey("auto_check_interval_hours")
        val AUTO_CHECK_WIFI_ONLY = booleanPreferencesKey("auto_check_wifi_only")
        val AUTO_DOWNLOAD_SUBS = booleanPreferencesKey("auto_download_subscriptions")
        val SKIP_DUPLICATES = booleanPreferencesKey("skip_duplicates")
        val AUTO_FETCH_LYRICS = booleanPreferencesKey("auto_fetch_lyrics")
        val CROSSFADE_SECONDS = intPreferencesKey("crossfade_seconds")
        val AUTO_MIX_WAVE = booleanPreferencesKey("auto_mix_wave")
        val SMART_MUSIC_FOLDERS = booleanPreferencesKey("smart_music_folders")
        val CLIPBOARD_QUICK_PROMPT = booleanPreferencesKey("clipboard_quick_prompt")
        val AUTO_CHECK_APP_UPDATES = booleanPreferencesKey("auto_check_app_updates")
        val DISMISSED_UPDATE_TAG = stringPreferencesKey("dismissed_update_tag")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val legacyAudio = AudioLanguages.normalizeCode(prefs[Keys.LEGACY_AUDIO])
        val videoAudio = AudioLanguages.normalizeCode(prefs[Keys.VIDEO_AUDIO] ?: legacyAudio)
        val musicAudio = AudioLanguages.normalizeCode(prefs[Keys.MUSIC_AUDIO] ?: legacyAudio)
        val conc = (prefs[Keys.MAX_CONCURRENT] ?: 1).coerceIn(1, 3)

        val recentList = prefs[Keys.RECENT_SEARCHES]?.let { raw ->
            runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
        } ?: emptyList()

        val customList = if (prefs.contains(Keys.CUSTOM_SEARCH_PRESETS)) {
            prefs[Keys.CUSTOM_SEARCH_PRESETS]?.let { raw ->
                runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
            } ?: emptyList()
        } else {
            DEFAULT_CUSTOM_SEARCH_PRESETS
        }

        val subsList = prefs[Keys.SUBSCRIBED_CHANNELS]?.let { raw ->
            runCatching { json.decodeFromString<List<SubscribedChannel>>(raw) }.getOrNull()
        } ?: emptyList()

        val intervalHours = (prefs[Keys.AUTO_CHECK_INTERVAL_HOURS] ?: 24).let {
            if (it == 12) 12 else 24
        }
        val section = AppSection.fromId(prefs[Keys.ACTIVE_SECTION])
        val videoPreset = QualityPreset.fromIdOrNull(prefs[Keys.DEFAULT_VIDEO_PRESET])
            ?.takeIf { !it.isAudioOnly }
            ?: QualityPreset.VIDEO_MAX
        val musicPreset = QualityPreset.fromIdOrNull(prefs[Keys.DEFAULT_MUSIC_PRESET])
            ?.takeIf { it.isAudioOnly }
            ?: QualityPreset.AUDIO_MP3

        AppSettings(
            activeSection = section,
            defaultVideoPresetId = videoPreset.id,
            defaultMusicPresetId = musicPreset.id,
            videoAudioCode = videoAudio,
            musicAudioCode = musicAudio,
            maxConcurrentDownloads = conc,
            downloadSubtitles = prefs[Keys.DOWNLOAD_SUBS] ?: false,
            sponsorBlockEnabled = prefs[Keys.SPONSOR_BLOCK] ?: true,
            videoTreeUri = prefs[Keys.VIDEO_TREE_URI]?.takeIf { it.isNotBlank() },
            musicTreeUri = prefs[Keys.MUSIC_TREE_URI]?.takeIf { it.isNotBlank() },
            themeMode = AppThemeMode.fromId(prefs[Keys.THEME]),
            exportToPublicDownloads = prefs[Keys.EXPORT_PUBLIC] ?: true,
            hasCookiesFile = prefs[Keys.HAS_COOKIES_FILE] ?: false,
            recentSearchQueries = recentList,
            customSearchPresets = customList,
            subscribedChannels = subsList,
            autoCheckSubscriptions = prefs[Keys.AUTO_CHECK_SUBS] ?: false,
            autoCheckIntervalHours = intervalHours,
            autoCheckWifiOnly = prefs[Keys.AUTO_CHECK_WIFI_ONLY] ?: true,
            autoDownloadSubscriptions = prefs[Keys.AUTO_DOWNLOAD_SUBS] ?: false,
            skipDuplicates = prefs[Keys.SKIP_DUPLICATES] ?: true,
            autoFetchLyrics = prefs[Keys.AUTO_FETCH_LYRICS] ?: true,
            crossfadeSeconds = (prefs[Keys.CROSSFADE_SECONDS] ?: 0).coerceIn(0, 8),
            autoMixWave = prefs[Keys.AUTO_MIX_WAVE] ?: true,
            smartMusicFolders = prefs[Keys.SMART_MUSIC_FOLDERS] ?: false,
            clipboardQuickPrompt = prefs[Keys.CLIPBOARD_QUICK_PROMPT] ?: true,
            autoCheckAppUpdates = prefs[Keys.AUTO_CHECK_APP_UPDATES] ?: true,
            dismissedUpdateTag = prefs[Keys.DISMISSED_UPDATE_TAG]?.takeIf { it.isNotBlank() },
        )
    }

    suspend fun setActiveSection(section: AppSection) {
        context.settingsDataStore.edit { it[Keys.ACTIVE_SECTION] = section.id }
    }

    suspend fun setDefaultVideoPreset(preset: QualityPreset) {
        if (preset.isAudioOnly) return
        context.settingsDataStore.edit { it[Keys.DEFAULT_VIDEO_PRESET] = preset.id }
    }

    suspend fun setDefaultMusicPreset(preset: QualityPreset) {
        if (!preset.isAudioOnly) return
        context.settingsDataStore.edit { it[Keys.DEFAULT_MUSIC_PRESET] = preset.id }
    }

    suspend fun setVideoAudioCode(code: String) {
        context.settingsDataStore.edit { it[Keys.VIDEO_AUDIO] = AudioLanguages.normalizeCode(code) }
    }

    suspend fun setMusicAudioCode(code: String) {
        context.settingsDataStore.edit { it[Keys.MUSIC_AUDIO] = AudioLanguages.normalizeCode(code) }
    }

    suspend fun setMaxConcurrentDownloads(limit: Int) {
        context.settingsDataStore.edit { it[Keys.MAX_CONCURRENT] = limit.coerceIn(1, 3) }
    }

    suspend fun setDownloadSubtitles(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.DOWNLOAD_SUBS] = enabled }
    }

    suspend fun setVideoTreeUri(uri: String?) {
        context.settingsDataStore.edit {
            if (uri.isNullOrBlank()) it.remove(Keys.VIDEO_TREE_URI) else it[Keys.VIDEO_TREE_URI] = uri
        }
    }

    suspend fun setMusicTreeUri(uri: String?) {
        context.settingsDataStore.edit {
            if (uri.isNullOrBlank()) it.remove(Keys.MUSIC_TREE_URI) else it[Keys.MUSIC_TREE_URI] = uri
        }
    }

    suspend fun setThemeMode(theme: AppThemeMode) {
        context.settingsDataStore.edit { it[Keys.THEME] = theme.id }
    }

    suspend fun setExportToPublicDownloads(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.EXPORT_PUBLIC] = enabled }
    }

    suspend fun setHasCookiesFile(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.HAS_COOKIES_FILE] = enabled }
    }

    suspend fun addRecentSearch(query: String) {
        val cleaned = query.trim()
        if (cleaned.isBlank()) return
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_SEARCHES]?.let { raw ->
                runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
            } ?: emptyList()
            val updated = (listOf(cleaned) + current.filterNot {
                it.equals(cleaned, ignoreCase = true)
            }).take(10)
            prefs[Keys.RECENT_SEARCHES] = json.encodeToString(updated)
        }
    }

    suspend fun removeRecentSearch(query: String) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_SEARCHES]?.let { raw ->
                runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
            } ?: emptyList()
            val updated = current.filterNot { it == query }
            prefs[Keys.RECENT_SEARCHES] = json.encodeToString(updated)
        }
    }

    suspend fun clearRecentSearches() {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.RECENT_SEARCHES] = json.encodeToString(emptyList<String>())
        }
    }

    suspend fun setCustomSearchPresets(presets: List<String>) {
        val cleaned = presets.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.CUSTOM_SEARCH_PRESETS] = json.encodeToString(cleaned)
        }
    }

    suspend fun resetCustomSearchPresets() {
        context.settingsDataStore.edit { prefs ->
            prefs.remove(Keys.CUSTOM_SEARCH_PRESETS)
        }
    }

    suspend fun setSponsorBlockEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SPONSOR_BLOCK] = enabled }
    }

    suspend fun toggleChannelSubscription(channel: SubscribedChannel): Boolean {
        var added = false
        context.settingsDataStore.edit { prefs ->
            val current = decodeSubs(prefs[Keys.SUBSCRIBED_CHANNELS])
            val exists = current.any { it.channelId == channel.channelId }
            added = !exists
            val updated = if (exists) {
                current.filterNot { it.channelId == channel.channelId }
            } else {
                listOf(channel) + current
            }
            prefs[Keys.SUBSCRIBED_CHANNELS] = json.encodeToString(updated)
        }
        return added
    }

    suspend fun setChannelAutoDownload(channelId: String, enabled: Boolean) {
        context.settingsDataStore.edit { prefs ->
            val current = decodeSubs(prefs[Keys.SUBSCRIBED_CHANNELS])
            val updated = current.map {
                if (it.channelId == channelId) it.copy(autoDownloadNew = enabled) else it
            }
            prefs[Keys.SUBSCRIBED_CHANNELS] = json.encodeToString(updated)
        }
    }

    suspend fun updateChannelSnapshot(
        channelId: String,
        lastSeenVideoId: String?,
        bannerUrl: String? = null,
        avatarUrl: String? = null,
        subscriberCountText: String? = null,
    ) {
        context.settingsDataStore.edit { prefs ->
            val current = decodeSubs(prefs[Keys.SUBSCRIBED_CHANNELS])
            var changed = false
            val updated = current.map { ch ->
                if (ch.channelId == channelId) {
                    val next = ch.copy(
                        lastSeenVideoId = lastSeenVideoId ?: ch.lastSeenVideoId,
                        bannerUrl = bannerUrl ?: ch.bannerUrl,
                        avatarUrl = avatarUrl ?: ch.avatarUrl,
                        subscriberCountText = subscriberCountText?.takeIf { it.isNotBlank() }
                            ?: ch.subscriberCountText,
                    )
                    if (next != ch) changed = true
                    next
                } else {
                    ch
                }
            }
            if (changed) {
                prefs[Keys.SUBSCRIBED_CHANNELS] = json.encodeToString(updated)
            }
        }
    }

    suspend fun setAutoCheckSubscriptions(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_CHECK_SUBS] = enabled }
    }

    suspend fun setAutoCheckIntervalHours(hours: Int) {
        val safeHours = if (hours == 12) 12 else 24
        context.settingsDataStore.edit { it[Keys.AUTO_CHECK_INTERVAL_HOURS] = safeHours }
    }

    suspend fun setAutoCheckWifiOnly(wifiOnly: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_CHECK_WIFI_ONLY] = wifiOnly }
    }

    suspend fun setAutoDownloadSubscriptions(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_DOWNLOAD_SUBS] = enabled }
    }

    suspend fun setSkipDuplicates(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SKIP_DUPLICATES] = enabled }
    }

    suspend fun setAutoFetchLyrics(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_FETCH_LYRICS] = enabled }
    }

    suspend fun setCrossfadeSeconds(seconds: Int) {
        context.settingsDataStore.edit { it[Keys.CROSSFADE_SECONDS] = seconds.coerceIn(0, 8) }
    }

    suspend fun setAutoMixWave(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_MIX_WAVE] = enabled }
    }

    suspend fun setSmartMusicFolders(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SMART_MUSIC_FOLDERS] = enabled }
    }

    suspend fun setClipboardQuickPrompt(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.CLIPBOARD_QUICK_PROMPT] = enabled }
    }

    suspend fun setAutoCheckAppUpdates(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_CHECK_APP_UPDATES] = enabled }
    }

    suspend fun setDismissedUpdateTag(tag: String?) {
        context.settingsDataStore.edit {
            if (tag.isNullOrBlank()) it.remove(Keys.DISMISSED_UPDATE_TAG)
            else it[Keys.DISMISSED_UPDATE_TAG] = tag
        }
    }

    suspend fun applyPortableProfile(
        themeMode: AppThemeMode?,
        defaultVideoPreset: QualityPreset,
        defaultMusicPreset: QualityPreset,
        videoAudioCode: String,
        maxConcurrent: Int,
        downloadSubtitles: Boolean,
        sponsorBlockEnabled: Boolean,
        skipDuplicates: Boolean,
        autoFetchLyrics: Boolean,
        crossfadeSeconds: Int = 0,
        autoMixWave: Boolean = true,
        smartMusicFolders: Boolean = false,
        clipboardQuickPrompt: Boolean = true,
        autoCheckSubscriptions: Boolean,
        autoCheckIntervalHours: Int,
        autoDownloadSubscriptions: Boolean,
        customSearchPresets: List<String>,
        recentSearchQueries: List<String>,
        subscribedChannels: List<SubscribedChannel>,
    ) {
        context.settingsDataStore.edit { prefs ->
            themeMode?.let { prefs[Keys.THEME] = it.id }
            if (!defaultVideoPreset.isAudioOnly) prefs[Keys.DEFAULT_VIDEO_PRESET] = defaultVideoPreset.id
            if (defaultMusicPreset.isAudioOnly) prefs[Keys.DEFAULT_MUSIC_PRESET] = defaultMusicPreset.id
            prefs[Keys.VIDEO_AUDIO] = AudioLanguages.normalizeCode(videoAudioCode)
            prefs[Keys.MAX_CONCURRENT] = maxConcurrent.coerceIn(1, 3)
            prefs[Keys.DOWNLOAD_SUBS] = downloadSubtitles
            prefs[Keys.SPONSOR_BLOCK] = sponsorBlockEnabled
            prefs[Keys.SKIP_DUPLICATES] = skipDuplicates
            prefs[Keys.AUTO_FETCH_LYRICS] = autoFetchLyrics
            prefs[Keys.CROSSFADE_SECONDS] = crossfadeSeconds.coerceIn(0, 8)
            prefs[Keys.AUTO_MIX_WAVE] = autoMixWave
            prefs[Keys.SMART_MUSIC_FOLDERS] = smartMusicFolders
            prefs[Keys.CLIPBOARD_QUICK_PROMPT] = clipboardQuickPrompt
            prefs[Keys.AUTO_CHECK_SUBS] = autoCheckSubscriptions
            prefs[Keys.AUTO_CHECK_INTERVAL_HOURS] = if (autoCheckIntervalHours == 12) 12 else 24
            prefs[Keys.AUTO_DOWNLOAD_SUBS] = autoDownloadSubscriptions
            prefs[Keys.CUSTOM_SEARCH_PRESETS] = json.encodeToString(customSearchPresets)
            prefs[Keys.RECENT_SEARCHES] = json.encodeToString(recentSearchQueries)
            prefs[Keys.SUBSCRIBED_CHANNELS] = json.encodeToString(subscribedChannels)
        }
    }

    private fun decodeSubs(raw: String?): List<SubscribedChannel> =
        raw?.let { runCatching { json.decodeFromString<List<SubscribedChannel>>(it) }.getOrNull() }
            ?: emptyList()
}
