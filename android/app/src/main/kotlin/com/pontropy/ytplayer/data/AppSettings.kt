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
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encodeToString
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URI
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private fun JsonObject.str(vararg keys: String): String? =
    keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.contentOrNull }

private fun JsonObject.intVal(vararg keys: String): Int? =
    keys.firstNotNullOfOrNull { k ->
        val p = this[k] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
        p.intOrNull ?: p.doubleOrNull?.roundToInt()
    }

private fun JsonObject.longVal(vararg keys: String): Long? =
    keys.firstNotNullOfOrNull { k ->
        val p = this[k] as? JsonPrimitive ?: return@firstNotNullOfOrNull null
        p.longOrNull ?: p.doubleOrNull?.toLong()
    }

private fun JsonObject.boolVal(vararg keys: String): Boolean? =
    keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.booleanOrNull }

private fun JsonObject.strList(key: String): List<String> =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

private fun normalizeEpochMillis(raw: Long?): Long {
    val v = raw ?: return System.currentTimeMillis()
    if (v <= 0L) return System.currentTimeMillis()
    return if (v < 10_000_000_000L) v * 1000L else v
}

object FlexibleStringListSerializer : KSerializer<List<String>> {
    private val delegate = ListSerializer(String.serializer())
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): List<String> {
        val jsonDecoder = decoder as? JsonDecoder ?: return delegate.deserialize(decoder)
        return when (val el = jsonDecoder.decodeJsonElement()) {
            is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            is JsonPrimitive -> {
                val raw = el.contentOrNull.orEmpty()
                raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            }
            else -> emptyList()
        }
    }

    override fun serialize(encoder: Encoder, value: List<String>) {
        delegate.serialize(encoder, value)
    }
}

object CustomEqPresetSerializer : KSerializer<CustomEqPreset> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("CustomEqPreset")

    override fun deserialize(decoder: Decoder): CustomEqPreset {
        val jsonDecoder = decoder as? JsonDecoder ?: error("JSON decoder required for CustomEqPreset")
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject ?: return CustomEqPreset(name = "")
        val name = obj.str("name").orEmpty().trim()
        val id = obj.str("id").orEmpty().trim().ifBlank {
            if (name.isNotEmpty()) "eq_${name.lowercase(Locale.ROOT).hashCode().toUInt()}" else "eq_custom"
        }
        val isDesktopBands = obj["bands_db"] == null && obj["bands"] != null
        val rawBands = (obj["bands_db"] as? JsonArray) ?: (obj["bands"] as? JsonArray)
        val rawBandsMb = rawBands?.mapNotNull { el ->
            val p = el as? JsonPrimitive ?: return@mapNotNull null
            val d = p.doubleOrNull ?: return@mapNotNull null
            if (!d.isFinite()) return@mapNotNull 0
            val mb = if (isDesktopBands && abs(d) <= 24.0) (d * 100.0).roundToInt() else d.roundToInt()
            mb.coerceIn(-1500, 1500)
        } ?: emptyList()
        val bandsMb = if (rawBandsMb.size == 10) {
            List(5) { i ->
                ((rawBandsMb[i * 2] + rawBandsMb[i * 2 + 1]) / 2.0)
                    .roundToInt()
                    .coerceIn(-1500, 1500)
            }
        } else {
            rawBandsMb
        }
        val loudness = obj.intVal("loudness_gain_mb") ?: 0
        return CustomEqPreset(id = id, name = name, bandsDb = bandsMb, loudnessGainMb = loudness)
    }

    override fun serialize(encoder: Encoder, value: CustomEqPreset) {
        val jsonEncoder = encoder as? JsonEncoder ?: error("JSON encoder required for CustomEqPreset")
        jsonEncoder.encodeJsonElement(
            buildJsonObject {
                put("id", value.id)
                put("name", value.name)
                put("bands_db", buildJsonArray { value.bandsDb.forEach { add(JsonPrimitive(it)) } })
                put("loudness_gain_mb", value.loudnessGainMb)
            },
        )
    }
}

