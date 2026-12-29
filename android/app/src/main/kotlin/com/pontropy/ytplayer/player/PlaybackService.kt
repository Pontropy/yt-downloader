package com.pontropy.ytplayer.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.pontropy.ytplayer.MainActivity
import com.pontropy.ytplayer.YTPlayerApplication
import com.pontropy.ytplayer.data.MediaEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var mediaLibrarySession: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private var outgoingCrossfadePlayer: ExoPlayer? = null
    private var outgoingFadeJob: Job? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private data class AutoPotokCache(
        val entries: List<MediaEntry>,
        val atMs: Long,
    )

    @Volatile
    private var autoPotokCache: AutoPotokCache = AutoPotokCache(emptyList(), 0L)

    private fun createDataSourceFactory(
        userAgent: String,
        requestHeaders: Map<String, String> = emptyMap(),
    ): DefaultDataSource.Factory {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setUserAgent(userAgent)
        if (requestHeaders.isNotEmpty()) {
            val filtered = requestHeaders.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
            if (filtered.isNotEmpty()) {
                httpFactory.setDefaultRequestProperties(filtered)
            }
        }
        return DefaultDataSource.Factory(this, httpFactory)
    }

    private fun createStreamMediaSourceFactory(): MediaSource.Factory {
        val defaultFactory = DefaultMediaSourceFactory(createDataSourceFactory(DEFAULT_HTTP_USER_AGENT))
        var customDrmProvider: DrmSessionManagerProvider? = null
        var customErrorPolicy: LoadErrorHandlingPolicy? = null
        val factoryCacheLock = Any()
        val factoryCache = object : LinkedHashMap<String, DefaultMediaSourceFactory>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DefaultMediaSourceFactory>?): Boolean =
                size > MAX_FACTORY_CACHE_ENTRIES
        }

        return object : MediaSource.Factory {
            override fun setDrmSessionManagerProvider(
                drmSessionManagerProvider: DrmSessionManagerProvider,
            ): MediaSource.Factory {
                customDrmProvider = drmSessionManagerProvider
                defaultFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
                synchronized(factoryCacheLock) {
                    factoryCache.values.forEach { it.setDrmSessionManagerProvider(drmSessionManagerProvider) }
                }
                return this
            }

            override fun setLoadErrorHandlingPolicy(
                loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
            ): MediaSource.Factory {
                customErrorPolicy = loadErrorHandlingPolicy
                defaultFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                synchronized(factoryCacheLock) {
                    factoryCache.values.forEach { it.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy) }
                }
                return this
            }

            override fun getSupportedTypes(): IntArray = defaultFactory.supportedTypes

            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val cfg = getPrivateStreamConfig(mediaItem.mediaId)
                val audioUrl = cfg?.audioStreamUrl?.trim()?.takeIf { it.isNotBlank() }
                val itemUa = cfg?.userAgent?.trim()?.takeIf { it.isNotBlank() }
                val headersMap = cfg?.headers.orEmpty()
                val itemFactory = if (itemUa != null || headersMap.isNotEmpty()) {
                    val effectiveUa = itemUa ?: DEFAULT_HTTP_USER_AGENT
                    val cacheKey = buildString {
                        append(effectiveUa)
                        headersMap.entries.sortedBy { it.key }.forEach { (k, v) ->
                            append('|').append(k).append('=').append(v)
                        }
                    }
                    synchronized(factoryCacheLock) {
                        factoryCache.getOrPut(cacheKey) {
                            DefaultMediaSourceFactory(createDataSourceFactory(effectiveUa, headersMap)).apply {
                                customDrmProvider?.let(::setDrmSessionManagerProvider)
                                customErrorPolicy?.let(::setLoadErrorHandlingPolicy)
                            }
                        }
                    }
                } else {
                    defaultFactory
                }
                val primarySource = itemFactory.createMediaSource(mediaItem)
                if (audioUrl == null) return primarySource
                val audioItem = MediaItem.Builder()
                    .setMediaId("${mediaItem.mediaId}_audio")
                    .setUri(Uri.parse(audioUrl))
                    .build()
                val audioSource = itemFactory.createMediaSource(audioItem)
                return MergingMediaSource(
                    /* adjustPeriodTimeOffsets = */ true,
                    /* clipDurations = */ true,
                    primarySource,
                    audioSource,
                )
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setAllowedVideoJoiningTimeMs(5_000L)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, 60_000, 1_000, 2_000)
            .setBackBuffer(15_000, true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(createStreamMediaSourceFactory())
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        _activeExoPlayer.value = player
        _audioSessionId.value = player.audioSessionId
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                _audioSessionId.value = audioSessionId
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) {
                    stopOutgoingCrossfade()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    stopOutgoingCrossfade()
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                stopOutgoingCrossfade()
            }
        })

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaLibrarySession = MediaLibrarySession.Builder(this, player, libraryCallback)
            .setSessionActivity(sessionActivityPendingIntent)
            .build()
        activeService = this
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    fun startOutgoingCrossfade(
        entry: MediaEntry,
        positionMs: Long,
        durationMs: Long,
        isMuted: Boolean = false,
    ) {
        if (isMuted || entry.isRemoteStream || !entry.isAudioOnly || entry.filePath.isBlank()) return
        val file = File(entry.filePath)
        if (!file.isFile) return
        val safeDur = durationMs.coerceIn(400L, 8_000L)
        outgoingFadeJob?.cancel()
        runCatching { outgoingCrossfadePlayer?.release() }

        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val fadeExo = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttrs, false)
            .build()
        outgoingCrossfadePlayer = fadeExo
        fadeExo.volume = 1.0f
        fadeExo.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        fadeExo.prepare()
        fadeExo.seekTo(positionMs.coerceAtLeast(0L))
        fadeExo.play()

        outgoingFadeJob = serviceScope.launch {
            val started = System.currentTimeMillis()
            while (isActive) {
                val frac = ((System.currentTimeMillis() - started).toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
                runCatching { fadeExo.volume = (1f - frac).coerceIn(0f, 1f) }
                if (frac >= 1f) break
                delay(40L)
            }
            runCatching {
                fadeExo.stop()
                fadeExo.release()
            }
            if (outgoingCrossfadePlayer === fadeExo) {
                outgoingCrossfadePlayer = null
            }
        }
    }

    fun stopOutgoingCrossfade() {
        outgoingFadeJob?.cancel()
        runCatching { outgoingCrossfadePlayer?.release() }
        outgoingCrossfadePlayer = null
    }

    fun updateAudioContentType(isAudioOnly: Boolean) {
        val targetType = if (isAudioOnly) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_MOVIE
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(targetType)
            .build()
        runCatching { player.setAudioAttributes(attrs, true) }
    }

    private fun entryToBrowsableItem(id: String, title: String, subtitle: String = ""): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            )
            .build()

    private fun entryToPlayableItem(entry: MediaEntry, includeArtworkData: Boolean = true): MediaItem {
        val uri = entry.streamUrl?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            ?: entry.filePath.takeIf { it.isNotBlank() }?.let { Uri.fromFile(File(it)) }
            ?: Uri.EMPTY
        registerPrivateStreamConfig(entry.id, entry)
        val artworkBytes = if (includeArtworkData) {
            runCatching {
                val thumb = entry.thumbnailUrl.orEmpty()
                if (thumb.startsWith("file://", ignoreCase = true)) {
                    Uri.parse(thumb).path?.let(::File)?.takeIf { it.isFile && it.length() in 256L..512_000L }?.readBytes()
                } else {
                    null
                }
            }.getOrNull()
        } else {
            null
        }
        val builder = MediaItem.Builder()
            .setMediaId(entry.id)
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(entry.title)
                    .setArtist(entry.artist.ifBlank { entry.qualityLabel })
                    .setAlbumTitle(entry.album)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(if (entry.isAudioOnly) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_VIDEO)
                    .apply {
                        entry.thumbnailUrl?.takeIf { it.isNotBlank() }?.let { setArtworkUri(Uri.parse(it)) }
                        if (artworkBytes != null) {
                            setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        }
                    }
                    .build(),
            )
        val subConfigs = buildSubtitleConfigurations(entry)
        if (subConfigs.isNotEmpty()) {
            builder.setSubtitleConfigurations(subConfigs)
        }
        return builder.build()
    }

    private val libraryCallback = object : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = entryToBrowsableItem(AUTO_ROOT, "YT Downloader", "Медиатека и Поток")
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val app = applicationContext as? YTPlayerApplication
            val entries = app?.libraryRepository?.entries?.value.orEmpty()
            val playlists = app?.libraryRepository?.playlists?.value.orEmpty()
            return when {
                mediaId == AUTO_ROOT -> Futures.immediateFuture(
                    LibraryResult.ofItem(entryToBrowsableItem(AUTO_ROOT, "YT Downloader", "Медиатека и Поток"), null)
                )
                mediaId == AUTO_POTOK -> Futures.immediateFuture(
                    LibraryResult.ofItem(entryToBrowsableItem(AUTO_POTOK, "🌊 Поток (Beta)", "Случайные любимые и миксы"), null)
                )
                mediaId == AUTO_FAVORITES -> Futures.immediateFuture(
                    LibraryResult.ofItem(entryToBrowsableItem(AUTO_FAVORITES, "⭐ Избранное", "${entries.count { it.isAudioOnly && it.isFavorite }} треков"), null)
                )
                mediaId == AUTO_MUSIC -> Futures.immediateFuture(
                    LibraryResult.ofItem(entryToBrowsableItem(AUTO_MUSIC, "🎵 Вся музыка", "${entries.count { it.isAudioOnly }} треков"), null)
                )
                mediaId == AUTO_PLAYLISTS -> Futures.immediateFuture(
                    LibraryResult.ofItem(entryToBrowsableItem(AUTO_PLAYLISTS, "📋 Плейлисты", "${playlists.size} списков"), null)
                )
                mediaId.startsWith(AUTO_PLAYLIST_PREFIX) -> {
                    val pl = playlists.firstOrNull { it.id == mediaId.removePrefix(AUTO_PLAYLIST_PREFIX) }
                    if (pl != null) {
                        Futures.immediateFuture(LibraryResult.ofItem(entryToBrowsableItem(mediaId, pl.name, "${pl.entryIds.size} треков"), null))
                    } else {
                        Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                    }
                }
                else -> {
                    val entry = entries.firstOrNull { it.id == mediaId || it.id == mediaId.removePrefix("stream_") }
                    if (entry != null) {
                        Futures.immediateFuture(LibraryResult.ofItem(entryToPlayableItem(entry, includeArtworkData = false), null))
                    } else {
                        Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
                    }
                }
            }
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val app = applicationContext as? YTPlayerApplication
            val entries = app?.libraryRepository?.entries?.value.orEmpty()
            val playlists = app?.libraryRepository?.playlists?.value.orEmpty()
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val items: List<MediaItem> = when {
                        parentId == AUTO_ROOT -> paginateLibraryItems(
                            listOf(
                                entryToBrowsableItem(AUTO_POTOK, "🌊 Поток (Beta)", "Случайные любимые и миксы"),
                                entryToBrowsableItem(AUTO_FAVORITES, "⭐ Избранное", "${entries.count { it.isAudioOnly && it.isFavorite }} треков"),
                                entryToBrowsableItem(AUTO_MUSIC, "🎵 Вся музыка", "${entries.count { it.isAudioOnly }} треков"),
                                entryToBrowsableItem(AUTO_PLAYLISTS, "📋 Плейлисты", "${playlists.size} списков"),
                            ),
                            page,
                            pageSize,
                        )
                        parentId == AUTO_FAVORITES -> paginateLibraryItems(
                            entries.filter { it.isAudioOnly && it.isFavorite },
                            page,
                            pageSize,
                        ).map { entryToPlayableItem(it, includeArtworkData = false) }
                        parentId == AUTO_MUSIC -> paginateLibraryItems(
                            entries.filter { it.isAudioOnly },
                            page,
                            pageSize,
                        ).map { entryToPlayableItem(it, includeArtworkData = false) }
                        parentId == AUTO_POTOK -> {
                            val now = System.currentTimeMillis()
                            val curCache = autoPotokCache
                            val effectiveEntries = if (page == 0 || curCache.entries.isEmpty() || now - curCache.atMs > 60_000L) {
                                val audio = entries.filter { it.isAudioOnly }
                                val fresh = audio.filter { it.isFavorite }.ifEmpty { audio }.shuffled().take(25)
                                autoPotokCache = AutoPotokCache(fresh, now)
                                fresh
                            } else {
                                curCache.entries
                            }
                            paginateLibraryItems(effectiveEntries, page, pageSize)
                                .map { entryToPlayableItem(it, includeArtworkData = false) }
                        }
                        parentId == AUTO_PLAYLISTS -> paginateLibraryItems(playlists, page, pageSize).map { pl ->
                            entryToBrowsableItem("$AUTO_PLAYLIST_PREFIX${pl.id}", pl.name, "${pl.entryIds.size} треков")
                        }
                        parentId.startsWith(AUTO_PLAYLIST_PREFIX) -> {
                            val plId = parentId.removePrefix(AUTO_PLAYLIST_PREFIX)
                            val pl = playlists.firstOrNull { it.id == plId }
                            val byId = entries.associateBy { it.id }
                            val plEntries = pl?.entryIds?.mapNotNull { byId[it] }.orEmpty()
                            paginateLibraryItems(plEntries, page, pageSize)
                                .map { entryToPlayableItem(it, includeArtworkData = false) }
                        }
                        else -> emptyList()
                    }
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
                } catch (t: Throwable) {
                    future.setException(t)
                }
            }
            return future
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val app = applicationContext as? YTPlayerApplication
            val entriesById = app?.libraryRepository?.entries?.value.orEmpty().associateBy { it.id }
            val requested = mediaItems.toList()
            val future = SettableFuture.create<MutableList<MediaItem>>()
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val resolved = requested.map { item ->
                        val existingUri = item.localConfiguration?.uri
                        if (existingUri != null && existingUri != Uri.EMPTY) {
                            item
                        } else {
                            val hit = entriesById[item.mediaId]
                                ?: entriesById[item.mediaId.removePrefix("stream_")]
                            if (hit != null) entryToPlayableItem(hit) else item
                        }
                    }.toMutableList()
                    future.set(resolved)
                } catch (t: Throwable) {
                    future.setException(t)
                }
            }
            return future
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val sessionPlayer = mediaLibrarySession?.player
        if (sessionPlayer == null || !sessionPlayer.playWhenReady || sessionPlayer.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        activeService = null
        stopOutgoingCrossfade()
        serviceScope.cancel()
        if (_activeExoPlayer.value === player) {
            _activeExoPlayer.value = null
            _audioSessionId.value = C.AUDIO_SESSION_ID_UNSET
        }
        mediaLibrarySession?.run {
            player.release()
            release()
            mediaLibrarySession = null
        }
        super.onDestroy()
    }

    internal data class StreamRequestConfig(
        val audioStreamUrl: String?,
        val userAgent: String?,
        val headers: Map<String, String>,
    )

    companion object {
        const val EXTRA_AUDIO_STREAM_URL = "extra_audio_stream_url"
        const val EXTRA_STREAM_USER_AGENT = "extra_stream_user_agent"
        const val EXTRA_STREAM_HEADERS = "extra_stream_headers"
        private const val MAX_STREAM_CONFIG_ENTRIES = 64
        private const val MAX_FACTORY_CACHE_ENTRIES = 16
        private val privateStreamLock = Any()
        private val privateStreamConfigs =
            object : LinkedHashMap<String, StreamRequestConfig>(MAX_STREAM_CONFIG_ENTRIES, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StreamRequestConfig>?): Boolean =
                    size > MAX_STREAM_CONFIG_ENTRIES
            }

        /** Keeps authenticated headers and secondary DASH URLs in process-private memory (never exported Binder extras). */
        fun registerPrivateStreamConfig(mediaId: String, entry: MediaEntry) {
            val cleanHeaders = buildMap<String, String> {
                entry.streamHeaders.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                }
            }
            val audioUrl = entry.audioStreamUrl?.trim()?.takeIf { it.isNotBlank() }
            val ua = entry.streamUserAgent?.trim()?.takeIf { it.isNotBlank() }
            synchronized(privateStreamLock) {
                if (audioUrl == null && ua == null && cleanHeaders.isEmpty()) {
                    privateStreamConfigs.remove(mediaId)
                } else {
                    privateStreamConfigs[mediaId] = StreamRequestConfig(audioUrl, ua, cleanHeaders)
                }
            }
        }

        internal fun getPrivateStreamConfig(mediaId: String): StreamRequestConfig? =
            synchronized(privateStreamLock) { privateStreamConfigs[mediaId] }

        internal fun clearPrivateStreamConfigs() {
            synchronized(privateStreamLock) { privateStreamConfigs.clear() }
        }

        /** Intentionally does NOT write credentials/stream URLs into exported MediaMetadata/RequestMetadata extras. */
        fun putEntryStreamExtras(extras: Bundle, entry: MediaEntry) {
            registerPrivateStreamConfig(entry.id, entry)
        }

        fun buildSubtitleConfigurations(
            entry: MediaEntry,
            preferredPath: String? = null,
        ): List<MediaItem.SubtitleConfiguration> {
            if (entry.isRemoteStream) return emptyList()
            val primary = entry.subtitlePath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
            val extraSiblings = primary?.parentFile?.listFiles()?.filter {
                it.isFile &&
                    (it.extension.equals("srt", ignoreCase = true) || it.extension.equals("vtt", ignoreCase = true)) &&
                    it.nameWithoutExtension.startsWith(entry.id)
            }.orEmpty()
            val ordered = buildList<File> {
                if (primary != null) add(primary)
                extraSiblings.sortedBy { it.name.lowercase() }.forEach { f ->
                    if (none { it.absolutePath == f.absolutePath }) add(f)
                }
            }
            return ordered.mapIndexed { idx, subFile ->
                val mime = if (subFile.extension.equals("vtt", ignoreCase = true)) {
                    MimeTypes.TEXT_VTT
                } else {
                    MimeTypes.APPLICATION_SUBRIP
                }
                val lang = Regex("""\.([a-z]{2,3})(?:\.[^.]+)?$""", RegexOption.IGNORE_CASE)
                    .find(subFile.nameWithoutExtension)?.groupValues?.getOrNull(1)?.lowercase()
                    ?: "ru"
                val isSelected = if (!preferredPath.isNullOrBlank()) {
                    subFile.absolutePath == preferredPath
                } else {
                    idx == 0
                }
                MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(subFile))
                    .setId(subFile.absolutePath)
                    .setMimeType(mime)
                    .setLanguage(lang)
                    .setLabel(subFile.name)
                    .setSelectionFlags(if (isSelected) C.SELECTION_FLAG_DEFAULT else 0)
                    .build()
            }
        }
        private const val AUTO_ROOT = "ytdl_root"
        private const val AUTO_POTOK = "ytdl_potok"
        private const val AUTO_FAVORITES = "ytdl_favorites"
        private const val AUTO_MUSIC = "ytdl_music"
        private const val AUTO_PLAYLISTS = "ytdl_playlists"
        private const val AUTO_PLAYLIST_PREFIX = "ytdl_pl_"
        private const val DEFAULT_HTTP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
        private val _activeExoPlayer = MutableStateFlow<ExoPlayer?>(null)
        val activeExoPlayer: StateFlow<ExoPlayer?> = _activeExoPlayer.asStateFlow()
        private val _audioSessionId = MutableStateFlow(C.AUDIO_SESSION_ID_UNSET)
        val audioSessionId: StateFlow<Int> = _audioSessionId.asStateFlow()
        @Volatile
        var activeService: PlaybackService? = null
            private set
    }
}

internal fun <T> paginateLibraryItems(items: List<T>, page: Int, pageSize: Int): List<T> {
    if (page < 0) return emptyList()
    val effectivePageSize = if (pageSize in 1..100) pageSize else 50
    val from = (page.toLong() * effectivePageSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
    return items.subList(from, minOf(items.size, from + effectivePageSize))
}
