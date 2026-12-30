package com.pontropy.ytplayer.player

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.pontropy.ytplayer.data.AppSettingsRepository
import com.pontropy.ytplayer.data.CustomEqPreset
import com.pontropy.ytplayer.data.LyricsClient
import com.pontropy.ytplayer.data.LyricsConflictException
import com.pontropy.ytplayer.data.MediaEntry
import com.pontropy.ytplayer.data.MediaKeyNormalizer
import com.pontropy.ytplayer.data.MediaLibraryRepository
import com.pontropy.ytplayer.data.MetadataJsonParser
import com.pontropy.ytplayer.data.SubtitleCue
import com.pontropy.ytplayer.data.SubtitleParser
import com.pontropy.ytplayer.widget.MusicPlayerWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sin

enum class EqPresetMode(val label: String) {
    NORMAL("Обычный"),
    BASS_BOOST("Бас +"),
    VOCAL("Вокал"),
    ROCK("Рок"),
    ELECTRONIC("Электроника"),
}

data class InternalAudioTrack(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val isSelected: Boolean,
)

data class EqBandState(
    val index: Int,
    val centerFreqHz: Int,
    val label: String,
    val levelMb: Int,
)

data class PlayerUiState(
    val currentEntry: MediaEntry? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val shuffleEnabled: Boolean = false,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val subtitlesAvailable: Boolean = false,
    val subtitlesEnabled: Boolean = true,
    val subtitleCues: List<SubtitleCue> = emptyList(),
    val lyricsLoading: Boolean = false,
    val lyricsError: String? = null,
    val lyricsSource: String? = null,
    val lyricsRawText: String? = null,
    val lyricsSavedToFile: Boolean = false,
    val lyricsSynced: Boolean = false,
    val lyricsRevision: String = MediaLibraryRepository.ABSENT_LYRICS_REVISION,
    val lyricsDrafts: Map<String, String> = emptyMap(),
    val audioTracks: List<InternalAudioTrack> = emptyList(),
    val sleepTimerRemainingMs: Long? = null,
    val lyricsEntryId: String? = null,
    val sleepAfterTrack: Boolean = false,
    val eqPreset: EqPresetMode = EqPresetMode.NORMAL,
    val isCustomEq: Boolean = false,
    val eqBands: List<EqBandState> = emptyList(),
    val eqBandMinMb: Int = -1500,
    val eqBandMaxMb: Int = 1500,
    val loudnessGainMb: Int = 0,
    val playerError: String? = null,
    val queueEntries: List<MediaEntry> = emptyList(),
    val currentQueueIndex: Int = -1,
    val crossfadeSeconds: Int = 0,
    val autoMixWave: Boolean = true,
    val waveLoading: Boolean = false,
    val isMuted: Boolean = false,
    val normalizeVolume: Boolean = false,
    val activePotokMood: String = "",
    val customEqPresetId: String? = null,
    val availableSubtitleFiles: List<String> = emptyList(),
    val selectedSubtitlePath: String? = null,
)

data class LyricsEditorOpenSnapshot(
    val entry: MediaEntry,
    val initialText: String,
    val expectedRevision: String,
)

class PlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val libraryRepository: MediaLibraryRepository,
    private val waveFetcher: (suspend (MediaEntry) -> List<MediaEntry>)? = null,
    private val streamResolver: (suspend (MediaEntry) -> MediaEntry?)? = null,
    private val settingsRepository: AppSettingsRepository? = null,
    private val potokFetcher: (suspend (MediaEntry?, String, Set<String>) -> List<MediaEntry>)? = null,
) {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: Player? = null
    private var playlistEntries: MutableList<MediaEntry> = mutableListOf()
    internal var sleepTickDelayMs: Long = 1000L
    internal var mediaItemBuilderForTest: ((MediaEntry) -> MediaItem)? = null
    internal var onAfterLocalLrcReadForTest: (() -> Unit)? = null
    internal var remoteLyricsFetcherForTest: (suspend (MediaEntry, Boolean) -> Result<com.pontropy.ytplayer.data.LyricsResult>)? = null

    private data class LocalLrcSnapshot(
        val result: com.pontropy.ytplayer.data.LyricsResult?,
        val revision: String,
    )

    private fun readLocalLrcSingleRead(entry: MediaEntry): LocalLrcSnapshot {
        val sidecar = entry.filePath.takeIf { it.isNotBlank() && !entry.isRemoteStream }
            ?.let { LyricsClient.lrcSidecarForAudio(File(it)) }
        val entryLyrics = entry.lyricsPath?.takeIf { it.isNotBlank() }?.let(::File)
            ?.takeIf { sidecar == null || it.absolutePath != sidecar.absolutePath }

        for (candidate in listOfNotNull(sidecar, entryLyrics)) {
            val rawBytes = runCatching {
                if (candidate.isFile) candidate.readBytes() else null
            }.getOrNull() ?: continue
            onAfterLocalLrcReadForTest?.invoke()
            val rev = MediaLibraryRepository.computeLyricsRevision(rawBytes)
            val rawText = rawBytes.toString(Charsets.UTF_8)
            val fallbackTitle = entry.title.ifBlank { File(entry.filePath).nameWithoutExtension }
            val parsed = LyricsClient.parseLocalLrc(rawText, candidate.absolutePath, fallbackTitle, entry.artist)
            return LocalLrcSnapshot(result = parsed, revision = rev)
        }

        val pending = if (!entry.isRemoteStream) libraryRepository.pendingLyricsFor(entry.id) else null
        if (pending != null) {
            val rawBytes = runCatching { pending.readBytes() }.getOrNull()
            if (rawBytes != null) {
                onAfterLocalLrcReadForTest?.invoke()
                val rawText = rawBytes.toString(Charsets.UTF_8)
                val fallbackTitle = entry.title.ifBlank { File(entry.filePath).nameWithoutExtension }
                val parsed = LyricsClient.parseLocalLrc(rawText, pending.absolutePath, fallbackTitle, entry.artist)
                // Sidecar does not exist on disk yet, so revision stays ABSENT until saved.
                return LocalLrcSnapshot(result = parsed, revision = MediaLibraryRepository.ABSENT_LYRICS_REVISION)
            }
        }
        return LocalLrcSnapshot(result = null, revision = MediaLibraryRepository.ABSENT_LYRICS_REVISION)
    }
    private var playPlaylistJob: Job? = null
    private var positionTickerJob: Job? = null
    private var sleepTickerJob: Job? = null
    private var subtitleLoadJob: Job? = null
    private var lazyResolveJob: Job? = null
    private var fadeInJob: Job? = null
    private var waveJob: Job? = null

    private var eqPreset: EqPresetMode = EqPresetMode.NORMAL
    private var isCustomEq: Boolean = false
    private val customBandLevelsMb = mutableMapOf<Int, Int>()
    private var loudnessGainMb: Int = 0
    private var normalizeVolumeEnabled: Boolean = false
    private var customEqPresetId: String? = null
    private var isMutedFlag: Boolean = false
    private var widgetThemeMode: String = "dark"
    private var subtitlesEnabled: Boolean = true
    private var loadedSubtitleEntryId: String? = null
    private var currentSubtitleCues: List<SubtitleCue> = emptyList()
    private var availableSubtitleFiles: List<String> = emptyList()
    private var selectedSubtitlePath: String? = null
    private var lyricsLoading: Boolean = false
    private var lyricsError: String? = null
    private var lyricsSource: String? = null
    private var lyricsRawText: String? = null
    private var lyricsSavedToFile: Boolean = false
    private var lyricsSynced: Boolean = false
    private var lyricsRevision: String = MediaLibraryRepository.ABSENT_LYRICS_REVISION
    private val lyricsDrafts = LinkedHashMap<String, String>()
    private var sleepRemainingMs: Long? = null
    private var sleepAfterTrack: Boolean = false
    private var lastTransitionEntryId: String? = null
    private var lastPlayerError: String? = null
    private var crossfadeSecondsConfig: Int = 0
    private var autoMixWaveEnabled: Boolean = true
    private var waveLoadingFlag: Boolean = false
    private var wavePrefetchedEntryId: String? = null
    private var crossfadeTriggeredForEntryId: String? = null
    private var crossfadeIncomingEntryId: String? = null
    private var widgetUpdateJob: Job? = null
    private var activePotokMood: String = ""
    private val playedPotokIds = mutableSetOf<String>()
    private var lastWidgetTitle: String = ""
    private var lastWidgetArtist: String = ""
    private var lastWidgetFilePath: String? = null
    private var lastWidgetLyric: String = ""
    private var lastWidgetPlaying: Boolean? = null
    private var lastWidgetThumb: String? = null
    private var lastWidgetTheme: String = ""

    private var statTrackedEntry: MediaEntry? = null
    private var statAccumulatedMs: Long = 0L
    private var statSessionTotalMs: Long = 0L
    private var statPlayCounted: Boolean = false
    private val queueOpMutex = Mutex()
    private val playGeneration = AtomicLong(0L)

    private var boundAudioSessionId: Int = 0
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    private val _state = MutableStateFlow(
        PlayerUiState(eqBands = defaultFallbackEqBands())
    )
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMsFlow: StateFlow<Long> = _positionMs.asStateFlow()

    private val _visualizerBars = MutableStateFlow(List(14) { 0.08f })
    val visualizerBars: StateFlow<List<Float>> = _visualizerBars.asStateFlow()

    private val _playerInstance = MutableStateFlow<Player?>(null)
    val playerInstance: StateFlow<Player?> = _playerInstance.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncStateFromPlayer(player)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            mediaController?.let { persistCurrentPosition(it, _positionMs.value) }
            flushPlayStats()
            val sleepNow = sleepAfterTrack &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
            if (sleepNow) {
                invalidatePendingPlaybackAndFlows()
                mediaController?.pause()
                sleepAfterTrack = false
                mediaController?.let { syncStateFromPlayer(it) } ?: run {
                    _state.update { it.copy(sleepAfterTrack = false, isPlaying = false, waveLoading = false) }
                }
            }
            lastPlayerError = null
            lastTransitionEntryId = mediaItem?.mediaId
            crossfadeTriggeredForEntryId = null
            ensureAudioEffectsAttached()

            val controller = mediaController
            val currentId = mediaItem?.mediaId
            val curEntry = resolveActiveEntry(controller, currentId)
            curEntry?.let { entry ->
                statTrackedEntry = entry
                statAccumulatedMs = 0L
                statSessionTotalMs = 0L
                statPlayCounted = false
                MetadataJsonParser.extractYouTubeVideoId(entry.sourceUrl)?.let { playedPotokIds.add(it) }
                PlaybackService.activeService?.updateAudioContentType(entry.isAudioOnly)
                if (!entry.isRemoteStream && entry.isAudioOnly) {
                    scope.launch { settingsRepository?.setLastPlayedEntryId(entry.id) }
                }
            }
            lazyResolveJob?.cancel()
            lazyResolveJob = null
            if (curEntry != null && curEntry.isRemoteStream && curEntry.streamUrl.isNullOrBlank() && curEntry.filePath.isBlank() && streamResolver != null) {
                val resume = !sleepNow && controller?.playWhenReady == true
                controller?.pause()
                resolveCurrentLazyEntry(curEntry, resumeAfterResolve = resume)
            } else if (controller != null && streamResolver != null) {
                val nextIdx = controller.nextMediaItemIndex
                val nextEntry = if (nextIdx != C.INDEX_UNSET) playlistEntries.getOrNull(nextIdx) else null
                if (nextEntry != null && nextEntry.isRemoteStream && nextEntry.streamUrl.isNullOrBlank() && nextEntry.filePath.isBlank()) {
                    lazyResolveJob = scope.launch {
                        val resolved = streamResolver.invoke(nextEntry) ?: return@launch
                        val built = buildMediaItem(resolved, loadEmbeddedArtwork = false)
                        withContext(Dispatchers.Main.immediate) {
                            queueOpMutex.withLock {
                                val mc = mediaController ?: return@withLock
                                val liveNext = mc.nextMediaItemIndex
                                if (liveNext != C.INDEX_UNSET &&
                                    liveNext in playlistEntries.indices &&
                                    liveNext < mc.mediaItemCount &&
                                    playlistEntries[liveNext].id == nextEntry.id &&
                                    playlistEntries[liveNext].streamUrl.isNullOrBlank()
                                ) {
                                    playlistEntries[liveNext] = resolved
                                    mc.replaceMediaItem(liveNext, built)
                                }
                            }
                        }
                    }
                }
            }
            val incomingId = mediaItem?.mediaId
            val isCrossfadeIncoming = crossfadeSecondsConfig > 0 &&
                curEntry?.isAudioOnly == true &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    (incomingId != null && incomingId == crossfadeIncomingEntryId))
            crossfadeIncomingEntryId = null
            if (isCrossfadeIncoming) {
                triggerFadeIn(crossfadeSecondsConfig)
            } else {
                restoreFullVolume()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                startPositionTicker()
            } else {
                positionTickerJob?.cancel()
                positionTickerJob = null
                _visualizerBars.value = List(14) { 0.08f }
                mediaController?.let {
                    if (it.playbackState != Player.STATE_ENDED) {
                        persistCurrentPosition(it)
                    }
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                mediaController?.let { persistCurrentPosition(it, explicitPosMs = 0L) }
            }
            if (sleepAfterTrack && playbackState == Player.STATE_ENDED) {
                sleepAfterTrack = false
                invalidatePendingPlaybackAndFlows()
                mediaController?.pause()
                mediaController?.let { syncStateFromPlayer(it) } ?: run {
                    _state.value = _state.value.copy(sleepAfterTrack = false, isPlaying = false, waveLoading = false)
                }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            mediaController?.let { syncStateFromPlayer(it) }
        }

        override fun onPlayerError(error: PlaybackException) {
            val active = _state.value.currentEntry
            val isUnresolvedLazyRemote = active != null &&
                active.isRemoteStream &&
                active.streamUrl.isNullOrBlank() &&
                active.filePath.isBlank() &&
                lazyResolveJob?.isActive == true
            if (isUnresolvedLazyRemote) {
                return
            }
            flushPlayStats()
            PlaybackService.activeService?.stopOutgoingCrossfade()
            restoreFullVolume()
            val msg = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.errorCodeName
            lastPlayerError = msg
            _state.value = _state.value.copy(
                isPlaying = false,
                playerError = msg,
            )
        }
    }

    init {
        scope.launch {
            settingsRepository?.settingsFlow?.first()?.let { s ->
                crossfadeSecondsConfig = s.crossfadeSeconds
                autoMixWaveEnabled = s.autoMixWave
                normalizeVolumeEnabled = s.normalizeVolume
                loudnessGainMb = s.loudnessGainMb.coerceIn(0, 1500)
                widgetThemeMode = s.widgetTheme
                val matchedEq = EqPresetMode.entries.firstOrNull { it.label == s.eqPresetName }
                if (matchedEq != null && s.eqCustomBandsDb.isEmpty()) {
                    eqPreset = matchedEq
                    isCustomEq = false
                } else if (s.eqCustomBandsDb.isNotEmpty()) {
                    isCustomEq = true
                    s.eqCustomBandsDb.forEachIndexed { idx, v -> customBandLevelsMb[idx] = v }
                }
                val bound = boundAudioSessionId
                if (bound != 0) {
                    boundAudioSessionId = 0
                    attachEffectsForSession(bound)
                } else {
                    mediaController?.let { syncStateFromPlayer(it) } ?: run {
                        val (bands, minMb, maxMb) = snapshotEqBands()
                        _state.value = _state.value.copy(
                            crossfadeSeconds = crossfadeSecondsConfig,
                            autoMixWave = autoMixWaveEnabled,
                            normalizeVolume = normalizeVolumeEnabled,
                            loudnessGainMb = loudnessGainMb,
                            eqPreset = eqPreset,
                            isCustomEq = isCustomEq,
                            eqBands = bands,
                            eqBandMinMb = minMb,
                            eqBandMaxMb = maxMb,
                        )
                    }
                }
            }
        }
        scope.launch {
            PlaybackService.activeExoPlayer.collect { exo ->
                if (exo == null) {
                    releaseAudioEffects()
                }
            }
        }
        scope.launch {
            PlaybackService.audioSessionId.collect { sid ->
                if (sid != 0 && sid != C.AUDIO_SESSION_ID_UNSET) {
                    attachEffectsForSession(sid)
                } else {
                    releaseAudioEffects()
                }
            }
        }
    }

    private fun ensureConnected(onReady: (Player?) -> Unit) {
        mediaController?.let { existing ->
            onReady(existing)
            return
        }

        val existingFuture = controllerFuture
        if (existingFuture != null) {
            existingFuture.addListener(
                { onReady(runCatching { existingFuture.get() }.getOrNull()) },
                ContextCompat.getMainExecutor(context),
            )
            return
        }

        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (mediaController === controller) {
                        positionTickerJob?.cancel()
                        positionTickerJob = null
                        lazyResolveJob?.cancel()
                        lazyResolveJob = null
                        mediaController = null
                        _playerInstance.value = null
                        controllerFuture = null
                        _state.update { it.copy(isPlaying = false) }
                        pushWidgetUpdateIfNeeded(0L)
                    }
                }
            })
            .buildAsync()
        controllerFuture = future
        future.addListener(
            {
                val controller = runCatching { future.get() }.getOrNull()
                if (controller == null) {
                    if (controllerFuture === future) {
                        controllerFuture = null
                    }
                    onReady(null)
                    return@addListener
                }
                mediaController = controller
                _playerInstance.value = controller
                controller.addListener(playerListener)
                syncStateFromPlayer(controller)
                if (controller.isPlaying) {
                    startPositionTicker()
                }
                onReady(controller)
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    private suspend fun buildMediaItem(
        entry: MediaEntry,
        preferredSubPath: String? = null,
        loadEmbeddedArtwork: Boolean = true,
    ): MediaItem = withContext(Dispatchers.IO) {
        // Keep stream headers and secondary audio URL strictly process-private (never exported in MediaMetadata.extras).
        PlaybackService.registerPrivateStreamConfig(entry.id, entry)
        val artworkBytes: ByteArray? = if (loadEmbeddedArtwork) {
            runCatching {
                val thumb = entry.thumbnailUrl.orEmpty()
                if (thumb.startsWith("file://", ignoreCase = true)) {
                    Uri.parse(thumb).path?.let(::File)?.takeIf { it.isFile && it.length() in 256L..512_000L }?.readBytes()
                } else if (!entry.isRemoteStream && entry.filePath.isNotBlank()) {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(entry.filePath)
                        mmr.embeddedPicture?.takeIf { it.size <= 512_000 }
                    } finally {
                        runCatching { mmr.release() }
                    }
                } else null
            }.getOrNull()
        } else null

        val metadata = MediaMetadata.Builder()
            .setTitle(entry.title)
            .setArtist(entry.artist.ifBlank { entry.qualityLabel })
            .setAlbumTitle(entry.album)
            .apply {
                entry.thumbnailUrl?.takeIf { it.isNotBlank() }?.let { thumb ->
                    setArtworkUri(Uri.parse(thumb))
                }
                if (artworkBytes != null) {
                    setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                }
            }
            .build()

        val mediaUri = entry.streamUrl?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            ?: entry.filePath.takeIf { it.isNotBlank() }?.let { Uri.fromFile(File(it)) }
            ?: Uri.EMPTY

        val builder = MediaItem.Builder()
            .setMediaId(entry.id)
            .setUri(mediaUri)
            .setMediaMetadata(metadata)

        val subConfigs = PlaybackService.buildSubtitleConfigurations(entry, preferredPath = preferredSubPath)
        if (subConfigs.isNotEmpty()) {
            builder.setSubtitleConfigurations(subConfigs)
        }
        builder.build()
    }

    fun playPlaylist(entries: List<MediaEntry>, startIndex: Int) {
        scope.launch { awaitPlayPlaylist(entries, startIndex) }
    }

    suspend fun awaitPlayPlaylist(
        entries: List<MediaEntry>,
        startIndex: Int,
        expectedGeneration: Long? = null,
    ) = withContext(Dispatchers.Main.immediate) {
        if (entries.isEmpty() || startIndex !in entries.indices) return@withContext
        val myGen = if (expectedGeneration != null) {
            if (!playGeneration.compareAndSet(expectedGeneration, expectedGeneration + 1)) {
                return@withContext
            }
            expectedGeneration + 1
        } else {
            playGeneration.incrementAndGet()
        }
        playPlaylistJob?.cancel()
        val controller = awaitConnectedController() ?: return@withContext
        if (myGen != playGeneration.get()) return@withContext
        val job = scope.launch(Dispatchers.Main.immediate) {
            queueOpMutex.withLock {
                if (myGen != playGeneration.get()) return@withLock
                val working = entries.toMutableList()
                val rawStart = working[startIndex]
                if (rawStart.isRemoteStream && rawStart.streamUrl.isNullOrBlank() && rawStart.filePath.isBlank() && streamResolver != null) {
                    val resolved = streamResolver.invoke(rawStart)
                    if (myGen != playGeneration.get()) return@withLock
                    if (resolved == null) {
                        lastPlayerError = "Не удалось получить аудиопоток «${rawStart.title}»"
                        syncStateFromPlayer(controller)
                        return@withLock
                    }
                    working[startIndex] = resolved
                }
                val mediaItems = working.mapIndexed { idx, item ->
                    buildMediaItem(item, loadEmbeddedArtwork = idx == startIndex)
                }
                if (myGen != playGeneration.get()) return@withLock
                playlistEntries = working
                val startEntry = working[startIndex]
                val resumePos = if (!startEntry.isRemoteStream &&
                    startEntry.durationSeconds >= 60 &&
                    startEntry.lastPositionMs in 5000L until ((startEntry.durationSeconds * 1000L) - 8000L)
                ) {
                    startEntry.lastPositionMs
                } else {
                    0L
                }
                flushPlayStats()
                persistCurrentPosition(controller)
                PlaybackService.activeService?.stopOutgoingCrossfade()
                crossfadeTriggeredForEntryId = null
                crossfadeIncomingEntryId = null
                PlaybackService.activeService?.updateAudioContentType(startEntry.isAudioOnly)
                loadSubtitlesForEntry(startEntry)
                lastPlayerError = null
                controller.setMediaItems(mediaItems, startIndex, resumePos)
                applySubtitleVisibility(controller, subtitlesEnabled)
                controller.prepare()
                restoreFullVolume()
                controller.play()
                syncStateFromPlayer(controller)
                ensureAudioEffectsAttached()
                statTrackedEntry = startEntry
                statAccumulatedMs = 0L
                statSessionTotalMs = 0L
                statPlayCounted = false
                if (!startEntry.isRemoteStream && startEntry.isAudioOnly) {
                    settingsRepository?.setLastPlayedEntryId(startEntry.id)
                }
            }
        }
        playPlaylistJob = job
        job.join()
    }

    private suspend fun awaitConnectedController(): Player? = withContext(Dispatchers.Main.immediate) {
        mediaController?.let { return@withContext it }
        val deferred = CompletableDeferred<Player?>()
        ensureConnected { mc -> deferred.complete(mc) }
        kotlinx.coroutines.withTimeoutOrNull(8_000L) { deferred.await() }
    }

    internal fun attachPlayerForTest(player: Player, initialEntries: List<MediaEntry> = emptyList()) {
        mediaController = player
        playlistEntries = initialEntries.toMutableList()
        _playerInstance.value = player
        player.addListener(playerListener)
        syncStateFromPlayer(player)
    }

    private fun invalidatePendingPlaybackAndFlows() {
        playGeneration.incrementAndGet()
        lazyResolveJob?.cancel()
        lazyResolveJob = null
        waveJob?.cancel()
        waveJob = null
        playPlaylistJob?.cancel()
        playPlaylistJob = null
        waveLoadingFlag = false
    }

    private fun resolveCurrentLazyEntry(curEntry: MediaEntry, resumeAfterResolve: Boolean) {
        val resolver = streamResolver ?: return
        val generation = playGeneration.get()
        lazyResolveJob?.cancel()
        lazyResolveJob = scope.launch(Dispatchers.Main.immediate) {
            val resolved = resolver.invoke(curEntry)
            if (!isActive || generation != playGeneration.get()) return@launch
            if (resolved == null) {
                lastPlayerError = "Не удалось загрузить поток трека «${curEntry.title}»"
                mediaController?.let { syncStateFromPlayer(it) } ?: run {
                    _state.value = _state.value.copy(playerError = lastPlayerError, isPlaying = false)
                }
                return@launch
            }
            val built = mediaItemBuilderForTest?.invoke(resolved)
                ?: buildMediaItem(resolved, loadEmbeddedArtwork = true)
            queueOpMutex.withLock {
                val mc = mediaController ?: return@withLock
                if (!isActive || generation != playGeneration.get()) return@withLock
                val liveIdx = mc.currentMediaItemIndex
                val targetIdx = when {
                    liveIdx in playlistEntries.indices && playlistEntries[liveIdx].id == curEntry.id -> liveIdx
                    else -> return@withLock
                }
                if (targetIdx < mc.mediaItemCount) {
                    lastPlayerError = null
                    playlistEntries[targetIdx] = resolved
                    mc.replaceMediaItem(targetIdx, built)
                    mc.prepare()
                    if (resumeAfterResolve && generation == playGeneration.get()) mc.play()
                    syncStateFromPlayer(mc)
                }
            }
        }
    }

    fun playRemoteStream(entry: MediaEntry) {
        if (entry.streamUrl.isNullOrBlank()) return
        playPlaylist(listOf(entry), 0)
    }

    fun playNext(entry: MediaEntry) {
        val controller = mediaController
        if (controller == null || controller.mediaItemCount == 0 || playlistEntries.isEmpty()) {
            playPlaylist(listOf(entry), 0)
            return
        }
        scope.launch {
            queueOpMutex.withLock {
                val mediaItem = buildMediaItem(entry)
                val mc = mediaController
                if (mc == null || mc.mediaItemCount == 0 || playlistEntries.isEmpty()) {
                    return@withLock
                }
                val maxCount = minOf(playlistEntries.size, mc.mediaItemCount)
                val curIdx = mc.currentMediaItemIndex.takeIf { it in 0 until maxCount } ?: 0
                val insertIdx = (curIdx + 1).coerceIn(0, maxCount)
                playlistEntries.add(insertIdx, entry)
                mc.addMediaItem(insertIdx, mediaItem)
                syncStateFromPlayer(mc)
            }
        }
    }

    fun enqueueToEnd(entry: MediaEntry) {
        val controller = mediaController
        if (controller == null || controller.mediaItemCount == 0 || playlistEntries.isEmpty()) {
            playPlaylist(listOf(entry), 0)
            return
        }
        scope.launch {
            queueOpMutex.withLock {
                val mediaItem = buildMediaItem(entry)
                val mc = mediaController
                if (mc == null || mc.mediaItemCount == 0 || playlistEntries.isEmpty()) {
                    return@withLock
                }
                playlistEntries.add(entry)
                mc.addMediaItem(mediaItem)
                syncStateFromPlayer(mc)
            }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        scope.launch(Dispatchers.Main.immediate) {
            queueOpMutex.withLock {
                val controller = mediaController ?: return@withLock
                if (fromIndex !in playlistEntries.indices || toIndex !in playlistEntries.indices) return@withLock
                val item = playlistEntries.removeAt(fromIndex)
                playlistEntries.add(toIndex, item)
                if (fromIndex < controller.mediaItemCount && toIndex < controller.mediaItemCount) {
                    controller.moveMediaItem(fromIndex, toIndex)
                }
                syncStateFromPlayer(controller)
            }
        }
    }

    fun removeQueueItem(index: Int) {
        scope.launch(Dispatchers.Main.immediate) {
            var shouldClearAll = false
            queueOpMutex.withLock {
                val controller = mediaController ?: return@withLock
                if (index !in playlistEntries.indices) return@withLock
                if (playlistEntries.size == 1) {
                    shouldClearAll = true
                    return@withLock
                }
                playlistEntries.removeAt(index)
                if (index < controller.mediaItemCount) {
                    controller.removeMediaItem(index)
                }
                syncStateFromPlayer(controller)
            }
            if (shouldClearAll) {
                stopAndClear()
            }
        }
    }

    fun updateMovedPaths(movedMap: Map<String, String>) {
        if (movedMap.isEmpty()) return
        scope.launch(Dispatchers.Main.immediate) {
            queueOpMutex.withLock {
                val updatedIndices = mutableListOf<Pair<Int, MediaEntry>>()
                for (i in playlistEntries.indices) {
                    val old = playlistEntries[i]
                    val newPath = movedMap[old.filePath] ?: continue
                    val newFile = File(newPath)
                    val newLrc = LyricsClient.lrcSidecarForAudio(newFile).takeIf { it.isFile }?.absolutePath ?: old.lyricsPath
                    val updated = old.copy(filePath = newPath, fileName = newFile.name, lyricsPath = newLrc)
                    playlistEntries[i] = updated
                    if (statTrackedEntry?.id == old.id && statTrackedEntry?.filePath == old.filePath) {
                        statTrackedEntry = updated
                    }
                    updatedIndices.add(i to updated)
                }
                val mc = mediaController
                if (mc != null && updatedIndices.isNotEmpty()) {
                    for ((idx, entry) in updatedIndices) {
                        val built = buildMediaItem(entry)
                        val curMc = mediaController ?: break
                        if (idx in playlistEntries.indices &&
                            playlistEntries[idx].id == entry.id &&
                            idx < curMc.mediaItemCount
                        ) {
                            if (idx != curMc.currentMediaItemIndex) {
                                curMc.replaceMediaItem(idx, built)
                            } else {
                                val wasPlaying = curMc.isPlaying
                                val curPos = curMc.currentPosition.coerceAtLeast(0L)
                                val wasEnded = curMc.playbackState == Player.STATE_ENDED
                                curMc.replaceMediaItem(idx, built)
                                curMc.seekTo(idx, if (wasEnded) 0L else curPos)
                                if (curMc.playbackState == Player.STATE_IDLE) {
                                    curMc.prepare()
                                }
                                if (wasPlaying) {
                                    curMc.play()
                                }
                            }
                        }
                    }
                    syncStateFromPlayer(mc)
                } else if (updatedIndices.isNotEmpty()) {
                    val curId = _state.value.currentEntry?.id
                    val updatedCur = curId?.let { id -> playlistEntries.firstOrNull { it.id == id } }
                    _state.update {
                        it.copy(
                            currentEntry = updatedCur ?: it.currentEntry,
                            queueEntries = playlistEntries.toList(),
                        )
                    }
                }
            }
        }
    }

    fun removeEntryById(entryId: String) {
        scope.launch(Dispatchers.Main.immediate) {
            var shouldClearAll = false
            queueOpMutex.withLock {
                val controller = mediaController
                val matchingIndices = playlistEntries.indices.filter { playlistEntries[it].id == entryId }
                if (matchingIndices.isEmpty()) return@withLock
                if (matchingIndices.size >= playlistEntries.size) {
                    shouldClearAll = true
                    return@withLock
                }
                for (idx in matchingIndices.asReversed()) {
                    playlistEntries.removeAt(idx)
                    if (controller != null && idx < controller.mediaItemCount) {
                        controller.removeMediaItem(idx)
                    }
                }
                if (controller != null) {
                    syncStateFromPlayer(controller)
                }
            }
            if (shouldClearAll) {
                stopAndClear()
            }
        }
    }

    fun refreshEntryMetadata(updated: MediaEntry) {
        scope.launch(Dispatchers.Main.immediate) {
            queueOpMutex.withLock {
                val matched = mutableListOf<Int>()
                var lyricsChangedForActive = false
                val activeId = _state.value.currentEntry?.id
                for (i in playlistEntries.indices) {
                    if (playlistEntries[i].id == updated.id) {
                        val oldLyricsPath = playlistEntries[i].lyricsPath
                        if (updated.id == activeId &&
                            (updated.lyricsPath != oldLyricsPath ||
                                (currentSubtitleCues.isEmpty() && !updated.lyricsPath.isNullOrBlank()))
                        ) {
                            lyricsChangedForActive = true
                        }
                        playlistEntries[i] = updated
                        matched.add(i)
                    }
                }
                if (statTrackedEntry?.id == updated.id) {
                    statTrackedEntry = updated
                }
                val mc = mediaController
                if (mc != null && matched.isNotEmpty()) {
                    for (idx in matched) {
                        if (idx < mc.mediaItemCount && idx != mc.currentMediaItemIndex) {
                            mc.replaceMediaItem(idx, buildMediaItem(updated, loadEmbeddedArtwork = false))
                        }
                    }
                    syncStateFromPlayer(mc)
                } else if (_state.value.currentEntry?.id == updated.id) {
                    _state.update { it.copy(currentEntry = updated, queueEntries = playlistEntries.toList()) }
                    pushWidgetUpdateIfNeeded(_positionMs.value)
                }
                if (lyricsChangedForActive) {
                    loadedSubtitleEntryId = null
                    loadSubtitlesForEntry(updated)
                }
            }
        }
    }

    fun playQueueItemAt(index: Int) {
        val controller = mediaController ?: return
        if (index !in playlistEntries.indices) return
        val target = playlistEntries[index]
        if (target.isRemoteStream && target.streamUrl.isNullOrBlank() && target.filePath.isBlank() && streamResolver != null) {
            val myGen = playGeneration.incrementAndGet()
            lazyResolveJob?.cancel()
            lazyResolveJob = scope.launch(Dispatchers.Main.immediate) {
                val resolved = streamResolver.invoke(target)
                if (myGen != playGeneration.get()) return@launch
                if (resolved == null) {
                    lastPlayerError = "Не удалось загрузить поток трека «${target.title}»"
                    mediaController?.let { syncStateFromPlayer(it) }
                    return@launch
                }
                val builtItem = buildMediaItem(resolved, loadEmbeddedArtwork = true)
                queueOpMutex.withLock {
                    if (myGen != playGeneration.get()) return@withLock
                    val curMc = mediaController ?: return@withLock
                    val curIdx = if (index in playlistEntries.indices && playlistEntries[index].id == target.id) {
                        index
                    } else {
                        playlistEntries.indexOfFirst { it.id == target.id }
                    }
                    if (curIdx !in playlistEntries.indices || curIdx >= curMc.mediaItemCount) return@withLock
                    lastPlayerError = null
                    playlistEntries[curIdx] = resolved
                    curMc.replaceMediaItem(curIdx, builtItem)
                    flushPlayStats()
                    PlaybackService.activeService?.stopOutgoingCrossfade()
                    PlaybackService.activeService?.updateAudioContentType(resolved.isAudioOnly)
                    crossfadeIncomingEntryId = null
                    restoreFullVolume()
                    curMc.seekTo(curIdx, 0L)
                    curMc.prepare()
                    curMc.play()
                    syncStateFromPlayer(curMc)
                }
            }
        } else {
            scope.launch(Dispatchers.Main.immediate) {
                queueOpMutex.withLock {
                    val curMc = mediaController ?: return@withLock
                    if (index !in playlistEntries.indices || index >= curMc.mediaItemCount) return@withLock
                    flushPlayStats()
                    PlaybackService.activeService?.stopOutgoingCrossfade()
                    PlaybackService.activeService?.updateAudioContentType(playlistEntries[index].isAudioOnly)
                    crossfadeIncomingEntryId = null
                    restoreFullVolume()
                    curMc.seekTo(index, 0L)
                    curMc.play()
                    syncStateFromPlayer(curMc)
                }
            }
        }
    }

    fun clearUpcomingQueue() {
        scope.launch(Dispatchers.Main.immediate) {
            queueOpMutex.withLock {
                val controller = mediaController ?: return@withLock
                val cur = controller.currentMediaItemIndex
                if (cur < 0 || cur + 1 >= playlistEntries.size) return@withLock
                while (playlistEntries.size > cur + 1) {
                    playlistEntries.removeAt(playlistEntries.lastIndex)
                }
                if (controller.mediaItemCount > cur + 1) {
                    controller.removeMediaItems(cur + 1, controller.mediaItemCount)
                }
                syncStateFromPlayer(controller)
            }
        }
    }

    fun updateSettings(
        crossfadeSec: Int,
        waveEnabled: Boolean,
        normalizeVol: Boolean = normalizeVolumeEnabled,
        widgetTheme: String = widgetThemeMode,
    ) {
        crossfadeSecondsConfig = crossfadeSec.coerceIn(0, 8)
        autoMixWaveEnabled = waveEnabled
        normalizeVolumeEnabled = normalizeVol
        widgetThemeMode = widgetTheme
        if (crossfadeSecondsConfig == 0) restoreFullVolume()
        applyLoudnessGain(effectiveLoudnessMb())
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            _state.value = _state.value.copy(
                crossfadeSeconds = crossfadeSecondsConfig,
                autoMixWave = autoMixWaveEnabled,
                normalizeVolume = normalizeVolumeEnabled,
            )
            pushWidgetUpdateIfNeeded(_positionMs.value)
        }
    }

    fun setPotokMood(mood: String) {
        activePotokMood = mood.trim()
        _state.value = _state.value.copy(activePotokMood = activePotokMood)
    }

    fun launchPotokFlow(moodQuery: String = activePotokMood) {
        val nextMood = moodQuery.trim()
        if (waveJob?.isActive == true) {
            if (nextMood == activePotokMood) return
            waveJob?.cancel()
        }
        val myGen = playGeneration.get()
        activePotokMood = nextMood
        waveLoadingFlag = true
        _state.value = _state.value.copy(waveLoading = true, activePotokMood = activePotokMood)
        waveJob = scope.launch {
            try {
                val seed = _state.value.currentEntry?.takeIf { it.isAudioOnly }
                val fetched = try {
                    when {
                        potokFetcher != null -> potokFetcher.invoke(seed, activePotokMood, playedPotokIds.toSet())
                        waveFetcher != null && seed != null -> waveFetcher.invoke(seed)
                        else -> emptyList()
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    emptyList()
                }
                if (!isActive || myGen != playGeneration.get()) return@launch
                if (fetched.isNotEmpty()) {
                    fetched.forEach { entry ->
                        MetadataJsonParser.extractYouTubeVideoId(entry.sourceUrl)?.let { playedPotokIds.add(it) }
                    }
                    awaitPlayPlaylist(fetched, 0, expectedGeneration = myGen)
                } else {
                    lastPlayerError = "Не удалось подобрать треки для Потока"
                }
            } finally {
                if (waveJob === coroutineContext[Job]) {
                    waveJob = null
                    waveLoadingFlag = false
                    mediaController?.let { syncStateFromPlayer(it) } ?: run {
                        _state.value = _state.value.copy(
                            waveLoading = false,
                            playerError = lastPlayerError,
                        )
                    }
                }
            }
        }
    }

    fun requestMoreWaveTracks(autoAdvance: Boolean = false) {
        val seed = _state.value.currentEntry ?: playlistEntries.lastOrNull()
        val hasFetcher = potokFetcher != null || (waveFetcher != null && seed != null)
        if (!hasFetcher) return
        if (waveJob?.isActive == true) return
        val myGen = playGeneration.get()
        waveLoadingFlag = true
        _state.value = _state.value.copy(waveLoading = true)
        waveJob = scope.launch {
            val fetched = try {
                if (potokFetcher != null) {
                    potokFetcher.invoke(seed, activePotokMood, playedPotokIds.toSet())
                } else if (waveFetcher != null && seed != null) {
                    waveFetcher.invoke(seed)
                } else {
                    emptyList()
                }
            } catch (ce: CancellationException) {
                waveLoadingFlag = false
                _state.value = _state.value.copy(waveLoading = false)
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
            val builtPairs = if (fetched.isNotEmpty()) {
                fetched.map { it to buildMediaItem(it) }
            } else {
                emptyList()
            }
            queueOpMutex.withLock {
                if (myGen != playGeneration.get()) {
                    if (waveJob === coroutineContext[Job]) {
                        waveLoadingFlag = false
                        _state.value = _state.value.copy(waveLoading = false)
                    }
                    return@withLock
                }
                val existingIds = playlistEntries.map { it.id }.toMutableSet()
                val toAddPairs = builtPairs.filter { existingIds.add(it.first.id) }
                toAddPairs.forEach { (entry, _) ->
                    MetadataJsonParser.extractYouTubeVideoId(entry.sourceUrl)?.let { playedPotokIds.add(it) }
                }
                val mc = mediaController
                if (toAddPairs.isNotEmpty() && mc != null) {
                    playlistEntries.addAll(toAddPairs.map { it.first })
                    mc.addMediaItems(toAddPairs.map { it.second })
                    if (autoAdvance && mc.hasNextMediaItem()) {
                        mc.seekToNextMediaItem()
                        mc.play()
                    }
                }
                if (waveJob === coroutineContext[Job]) {
                    waveLoadingFlag = false
                }
                mc?.let { syncStateFromPlayer(it) } ?: run {
                    _state.value = _state.value.copy(waveLoading = waveLoadingFlag)
                }
            }
        }
    }

    fun prepareLyricsEditorOpen(entry: MediaEntry): LyricsEditorOpenSnapshot? {
        val st = _state.value
        if (st.lyricsEntryId != entry.id || st.lyricsLoading) return null
        val fallback = st.lyricsRawText ?: if (st.lyricsSynced) {
            st.subtitleCues.joinToString("\n") { "${LyricsClient.formatLrcTimestamp(it.startMs)} ${it.text}" }
        } else {
            st.subtitleCues.joinToString("\n") { it.text }
        }
        val initial = lyricsDrafts[entry.id] ?: fallback
        return LyricsEditorOpenSnapshot(
            entry = entry,
            initialText = initial,
            expectedRevision = st.lyricsRevision,
        )
    }

    fun rememberLyricsDraft(entryId: String, text: String) {
        lyricsDrafts[entryId] = text
        _state.update { it.copy(lyricsDrafts = lyricsDrafts.toMap()) }
    }

    fun clearLyricsDraft(entryId: String) {
        if (lyricsDrafts.remove(entryId) != null) {
            _state.update { it.copy(lyricsDrafts = lyricsDrafts.toMap()) }
        }
    }

    fun saveManualLyrics(
        rawText: String,
        targetEntry: MediaEntry? = _state.value.currentEntry,
        expectedRevision: String? = null,
        onDone: (Boolean, String) -> Unit,
    ) {
        val entry = targetEntry
        if (entry == null || entry.isRemoteStream || entry.filePath.isBlank()) {
            onDone(false, "Сохранение .lrc доступно только для скачанных треков")
            return
        }
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    libraryRepository.saveLyricsForEntry(
                        entryId = entry.id,
                        rawText = rawText,
                        replace = true,
                        expectedRevision = expectedRevision,
                    )
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                }
            }
            res.onSuccess { updatedEntry ->
                lyricsDrafts.remove(entry.id)
                val saved = File(requireNotNull(updatedEntry.lyricsPath))
                for (i in playlistEntries.indices) {
                    if (playlistEntries[i].id == entry.id) {
                        playlistEntries[i] = updatedEntry
                    }
                }
                if (_state.value.currentEntry?.id == entry.id) {
                    loadedSubtitleEntryId = null
                    loadSubtitlesForEntry(updatedEntry)
                    mediaController?.let { syncStateFromPlayer(it) }
                } else {
                    _state.update { it.copy(lyricsDrafts = lyricsDrafts.toMap()) }
                }
                onDone(true, "Текст сохранён: ${saved.name}")
            }.onFailure { err ->
                // Preserve draft on conflict or write failure so user never loses edits.
                lyricsDrafts[entry.id] = rawText
                _state.update { it.copy(lyricsDrafts = lyricsDrafts.toMap()) }
                if (err is LyricsConflictException && _state.value.currentEntry?.id == entry.id) {
                    val liveEntry = libraryRepository.entries.value.firstOrNull { it.id == entry.id } ?: entry
                    loadedSubtitleEntryId = null
                    loadSubtitlesForEntry(liveEntry)
                }
                onDone(false, err.message ?: "Ошибка сохранения .lrc")
            }
        }
    }

    private fun restoreFullVolume() {
        fadeInJob?.cancel()
        runCatching { PlaybackService.activeExoPlayer.value?.volume = if (isMutedFlag) 0f else 1.0f }
    }

    private fun effectiveLoudnessMb(): Int =
        (loudnessGainMb + if (normalizeVolumeEnabled) 550 else 0).coerceIn(0, 1500)

    private fun triggerFadeIn(fadeSec: Int) {
        fadeInJob?.cancel()
        val fadeMs = (fadeSec.coerceIn(1, 8) * 1000L).coerceAtLeast(400L)
        fadeInJob = scope.launch {
            val startAt = System.currentTimeMillis()
            while (isActive) {
                val frac = ((System.currentTimeMillis() - startAt).toFloat() / fadeMs.toFloat()).coerceIn(0f, 1f)
                val targetVol = if (isMutedFlag) 0f else (0.08f + 0.92f * frac)
                runCatching { PlaybackService.activeExoPlayer.value?.volume = targetVol }
                if (frac >= 1f) break
                delay(40L)
            }
        }
    }

    fun toggleMute() {
        isMutedFlag = !isMutedFlag
        if (isMutedFlag) {
            PlaybackService.activeService?.stopOutgoingCrossfade()
        }
        restoreFullVolume()
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            _state.value = _state.value.copy(isMuted = isMutedFlag)
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        val controller = mediaController ?: return
        controller.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 2.5f))
        syncStateFromPlayer(controller)
    }

    fun selectSubtitleFile(path: String) {
        val entry = _state.value.currentEntry ?: return
        selectedSubtitlePath = path
        subtitlesEnabled = true
        mediaController?.let { mc ->
            applySubtitleVisibility(mc, true)
            for (group in mc.currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_TEXT) {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        if (fmt.id == path || fmt.label == File(path).name) {
                            mc.trackSelectionParameters = mc.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(tIdx)))
                                .build()
                            break
                        }
                    }
                }
            }
        }
        subtitleLoadJob?.cancel()
        subtitleLoadJob = scope.launch {
            val cues = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(path)
                    if (f.isFile) SubtitleParser.parse(f.readText(Charsets.UTF_8)) else emptyList()
                }.getOrDefault(emptyList())
            }
            if (_state.value.currentEntry?.id == entry.id) {
                currentSubtitleCues = cues
                mediaController?.let { syncStateFromPlayer(it) } ?: run {
                    _state.value = _state.value.copy(subtitleCues = cues, selectedSubtitlePath = path)
                }
            }
        }
    }

    fun togglePlayPause() {
        val controller = mediaController ?: run {
            val curId = _state.value.currentEntry?.id
            if (playlistEntries.isNotEmpty()) {
                val idx = playlistEntries.indexOfFirst { it.id == curId }.takeIf { it >= 0 } ?: 0
                playPlaylist(playlistEntries.toList(), idx)
            } else if (_state.value.currentEntry != null) {
                _state.update { it.copy(currentEntry = null, isPlaying = false) }
            }
            return
        }
        PlaybackService.activeService?.stopOutgoingCrossfade()
        restoreFullVolume()
        if (controller.isPlaying || controller.playWhenReady) {
            invalidatePendingPlaybackAndFlows()
            flushPlayStats()
            persistCurrentPosition(controller)
            controller.pause()
            syncStateFromPlayer(controller)
        } else {
            val curEntry = resolveActiveEntry(controller, controller.currentMediaItem?.mediaId)
            if (curEntry != null && curEntry.isRemoteStream && curEntry.streamUrl.isNullOrBlank() &&
                curEntry.filePath.isBlank() && streamResolver != null
            ) {
                if (lazyResolveJob?.isActive != true) {
                    lastPlayerError = null
                    playGeneration.incrementAndGet()
                    resolveCurrentLazyEntry(curEntry, resumeAfterResolve = true)
                }
                return
            }
            when (controller.playbackState) {
                Player.STATE_IDLE -> controller.prepare()
                Player.STATE_ENDED -> {
                    if (controller.mediaItemCount > 1) controller.seekTo(0, 0L)
                    else controller.seekTo(0L)
                }
            }
            controller.play()
        }
    }

    fun seekTo(positionMs: Long) {
        val controller = mediaController ?: return
        PlaybackService.activeService?.stopOutgoingCrossfade()
        restoreFullVolume()
        val clamped = positionMs.coerceAtLeast(0L)
        controller.seekTo(clamped)
        _positionMs.value = clamped
        persistCurrentPosition(controller, clamped)
        syncStateFromPlayer(controller)
    }

    fun seekBy(deltaMs: Long) {
        val controller = mediaController ?: return
        PlaybackService.activeService?.stopOutgoingCrossfade()
        restoreFullVolume()
        val maxDur = controller.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
        val target = (controller.currentPosition + deltaMs).coerceIn(0L, maxDur)
        controller.seekTo(target)
        _positionMs.value = target
        persistCurrentPosition(controller, target)
        syncStateFromPlayer(controller)
    }

    fun skipNext() {
        val controller = mediaController ?: run {
            val curId = _state.value.currentEntry?.id
            if (playlistEntries.isNotEmpty()) {
                val curIdx = playlistEntries.indexOfFirst { it.id == curId }.takeIf { it >= 0 } ?: 0
                val nextIdx = if (curIdx + 1 < playlistEntries.size) curIdx + 1 else 0
                playPlaylist(playlistEntries.toList(), nextIdx)
            } else if (_state.value.currentEntry != null) {
                _state.update { it.copy(currentEntry = null, isPlaying = false) }
            }
            return
        }
        flushPlayStats()
        PlaybackService.activeService?.stopOutgoingCrossfade()
        crossfadeIncomingEntryId = null
        restoreFullVolume()
        if (controller.hasNextMediaItem()) {
            controller.seekToNextMediaItem()
        } else if (autoMixWaveEnabled && _state.value.currentEntry?.isAudioOnly == true) {
            requestMoreWaveTracks(autoAdvance = true)
        }
    }

    fun skipPrevious() {
        val controller = mediaController ?: run {
            val curId = _state.value.currentEntry?.id
            if (playlistEntries.isNotEmpty()) {
                val curIdx = playlistEntries.indexOfFirst { it.id == curId }.takeIf { it >= 0 } ?: 0
                val prevIdx = if (curIdx > 0) curIdx - 1 else 0
                playPlaylist(playlistEntries.toList(), prevIdx)
            } else if (_state.value.currentEntry != null) {
                _state.update { it.copy(currentEntry = null, isPlaying = false) }
            }
            return
        }
        PlaybackService.activeService?.stopOutgoingCrossfade()
        crossfadeIncomingEntryId = null
        restoreFullVolume()
        if (controller.currentPosition > 3000L || !controller.hasPreviousMediaItem()) {
            controller.seekTo(0L)
        } else {
            flushPlayStats()
            controller.seekToPreviousMediaItem()
        }
    }

    fun cycleSpeed() {
        val controller = mediaController ?: return
        val speeds = listOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
        val current = controller.playbackParameters.speed
        val idx = speeds.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }
        val next = speeds[(idx + 1) % speeds.size]
        controller.playbackParameters = PlaybackParameters(next)
        syncStateFromPlayer(controller)
    }

    fun toggleRepeatMode() {
        val controller = mediaController ?: return
        controller.repeatMode = when (controller.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        syncStateFromPlayer(controller)
    }

    fun toggleShuffle() {
        val controller = mediaController ?: return
        controller.shuffleModeEnabled = !controller.shuffleModeEnabled
        syncStateFromPlayer(controller)
    }

    fun toggleSubtitles() {
        val controller = mediaController ?: return
        subtitlesEnabled = !subtitlesEnabled
        applySubtitleVisibility(controller, subtitlesEnabled)
        syncStateFromPlayer(controller)
    }

    fun selectInternalAudioTrack(track: InternalAudioTrack) {
        val controller = mediaController ?: return
        val group = controller.currentTracks.groups.getOrNull(track.groupIndex) ?: return
        controller.trackSelectionParameters = controller.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(track.trackIndex)))
            .build()
        syncStateFromPlayer(controller)
    }

    fun setSleepTimerMinutes(minutes: Int?) {
        sleepTickerJob?.cancel()
        sleepAfterTrack = false
        if (minutes == null || minutes <= 0) {
            sleepRemainingMs = null
            _state.value = _state.value.copy(sleepTimerRemainingMs = null, sleepAfterTrack = false)
            mediaController?.let { syncStateFromPlayer(it) }
            return
        }
        sleepRemainingMs = minutes * 60_000L
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            _state.value = _state.value.copy(sleepTimerRemainingMs = sleepRemainingMs, sleepAfterTrack = false)
        }
        sleepTickerJob = scope.launch {
            while (isActive) {
                delay(sleepTickDelayMs)
                val rem = (sleepRemainingMs ?: 0L) - 1000L
                if (rem <= 0L) {
                    sleepRemainingMs = null
                    invalidatePendingPlaybackAndFlows()
                    mediaController?.pause()
                    mediaController?.let { syncStateFromPlayer(it) } ?: run {
                        _state.update { it.copy(sleepTimerRemainingMs = null, isPlaying = false, waveLoading = false) }
                    }
                    break
                } else {
                    sleepRemainingMs = rem
                    _state.value = _state.value.copy(sleepTimerRemainingMs = rem)
                }
            }
        }
    }

    fun setSleepAfterCurrentTrack(enabled: Boolean) {
        sleepTickerJob?.cancel()
        sleepRemainingMs = null
        sleepAfterTrack = enabled
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            _state.value = _state.value.copy(sleepTimerRemainingMs = null, sleepAfterTrack = enabled)
        }
    }

    fun setEqPreset(preset: EqPresetMode) {
        eqPreset = preset
        isCustomEq = false
        customEqPresetId = null
        customBandLevelsMb.clear()
        applyEqualizerPreset(preset)
        persistEqState()
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            val (bands, minMb, maxMb) = snapshotEqBands()
            _state.value = _state.value.copy(
                eqPreset = preset,
                isCustomEq = false,
                customEqPresetId = null,
                eqBands = bands,
                eqBandMinMb = minMb,
                eqBandMaxMb = maxMb,
            )
        }
    }

    fun applyCustomEqPreset(custom: CustomEqPreset) {
        isCustomEq = true
        customEqPresetId = custom.id
        customBandLevelsMb.clear()
        custom.bandsDb.forEachIndexed { idx, mb -> customBandLevelsMb[idx] = mb }
        loudnessGainMb = custom.loudnessGainMb.coerceIn(0, 1500)
        applyCustomBandsToEqualizer()
        applyLoudnessGain(effectiveLoudnessMb())
        persistEqState()
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            val (bands, minMb, maxMb) = snapshotEqBands()
            _state.value = _state.value.copy(
                isCustomEq = true,
                customEqPresetId = custom.id,
                eqBands = bands,
                eqBandMinMb = minMb,
                eqBandMaxMb = maxMb,
                loudnessGainMb = loudnessGainMb,
            )
        }
    }

    fun saveCurrentEqAsCustom(name: String) {
        val levels = snapshotEqBands().first.sortedBy { it.index }.map { it.levelMb }
        scope.launch {
            settingsRepository?.saveCustomEqPreset(name, levels, loudnessGainMb)
        }
    }

    fun deleteCustomEqPreset(id: String) {
        if (customEqPresetId == id) {
            customEqPresetId = null
            if (_state.value.customEqPresetId == id) {
                _state.value = _state.value.copy(customEqPresetId = null)
            }
        }
        scope.launch {
            settingsRepository?.deleteCustomEqPreset(id)
        }
    }

    fun setEqBandLevel(bandIndex: Int, levelMb: Int, persist: Boolean = true) {
        if (!isCustomEq) {
            snapshotEqBands().first.forEach { band ->
                customBandLevelsMb.putIfAbsent(band.index, band.levelMb)
            }
            isCustomEq = true
        }
        customEqPresetId = null
        val eq = equalizer
        val (minMb, maxMb) = if (eq != null) {
            runCatching { eq.bandLevelRange[0].toInt() to eq.bandLevelRange[1].toInt() }
                .getOrDefault(-1500 to 1500)
        } else {
            -1500 to 1500
        }
        val clamped = levelMb.coerceIn(minMb, maxMb)
        customBandLevelsMb[bandIndex] = clamped
        if (eq != null) {
            runCatching {
                eq.enabled = true
                eq.setBandLevel(bandIndex.toShort(), clamped.toShort())
            }
        }
        if (persist) persistEqState()
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            val (bands, lo, hi) = snapshotEqBands()
            _state.value = _state.value.copy(
                isCustomEq = true,
                customEqPresetId = null,
                eqBands = bands,
                eqBandMinMb = lo,
                eqBandMaxMb = hi,
            )
        }
    }

    fun commitEqState() {
        persistEqState()
    }

    fun resetEqualizer() {
        loudnessGainMb = 0
        customEqPresetId = null
        applyLoudnessGain(effectiveLoudnessMb())
        setEqPreset(EqPresetMode.NORMAL)
    }

    private fun persistEqState() {
        val repo = settingsRepository ?: return
        val levels = if (isCustomEq) {
            snapshotEqBands().first.sortedBy { it.index }.map { it.levelMb }
        } else {
            emptyList()
        }
        scope.launch {
            repo.setEqState(eqPreset.label, levels, loudnessGainMb)
        }
    }

    fun clearPlayerError() {
        lastPlayerError = null
        if (_state.value.playerError != null) {
            _state.value = _state.value.copy(playerError = null)
        }
    }

    fun setLoudnessGainMb(gainMb: Int, persist: Boolean = true) {
        loudnessGainMb = gainMb.coerceIn(0, 1500)
        applyLoudnessGain(effectiveLoudnessMb())
        if (persist) persistEqState()
        mediaController?.let { syncStateFromPlayer(it) } ?: run {
            _state.value = _state.value.copy(loudnessGainMb = loudnessGainMb)
        }
    }

    fun stopAndClear() {
        flushPlayStats()
        statTrackedEntry = null
        statAccumulatedMs = 0L
        statSessionTotalMs = 0L
        statPlayCounted = false
        activePotokMood = ""
        playGeneration.incrementAndGet()
        playPlaylistJob?.cancel()
        lazyResolveJob?.cancel()
        lazyResolveJob = null
        positionTickerJob?.cancel()
        positionTickerJob = null
        waveJob?.cancel()
        waveJob = null
        waveLoadingFlag = false
        wavePrefetchedEntryId = null
        fadeInJob?.cancel()
        fadeInJob = null
        PlaybackService.activeService?.stopOutgoingCrossfade()
        sleepTickerJob?.cancel()
        sleepRemainingMs = null
        sleepAfterTrack = false
        subtitleLoadJob?.cancel()
        loadedSubtitleEntryId = null
        currentSubtitleCues = emptyList()
        availableSubtitleFiles = emptyList()
        selectedSubtitlePath = null
        lyricsSynced = false
        lastPlayerError = null
        _positionMs.value = 0L
        _visualizerBars.value = List(14) { 0.08f }
        mediaController?.let { controller ->
            persistCurrentPosition(controller)
            controller.stop()
            controller.clearMediaItems()
        }
        playlistEntries.clear()
        val (bands, minMb, maxMb) = snapshotEqBands()
        _state.value = PlayerUiState(
            eqPreset = eqPreset,
            isCustomEq = isCustomEq,
            customEqPresetId = customEqPresetId,
            eqBands = bands,
            eqBandMinMb = minMb,
            eqBandMaxMb = maxMb,
            loudnessGainMb = loudnessGainMb,
            normalizeVolume = normalizeVolumeEnabled,
            activePotokMood = activePotokMood,
            isMuted = isMutedFlag,
            crossfadeSeconds = crossfadeSecondsConfig,
            autoMixWave = autoMixWaveEnabled,
            subtitlesEnabled = subtitlesEnabled,
        )
        pushWidgetUpdateIfNeeded(0L)
    }

    private fun applySubtitleVisibility(player: Player, enabled: Boolean) {
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enabled)
            .build()
    }

    private fun ensureAudioEffectsAttached() {
        val exo: ExoPlayer? = PlaybackService.activeExoPlayer.value
        if (exo != null && exo.audioSessionId != 0 && exo.audioSessionId != boundAudioSessionId) {
            attachEffectsForSession(exo.audioSessionId)
        }
    }

    private fun attachEffectsForSession(audioSessionId: Int) {
        if (audioSessionId == 0 || audioSessionId == boundAudioSessionId) return
        releaseAudioEffects()
        var eqOk = false
        var loudOk = false
        runCatching {
            equalizer = Equalizer(0, audioSessionId).apply {
                enabled = isCustomEq || eqPreset != EqPresetMode.NORMAL
            }
            if (isCustomEq && customBandLevelsMb.isNotEmpty()) {
                applyCustomBandsToEqualizer()
            } else {
                applyEqualizerPreset(eqPreset)
            }
            eqOk = true
        }.onFailure {
            runCatching { equalizer?.release() }
            equalizer = null
        }
        runCatching {
            loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                val gain = effectiveLoudnessMb()
                setTargetGain(gain)
                enabled = gain > 0
            }
            loudOk = true
        }.onFailure {
            runCatching { loudnessEnhancer?.release() }
            loudnessEnhancer = null
        }
        boundAudioSessionId = if (eqOk || loudOk) audioSessionId else 0
        mediaController?.let { syncStateFromPlayer(it) }
    }

    private fun applyCustomBandsToEqualizer() {
        val eq = equalizer ?: return
        runCatching {
            eq.enabled = true
            val bands = eq.numberOfBands.toInt()
            val minLv = eq.bandLevelRange[0].toInt()
            val maxLv = eq.bandLevelRange[1].toInt()
            for (b in 0 until bands) {
                val target = customBandLevelsMb[b] ?: continue
                eq.setBandLevel(b.toShort(), target.coerceIn(minLv, maxLv).toShort())
            }
        }
    }

    private fun applyEqualizerPreset(preset: EqPresetMode) {
        val eq = equalizer ?: return
        runCatching {
            if (preset == EqPresetMode.NORMAL) {
                val bands = eq.numberOfBands.toInt()
                for (b in 0 until bands) {
                    eq.setBandLevel(b.toShort(), 0)
                }
                eq.enabled = false
                return
            }
            eq.enabled = true
            val bands = eq.numberOfBands.toInt()
            val minLv = eq.bandLevelRange[0].toInt()
            val maxLv = eq.bandLevelRange[1].toInt()
            for (b in 0 until bands) {
                eq.setBandLevel(b.toShort(), presetBandLevelMb(preset, b, bands, minLv, maxLv).toShort())
            }
        }
    }

    private fun snapshotEqBands(): Triple<List<EqBandState>, Int, Int> {
        val eq = equalizer ?: return Triple(defaultFallbackEqBands(), -1500, 1500)
        return runCatching {
            val count = eq.numberOfBands.toInt()
            val minLv = eq.bandLevelRange[0].toInt()
            val maxLv = eq.bandLevelRange[1].toInt()
            val list = (0 until count).map { idx ->
                val hz = eq.getCenterFreq(idx.toShort()) / 1000
                val level = eq.getBandLevel(idx.toShort()).toInt()
                EqBandState(
                    index = idx,
                    centerFreqHz = hz,
                    label = formatBandFreqLabel(hz),
                    levelMb = level,
                )
            }
            Triple(list, minLv, maxLv)
        }.getOrElse {
            Triple(defaultFallbackEqBands(), -1500, 1500)
        }
    }

    private fun defaultFallbackEqBands(): List<EqBandState> =
        buildFallbackEqBands(
            preset = eqPreset,
            isCustomEq = isCustomEq,
            customBandLevelsMb = customBandLevelsMb,
        )

    private fun applyLoudnessGain(gainMb: Int) {
        val enhancer = loudnessEnhancer ?: return
        runCatching {
            enhancer.setTargetGain(gainMb)
            enhancer.enabled = gainMb > 0
        }
    }

    private fun releaseAudioEffects() {
        runCatching { equalizer?.release() }
        runCatching { loudnessEnhancer?.release() }
        equalizer = null
        loudnessEnhancer = null
        boundAudioSessionId = 0
    }

    private fun flushPlayStats() {
        val entry = statTrackedEntry ?: return
        val secs = statAccumulatedMs / 1000L
        val totalSecs = statSessionTotalMs / 1000L
        val shouldCount = !statPlayCounted && totalSecs >= 8L
        if (secs <= 0L && !shouldCount) return
        if (!statPlayCounted && !shouldCount && secs < 4L) return
        val repo = settingsRepository ?: return
        if (shouldCount) statPlayCounted = true
        statAccumulatedMs %= 1000L
        val mediaKey = resolvePlayStatMediaKey(entry)
        scope.launch {
            repo.recordPlayStat(
                mediaKey = mediaKey,
                title = entry.title,
                artist = entry.artist,
                thumbnailUrl = entry.thumbnailUrl,
                incrementPlayCount = shouldCount,
                addSeconds = secs,
            )
        }
    }

    private fun startPositionTicker() {
        if (positionTickerJob?.isActive == true) return
        positionTickerJob = scope.launch {
            var persistTickCounter = 0
            var vizPhase = 0.0
            while (isActive) {
                mediaController?.let { controller ->
                    if (controller.isPlaying) {
                        val pos = controller.currentPosition.coerceAtLeast(0L)
                        _positionMs.value = pos
                        statAccumulatedMs += 120L
                        statSessionTotalMs += 120L
                        if (statAccumulatedMs >= 10_000L) {
                            flushPlayStats()
                        }

                        val knownDur = controller.duration.takeIf { it > 0 } ?: 0L
                        if (knownDur != _state.value.durationMs && knownDur > 0L) {
                            _state.value = _state.value.copy(durationMs = knownDur)
                        }
                        val curEntry = _state.value.currentEntry
                        if (curEntry?.isAudioOnly == true) {
                            vizPhase += 0.34
                            val boost = (effectiveLoudnessMb() / 1500f) * 0.25f
                            _visualizerBars.value = List(14) { i ->
                                val w = 0.5f + 0.5f * sin(vizPhase + i * 0.62 + (pos % 700L) * 0.002).toFloat()
                                (0.18f + w * 0.68f + boost * ((i % 3) * 0.25f)).coerceIn(0.10f, 1.0f)
                            }
                        } else {
                            _visualizerBars.value = List(14) { 0.08f }
                        }

                        if (knownDur > 0L && curEntry?.isAudioOnly == true) {
                            val rem = knownDur - pos
                            if (crossfadeSecondsConfig > 0 &&
                                !sleepAfterTrack &&
                                controller.repeatMode != Player.REPEAT_MODE_ONE &&
                                controller.hasNextMediaItem()
                            ) {
                                val nextEntry = playlistEntries.getOrNull(controller.nextMediaItemIndex)
                                val fadeMs = crossfadeSecondsConfig.coerceIn(1, 8) * 1000L
                                if (!curEntry.isRemoteStream &&
                                    nextEntry?.isAudioOnly == true &&
                                    crossfadeTriggeredForEntryId != curEntry.id &&
                                    rem in 250L..fadeMs
                                ) {
                                    crossfadeTriggeredForEntryId = curEntry.id
                                    crossfadeIncomingEntryId = nextEntry.id
                                    PlaybackService.activeService?.startOutgoingCrossfade(
                                        entry = curEntry,
                                        positionMs = pos,
                                        durationMs = fadeMs,
                                        isMuted = isMutedFlag,
                                    )
                                    controller.seekToNextMediaItem()
                                } else if (curEntry.isRemoteStream && nextEntry?.isAudioOnly == true) {
                                    val halfMs = (fadeMs / 2L).coerceAtLeast(300L)
                                    if (rem in 60L..halfMs) {
                                        val vol = (rem.toFloat() / halfMs.toFloat()).coerceIn(0.08f, 1f)
                                        runCatching { PlaybackService.activeExoPlayer.value?.volume = if (isMutedFlag) 0f else vol }
                                    }
                                }
                            }
                            if (rem in 500L..22_000L &&
                                autoMixWaveEnabled &&
                                controller.repeatMode != Player.REPEAT_MODE_ONE &&
                                !controller.hasNextMediaItem() &&
                                wavePrefetchedEntryId != curEntry.id
                            ) {
                                wavePrefetchedEntryId = curEntry.id
                                requestMoreWaveTracks(autoAdvance = false)
                            }
                        }
                        persistTickCounter++
                        if (persistTickCounter % 5 == 0) {
                            pushWidgetUpdateIfNeeded(pos)
                        }
                        if (persistTickCounter % 125 == 0) {
                            persistCurrentPosition(controller, pos)
                        }
                    } else if (_visualizerBars.value.any { it > 0.10f }) {
                        _visualizerBars.value = List(14) { 0.08f }
                    }
                }
                delay(120L)
            }
        }
    }

    private fun persistCurrentPosition(controller: Player, explicitPosMs: Long? = null) {
        val currentEntry = _state.value.currentEntry ?: return
        if (currentEntry.isRemoteStream) return
        val dur = controller.duration.takeIf { it > 0L } ?: (currentEntry.durationSeconds * 1000L)
        if (dur < 60_000L) return
        val pos = (explicitPosMs ?: controller.currentPosition).coerceAtLeast(0L)
        scope.launch {
            libraryRepository.updatePlaybackPosition(currentEntry.id, pos)
        }
    }

    private fun loadSubtitlesForEntry(entry: MediaEntry?) {
        if (entry == null) {
            subtitleLoadJob?.cancel()
            subtitleLoadJob = null
            loadedSubtitleEntryId = null
            currentSubtitleCues = emptyList()
            availableSubtitleFiles = emptyList()
            selectedSubtitlePath = null
            lyricsLoading = false
            lyricsError = null
            lyricsSource = null
            lyricsRawText = null
            lyricsSavedToFile = false
            lyricsRevision = MediaLibraryRepository.ABSENT_LYRICS_REVISION
            _state.value = _state.value.copy(
                lyricsEntryId = null,
                subtitleCues = emptyList(),
                availableSubtitleFiles = emptyList(),
                selectedSubtitlePath = null,
                lyricsLoading = false,
                lyricsError = null,
                lyricsSource = null,
                lyricsRawText = null,
                lyricsSavedToFile = false,
                lyricsRevision = lyricsRevision,
            )
            return
        }
        if (loadedSubtitleEntryId == entry.id) return
        loadedSubtitleEntryId = entry.id
        subtitleLoadJob?.cancel()
        subtitleLoadJob = null
        currentSubtitleCues = emptyList()
        availableSubtitleFiles = emptyList()
        selectedSubtitlePath = null
        lyricsLoading = false
        lyricsError = null
        lyricsSource = null
        lyricsRawText = null
        lyricsSavedToFile = false
        lyricsSynced = false
        lyricsRevision = MediaLibraryRepository.ABSENT_LYRICS_REVISION
        _state.update {
            it.copy(
                lyricsEntryId = entry.id,
                subtitleCues = emptyList(),
                lyricsRawText = null,
                lyricsSynced = false,
                lyricsSource = null,
                lyricsSavedToFile = false,
                lyricsError = null,
                lyricsLoading = false,
                lyricsRevision = lyricsRevision,
            )
        }

        if (entry.isAudioOnly) {
            val lrcCandidate = resolveAudioLrcCandidate(entry)
                ?: if (!entry.isRemoteStream) libraryRepository.pendingLyricsFor(entry.id) else null
            if (lrcCandidate == null) {
                currentSubtitleCues = emptyList()
                _state.value = _state.value.copy(
                    lyricsEntryId = entry.id,
                    subtitleCues = emptyList(),
                    availableSubtitleFiles = emptyList(),
                    selectedSubtitlePath = null,
                    lyricsLoading = false,
                    lyricsError = null,
                    lyricsSource = null,
                    lyricsRawText = null,
                    lyricsSavedToFile = false,
                    lyricsRevision = MediaLibraryRepository.ABSENT_LYRICS_REVISION,
                )
                return
            }
            lyricsLoading = true
            _state.update { it.copy(lyricsEntryId = entry.id, lyricsLoading = true) }
            val job = scope.launch {
                val snap = withContext(Dispatchers.IO) { readLocalLrcSingleRead(entry) }
                val res = snap.result
                val rev = snap.revision
                if (loadedSubtitleEntryId == entry.id && subtitleLoadJob === coroutineContext[Job]) {
                    lyricsSynced = res?.synced == true
                    currentSubtitleCues = res?.let {
                        if (it.synced) LyricsClient.toSubtitleCues(it.lines)
                        else it.lines.map { ln -> SubtitleCue(0L, 0L, ln.text) }
                    } ?: emptyList()
                    lyricsSource = res?.source
                    lyricsRawText = res?.rawLrc ?: res?.plainText
                    lyricsSavedToFile = res?.savedToFile ?: false
                    lyricsRevision = rev
                    lyricsLoading = false
                    _state.value = _state.value.copy(
                        lyricsEntryId = entry.id,
                        subtitleCues = currentSubtitleCues,
                        availableSubtitleFiles = emptyList(),
                        selectedSubtitlePath = null,
                        lyricsLoading = false,
                        lyricsError = null,
                        lyricsSource = lyricsSource,
                        lyricsRawText = lyricsRawText,
                        lyricsSavedToFile = lyricsSavedToFile,
                        lyricsSynced = lyricsSynced,
                        lyricsRevision = lyricsRevision,
                    )
                }
            }
            subtitleLoadJob = job
            job.invokeOnCompletion {
                if (loadedSubtitleEntryId == entry.id && subtitleLoadJob === job && lyricsLoading) {
                    lyricsLoading = false
                    _state.update { it.copy(lyricsLoading = false) }
                }
            }
            return
        }

        val path = entry.subtitlePath
        availableSubtitleFiles = if (path.isNullOrBlank()) emptyList() else listOf(path)
        selectedSubtitlePath = path
        if (path.isNullOrBlank()) {
            currentSubtitleCues = emptyList()
            _state.value = _state.value.copy(
                subtitleCues = emptyList(),
                availableSubtitleFiles = emptyList(),
                selectedSubtitlePath = null,
            )
            return
        }
        subtitleLoadJob = scope.launch {
            val (allSubs, cues) = withContext(Dispatchers.IO) {
                val f = File(path)
                val subsRoot = f.parentFile
                val matching = subsRoot?.listFiles()?.filter {
                    it.isFile && (it.extension.equals("srt", true) || it.extension.equals("vtt", true)) &&
                        (it.absolutePath == f.absolutePath || it.nameWithoutExtension.startsWith(entry.id))
                }?.map { it.absolutePath }.orEmpty()
                val subList = (listOf(path) + matching).distinct()
                val parsed = runCatching {
                    if (f.isFile) SubtitleParser.parse(f.readText(Charsets.UTF_8)) else emptyList()
                }.getOrDefault(emptyList())
                subList to parsed
            }
            if (loadedSubtitleEntryId == entry.id) {
                availableSubtitleFiles = allSubs
                currentSubtitleCues = cues
                lyricsSynced = cues.isNotEmpty()
                _state.value = _state.value.copy(
                    subtitleCues = cues,
                    availableSubtitleFiles = allSubs,
                    selectedSubtitlePath = selectedSubtitlePath,
                    lyricsSynced = lyricsSynced,
                )
            }
        }
    }

    fun fetchLyricsForCurrentTrack(forceRefresh: Boolean = false) {
        val entry = _state.value.currentEntry ?: return
        if (!entry.isAudioOnly) return
        subtitleLoadJob?.cancel()
        lyricsLoading = true
        lyricsError = null
        _state.value = _state.value.copy(lyricsLoading = true, lyricsError = null)
        val entryId = entry.id
        subtitleLoadJob = scope.launch {
            val localFile = entry.filePath.takeIf { it.isNotBlank() && !entry.isRemoteStream }
                ?.let(::File)
                ?.takeIf { it.isFile }
            if (!forceRefresh && localFile != null && remoteLyricsFetcherForTest == null) {
                val localSnap = withContext(Dispatchers.IO) { readLocalLrcSingleRead(entry) }
                val localRes = localSnap.result
                if (localRes != null) {
                    if (loadedSubtitleEntryId != entryId) return@launch
                    lyricsLoading = false
                    lyricsSynced = localRes.synced
                    val cues = if (localRes.synced) {
                        LyricsClient.toSubtitleCues(localRes.lines)
                    } else {
                        localRes.lines.map { ln -> SubtitleCue(0L, 0L, ln.text) }
                    }
                    currentSubtitleCues = cues
                    lyricsError = null
                    lyricsSource = if (localRes.synced) "${localRes.source} (синхр.)" else "${localRes.source} (текст)"
                    lyricsRawText = localRes.rawLrc ?: localRes.plainText
                    lyricsSavedToFile = localRes.savedToFile
                    lyricsRevision = localSnap.revision
                    _state.value = _state.value.copy(
                        subtitleCues = cues,
                        lyricsLoading = false,
                        lyricsError = null,
                        lyricsSource = lyricsSource,
                        lyricsRawText = lyricsRawText,
                        lyricsSavedToFile = lyricsSavedToFile,
                        lyricsSynced = lyricsSynced,
                        lyricsRevision = lyricsRevision,
                    )
                    return@launch
                }
            }
            val result = remoteLyricsFetcherForTest?.invoke(entry, forceRefresh)
                ?: LyricsClient.resolveForTrack(
                    title = entry.title,
                    artist = entry.artist,
                    album = entry.album,
                    durationSeconds = entry.durationSeconds,
                    localAudioFile = localFile,
                    saveToFile = false,
                    forceRefresh = forceRefresh,
                )
            if (loadedSubtitleEntryId != entryId) return@launch
            lyricsLoading = false
            result.onSuccess { res ->
                lyricsSynced = res.synced
                val cues = if (res.synced) {
                    LyricsClient.toSubtitleCues(res.lines)
                } else {
                    res.lines.map { ln -> SubtitleCue(0L, 0L, ln.text) }
                }
                val payload = res.rawLrc ?: res.plainText
                currentSubtitleCues = cues
                lyricsError = null
                lyricsSource = if (res.synced) "${res.source} (синхр.)" else "${res.source} (текст)"
                lyricsRawText = payload
                lyricsSavedToFile = res.savedToFile
                lyricsRevision = if (res.source == "local") {
                    MediaLibraryRepository.computeLyricsRevision(payload.toByteArray(Charsets.UTF_8))
                } else if (localFile != null) {
                    val stored = runCatching {
                        libraryRepository.saveLyricsForEntry(entryId, payload, replace = false)
                    }.isSuccess
                    if (loadedSubtitleEntryId != entryId) return@launch
                    lyricsSavedToFile = stored
                    if (stored) {
                        MediaLibraryRepository.computeLyricsRevision(payload.toByteArray(Charsets.UTF_8))
                    } else {
                        MediaLibraryRepository.ABSENT_LYRICS_REVISION
                    }
                } else {
                    MediaLibraryRepository.ABSENT_LYRICS_REVISION
                }
                _state.value = _state.value.copy(
                    subtitleCues = cues,
                    lyricsLoading = false,
                    lyricsError = null,
                    lyricsSource = lyricsSource,
                    lyricsRawText = lyricsRawText,
                    lyricsSavedToFile = lyricsSavedToFile,
                    lyricsSynced = lyricsSynced,
                    lyricsRevision = lyricsRevision,
                )
            }.onFailure { err ->
                lyricsError = err.message ?: "Текст не найден"
                _state.value = _state.value.copy(
                    lyricsLoading = false,
                    lyricsError = lyricsError,
                )
            }
        }
    }

    private fun resolveActiveEntry(player: Player?, currentId: String?): MediaEntry? {
        if (currentId != null) {
            playlistEntries.firstOrNull { it.id == currentId }?.let { return it }
            val repoById = libraryRepository.entries.value.associateBy { it.id }
            val libHit = repoById[currentId] ?: repoById[currentId.removePrefix("stream_")]
            if (libHit != null && player != null) {
                val rebuilt = (0 until player.mediaItemCount).mapNotNull { idx ->
                    val mid = player.getMediaItemAt(idx).mediaId
                    repoById[mid] ?: repoById[mid.removePrefix("stream_")]
                }
                if (rebuilt.isNotEmpty()) {
                    playlistEntries = rebuilt.toMutableList()
                    return playlistEntries.firstOrNull { it.id == currentId } ?: libHit
                }
            }
            return libHit
        }
        val curIdx = player?.currentMediaItemIndex ?: -1
        return playlistEntries.getOrNull(curIdx)
    }

    private fun syncStateFromPlayer(player: Player) {
        val currentId = player.currentMediaItem?.mediaId
        val entry = resolveActiveEntry(player, currentId)
        if (entry?.id != loadedSubtitleEntryId) {
            loadSubtitlesForEntry(entry)
        }

        var subsAvailable = (entry?.isRemoteStream != true && !entry?.subtitlePath.isNullOrBlank()) ||
            availableSubtitleFiles.isNotEmpty() ||
            currentSubtitleCues.isNotEmpty()
        val audioTracks = mutableListOf<InternalAudioTrack>()
        player.currentTracks.groups.forEachIndexed { gIdx, group ->
            if (group.type == C.TRACK_TYPE_TEXT) {
                subsAvailable = true
            } else if (group.type == C.TRACK_TYPE_AUDIO) {
                for (tIdx in 0 until group.length) {
                    val fmt = group.getTrackFormat(tIdx)
                    val lang = fmt.language?.takeIf { it.isNotBlank() }
                    val label = buildString {
                        append(fmt.label ?: lang?.uppercase() ?: "Дорожка ${audioTracks.size + 1}")
                        if (lang != null && fmt.label != null && !fmt.label!!.contains(lang, ignoreCase = true)) {
                            append(" ($lang)")
                        }
                    }
                    audioTracks.add(
                        InternalAudioTrack(
                            groupIndex = gIdx,
                            trackIndex = tIdx,
                            label = label,
                            isSelected = group.isTrackSelected(tIdx),
                        )
                    )
                }
            }
        }

        val (bands, minMb, maxMb) = snapshotEqBands()
        val curQueueIdx = player.currentMediaItemIndex.takeIf { it in playlistEntries.indices } ?: -1
        val pos = player.currentPosition.coerceAtLeast(0L)
        _positionMs.value = pos
        val hasNextOrWave = player.hasNextMediaItem() || (autoMixWaveEnabled && entry?.isAudioOnly == true)
        _state.value = PlayerUiState(
            currentEntry = entry,
            isPlaying = player.isPlaying,
            positionMs = pos,
            durationMs = player.duration.takeIf { it > 0 } ?: 0L,
            playbackSpeed = player.playbackParameters.speed,
            repeatMode = player.repeatMode,
            shuffleEnabled = player.shuffleModeEnabled,
            hasNext = hasNextOrWave,
            hasPrevious = player.hasPreviousMediaItem(),
            subtitlesAvailable = subsAvailable,
            subtitlesEnabled = subtitlesEnabled,
            subtitleCues = currentSubtitleCues,
            lyricsEntryId = loadedSubtitleEntryId,
            lyricsLoading = lyricsLoading,
            lyricsError = lyricsError,
            lyricsSource = lyricsSource,
            lyricsRawText = lyricsRawText,
            lyricsSavedToFile = lyricsSavedToFile,
            lyricsSynced = lyricsSynced,
            lyricsRevision = lyricsRevision,
            lyricsDrafts = lyricsDrafts.toMap(),
            audioTracks = audioTracks,
            sleepTimerRemainingMs = sleepRemainingMs,
            sleepAfterTrack = sleepAfterTrack,
            eqPreset = eqPreset,
            isCustomEq = isCustomEq,
            eqBands = bands,
            eqBandMinMb = minMb,
            eqBandMaxMb = maxMb,
            loudnessGainMb = loudnessGainMb,
            playerError = lastPlayerError,
            queueEntries = playlistEntries.toList(),
            currentQueueIndex = curQueueIdx,
            crossfadeSeconds = crossfadeSecondsConfig,
            autoMixWave = autoMixWaveEnabled,
            waveLoading = waveLoadingFlag,
            isMuted = isMutedFlag,
            normalizeVolume = normalizeVolumeEnabled,
            activePotokMood = activePotokMood,
            customEqPresetId = customEqPresetId,
            availableSubtitleFiles = availableSubtitleFiles,
            selectedSubtitlePath = selectedSubtitlePath,
        )
        pushWidgetUpdateIfNeeded(pos)
    }

    private fun pushWidgetUpdateIfNeeded(posMs: Long) {
        val st = _state.value
        val cur = st.currentEntry
        val title = cur?.title ?: "Трек не выбран"
        val artist = cur?.artist ?: "Откройте медиатеку YT Downloader"
        val activeLine = if (st.lyricsSynced && st.subtitleCues.isNotEmpty()) {
            val idx = SubtitleParser.findActiveCueIndex(st.subtitleCues, posMs)
            if (idx in st.subtitleCues.indices) st.subtitleCues[idx].text else ""
        } else ""
        val thumb = cur?.thumbnailUrl
        val filePathSnapshot = cur?.filePath
        if (title != lastWidgetTitle ||
            artist != lastWidgetArtist ||
            filePathSnapshot != lastWidgetFilePath ||
            activeLine != lastWidgetLyric ||
            st.isPlaying != lastWidgetPlaying ||
            thumb != lastWidgetThumb ||
            widgetThemeMode != lastWidgetTheme
        ) {
            lastWidgetTitle = title
            lastWidgetArtist = artist
            lastWidgetFilePath = filePathSnapshot
            lastWidgetLyric = activeLine
            lastWidgetPlaying = st.isPlaying
            lastWidgetThumb = thumb
            lastWidgetTheme = widgetThemeMode
            val themeSnapshot = widgetThemeMode
            val playingSnapshot = st.isPlaying
            widgetUpdateJob?.cancel()
            widgetUpdateJob = scope.launch(Dispatchers.IO) {
                MusicPlayerWidgetProvider.updateAllWidgets(
                    context = context,
                    title = title,
                    artist = artist,
                    activeLyric = activeLine,
                    isPlaying = playingSnapshot,
                    thumbnailUrl = thumb,
                    filePath = filePathSnapshot,
                    widgetTheme = themeSnapshot,
                )
            }
        }
    }

    companion object {
        private val FALLBACK_BAND_FREQS_HZ = listOf(60, 230, 910, 3600, 14000)

        internal fun resolveAudioLrcCandidate(entry: MediaEntry): File? =
            entry.lyricsPath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
                ?: entry.filePath.takeIf { it.isNotBlank() && !entry.isRemoteStream }
                    ?.let { LyricsClient.lrcSidecarForAudio(File(it)) }
                    ?.takeIf { it.isFile }

        fun presetBandLevelMb(
            preset: EqPresetMode,
            bandIndex: Int,
            bandCount: Int,
            minMb: Int,
            maxMb: Int,
        ): Int {
            if (preset == EqPresetMode.NORMAL || bandCount <= 0) return 0
            val ratio = when (preset) {
                EqPresetMode.BASS_BOOST -> when (bandIndex) {
                    0 -> 0.85f
                    1 -> 0.55f
                    else -> 0.0f
                }
                EqPresetMode.VOCAL -> if (bandIndex in 1..(bandCount - 2)) 0.45f else -0.15f
                EqPresetMode.ROCK -> if (bandIndex == 0 || bandIndex == bandCount - 1) 0.55f else -0.1f
                EqPresetMode.ELECTRONIC -> when (bandIndex) {
                    0 -> 0.7f
                    bandCount - 1 -> 0.6f
                    else -> 0.1f
                }
                EqPresetMode.NORMAL -> 0.0f
            }
            val level = if (ratio >= 0f) (ratio * maxMb).toInt() else (-ratio * minMb).toInt()
            return level.coerceIn(minMb, maxMb)
        }

        fun buildFallbackEqBands(
            preset: EqPresetMode,
            isCustomEq: Boolean = false,
            customBandLevelsMb: Map<Int, Int> = emptyMap(),
            minMb: Int = -1500,
            maxMb: Int = 1500,
        ): List<EqBandState> {
            return FALLBACK_BAND_FREQS_HZ.mapIndexed { idx, hz ->
                val level = if (isCustomEq) {
                    (customBandLevelsMb[idx] ?: 0).coerceIn(minMb, maxMb)
                } else {
                    presetBandLevelMb(preset, idx, FALLBACK_BAND_FREQS_HZ.size, minMb, maxMb)
                }
                EqBandState(
                    index = idx,
                    centerFreqHz = hz,
                    label = formatBandFreqLabel(hz),
                    levelMb = level,
                )
            }
        }

        fun formatBandFreqLabel(hz: Int): String {
            return if (hz >= 1000) {
                val khz = hz / 1000.0
                if (khz % 1.0 == 0.0) "${khz.toInt()} kHz"
                else String.format(Locale.US, "%.1f kHz", khz)
            } else {
                "$hz Hz"
            }
        }

        internal fun resolvePlayStatMediaKey(entry: MediaEntry): String {
            return MetadataJsonParser.extractYouTubeVideoId(entry.sourceUrl)
                ?: if (entry.isRemoteStream) {
                    MediaKeyNormalizer.extractCanonicalMediaKey(entry.sourceUrl, entry.title, entry.artist)
                } else {
                    entry.fileName.ifBlank { entry.id }
                }
        }
    }
}