object OnlineTrackBookmarkSerializer : KSerializer<OnlineTrackBookmark> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("OnlineTrackBookmark")

    override fun deserialize(decoder: Decoder): OnlineTrackBookmark {
        val jsonDecoder = decoder as? JsonDecoder ?: error("JSON decoder required for OnlineTrackBookmark")
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject ?: return OnlineTrackBookmark()
        val url = obj.str("url").orEmpty().trim()
        val id = obj.str("id").orEmpty().trim().ifBlank {
            if (url.isNotEmpty()) "bm_${url.hashCode().toUInt()}" else ""
        }
        return OnlineTrackBookmark(
            id = id,
            url = url,
            title = obj.str("title").orEmpty(),
            artist = obj.str("artist").orEmpty(),
            album = obj.str("album").orEmpty(),
            thumbnailUrl = obj.str("thumbnail_url"),
            durationSeconds = obj.intVal("duration_seconds") ?: 0,
            platform = obj.str("platform", "source")?.takeIf { it.isNotBlank() } ?: "ytmusic",
            playlistIds = obj.strList("playlist_ids"),
            isFavorite = obj.boolVal("is_favorite") ?: false,
            addedAtMillis = normalizeEpochMillis(obj.longVal("added_at_millis")),
        )
    }

    override fun serialize(encoder: Encoder, value: OnlineTrackBookmark) {
        val jsonEncoder = encoder as? JsonEncoder ?: error("JSON encoder required for OnlineTrackBookmark")
        jsonEncoder.encodeJsonElement(
            buildJsonObject {
                put("id", value.id)
                put("url", value.url)
                put("title", value.title)
                put("artist", value.artist)
                put("album", value.album)
                put("thumbnail_url", value.thumbnailUrl?.let(::JsonPrimitive) ?: JsonNull)
                put("duration_seconds", value.durationSeconds)
                put("platform", value.platform)
                put("playlist_ids", buildJsonArray { value.playlistIds.forEach { add(JsonPrimitive(it)) } })
                put("is_favorite", value.isFavorite)
                put("added_at_millis", value.addedAtMillis)
            },
        )
    }
}

object PlayStatEntrySerializer : KSerializer<PlayStatEntry> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("PlayStatEntry")

    override fun deserialize(decoder: Decoder): PlayStatEntry {
        val jsonDecoder = decoder as? JsonDecoder ?: error("JSON decoder required for PlayStatEntry")
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject ?: return PlayStatEntry()
        return PlayStatEntry(
            mediaKey = obj.str("media_key", "key").orEmpty(),
            title = obj.str("title").orEmpty(),
            artist = obj.str("artist").orEmpty(),
            thumbnailUrl = obj.str("thumbnail_url"),
            playCount = obj.intVal("play_count") ?: 0,
            totalSeconds = obj.longVal("total_seconds") ?: 0L,
            lastPlayedAtMillis = normalizeEpochMillis(obj.longVal("last_played_at_millis", "last_played_epoch")),
        )
    }

    override fun serialize(encoder: Encoder, value: PlayStatEntry) {
        val jsonEncoder = encoder as? JsonEncoder ?: error("JSON encoder required for PlayStatEntry")
        jsonEncoder.encodeJsonElement(
            buildJsonObject {
                put("media_key", value.mediaKey)
                put("title", value.title)
                put("artist", value.artist)
                put("thumbnail_url", value.thumbnailUrl?.let(::JsonPrimitive) ?: JsonNull)
                put("play_count", value.playCount)
                put("total_seconds", value.totalSeconds)
                put("last_played_at_millis", value.lastPlayedAtMillis)
            },
        )
    }
}

object SavedLanPeerSerializer : KSerializer<SavedLanPeer> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("SavedLanPeer")

    override fun deserialize(decoder: Decoder): SavedLanPeer {
        val jsonDecoder = decoder as? JsonDecoder ?: error("JSON decoder required for SavedLanPeer")
        val obj = jsonDecoder.decodeJsonElement() as? JsonObject ?: return SavedLanPeer()
        var ip = obj.str("ip").orEmpty().trim()
        var port = obj.intVal("port") ?: 0
        val target = obj.str("target").orEmpty().trim()
        if ((ip.isEmpty() || port !in 1..65535) && target.isNotEmpty()) {
            val withScheme = if (target.contains("://")) target else "http://$target"
            runCatching { URI(withScheme) }.getOrNull()?.let { uri ->
                if (ip.isEmpty() && !uri.host.isNullOrBlank()) ip = uri.host
                if (port !in 1..65535 && uri.port in 1..65535) port = uri.port
            }
        }
        return SavedLanPeer(
            ip = ip,
            port = port,
            name = obj.str("name").orEmpty(),
            lastUsedAtMillis = normalizeEpochMillis(obj.longVal("last_used_at_millis", "last_sync_epoch")),
        )
    }

    override fun serialize(encoder: Encoder, value: SavedLanPeer) {
        val jsonEncoder = encoder as? JsonEncoder ?: error("JSON encoder required for SavedLanPeer")
        jsonEncoder.encodeJsonElement(
            buildJsonObject {
                put("ip", value.ip)
                put("port", value.port)
                put("name", value.name)
                put("last_used_at_millis", value.lastUsedAtMillis)
            },
        )
    }
}

