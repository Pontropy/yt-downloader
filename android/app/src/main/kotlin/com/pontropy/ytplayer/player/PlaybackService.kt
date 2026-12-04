package com.pontropy.ytplayer.player

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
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
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.pontropy.ytplayer.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private lateinit var player: ExoPlayer

    private fun createDataSourceFactory(userAgent: String): DefaultDataSource.Factory {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setUserAgent(userAgent)
        return DefaultDataSource.Factory(this, httpFactory)
    }

    private fun createStreamMediaSourceFactory(): MediaSource.Factory {
        val defaultFactory = DefaultMediaSourceFactory(createDataSourceFactory(DEFAULT_HTTP_USER_AGENT))
        var customDrmProvider: DrmSessionManagerProvider? = null
        var customErrorPolicy: LoadErrorHandlingPolicy? = null
        val factoryCache = ConcurrentHashMap<String, DefaultMediaSourceFactory>()

        return object : MediaSource.Factory {
            override fun setDrmSessionManagerProvider(
                drmSessionManagerProvider: DrmSessionManagerProvider,
            ): MediaSource.Factory {
                customDrmProvider = drmSessionManagerProvider
                defaultFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
                factoryCache.values.forEach { it.setDrmSessionManagerProvider(drmSessionManagerProvider) }
                return this
            }

            override fun setLoadErrorHandlingPolicy(
                loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
            ): MediaSource.Factory {
                customErrorPolicy = loadErrorHandlingPolicy
                defaultFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                factoryCache.values.forEach { it.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy) }
                return this
            }

            override fun getSupportedTypes(): IntArray = defaultFactory.supportedTypes

            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                val extras = mediaItem.mediaMetadata.extras ?: mediaItem.requestMetadata.extras
                val audioUrl = extras?.getString(EXTRA_AUDIO_STREAM_URL)?.trim()?.takeIf { it.isNotBlank() }
                val itemUa = extras?.getString(EXTRA_STREAM_USER_AGENT)?.trim()?.takeIf { it.isNotBlank() }
                val itemFactory = if (itemUa != null) {
                    factoryCache.getOrPut(itemUa) {
                        DefaultMediaSourceFactory(createDataSourceFactory(itemUa)).apply {
                            customDrmProvider?.let(::setDrmSessionManagerProvider)
                            customErrorPolicy?.let(::setLoadErrorHandlingPolicy)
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

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivityPendingIntent)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val sessionPlayer = mediaSession?.player
        if (sessionPlayer == null || !sessionPlayer.playWhenReady || sessionPlayer.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        if (_activeExoPlayer.value === player) {
            _activeExoPlayer.value = null
        }
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_AUDIO_STREAM_URL = "extra_audio_stream_url"
        const val EXTRA_STREAM_USER_AGENT = "extra_stream_user_agent"
        private const val DEFAULT_HTTP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
        private val _activeExoPlayer = MutableStateFlow<ExoPlayer?>(null)
        val activeExoPlayer: StateFlow<ExoPlayer?> = _activeExoPlayer.asStateFlow()
    }
}
