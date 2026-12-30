package com.pontropy.ytplayer.ui.player

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import com.pontropy.ytplayer.data.LyricsClient
import com.pontropy.ytplayer.data.MediaEntry
import com.pontropy.ytplayer.data.SubtitleCue
import com.pontropy.ytplayer.data.SubtitleParser
import com.pontropy.ytplayer.player.EqPresetMode
import com.pontropy.ytplayer.player.PlayerController
import com.pontropy.ytplayer.player.PlayerUiState
import com.pontropy.ytplayer.ui.formatDurationMillis
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MiniPlayerBar(
    state: PlayerUiState,
    positionMsFlow: StateFlow<Long>,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onOpenEqualizer: (() -> Unit)? = null,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val entry = state.currentEntry ?: return
    val positionMs by positionMsFlow.collectAsStateWithLifecycle()
    val progress = if (state.durationMs > 0L) {
        (positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onExpand),
        tonalElevation = 6.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!entry.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = entry.thumbnailUrl,
                            contentDescription = entry.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Icon(
                            if (entry.isAudioOnly) Icons.Default.MusicNote else Icons.Default.VideoFile,
                            contentDescription = null,
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${entry.extension} • ${formatDurationMillis(positionMs)} / ${formatDurationMillis(state.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                if (entry.isAudioOnly && onOpenEqualizer != null) {
                    IconButton(onClick = onOpenEqualizer) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = "Эквалайзер",
                            tint = if (state.isCustomEq || state.eqPreset != EqPresetMode.NORMAL || state.loudnessGainMb > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                IconButton(onClick = onTogglePlayPause) {
                    Icon(
                        if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Старт/Пауза",
                    )
                }
                IconButton(onClick = onNext, enabled = state.hasNext) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Следующий")
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Закрыть")
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@OptIn(UnstableApi::class)
@Composable
fun FullPlayerOverlay(
    state: PlayerUiState,
    positionMsFlow: StateFlow<Long>,
    playerInstance: Player?,
    controller: PlayerController,
    isInPictureInPicture: Boolean,
    onEnterPip: () -> Unit,
    onCollapse: () -> Unit,
    onDownloadRemoteStream: ((MediaEntry) -> Unit)? = null,
    customEqPresets: List<com.pontropy.ytplayer.data.CustomEqPreset> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val entry = state.currentEntry ?: return
    val context = LocalContext.current
    val activity = context as? Activity
    var isFullscreenLandscape by rememberSaveable { mutableStateOf(false) }
    var isScreenLocked by remember { mutableStateOf(false) }
    var showSleepDialog by rememberSaveable { mutableStateOf(false) }
    var showEqDialog by rememberSaveable { mutableStateOf(false) }
    var showAudioTracksDialog by rememberSaveable { mutableStateOf(false) }
    var showSubtitleTracksDialog by rememberSaveable { mutableStateOf(false) }
    var showSyncedLyrics by rememberSaveable { mutableStateOf(false) }
    var showQueueDialog by rememberSaveable { mutableStateOf(false) }
    var showLyricsEditorDialog by remember { mutableStateOf(false) }
    var editorOpenSnapshot by remember { mutableStateOf<com.pontropy.ytplayer.player.LyricsEditorOpenSnapshot?>(null) }
    val visualizerBars by controller.visualizerBars.collectAsStateWithLifecycle()

    DisposableEffect(activity) {
        onDispose {
            val win = activity?.window ?: return@onDispose
            val attrs = win.attributes
            if (attrs.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                win.attributes = attrs
            }
        }
    }

    LaunchedEffect(entry.id, isFullscreenLandscape) {
        if (!isFullscreenLandscape) {
            isScreenLocked = false
        }
    }

    LaunchedEffect(isInPictureInPicture, entry.isAudioOnly) {
        if (isInPictureInPicture || entry.isAudioOnly) {
            val win = activity?.window ?: return@LaunchedEffect
            val attrs = win.attributes
            if (attrs.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                win.attributes = attrs
            }
        }
    }

    LaunchedEffect(entry.id) {
        showSyncedLyrics = false
        isScreenLocked = false
    }

    var hadEnteredFullscreen by remember { mutableStateOf(false) }
    var isSeekDragging by remember { mutableStateOf(false) }

    LaunchedEffect(isFullscreenLandscape, entry.isAudioOnly, isInPictureInPicture) {
        val act = activity ?: return@LaunchedEffect
        val win = act.window
        if (entry.isAudioOnly && isFullscreenLandscape) {
            isFullscreenLandscape = false
            return@LaunchedEffect
        }
        if (isInPictureInPicture) {
            win?.let {
                WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
            return@LaunchedEffect
        }
        if (isFullscreenLandscape && !entry.isAudioOnly) {
            hadEnteredFullscreen = true
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            win?.let {
                WindowCompat.getInsetsController(it, it.decorView).apply {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    hide(WindowInsetsCompat.Type.systemBars())
                }
            }
        } else if (hadEnteredFullscreen) {
            hadEnteredFullscreen = false
            win?.let {
                WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            delay(450L)
            if (act.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    val latestIsInPip by rememberUpdatedState(isInPictureInPicture)
    DisposableEffect(activity) {
        onDispose {
            val act = activity ?: return@onDispose
            val win = act.window
            win?.let {
                WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
            if (!latestIsInPip && act.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                win?.decorView?.postDelayed(
                    {
                        if (act.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
                            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    },
                    450L,
                )
            } else if (latestIsInPip && act.requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            } else if (act.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) {
                win?.decorView?.postDelayed(
                    {
                        if (act.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    },
                    450L,
                ) ?: run {
                    act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
        }
    }

    BackHandler(enabled = !isInPictureInPicture) {
        isSeekDragging = false
        isScreenLocked = false
        if (isFullscreenLandscape) {
            isFullscreenLandscape = false
        } else {
            onCollapse()
        }
    }

    // Minimal PiP surface without chrome (video or compact audio fallback)
    if (isInPictureInPicture) {
        if (!entry.isAudioOnly) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
            ) {
                VideoPlayerSurface(
                    player = playerInstance,
                    useController = false,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!entry.thumbnailUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = entry.thumbnailUrl,
                            contentDescription = entry.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(MaterialTheme.shapes.small),
                        )
                    } else {
                        Icon(
                            Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (entry.artist.isNotBlank()) {
                            Text(
                                text = entry.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        return
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = if (!entry.isAudioOnly && isFullscreenLandscape) {
            Color.Black
        } else {
            MaterialTheme.colorScheme.background
        },
    ) {
        if (!entry.isAudioOnly && isFullscreenLandscape) {
            var showControls by remember { mutableStateOf(true) }
            LaunchedEffect(showControls, state.isPlaying, isSeekDragging) {
                if (showControls && state.isPlaying && !isSeekDragging) {
                    delay(3_500L)
                    showControls = false
                }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                VideoPlayerSurface(
                    player = playerInstance,
                    useController = false,
                    modifier = Modifier.fillMaxSize(),
                )
                VideoGestureOverlay(
                    locked = isScreenLocked,
                    positionMsFlow = positionMsFlow,
                    durationMs = state.durationMs,
                    onSingleTap = { showControls = !showControls },
                    onSeekDelta = { delta -> controller.seekBy(delta) },
                    onTogglePlayPause = { controller.togglePlayPause() },
                    modifier = Modifier.fillMaxSize(),
                )
                AnimatedVisibility(
                    visible = showControls,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (isScreenLocked) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .padding(20.dp),
                        ) {
                            IconButton(
                                onClick = { isScreenLocked = false },
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .background(Color.Black.copy(alpha = 0.65f), CircleShape),
                            ) {
                                Icon(Icons.Default.LockOpen, contentDescription = "Разблокировать экран", tint = Color.White)
                            }
                        }
                    } else {
                        FullscreenControlsOverlay(
                            entry = entry,
                            state = state,
                            positionMsFlow = positionMsFlow,
                            controller = controller,
                            onLockScreen = { isScreenLocked = true },
                            onExitFullscreen = {
                                isSeekDragging = false
                                isFullscreenLandscape = false
                            },
                            onDragStateChanged = { dragging -> isSeekDragging = dragging },
                        )
                    }
                }
            }
            return@Surface
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Top bar with EQ, Timer, Subtitles, PiP, Speed
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onCollapse,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Свернуть")
                }

                Text(
                    text = if (entry.isAudioOnly) "Аудиоплеер" else "Видеоплеер",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    if (entry.isRemoteStream && onDownloadRemoteStream != null) {
                        IconButton(
                            onClick = { onDownloadRemoteStream(entry) },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.Download,
                                contentDescription = "Скачать видео или аудио",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (state.audioTracks.size > 1) {
                        IconButton(
                            onClick = { showAudioTracksDialog = true },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.Audiotrack,
                                contentDescription = "Выбор аудиодорожки",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    if (!entry.isAudioOnly && state.subtitlesAvailable) {
                        IconButton(
                            onClick = {
                                if (state.availableSubtitleFiles.size > 1) {
                                    showSubtitleTracksDialog = true
                                } else {
                                    controller.toggleSubtitles()
                                }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.Subtitles,
                                contentDescription = "Субтитры",
                                tint = if (state.subtitlesEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                    IconButton(
                        onClick = { controller.toggleMute() },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            if (state.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (state.isMuted) "Включить звук" else "Без звука",
                            tint = if (state.isMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (entry.isAudioOnly || state.subtitleCues.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                showSyncedLyrics = !showSyncedLyrics
                                if (showSyncedLyrics && entry.isAudioOnly && state.subtitleCues.isEmpty() && !state.lyricsLoading) {
                                    controller.fetchLyricsForCurrentTrack(false)
                                }
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.Article,
                                contentDescription = if (entry.isAudioOnly) "Текст песни (.lrc)" else "Текст / таймкоды субтитров",
                                tint = if (showSyncedLyrics) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                    IconButton(
                        onClick = { showQueueDialog = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.QueueMusic,
                            contentDescription = "Очередь воспроизведения",
                            tint = if (state.queueEntries.size > 1) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    IconButton(
                        onClick = { showEqDialog = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = "Эквалайзер",
                            tint = if (state.isCustomEq || state.eqPreset != EqPresetMode.NORMAL || state.loudnessGainMb > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    IconButton(
                        onClick = { showSleepDialog = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Default.Timer,
                            contentDescription = "Таймер сна",
                            tint = if (state.sleepTimerRemainingMs != null || state.sleepAfterTrack) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    if (!entry.isAudioOnly) {
                        IconButton(
                            onClick = onEnterPip,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                Icons.Default.PictureInPictureAlt,
                                contentDescription = "Картинка в картинке",
                            )
                        }
                    }
                    TextButton(
                        onClick = { controller.cycleSpeed() },
                        modifier = Modifier.defaultMinSize(minWidth = 42.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = formatSpeedLabel(state.playbackSpeed),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            // Artwork or Video Surface
            if (!entry.isAudioOnly) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(MaterialTheme.shapes.medium)
                            .background(Color.Black),
                    ) {
                        VideoPlayerSurface(
                            player = playerInstance,
                            useController = false,
                            modifier = Modifier.fillMaxSize(),
                        )
                        VideoGestureOverlay(
                            positionMsFlow = positionMsFlow,
                            durationMs = state.durationMs,
                            onSingleTap = { controller.togglePlayPause() },
                            onSeekDelta = { delta -> controller.seekBy(delta) },
                            onTogglePlayPause = { controller.togglePlayPause() },
                            modifier = Modifier.fillMaxSize(),
                        )
                        IconButton(
                            onClick = { isFullscreenLandscape = true },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                        ) {
                            Icon(
                                Icons.Default.Fullscreen,
                                contentDescription = "На весь экран",
                                tint = Color.White,
                            )
                        }
                    }
                    if (showSyncedLyrics && state.subtitleCues.isNotEmpty()) {
                        SyncedLyricsPanel(
                            cues = state.subtitleCues,
                            isSynced = state.lyricsSynced,
                            positionMsFlow = positionMsFlow,
                            onSeekTo = { controller.seekTo(it) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(132.dp),
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (showSyncedLyrics) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = state.lyricsSource?.let { "Текст: $it" } ?: "Текст песни (LRCLIB)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                                    if (!entry.isRemoteStream && entry.filePath.isNotBlank()) {
                                        val lyricsReady = state.lyricsEntryId == entry.id && !state.lyricsLoading
                                        IconButton(
                                            onClick = {
                                                val snap = controller.prepareLyricsEditorOpen(entry)
                                                if (snap != null) {
                                                    editorOpenSnapshot = snap
                                                    showLyricsEditorDialog = true
                                                } else {
                                                    Toast.makeText(context, "Дождитесь загрузки текста песни", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            enabled = lyricsReady,
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = "Редактор .lrc",
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    TextButton(
                                        onClick = { controller.fetchLyricsForCurrentTrack(forceRefresh = true) },
                                        enabled = !state.lyricsLoading,
                                    ) {
                                        Text("Найти заново")
                                    }
                                }
                            }
                            when {
                                state.lyricsLoading -> {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(230.dp)
                                            .clip(MaterialTheme.shapes.large),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            androidx.compose.material3.CircularProgressIndicator()
                                        }
                                    }
                                }
                                state.subtitleCues.isNotEmpty() -> {
                                    SyncedLyricsPanel(
                                        cues = state.subtitleCues,
                                        isSynced = state.lyricsSynced,
                                        positionMsFlow = positionMsFlow,
                                        onSeekTo = { controller.seekTo(it) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(230.dp),
                                    )
                                }
                                else -> {
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(230.dp)
                                            .clip(MaterialTheme.shapes.large),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    ) {
                                        Column(
                                            modifier = Modifier.fillMaxSize().padding(16.dp),
                                            verticalArrangement = Arrangement.Center,
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = state.lyricsError ?: "Текст пока не загружен",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            Spacer(Modifier.height(8.dp))
                                            TextButton(onClick = { controller.fetchLyricsForCurrentTrack(true) }) {
                                                Text("Поискать на LRCLIB")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(240.dp)
                                    .clip(MaterialTheme.shapes.extraLarge)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (!entry.thumbnailUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = entry.thumbnailUrl,
                                        contentDescription = entry.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.MusicNote,
                                        contentDescription = null,
                                        modifier = Modifier.size(92.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .height(24.dp)
                                    .padding(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                visualizerBars.forEach { frac ->
                                    val barHeight = (4f + frac * 18f).dp
                                    Box(
                                        modifier = Modifier
                                            .width(6.dp)
                                            .height(barHeight)
                                            .clip(CircleShape)
                                            .background(
                                                if (state.isPlaying) {
                                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.55f + frac * 0.45f)
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                                                },
                                            ),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Track Metadata & Controls
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = buildList {
                        if (entry.artist.isNotBlank()) add(entry.artist)
                        if (entry.extension.isNotBlank()) add(entry.extension)
                        if (entry.qualityLabel.isNotBlank() &&
                            !entry.qualityLabel.equals(entry.extension, ignoreCase = true)
                        ) {
                            add(entry.qualityLabel)
                        }
                        if (state.sleepTimerRemainingMs != null) {
                            add("Сон: ${formatDurationMillis(state.sleepTimerRemainingMs)}")
                        } else if (state.sleepAfterTrack) {
                            add("Сон после трека")
                        }
                    }.joinToString(" • ")
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Seek bar isolated on positionMsFlow so VideoPlayerSurface never recomposes on ticks
                PlayerSeekSection(
                    positionMsFlow = positionMsFlow,
                    durationMs = state.durationMs,
                    onSeekTo = { target -> controller.seekTo(target) },
                )

                // Transport buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { controller.toggleShuffle() }) {
                        Icon(
                            Icons.Default.Shuffle,
                            contentDescription = "Перемешать",
                            tint = if (state.shuffleEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }

                    IconButton(onClick = { controller.skipPrevious() }) {
                        Icon(
                            Icons.Default.SkipPrevious,
                            contentDescription = "Предыдущий",
                            modifier = Modifier.size(32.dp),
                        )
                    }

                    FilledTonalIconButton(onClick = { controller.seekBy(-10_000L) }) {
                        Icon(Icons.Default.Replay10, contentDescription = "-10 сек")
                    }

                    FilledIconButton(
                        onClick = { controller.togglePlayPause() },
                        modifier = Modifier.size(64.dp),
                    ) {
                        Icon(
                            if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Старт/Пауза",
                            modifier = Modifier.size(34.dp),
                        )
                    }

                    FilledTonalIconButton(onClick = { controller.seekBy(10_000L) }) {
                        Icon(Icons.Default.Forward10, contentDescription = "+10 сек")
                    }

                    IconButton(
                        onClick = { controller.skipNext() },
                        enabled = state.hasNext,
                    ) {
                        Icon(
                            Icons.Default.SkipNext,
                            contentDescription = "Следующий",
                            modifier = Modifier.size(32.dp),
                        )
                    }

                    IconButton(onClick = { controller.toggleRepeatMode() }) {
                        val (repIcon, active) = when (state.repeatMode) {
                            Player.REPEAT_MODE_ONE -> Icons.Default.RepeatOne to true
                            Player.REPEAT_MODE_ALL -> Icons.Default.Repeat to true
                            else -> Icons.Default.Repeat to false
                        }
                        Icon(
                            repIcon,
                            contentDescription = "Повтор",
                            tint = if (active) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }

    if (showSleepDialog) {
        AlertDialog(
            onDismissRequest = { showSleepDialog = false },
            title = { Text("Таймер сна") },
            text = {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = state.sleepTimerRemainingMs == null && !state.sleepAfterTrack,
                        onClick = {
                            controller.setSleepTimerMinutes(null)
                            showSleepDialog = false
                        },
                        label = { Text("Выкл") },
                    )
                    listOf(15, 30, 60).forEach { mins ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                controller.setSleepTimerMinutes(mins)
                                showSleepDialog = false
                            },
                            label = { Text("$mins мин") },
                        )
                    }
                    FilterChip(
                        selected = state.sleepAfterTrack,
                        onClick = {
                            controller.setSleepAfterCurrentTrack(!state.sleepAfterTrack)
                            showSleepDialog = false
                        },
                        label = { Text("До конца трека") },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSleepDialog = false }) {
                    Text("Закрыть")
                }
            },
        )
    }

    if (showEqDialog) {
        AudioEqualizerDialog(
            state = state,
            controller = controller,
            customPresets = customEqPresets,
            onDismiss = { showEqDialog = false },
        )
    }

    if (showSubtitleTracksDialog) {
        AlertDialog(
            onDismissRequest = { showSubtitleTracksDialog = false },
            title = { Text("Дорожка субтитров") },
            text = {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (state.subtitlesEnabled) controller.toggleSubtitles()
                                showSubtitleTracksDialog = false
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = !state.subtitlesEnabled, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Отключить субтитры")
                    }
                    state.availableSubtitleFiles.forEach { subPath ->
                        val fileName = java.io.File(subPath).name
                        val isSelected = state.subtitlesEnabled && state.selectedSubtitlePath == subPath
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    controller.selectSubtitleFile(subPath)
                                    showSubtitleTracksDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = isSelected, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSubtitleTracksDialog = false }) { Text("Закрыть") }
            },
        )
    }

    if (showQueueDialog) {
        UpNextQueueDialog(
            state = state,
            controller = controller,
            onDismiss = { showQueueDialog = false },
        )
    }

    val activeEditorSnap = editorOpenSnapshot
    if (showLyricsEditorDialog && activeEditorSnap != null) {
        val editorTargetSnapshot = activeEditorSnap.entry
        LyricsEditorDialog(
            entryId = editorTargetSnapshot.id,
            initialText = activeEditorSnap.initialText,
            isTargetTrackActive = state.currentEntry?.id == editorTargetSnapshot.id,
            positionMsFlow = positionMsFlow,
            onDraftChange = { draft -> controller.rememberLyricsDraft(editorTargetSnapshot.id, draft) },
            onSave = { rawLrc ->
                controller.saveManualLyrics(
                    rawLrc,
                    targetEntry = editorTargetSnapshot,
                    expectedRevision = activeEditorSnap.expectedRevision,
                ) { ok, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    if (ok) {
                        showLyricsEditorDialog = false
                        editorOpenSnapshot = null
                    }
                }
            },
            onDismiss = {
                showLyricsEditorDialog = false
                editorOpenSnapshot = null
            },
        )
    }

    if (showAudioTracksDialog) {
        AlertDialog(
            onDismissRequest = { showAudioTracksDialog = false },
            title = { Text("Встроенные аудиодорожки") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(androidx.compose.foundation.rememberScrollState()),
                ) {
                    state.audioTracks.forEach { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    controller.selectInternalAudioTrack(track)
                                    showAudioTracksDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = track.isSelected,
                                onClick = {
                                    controller.selectInternalAudioTrack(track)
                                    showAudioTracksDialog = false
                                },
                            )
                            Text(track.label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAudioTracksDialog = false }) {
                    Text("Закрыть")
                }
            },
        )
    }
}

@Composable
private fun PlayerSeekSection(
    positionMsFlow: StateFlow<Long>,
    durationMs: Long,
    onSeekTo: (Long) -> Unit,
    onDragStateChanged: (Boolean) -> Unit = {},
) {
    val positionMs by positionMsFlow.collectAsStateWithLifecycle()
    val duration = durationMs.coerceAtLeast(1L)
    var isDragging by remember { mutableStateOf(false) }
    val latestOnDragStateChanged by rememberUpdatedState(onDragStateChanged)
    DisposableEffect(Unit) {
        onDispose {
            if (isDragging) {
                latestOnDragStateChanged(false)
            }
        }
    }
    var dragProgress by remember { mutableFloatStateOf(0f) }
    val sliderValue = if (isDragging) {
        dragProgress
    } else {
        (positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    }

    Column {
        Slider(
            value = sliderValue,
            onValueChange = { value ->
                if (!isDragging) onDragStateChanged(true)
                isDragging = true
                dragProgress = value
            },
            onValueChangeFinished = {
                onSeekTo((dragProgress * duration).toLong())
                isDragging = false
                onDragStateChanged(false)
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatDurationMillis(
                    if (isDragging) (dragProgress * duration).toLong() else positionMs
                ),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = formatDurationMillis(durationMs),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoPlayerSurface(
    player: Player?,
    useController: Boolean,
    modifier: Modifier = Modifier,
    onSurfaceTap: (() -> Unit)? = null,
) {
    val latestOnTap by rememberUpdatedState(onSurfaceTap)
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                setKeepContentOnPlayerReset(true)
                this.useController = useController
                if (!useController) {
                    hideController()
                    setOnClickListener { latestOnTap?.invoke() }
                }
                this.player = player
            }
        },
        update = { view ->
            if (view.useController != useController) {
                view.useController = useController
                if (!useController) {
                    view.hideController()
                    view.setOnClickListener { latestOnTap?.invoke() }
                } else {
                    view.setOnClickListener(null)
                    view.isClickable = false
                }
            }
            if (view.player !== player) {
                view.player = player
            }
        },
        onRelease = { view ->
            view.setOnClickListener(null)
            view.player = null
        },
        modifier = modifier,
    )
}

@Composable
private fun VideoGestureOverlay(
    onSingleTap: () -> Unit,
    onSeekDelta: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    positionMsFlow: StateFlow<Long>,
    modifier: Modifier = Modifier,
    locked: Boolean = false,
    durationMs: Long = 0L,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    var hudIcon by remember { mutableStateOf<ImageVector?>(null) }
    var hudLabel by remember { mutableStateOf<String?>(null) }
    var seekBadgeLeft by remember { mutableStateOf<String?>(null) }
    var seekBadgeRight by remember { mutableStateOf<String?>(null) }
    var hudSeq by remember { mutableStateOf(0) }

    val latestSingleTap by rememberUpdatedState(onSingleTap)
    val latestSeekDelta by rememberUpdatedState(onSeekDelta)
    val latestTogglePlay by rememberUpdatedState(onTogglePlayPause)
    val latestLocked by rememberUpdatedState(locked)
    val latestPositionMsFlow by rememberUpdatedState(positionMsFlow)
    val latestDurationMs by rememberUpdatedState(durationMs)

    LaunchedEffect(hudSeq) {
        if (hudSeq > 0) {
            delay(950L)
            hudIcon = null
            hudLabel = null
            seekBadgeLeft = null
            seekBadgeRight = null
        }
    }

    Box(
        modifier = modifier
            .onSizeChanged { boxSize = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { latestSingleTap() },
                    onDoubleTap = { offset ->
                        if (latestLocked) return@detectTapGestures
                        val width = boxSize.width.coerceAtLeast(1)
                        val relX = offset.x / width
                        when {
                            relX < 0.42f -> {
                                latestSeekDelta(-10_000L)
                                seekBadgeLeft = "« 10 сек"
                                seekBadgeRight = null
                                hudIcon = Icons.Default.Replay10
                                hudLabel = "-10 сек"
                                hudSeq++
                            }
                            relX > 0.58f -> {
                                latestSeekDelta(10_000L)
                                seekBadgeRight = "10 сек »"
                                seekBadgeLeft = null
                                hudIcon = Icons.Default.Forward10
                                hudLabel = "+10 сек"
                                hudSeq++
                            }
                            else -> {
                                latestTogglePlay()
                            }
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                var accumHorizontalDeltaMs = 0L
                detectHorizontalDragGestures(
                    onDragStart = { accumHorizontalDeltaMs = 0L },
                    onHorizontalDrag = { _, dragAmount ->
                        if (latestLocked) return@detectHorizontalDragGestures
                        val width = boxSize.width.coerceAtLeast(240).toFloat()
                        val stepMs = ((dragAmount / width) * 90_000f).toLong()
                        accumHorizontalDeltaMs += stepMs
                        val sign = if (accumHorizontalDeltaMs >= 0L) "+" else ""
                        val secs = accumHorizontalDeltaMs / 1000L
                        val previewPos = (latestPositionMsFlow.value + accumHorizontalDeltaMs).coerceAtLeast(0L)
                            .let { if (latestDurationMs > 0L) it.coerceAtMost(latestDurationMs) else it }
                        hudIcon = if (accumHorizontalDeltaMs >= 0L) Icons.Default.FastForward else Icons.Default.FastRewind
                        hudLabel = "${sign}${secs} сек • ${formatDurationMillis(previewPos)}"
                        seekBadgeLeft = null
                        seekBadgeRight = null
                        hudSeq++
                    },
                    onDragEnd = {
                        if (!latestLocked && abs(accumHorizontalDeltaMs) >= 1500L) {
                            latestSeekDelta(accumHorizontalDeltaMs)
                        }
                        accumHorizontalDeltaMs = 0L
                    },
                    onDragCancel = { accumHorizontalDeltaMs = 0L },
                )
            }
            .pointerInput(Unit) {
                var dragLeftSide = true
                var startBrightness = 0.5f
                var brightnessFraction = 0.5f
                var volumeFraction = 0.5f

                detectVerticalDragGestures(
                    onDragStart = { start ->
                        if (latestLocked) return@detectVerticalDragGestures
                        val width = boxSize.width.coerceAtLeast(1)
                        dragLeftSide = start.x < width / 2f
                        if (dragLeftSide) {
                            val win = activity?.window
                            val attr = win?.attributes?.screenBrightness ?: -1f
                            startBrightness = if (attr in 0f..1f) {
                                attr
                            } else {
                                runCatching {
                                    Settings.System.getInt(
                                        context.contentResolver,
                                        Settings.System.SCREEN_BRIGHTNESS,
                                    ) / 255f
                                }.getOrDefault(0.5f)
                            }
                            brightnessFraction = startBrightness.coerceIn(0.05f, 1.0f)
                        } else if (audioManager != null) {
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                            volumeFraction = (curVol.toFloat() / maxVol).coerceIn(0f, 1f)
                        }
                    },
                    onVerticalDrag = { _, dragAmount ->
                        if (latestLocked) return@detectVerticalDragGestures
                        val h = boxSize.height.coerceAtLeast(200).toFloat()
                        val delta = (-dragAmount / h) * 1.35f
                        if (dragLeftSide) {
                            brightnessFraction = (brightnessFraction + delta).coerceIn(0.05f, 1.0f)
                            activity?.window?.let { win ->
                                val params = win.attributes
                                params.screenBrightness = brightnessFraction
                                win.attributes = params
                            }
                            hudIcon = Icons.Default.BrightnessHigh
                            hudLabel = "Яркость ${(brightnessFraction * 100f).roundToInt()}%"
                            hudSeq++
                        } else if (audioManager != null) {
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            volumeFraction = (volumeFraction + delta).coerceIn(0f, 1f)
                            val targetVol = (volumeFraction * maxVol).roundToInt().coerceIn(0, maxVol)
                            runCatching {
                                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                            }
                            hudIcon = Icons.AutoMirrored.Filled.VolumeUp
                            hudLabel = "Громкость ${(volumeFraction * 100f).roundToInt()}%"
                            hudSeq++
                        }
                    },
                )
            },
    ) {
        if (seekBadgeLeft != null) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 24.dp),
            ) {
                Text(
                    text = seekBadgeLeft.orEmpty(),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        if (seekBadgeRight != null) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.6f),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 24.dp),
            ) {
                Text(
                    text = seekBadgeRight.orEmpty(),
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        if (hudLabel != null && seekBadgeLeft == null && seekBadgeRight == null) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = Color.Black.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    hudIcon?.let { icon ->
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Text(
                        text = hudLabel.orEmpty(),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun FullscreenControlsOverlay(
    entry: MediaEntry,
    state: PlayerUiState,
    positionMsFlow: StateFlow<Long>,
    controller: PlayerController,
    onLockScreen: () -> Unit = {},
    onExitFullscreen: () -> Unit,
    onDragStateChanged: (Boolean) -> Unit = {},
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.34f))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = entry.title,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { controller.cycleSpeed() }) {
                Text(
                    text = formatSpeedLabel(state.playbackSpeed),
                    color = Color.White,
                )
            }
            IconButton(
                onClick = onLockScreen,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                Icon(
                    Icons.Default.Lock,
                    contentDescription = "Блокировка экрана",
                    tint = Color.White,
                )
            }
            Spacer(Modifier.width(6.dp))
            IconButton(
                onClick = onExitFullscreen,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                Icon(
                    Icons.Default.FullscreenExit,
                    contentDescription = "Выйти из полноэкранного режима",
                    tint = Color.White,
                )
            }
        }

        Row(
            modifier = Modifier.align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { controller.seekBy(-10_000L) },
                modifier = Modifier
                    .size(52.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                Icon(Icons.Default.Replay10, contentDescription = "-10 сек", tint = Color.White)
            }
            IconButton(
                onClick = { controller.togglePlayPause() },
                modifier = Modifier
                    .size(64.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            ) {
                Icon(
                    if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = "Старт/Пауза",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(34.dp),
                )
            }
            IconButton(
                onClick = { controller.seekBy(10_000L) },
                modifier = Modifier
                    .size(52.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                Icon(Icons.Default.Forward10, contentDescription = "+10 сек", tint = Color.White)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
        ) {
            PlayerSeekSection(
                positionMsFlow = positionMsFlow,
                durationMs = state.durationMs,
                onSeekTo = { controller.seekTo(it) },
                onDragStateChanged = onDragStateChanged,
            )
        }
    }
}

private fun formatSpeedLabel(speed: Float): String {
    val rounded = kotlin.math.round(speed * 100f) / 100f
    return if (rounded == rounded.toInt().toFloat()) {
        "${rounded.toInt()}.0x"
    } else {
        "${rounded.toString().trimEnd('0').trimEnd('.')}x"
    }
}

@Composable
private fun SyncedLyricsPanel(
    cues: List<SubtitleCue>,
    positionMsFlow: StateFlow<Long>,
    onSeekTo: (Long) -> Unit,
    isSynced: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val positionMs by positionMsFlow.collectAsStateWithLifecycle()
    val activeIdx = remember(cues, positionMs, isSynced) {
        if (isSynced) SubtitleParser.findActiveCueIndex(cues, positionMs) else -1
    }
    val listState = rememberLazyListState()

    LaunchedEffect(activeIdx, isSynced) {
        if (isSynced && activeIdx in cues.indices) {
            listState.animateScrollToItem(index = activeIdx)
        }
    }

    Surface(
        modifier = modifier.clip(MaterialTheme.shapes.large),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(cues, key = { idx, cue -> "${idx}_${cue.startMs}" }) { idx, cue ->
                val isActive = isSynced && idx == activeIdx
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .clickable(enabled = isSynced) { onSeekTo(cue.startMs) }
                        .background(
                            if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            } else {
                                Color.Transparent
                            }
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    if (isSynced) {
                        Text(
                            text = formatDurationMillis(cue.startMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isActive) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                    Text(
                        text = cue.text,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal,
                        color = if (isActive) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioEqualizerDialog(
    state: PlayerUiState,
    controller: PlayerController,
    onDismiss: () -> Unit,
    customPresets: List<com.pontropy.ytplayer.data.CustomEqPreset> = emptyList(),
) {
    var presetSaveName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Звук и эквалайзер") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    EqPresetMode.entries.forEach { preset ->
                        FilterChip(
                            selected = !state.isCustomEq && state.eqPreset == preset,
                            onClick = { controller.setEqPreset(preset) },
                            label = { Text(preset.label) },
                        )
                    }
                    customPresets.forEach { custom ->
                        FilterChip(
                            selected = state.customEqPresetId == custom.id,
                            onClick = { controller.applyCustomEqPreset(custom) },
                            label = { Text(custom.name) },
                            trailingIcon = {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = "Удалить пресет",
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clickable { controller.deleteCustomEqPreset(custom.id) },
                                )
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = presetSaveName,
                        onValueChange = { presetSaveName = it },
                        label = { Text("Сохранить профиль") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            controller.saveCurrentEqAsCustom(presetSaveName)
                            presetSaveName = ""
                        },
                        enabled = presetSaveName.trim().isNotEmpty(),
                    ) {
                        Text("Ок")
                    }
                }

                if (state.eqBands.isNotEmpty()) {
                    HorizontalDivider()
                    Text(
                        text = if (state.isCustomEq) "Полосы частот (Свой профиль)" else "Полосы частот",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val minRange = state.eqBandMinMb.toFloat()
                    val maxRange = state.eqBandMaxMb.toFloat().coerceAtLeast(minRange + 100f)
                    state.eqBands.forEach { band ->
                        val dbText = String.format(Locale.US, "%+.1f дБ", band.levelMb / 100.0f)
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = band.label,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = dbText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Slider(
                                value = band.levelMb.toFloat().coerceIn(minRange, maxRange),
                                onValueChange = { controller.setEqBandLevel(band.index, it.roundToInt(), persist = false) },
                                onValueChangeFinished = { controller.commitEqState() },
                                valueRange = minRange..maxRange,
                            )
                        }
                    }
                }

                HorizontalDivider()
                Column {
                    Text(
                        text = "Усиление громкости: +${state.loudnessGainMb / 100} дБ",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Slider(
                        value = state.loudnessGainMb.toFloat(),
                        onValueChange = { controller.setLoudnessGainMb(it.roundToInt(), persist = false) },
                        onValueChangeFinished = { controller.commitEqState() },
                        valueRange = 0f..1500f,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { controller.resetEqualizer() }) {
                Text("Сброс")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Готово")
            }
        },
    )
}

@Composable
private fun UpNextQueueDialog(
    state: PlayerUiState,
    controller: PlayerController,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Очередь (${state.queueEntries.size})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.queueEntries.size > 1) {
                    IconButton(
                        onClick = { controller.clearUpcomingQueue() },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(Icons.Default.ClearAll, contentDescription = "Очистить следующие")
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.currentEntry?.isAudioOnly == true) {
                    OutlinedButton(
                        onClick = { controller.requestMoreWaveTracks(autoAdvance = false) },
                        enabled = !state.waveLoading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(if (state.waveLoading) "Подбираем похожие треки..." else "🌊 Добавить Поток (Beta)")
                    }
                }
                if (state.queueEntries.isEmpty()) {
                    Text(
                        text = "Очередь воспроизведения пуста.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(state.queueEntries) { idx, qItem ->
                            val isNow = idx == state.currentQueueIndex
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (isNow) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { controller.playQueueItemAt(idx) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = (if (isNow) "▶ " else "") + qItem.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = if (isNow) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (qItem.artist.isNotBlank()) {
                                            Text(
                                                text = qItem.artist,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (idx > 0) {
                                        IconButton(
                                            onClick = { controller.moveQueueItem(idx, idx - 1) },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Выше", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    if (idx + 1 < state.queueEntries.size) {
                                        IconButton(
                                            onClick = { controller.moveQueueItem(idx, idx + 1) },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Ниже", modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    IconButton(
                                        onClick = { controller.removeQueueItem(idx) },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(Icons.Default.Close, contentDescription = "Убрать", modifier = Modifier.size(15.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Готово")
            }
        },
    )
}

@Composable
private fun LyricsEditorDialog(
    entryId: String,
    initialText: String,
    isTargetTrackActive: Boolean = true,
    positionMsFlow: StateFlow<Long>,
    onDraftChange: (String) -> Unit = {},
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var editorText by rememberSaveable(entryId) { mutableStateOf(initialText) }
    var activeLineIdx by rememberSaveable(entryId) { mutableIntStateOf(0) }
    val tsPrefixRegex = remember { Regex("""^(\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]\s*)+""") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Редактор текста и таймингов (.lrc)") },
        text = {
            val splitLines = editorText.split('\n')
            val nextStampIdx = (activeLineIdx until splitLines.size).firstOrNull { splitLines[it].isNotBlank() }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            val exactMs = positionMsFlow.value
                            val lines = editorText.split('\n').toMutableList()
                            while (activeLineIdx < lines.size && lines[activeLineIdx].isBlank()) {
                                activeLineIdx++
                            }
                            if (activeLineIdx < lines.size) {
                                val ts = LyricsClient.formatLrcTimestamp(exactMs)
                                val clean = tsPrefixRegex.replace(lines[activeLineIdx], "").trim()
                                lines[activeLineIdx] = "$ts $clean".trim()
                                editorText = lines.joinToString("\n")
                                activeLineIdx++
                                while (activeLineIdx < lines.size && lines[activeLineIdx].isBlank()) {
                                    activeLineIdx++
                                }
                            }
                        },
                        enabled = isTargetTrackActive && nextStampIdx != null,
                        modifier = Modifier.weight(1f),
                    ) {
                        val stampLabel = when {
                            !isTargetTrackActive -> "Трек сменился"
                            nextStampIdx != null -> "⏱ Строка #${nextStampIdx + 1}"
                            else -> "✓ Все строки размечены"
                        }
                        Text(stampLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = {
                            editorText = editorText.split('\n')
                                .joinToString("\n") { tsPrefixRegex.replace(it, "").trim() }
                            activeLineIdx = 0
                        },
                    ) {
                        Text("Сброс")
                    }
                }
                OutlinedTextField(
                    value = editorText,
                    onValueChange = { newText ->
                        val oldLines = editorText.split('\n')
                        val newLines = newText.split('\n')
                        val maxNewIdx = (newLines.size - 1).coerceAtLeast(0)
                        if (oldLines.size != newLines.size) {
                            val minLen = minOf(oldLines.size, newLines.size)
                            var prefix = 0
                            while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
                                prefix++
                            }
                            var suffix = 0
                            while (suffix < minLen - prefix &&
                                oldLines[oldLines.lastIndex - suffix] == newLines[newLines.lastIndex - suffix]
                            ) {
                                suffix++
                            }
                            activeLineIdx = when {
                                activeLineIdx < prefix -> activeLineIdx.coerceIn(0, maxNewIdx)
                                activeLineIdx >= oldLines.size - suffix ->
                                    (activeLineIdx + (newLines.size - oldLines.size)).coerceIn(0, maxNewIdx)
                                else -> activeLineIdx.coerceIn(0, maxNewIdx)
                            }
                        } else if (activeLineIdx > maxNewIdx) {
                            activeLineIdx = maxNewIdx
                        }
                        editorText = newText
                        onDraftChange(newText)
                    },
                    placeholder = { Text("[00:12.50] Первая строка...") },
                    minLines = 7,
                    maxLines = 11,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 260.dp),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(editorText) },
                enabled = editorText.isNotBlank(),
            ) {
                Text("Сохранить .lrc")
            }
        },
    )
}