@Serializable(with = CustomEqPresetSerializer::class)
data class CustomEqPreset(
    val id: String = "",
    val name: String = "",
    @SerialName("bands_db")
    val bandsDb: List<Int> = emptyList(),
    @SerialName("loudness_gain_mb")
    val loudnessGainMb: Int = 0,
)

@Serializable(with = OnlineTrackBookmarkSerializer::class)
data class OnlineTrackBookmark(
    val id: String = "",
    val url: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    @SerialName("thumbnail_url")
    val thumbnailUrl: String? = null,
    @SerialName("duration_seconds")
    val durationSeconds: Int = 0,
    val platform: String = "ytmusic",
    @SerialName("playlist_ids")
    val playlistIds: List<String> = emptyList(),
    @SerialName("is_favorite")
    val isFavorite: Boolean = false,
    @SerialName("added_at_millis")
    val addedAtMillis: Long = System.currentTimeMillis(),
)

@Serializable(with = PlayStatEntrySerializer::class)
data class PlayStatEntry(
    @SerialName("media_key")
    val mediaKey: String = "",
    val title: String = "",
    val artist: String = "",
    @SerialName("thumbnail_url")
    val thumbnailUrl: String? = null,
    @SerialName("play_count")
    val playCount: Int = 0,
    @SerialName("total_seconds")
    val totalSeconds: Long = 0L,
    @SerialName("last_played_at_millis")
    val lastPlayedAtMillis: Long = System.currentTimeMillis(),
)

@Serializable(with = SavedLanPeerSerializer::class)
data class SavedLanPeer(
    val ip: String = "",
    val port: Int = 0,
    val name: String = "",
    @SerialName("last_used_at_millis")
    val lastUsedAtMillis: Long = System.currentTimeMillis(),
)

val DEFAULT_SPONSORBLOCK_CATEGORIES: List<String> = listOf(
    "sponsor",
    "selfpromo",
    "interaction",
)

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
    val normalizeVolume: Boolean = false,
    val sponsorBlockCategories: List<String> = DEFAULT_SPONSORBLOCK_CATEGORIES,
    val embedChapters: Boolean = true,
    val splitChapters: Boolean = false,
    val poToken: String = "",
    val eqPresetName: String = "Выкл",
    val eqCustomBandsDb: List<Int> = emptyList(),
    val loudnessGainMb: Int = 0,
    val lastPlayedEntryId: String? = null,
    val widgetTheme: String = "dark",
    val customEqPresets: List<CustomEqPreset> = emptyList(),
    val onlineBookmarks: List<OnlineTrackBookmark> = emptyList(),
    val playStats: List<PlayStatEntry> = emptyList(),
    val listeningDays: Map<Long, List<Long>> = emptyMap(),
    val savedLanPeers: List<SavedLanPeer> = emptyList(),
) {
    val defaultVideoPreset: QualityPreset
        get() = QualityPreset.fromIdOrNull(defaultVideoPresetId)?.takeIf { !it.isAudioOnly } ?: QualityPreset.VIDEO_MAX

    val defaultMusicPreset: QualityPreset
        get() = QualityPreset.fromIdOrNull(defaultMusicPresetId)?.takeIf { it.isAudioOnly } ?: QualityPreset.AUDIO_MP3

    fun audioCodeFor(preset: QualityPreset): String =
        if (preset.isAudioOnly) musicAudioCode else videoAudioCode
}

class AppSettingsRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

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
        val NORMALIZE_VOLUME = booleanPreferencesKey("normalize_volume")
        val SPONSORBLOCK_CATEGORIES = stringPreferencesKey("sponsorblock_categories")
        val EMBED_CHAPTERS = booleanPreferencesKey("embed_chapters")
        val SPLIT_CHAPTERS = booleanPreferencesKey("split_chapters")
        val PO_TOKEN = stringPreferencesKey("po_token")
        val EQ_PRESET_NAME = stringPreferencesKey("eq_preset_name")
        val EQ_CUSTOM_BANDS_DB = stringPreferencesKey("eq_custom_bands_db")
        val LOUDNESS_GAIN_MB = intPreferencesKey("loudness_gain_mb")
        val LAST_PLAYED_ENTRY_ID = stringPreferencesKey("last_played_entry_id")
        val WIDGET_THEME = stringPreferencesKey("widget_theme")
        val CUSTOM_EQ_PRESETS = stringPreferencesKey("custom_eq_presets")
        val ONLINE_BOOKMARKS = stringPreferencesKey("online_bookmarks")
        val DAILY = stringPreferencesKey("listening_days")
        val PLAY_STATS = stringPreferencesKey("play_stats")
        val SAVED_LAN_PEERS = stringPreferencesKey("saved_lan_peers")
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
            normalizeVolume = prefs[Keys.NORMALIZE_VOLUME] ?: false,
            sponsorBlockCategories = prefs[Keys.SPONSORBLOCK_CATEGORIES]?.let { raw ->
                runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
            } ?: DEFAULT_SPONSORBLOCK_CATEGORIES,
            embedChapters = prefs[Keys.EMBED_CHAPTERS] ?: true,
            splitChapters = prefs[Keys.SPLIT_CHAPTERS] ?: false,
            poToken = prefs[Keys.PO_TOKEN].orEmpty(),
            eqPresetName = prefs[Keys.EQ_PRESET_NAME] ?: "Выкл",
            eqCustomBandsDb = prefs[Keys.EQ_CUSTOM_BANDS_DB]?.let { raw ->
                runCatching { json.decodeFromString<List<Int>>(raw) }.getOrNull()
            } ?: emptyList(),
            loudnessGainMb = (prefs[Keys.LOUDNESS_GAIN_MB] ?: 0).coerceIn(0, 1500),
            lastPlayedEntryId = prefs[Keys.LAST_PLAYED_ENTRY_ID]?.takeIf { it.isNotBlank() },
            widgetTheme = prefs[Keys.WIDGET_THEME]?.takeIf { it in setOf("dark", "light") } ?: "dark",
            customEqPresets = prefs[Keys.CUSTOM_EQ_PRESETS]?.let { raw ->
                runCatching { json.decodeFromString<List<CustomEqPreset>>(raw) }.getOrNull()
            } ?: emptyList(),
            onlineBookmarks = prefs[Keys.ONLINE_BOOKMARKS]?.let { raw ->
                runCatching { json.decodeFromString<List<OnlineTrackBookmark>>(raw) }.getOrNull()
            } ?: emptyList(),
            listeningDays = prefs[Keys.DAILY]?.let { runCatching { json.decodeFromString<Map<Long,List<Long>>>(it) }.getOrNull() }.orEmpty(),
            playStats = prefs[Keys.PLAY_STATS]?.let { raw ->
                runCatching { json.decodeFromString<List<PlayStatEntry>>(raw) }.getOrNull()
            } ?: emptyList(),
            savedLanPeers = prefs[Keys.SAVED_LAN_PEERS]?.let { raw ->
                runCatching { json.decodeFromString<List<SavedLanPeer>>(raw) }.getOrNull()
            } ?: emptyList(),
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

    suspend fun setNormalizeVolume(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.NORMALIZE_VOLUME] = enabled }
    }

    suspend fun setSponsorBlockCategories(categories: List<String>) {
        val cleaned = PresetFlagBuilder.normalizeSponsorBlockCategories(categories)
        context.settingsDataStore.edit { it[Keys.SPONSORBLOCK_CATEGORIES] = json.encodeToString(cleaned) }
    }

    suspend fun setEmbedChapters(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.EMBED_CHAPTERS] = enabled }
    }

    suspend fun setSplitChapters(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SPLIT_CHAPTERS] = enabled }
    }

    suspend fun setPoToken(token: String) {
        context.settingsDataStore.edit { it[Keys.PO_TOKEN] = token.trim() }
    }

    suspend fun setEqState(presetName: String, bandsDb: List<Int>, loudnessGainMb: Int) {
        context.settingsDataStore.edit {
            it[Keys.EQ_PRESET_NAME] = presetName
            it[Keys.EQ_CUSTOM_BANDS_DB] = json.encodeToString(bandsDb)
            it[Keys.LOUDNESS_GAIN_MB] = loudnessGainMb.coerceIn(0, 1500)
        }
    }

    suspend fun saveCustomEqPreset(name: String, bandsDb: List<Int>, loudnessGainMb: Int) {
        val cleanedName = name.trim().ifBlank { "Мой пресет" }
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_EQ_PRESETS]?.let { raw ->
                runCatching { json.decodeFromString<List<CustomEqPreset>>(raw) }.getOrNull()
            } ?: emptyList()
            val updated = current.filterNot { it.name.equals(cleanedName, ignoreCase = true) } +
                CustomEqPreset(
                    id = "eq_${System.currentTimeMillis()}",
                    name = cleanedName,
                    bandsDb = bandsDb,
                    loudnessGainMb = loudnessGainMb.coerceIn(0, 1500),
                )
            prefs[Keys.CUSTOM_EQ_PRESETS] = json.encodeToString(updated.takeLast(12))
        }
    }

    suspend fun deleteCustomEqPreset(id: String) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_EQ_PRESETS]?.let { raw ->
                runCatching { json.decodeFromString<List<CustomEqPreset>>(raw) }.getOrNull()
            } ?: emptyList()
            prefs[Keys.CUSTOM_EQ_PRESETS] = json.encodeToString(current.filterNot { it.id == id })
        }
    }

    suspend fun setLastPlayedEntryId(entryId: String?) {
        context.settingsDataStore.edit {
            if (entryId.isNullOrBlank()) it.remove(Keys.LAST_PLAYED_ENTRY_ID)
            else it[Keys.LAST_PLAYED_ENTRY_ID] = entryId
        }
    }

    suspend fun setWidgetTheme(theme: String) {
        val safe = if (theme == "light") "light" else "dark"
        context.settingsDataStore.edit { it[Keys.WIDGET_THEME] = safe }
    }

    suspend fun toggleOnlineFavorite(entry: SearchResultEntry): Boolean {
        var nowFav = false
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.ONLINE_BOOKMARKS]?.let { raw ->
                runCatching { json.decodeFromString<List<OnlineTrackBookmark>>(raw) }.getOrNull()
            }.orEmpty().toMutableList()
            val idx = current.indexOfFirst { it.id == entry.id || it.url == entry.url }
            if (idx >= 0) {
                val existing = current[idx]
                nowFav = !existing.isFavorite
                val updated = existing.copy(isFavorite = nowFav)
                if (!updated.isFavorite && updated.playlistIds.isEmpty()) {
                    current.removeAt(idx)
                } else {
                    current[idx] = updated
                }
            } else {
                nowFav = true
                current.add(
                    0,
                    OnlineTrackBookmark(
                        id = entry.id.ifBlank { entry.url.hashCode().toString() },
                        url = entry.url,
                        title = entry.title,
                        artist = entry.artist,
                        album = entry.album,
                        thumbnailUrl = entry.thumbnailUrl,
                        durationSeconds = entry.durationSeconds,
                        platform = entry.source.id,
                        isFavorite = true,
                    ),
                )
            }
            prefs[Keys.ONLINE_BOOKMARKS] = json.encodeToString(current)
        }
        return nowFav
    }

    suspend fun toggleOnlineBookmarkInPlaylist(entry: SearchResultEntry, playlistId: String): Boolean {
        var added = false
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.ONLINE_BOOKMARKS]?.let { raw ->
                runCatching { json.decodeFromString<List<OnlineTrackBookmark>>(raw) }.getOrNull()
            }.orEmpty().toMutableList()
            val idx = current.indexOfFirst { it.id == entry.id || it.url == entry.url }
            if (idx >= 0) {
                val existing = current[idx]
                val nextIds = if (playlistId in existing.playlistIds) {
                    added = false
                    existing.playlistIds - playlistId
                } else {
                    added = true
                    existing.playlistIds + playlistId
                }
                val updated = existing.copy(playlistIds = nextIds)
                if (!updated.isFavorite && updated.playlistIds.isEmpty()) {
                    current.removeAt(idx)
                } else {
                    current[idx] = updated
                }
            } else {
                added = true
                current.add(
                    0,
                    OnlineTrackBookmark(
                        id = entry.id.ifBlank { entry.url.hashCode().toString() },
                        url = entry.url,
                        title = entry.title,
                        artist = entry.artist,
                        album = entry.album,
                        thumbnailUrl = entry.thumbnailUrl,
                        durationSeconds = entry.durationSeconds,
                        platform = entry.source.id,
                        playlistIds = listOf(playlistId),
                    ),
                )
            }
            prefs[Keys.ONLINE_BOOKMARKS] = json.encodeToString(current)
        }
        return added
    }

    suspend fun mergeOnlineBookmarks(bookmarks: List<OnlineTrackBookmark>) {
        if (bookmarks.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.ONLINE_BOOKMARKS]?.let { raw ->
                runCatching { json.decodeFromString<List<OnlineTrackBookmark>>(raw) }.getOrNull()
            }.orEmpty().toMutableList()
            bookmarks.forEach { bm ->
                val idx = current.indexOfFirst { it.id == bm.id || it.url == bm.url }
                if (idx >= 0) {
                    val existing = current[idx]
                    current[idx] = existing.copy(
                        isFavorite = existing.isFavorite || bm.isFavorite,
                        playlistIds = (existing.playlistIds + bm.playlistIds).distinct(),
                    )
                } else {
                    current.add(bm)
                }
            }
            prefs[Keys.ONLINE_BOOKMARKS] = json.encodeToString(current)
        }
    }

    suspend fun removePlaylistFromBookmarks(playlistId: String) {
        if (playlistId.isBlank()) return
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.ONLINE_BOOKMARKS]?.let { raw ->
                runCatching { json.decodeFromString<List<OnlineTrackBookmark>>(raw) }.getOrNull()
            }.orEmpty()
            val updated = current.mapNotNull { bm ->
                val remaining = bm.playlistIds.filterNot { it == playlistId }
                if (!bm.isFavorite && remaining.isEmpty()) null else bm.copy(playlistIds = remaining)
            }
            prefs[Keys.ONLINE_BOOKMARKS] = json.encodeToString(updated)
        }
    }

    suspend fun recordPlayStat(
        mediaKey: String,
        title: String,
        artist: String,
        thumbnailUrl: String?,
        incrementPlayCount: Boolean,
        addSeconds: Long,
    ) {
        if (mediaKey.isBlank()) return
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.PLAY_STATS]?.let { raw ->
                runCatching { json.decodeFromString<List<PlayStatEntry>>(raw) }.getOrNull()
            }.orEmpty().toMutableList()
            val idx = current.indexOfFirst { it.mediaKey == mediaKey }
            val now = System.currentTimeMillis()
            val days = prefs[Keys.DAILY]?.let { runCatching { json.decodeFromString<Map<Long,List<Long>>>(it) }.getOrNull() }.orEmpty()
            prefs[Keys.DAILY] = json.encodeToString(ListeningDays.record(days, now / 86400000L, incrementPlayCount, addSeconds))
            if (idx >= 0) {
                val old = current[idx]
                current[idx] = old.copy(
                    title = title.ifBlank { old.title },
                    artist = artist.ifBlank { old.artist },
                    thumbnailUrl = thumbnailUrl ?: old.thumbnailUrl,
                    playCount = old.playCount + if (incrementPlayCount) 1 else 0,
                    totalSeconds = old.totalSeconds + addSeconds.coerceAtLeast(0L),
                    lastPlayedAtMillis = now,
                )
            } else {
                current.add(
                    0,
                    PlayStatEntry(
                        mediaKey = mediaKey,
                        title = title,
                        artist = artist,
                        thumbnailUrl = thumbnailUrl,
                        playCount = if (incrementPlayCount) 1 else 0,
                        totalSeconds = addSeconds.coerceAtLeast(0L),
                        lastPlayedAtMillis = now,
                    ),
                )
            }
            val trimmed = current.sortedByDescending { it.lastPlayedAtMillis }.take(300)
            prefs[Keys.PLAY_STATS] = json.encodeToString(trimmed)
        }
    }

    suspend fun mergePlayStats(imported: List<PlayStatEntry>) {
        if (imported.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.PLAY_STATS]?.let { raw ->
                runCatching { json.decodeFromString<List<PlayStatEntry>>(raw) }.getOrNull()
            }.orEmpty().toMutableList()
            imported.forEach { st ->
                if (st.mediaKey.isBlank()) return@forEach
                val idx = current.indexOfFirst { it.mediaKey == st.mediaKey }
                if (idx >= 0) {
                    val old = current[idx]
                    current[idx] = old.copy(
                        title = old.title.ifBlank { st.title },
                        artist = old.artist.ifBlank { st.artist },
                        thumbnailUrl = old.thumbnailUrl ?: st.thumbnailUrl,
                        playCount = maxOf(old.playCount, st.playCount),
                        totalSeconds = maxOf(old.totalSeconds, st.totalSeconds),
                        lastPlayedAtMillis = maxOf(old.lastPlayedAtMillis, st.lastPlayedAtMillis),
                    )
                } else {
                    current.add(st)
                }
            }
            val trimmed = current.sortedByDescending { it.lastPlayedAtMillis }.take(300)
            prefs[Keys.PLAY_STATS] = json.encodeToString(trimmed)
        }
    }

    suspend fun clearPlayStats() {
        context.settingsDataStore.edit { it.remove(Keys.DAILY); it[Keys.PLAY_STATS] = json.encodeToString(emptyList<PlayStatEntry>()) }
    }

    suspend fun upsertSavedLanPeer(ip: String, port: Int, name: String) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty() || port !in 1..65535) return
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.SAVED_LAN_PEERS]?.let { raw ->
                runCatching { json.decodeFromString<List<SavedLanPeer>>(raw) }.getOrNull()
            }.orEmpty()
            val filtered = current.filterNot { it.ip == cleanIp && it.port == port }
            val updated = (listOf(SavedLanPeer(cleanIp, port, name.trim())) + filtered).take(8)
            prefs[Keys.SAVED_LAN_PEERS] = json.encodeToString(updated)
        }
    }

    suspend fun removeSavedLanPeer(ip: String, port: Int) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.SAVED_LAN_PEERS]?.let { raw ->
                runCatching { json.decodeFromString<List<SavedLanPeer>>(raw) }.getOrNull()
            }.orEmpty()
            prefs[Keys.SAVED_LAN_PEERS] = json.encodeToString(
                current.filterNot { it.ip == ip && it.port == port },
            )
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
        normalizeVolume: Boolean = false,
        sponsorBlockCategories: List<String> = DEFAULT_SPONSORBLOCK_CATEGORIES,
        embedChapters: Boolean = true,
        splitChapters: Boolean = false,
        poToken: String = "",
        customEqPresets: List<CustomEqPreset> = emptyList(),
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
            prefs[Keys.NORMALIZE_VOLUME] = normalizeVolume
            prefs[Keys.SPONSORBLOCK_CATEGORIES] = json.encodeToString(
                PresetFlagBuilder.normalizeSponsorBlockCategories(sponsorBlockCategories),
            )
            prefs[Keys.EMBED_CHAPTERS] = embedChapters
            prefs[Keys.SPLIT_CHAPTERS] = splitChapters
            if (poToken.isNotBlank()) prefs[Keys.PO_TOKEN] = poToken.trim()
            if (customEqPresets.isNotEmpty()) {
                val currentEq = prefs[Keys.CUSTOM_EQ_PRESETS]?.let { raw ->
                    runCatching { json.decodeFromString<List<CustomEqPreset>>(raw) }.getOrNull()
                }.orEmpty()
                val mergedEq = (currentEq + customEqPresets).distinctBy { it.name.lowercase() }.take(12)
                prefs[Keys.CUSTOM_EQ_PRESETS] = json.encodeToString(mergedEq)
            }
        }
    }

    private fun decodeSubs(raw: String?): List<SubscribedChannel> =
        raw?.let { runCatching { json.decodeFromString<List<SubscribedChannel>>(it) }.getOrNull() }
            ?: emptyList()
}
