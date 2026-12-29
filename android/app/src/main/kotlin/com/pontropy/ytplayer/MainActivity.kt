package com.pontropy.ytplayer

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon as AndroidIcon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Rational
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.pontropy.ytplayer.data.AppSection
import com.pontropy.ytplayer.data.AppSettings
import com.pontropy.ytplayer.data.AppThemeMode
import com.pontropy.ytplayer.data.AppUpdateUiState
import com.pontropy.ytplayer.data.AudioLanguages
import com.pontropy.ytplayer.data.ChannelProfileUiState
import com.pontropy.ytplayer.data.MediaEntry
import com.pontropy.ytplayer.data.MediaPlatform
import com.pontropy.ytplayer.data.MusicArtistUiState
import com.pontropy.ytplayer.data.MusicSourceProbeState
import com.pontropy.ytplayer.data.PendingDownloadSpec
import com.pontropy.ytplayer.data.PreviewState
import com.pontropy.ytplayer.data.ProfileBackupManager
import com.pontropy.ytplayer.data.QueueItemStatus
import com.pontropy.ytplayer.data.SearchResultEntry
import com.pontropy.ytplayer.data.SearchSource
import com.pontropy.ytplayer.data.StreamResolveState
import com.pontropy.ytplayer.data.UrlValidator
import com.pontropy.ytplayer.data.YoutubeApiClient
import com.pontropy.ytplayer.ui.download.DownloadPickerSheet
import com.pontropy.ytplayer.ui.download.DownloadTabScreen
import com.pontropy.ytplayer.ui.download.MusicSourcePickerSheet
import com.pontropy.ytplayer.ui.formatFileSize
import com.pontropy.ytplayer.ui.library.LibraryTabScreen
import com.pontropy.ytplayer.ui.player.AudioEqualizerDialog
import com.pontropy.ytplayer.ui.player.FullPlayerOverlay
import com.pontropy.ytplayer.ui.player.MiniPlayerBar
import com.pontropy.ytplayer.ui.search.SearchTabScreen
import com.pontropy.ytplayer.ui.search.StreamResolveBanner
import com.pontropy.ytplayer.ui.settings.LanSyncDialog
import com.pontropy.ytplayer.ui.settings.SettingsTabScreen
import com.pontropy.ytplayer.ui.settings.YouTubeWebLoginDialog
import com.pontropy.ytplayer.ui.theme.YTPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class AppTab(val title: String, val icon: ImageVector) {
    DOWNLOAD("Загрузка", Icons.Default.Download),
    SEARCH("Поиск", Icons.Default.Search),
    LIBRARY("Медиатека", Icons.Default.VideoLibrary),
    SETTINGS("Настройки", Icons.Default.Settings),
}

class MainActivity : ComponentActivity() {

    private var pendingSharedUrl by mutableStateOf<String?>(null)
    private var pendingSharedMultipleUrls by mutableStateOf<List<String>?>(null)
    private var openFullPlayerNonce by mutableStateOf(0)
    private var isInPipState by mutableStateOf(false)
    private var activeVideoInFullPlayer = false
    private var pendingSnackbarMessage by mutableStateOf<Pair<Long, String>?>(null)
    private var windowFocusTick by mutableStateOf(0)
    private var pendingCoverEntryId: String? = null
    private var pickedCoverResult by mutableStateOf<Pair<String, String>?>(null)
    private var pendingExportM3uPlaylistId: String? = null
    private var pendingUnknownSourcesInstall: Pair<File, com.pontropy.ytplayer.data.ReleaseUpdateInfo>? = null
    private var isPreparingApkInstall = false

    private fun savePendingUnknownSourcesInstall(
        apkFile: File,
        release: com.pontropy.ytplayer.data.ReleaseUpdateInfo,
    ) {
        getSharedPreferences("pending_apk_install", MODE_PRIVATE)
            .edit()
            .putString("apk_path", apkFile.absolutePath)
            .putLong("apk_size", release.apkSizeBytes)
            .putString("apk_sha256", release.apkSha256)
            .putString("tag_name", release.tagName)
            .putString("release_name", release.releaseName)
            .putString("apk_url", release.apkUrl)
            .putString("apk_name", release.apkName)
            .apply()
    }

    private fun consumePersistedUnknownSourcesInstall(): Pair<File, com.pontropy.ytplayer.data.ReleaseUpdateInfo>? {
        val prefs = getSharedPreferences("pending_apk_install", MODE_PRIVATE)
        val path = prefs.getString("apk_path", null)?.takeIf { it.isNotBlank() } ?: return null
        val size = prefs.getLong("apk_size", 0L)
        val sha = prefs.getString("apk_sha256", null)
        val tag = prefs.getString("tag_name", "") ?: ""
        val relName = prefs.getString("release_name", tag) ?: tag
        val apkUrl = prefs.getString("apk_url", null)
        val apkName = prefs.getString("apk_name", null)
        prefs.edit().clear().apply()
        val f = File(path)
        if (!f.isFile) return null
        val rel = com.pontropy.ytplayer.data.ReleaseUpdateInfo(
            tagName = tag,
            releaseName = relName,
            notes = "",
            htmlUrl = "",
            apkUrl = apkUrl,
            apkName = apkName,
            apkSizeBytes = size,
            isNewerThanCurrent = true,
            apkSha256 = sha,
        )
        return f to rel
    }

    private fun clearPersistedUnknownSourcesInstall() {
        getSharedPreferences("pending_apk_install", MODE_PRIVATE).edit().clear().apply()
    }

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val pending = pendingUnknownSourcesInstall ?: consumePersistedUnknownSourcesInstall()
        pendingUnknownSourcesInstall = null
        clearPersistedUnknownSourcesInstall()
        if (pending != null &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls())
        ) {
            installApkSafely(application as YTPlayerApplication, pending.first, pending.second, isBackgroundCallback = false)
        }
    }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val app = application as? YTPlayerApplication ?: return
            when (intent?.getIntExtra(EXTRA_PIP_CONTROL_CODE, -1)) {
                PIP_CONTROL_RW -> app.playerController.seekBy(-10_000L)
                PIP_CONTROL_PLAY_PAUSE -> app.playerController.togglePlayPause()
                PIP_CONTROL_FF -> app.playerController.seekBy(10_000L)
            }
        }
    }

    private val pickCoverImageLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val targetEntryId = pendingCoverEntryId
        pendingCoverEntryId = null
        if (uri != null && !targetEntryId.isNullOrBlank()) {
            lifecycleScope.launch(Dispatchers.IO) {
                val mime = contentResolver.getType(uri).orEmpty().lowercase()
                val ext = when {
                    "png" in mime -> "png"
                    "webp" in mime -> "webp"
                    else -> "jpg"
                }
                val now = System.currentTimeMillis()
                cacheDir.listFiles { f ->
                    f.isFile && f.name.startsWith("picked_cover_") && (now - f.lastModified() > 10 * 60_000L)
                }?.forEach { it.delete() }
                val dest = File(cacheDir, "picked_cover_${now}.$ext")
                val ok = runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    }
                    dest.isFile && dest.length() > 256L
                }.getOrDefault(false)
                if (ok) {
                    withContext(Dispatchers.Main) { pickedCoverResult = targetEntryId to dest.absolutePath }
                } else {
                    dest.delete()
                }
            }
        }
    }

    private val exportM3uLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("audio/x-mpegurl")
    ) { uri ->
        val plId = pendingExportM3uPlaylistId
        pendingExportM3uPlaylistId = null
        if (uri != null && !plId.isNullOrBlank()) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch(Dispatchers.IO) {
                val res = runCatching {
                    val content = app.libraryRepository.exportM3uPlaylist(plId)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error("Ошибка записи")
                }
                withContext(Dispatchers.Main) {
                    pendingSnackbarMessage = System.currentTimeMillis() to res.fold(
                        onSuccess = { "Плейлист .m3u8 сохранён" },
                        onFailure = { "Ошибка экспорта: ${it.message}" },
                    )
                }
            }
        }
    }

    private val importM3uLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch(Dispatchers.IO) {
                val res = runCatching {
                    val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Не удалось открыть .m3u")
                    app.libraryRepository.importM3uPlaylist("", raw)
                }
                withContext(Dispatchers.Main) {
                    pendingSnackbarMessage = System.currentTimeMillis() to res.fold(
                        onSuccess = { (pl, matched) ->
                            if (pl != null) "Импортирован «${pl.name}» (совпало треков: $matched)"
                            else "Плейлист пуст"
                        },
                        onFailure = { "Ошибка импорта .m3u: ${it.message}" },
                    )
                }
            }
        }
    }

    private val exportProfileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch(Dispatchers.IO) {
                val res = runCatching {
                    val s = app.settingsRepository.settingsFlow.first()
                    val backup = ProfileBackupManager.buildBackup(
                        settings = s,
                        entries = app.libraryRepository.entries.value,
                        playlists = app.libraryRepository.playlists.value,
                        history = app.historyRepository.entries.value,
                    )
                    val jsonStr = ProfileBackupManager.encodeBackup(backup)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(jsonStr.toByteArray(Charsets.UTF_8))
                    } ?: error("Не удалось открыть файл для записи")
                }
                withContext(Dispatchers.Main) {
                    pendingSnackbarMessage = System.currentTimeMillis() to res.fold(
                        onSuccess = { "Профиль (подписки, плейлисты, история) экспортирован" },
                        onFailure = { "Ошибка экспорта: ${it.message}" },
                    )
                }
            }
        }
    }

    private val importProfileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch(Dispatchers.IO) {
                val res = runCatching {
                    val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                        it.readText()
                    } ?: error("Не удалось прочитать файл")
                    val backup = ProfileBackupManager.decodeBackup(raw)
                    ProfileBackupManager.applyBackup(
                        backup = backup,
                        settingsRepository = app.settingsRepository,
                        libraryRepository = app.libraryRepository,
                        historyRepository = app.historyRepository,
                    )
                }
                withContext(Dispatchers.Main) {
                    pendingSnackbarMessage = System.currentTimeMillis() to res.fold(
                        onSuccess = { r ->
                            "Импортировано: подписок +${r.subscriptionsAdded}, плейлистов +${r.playlistsAdded}, истории +${r.historyAdded}"
                        },
                        onFailure = { "Ошибка импорта JSON: ${it.message}" },
                    )
                }
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Notification permission handled cleanly by Foreground services if granted. */ }

    private val pickVideoTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val granted = runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.isSuccess
            if (granted) {
                val app = application as YTPlayerApplication
                lifecycleScope.launch { app.settingsRepository.setVideoTreeUri(uri.toString()) }
            } else {
                pendingSnackbarMessage = System.currentTimeMillis() to "Не удалось сохранить доступ к папке — выберите доступную для записи папку"
            }
        }
    }

    private val pickMusicTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val granted = runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }.isSuccess
            if (granted) {
                val app = application as YTPlayerApplication
                lifecycleScope.launch { app.settingsRepository.setMusicTreeUri(uri.toString()) }
            } else {
                pendingSnackbarMessage = System.currentTimeMillis() to "Не удалось сохранить доступ к папке — выберите доступную для записи папку"
            }
        }
    }

    private val pickCookiesFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch(Dispatchers.IO) {
                val ok = runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        val bytes = input.readBytes()
                        if (bytes.isEmpty()) error("Пустой файл")
                        File(filesDir, "cookies.txt").writeBytes(bytes)
                    } ?: error("Не удалось открыть файл")
                }.isSuccess
                if (ok) {
                    app.settingsRepository.setHasCookiesFile(true)
                }
            }
        }
    }

    @kotlin.OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isInPipState = isInPictureInPictureMode
        enableEdgeToEdge()
        applyPreferredHighRefreshRate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipActionReceiver, IntentFilter(ACTION_PIP_CONTROL), RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(pipActionReceiver, IntentFilter(ACTION_PIP_CONTROL))
        }
        if (savedInstanceState != null) {
            pendingCoverEntryId = savedInstanceState.getString(STATE_PENDING_COVER_ENTRY_ID)
            pendingExportM3uPlaylistId = savedInstanceState.getString(STATE_PENDING_EXPORT_M3U_ID)
        } else {
            handleIncomingIntent(intent)
        }
        requestNotificationsIfNeeded()

        addOnPictureInPictureModeChangedListener { info ->
            isInPipState = info.isInPictureInPictureMode
            if (!info.isInPictureInPictureMode && lifecycle.currentState == Lifecycle.State.CREATED) {
                val st = (application as YTPlayerApplication).playerController.state.value
                if (st.isPlaying && st.currentEntry?.isAudioOnly == false) {
                    (application as YTPlayerApplication).playerController.togglePlayPause()
                }
            }
        }

        val app = application as YTPlayerApplication

        setContent {
            val loadedSettings by app.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
                initialValue = null
            )
            val initialTheme = remember {
                val raw = getSharedPreferences("yt_player_ui", MODE_PRIVATE).getString("theme_mode", null)
                AppThemeMode.entries.firstOrNull { it.name == raw } ?: AppThemeMode.NOTHING_OS
            }
            val settings = loadedSettings ?: run {
                YTPlayerTheme(themeMode = initialTheme) { Surface(Modifier.fillMaxSize()) {} }
                return@setContent
            }
            LaunchedEffect(settings.themeMode) {
                getSharedPreferences("yt_player_ui", MODE_PRIVATE)
                    .edit()
                    .putString("theme_mode", settings.themeMode.name)
                    .apply()
            }
            val engineState by app.engineInitState.collectAsStateWithLifecycle()
            val previewState by app.downloadController.preview.collectAsStateWithLifecycle()
            val playlistState by app.downloadController.playlistState.collectAsStateWithLifecycle()
            val searchState by app.downloadController.searchState.collectAsStateWithLifecycle()
            val channelProfileState by app.downloadController.channelProfileState.collectAsStateWithLifecycle()
            val musicArtistState by app.downloadController.musicArtistState.collectAsStateWithLifecycle()
            val musicSourceProbeState by app.downloadController.musicSourceProbeState.collectAsStateWithLifecycle()
            val streamResolveState by app.downloadController.streamResolveState.collectAsStateWithLifecycle()
            val isCheckingSubscriptions by app.downloadController.isCheckingSubscriptions.collectAsStateWithLifecycle()
            val progressState by app.downloadController.progress.collectAsStateWithLifecycle()
            val queue by app.downloadController.queue.collectAsStateWithLifecycle()
            val allLibraryEntries by app.libraryRepository.entries.collectAsStateWithLifecycle()
            val libraryEntries = remember(allLibraryEntries) {
                val existing = allLibraryEntries.map { it.id }.toSet()
                allLibraryEntries.filter { it.mergedInto !in existing }
            }
            val userPlaylists by app.libraryRepository.playlists.collectAsStateWithLifecycle()
            val historyEntries by app.historyRepository.entries.collectAsStateWithLifecycle()
            val enqueueNotice by app.downloadController.enqueueNotice.collectAsStateWithLifecycle()
            val retryingExportIds by app.downloadController.retryingExportIds.collectAsStateWithLifecycle()
            val retryingLyricsIds by app.downloadController.retryingLyricsIds.collectAsStateWithLifecycle()
            val playerState by app.playerController.state.collectAsStateWithLifecycle()
            val playerInstance by app.playerController.playerInstance.collectAsStateWithLifecycle()
            val updateState by app.updateState.collectAsStateWithLifecycle()
            val pendingUpdateInstall by app.pendingUpdateInstall.collectAsStateWithLifecycle()
            val reorgState by app.reorgState.collectAsStateWithLifecycle()

            var currentTab by rememberSaveable { mutableStateOf(AppTab.DOWNLOAD) }
            var urlInput by rememberSaveable { mutableStateOf("") }
            var searchQuery by rememberSaveable { mutableStateOf("") }
            var searchSource by rememberSaveable { mutableStateOf(SearchSource.defaultFor(settings.activeSection)) }
            var isSearchHistoryOpen by remember { mutableStateOf(false) }
            var wasSearchFieldFocused by remember { mutableStateOf(false) }
            val searchInteractionSource = remember { MutableInteractionSource() }
            val hasSearchHistory by rememberUpdatedState(settings.recentSearchQueries.isNotEmpty())
            val focusManager = LocalFocusManager.current
            val keyboardController = LocalSoftwareKeyboardController.current
            var isFullPlayerOpen by rememberSaveable { mutableStateOf(false) }
            var pendingOpenPotokPlayer by rememberSaveable { mutableStateOf(false) }
            var isEqDialogOpen by rememberSaveable { mutableStateOf(false) }
            var isLanSyncDialogOpen by rememberSaveable { mutableStateOf(false) }
            var isYouTubeLoginOpen by rememberSaveable { mutableStateOf(false) }
            var addOnlineToPlaylistTarget by remember { mutableStateOf<SearchResultEntry?>(null) }
            var autoUpdateDialogDismissed by rememberSaveable { mutableStateOf(false) }
            var autoUpdateInDialog by rememberSaveable { mutableStateOf(false) }
            var pickerUrls by rememberSaveable(
                stateSaver = Saver<List<String>?, Array<String>>(
                    save = { it?.toTypedArray() },
                    restore = { it.toList() },
                ),
            ) { mutableStateOf<List<String>?>(null) }
            var clipboardPromptUrl by remember { mutableStateOf<String?>(null) }
            var lastPromptedClipboardUrl by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(windowFocusTick, settings.clipboardQuickPrompt) {
                if (!settings.clipboardQuickPrompt) {
                    clipboardPromptUrl = null
                    return@LaunchedEffect
                }
                delay(180L)
                if (!hasWindowFocus()) return@LaunchedEffect
                val rawClip = readClipboardText(this@MainActivity).orEmpty()
                val clipUrl = UrlValidator.parseUrls(rawClip).firstOrNull()
                if (clipUrl != null &&
                    clipUrl != lastPromptedClipboardUrl &&
                    clipUrl != urlInput.trim()
                ) {
                    clipboardPromptUrl = clipUrl
                }
            }

            val activeSection = settings.activeSection
            var lastSyncedSection by rememberSaveable { mutableStateOf(activeSection) }
            LaunchedEffect(activeSection) {
                if (activeSection != lastSyncedSection) {
                    lastSyncedSection = activeSection
                    if (searchSource.section != activeSection) {
                        searchSource = SearchSource.defaultFor(activeSection)
                    }
                }
            }
            LaunchedEffect(searchInteractionSource) {
                searchInteractionSource.interactions.collect { interaction ->
                    if (interaction is PressInteraction.Release && hasSearchHistory) {
                        isSearchHistoryOpen = true
                    }
                }
            }

            val snackbarHostState = remember { SnackbarHostState() }
            val scope = rememberCoroutineScope()

            LaunchedEffect(playerState.playerError) {
                val err = playerState.playerError ?: return@LaunchedEffect
                snackbarHostState.showSnackbar("Ошибка воспроизведения: $err")
                app.playerController.clearPlayerError()
            }
            LaunchedEffect(streamResolveState) {
                val errState = streamResolveState as? StreamResolveState.Error ?: return@LaunchedEffect
                snackbarHostState.showSnackbar("Ошибка потока: ${errState.message}")
            }
            LaunchedEffect(playerState.currentEntry) {
                if (playerState.currentEntry == null && isFullPlayerOpen) {
                    isFullPlayerOpen = false
                }
            }
            LaunchedEffect(pendingUpdateInstall) {
                if (pendingUpdateInstall != null) {
                    val consumed = app.consumePendingUpdateInstall() ?: return@LaunchedEffect
                    installApkSafely(app, consumed.first, consumed.second, isBackgroundCallback = true)
                }
            }
            LaunchedEffect(pendingOpenPotokPlayer, playerState.waveLoading, playerState.currentEntry?.id, playerState.playerError) {
                if (pendingOpenPotokPlayer && !playerState.waveLoading) {
                    if (playerState.playerError != null) {
                        pendingOpenPotokPlayer = false
                    } else if (playerState.currentEntry != null) {
                        isFullPlayerOpen = true
                        pendingOpenPotokPlayer = false
                    } else {
                        pendingOpenPotokPlayer = false
                    }
                }
            }
            LaunchedEffect(enqueueNotice) {
                val note = enqueueNotice ?: return@LaunchedEffect
                snackbarHostState.showSnackbar(note.second)
                app.downloadController.clearEnqueueNotice()
            }
            LaunchedEffect(pendingSnackbarMessage) {
                val msg = pendingSnackbarMessage ?: return@LaunchedEffect
                snackbarHostState.showSnackbar(msg.second)
                pendingSnackbarMessage = null
            }

            fun dismissSearchChrome() {
                isSearchHistoryOpen = false
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
            }

            fun submitSearchQuery(
                targetQuery: String = searchQuery,
                targetSource: SearchSource = searchSource,
            ) {
                val cleaned = targetQuery.trim()
                if (cleaned.isNotBlank()) {
                    val effectiveSource = if (targetSource == SearchSource.SUBSCRIPTIONS) {
                        SearchSource.YOUTUBE
                    } else {
                        targetSource
                    }
                    searchQuery = cleaned
                    searchSource = effectiveSource
                    dismissSearchChrome()
                    scope.launch { app.settingsRepository.addRecentSearch(cleaned) }
                    app.downloadController.searchCatalog(cleaned, effectiveSource) {
                        app.ensureEngineReady()
                    }
                }
            }
            val videoLibCount = remember(libraryEntries) { libraryEntries.count { !it.isAudioOnly } }
            val musicLibCount = remember(libraryEntries) { libraryEntries.count { it.isAudioOnly } }
            val activeVideoDlCount = remember(queue) {
                queue.count { it.section == AppSection.VIDEO && (it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING) }
            }
            val activeMusicDlCount = remember(queue) {
                queue.count { it.section == AppSection.MUSIC && (it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING) }
            }

            SideEffect {
                activeVideoInFullPlayer = isFullPlayerOpen &&
                    playerState.currentEntry != null &&
                    !playerState.currentEntry!!.isAudioOnly &&
                    playerState.isPlaying
            }

            LaunchedEffect(activeVideoInFullPlayer, playerState.isPlaying) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) {
                    runCatching { setPictureInPictureParams(buildVideoPipParams(playerState.isPlaying)) }
                }
            }

            // Handle shared URLs coming from YouTube / YouTube Music / SoundCloud / Spotify app
            LaunchedEffect(pendingSharedUrl) {
                val shared = pendingSharedUrl ?: return@LaunchedEffect
                urlInput = shared
                currentTab = AppTab.DOWNLOAD
                isFullPlayerOpen = false
                pendingSharedUrl = null
                val targetSection = if (UrlValidator.isMusicSectionUrl(shared)) AppSection.MUSIC else AppSection.VIDEO
                if (targetSection != settings.activeSection) {
                    app.downloadController.clearSearch()
                    app.downloadController.closeChannelProfile()
                    app.downloadController.closeMusicArtistProfile()
                }
                app.settingsRepository.setActiveSection(targetSection)
                app.downloadController.clearPlaylistState()
                if (!UrlValidator.isPurePlaylistUrl(shared)) {
                    app.downloadController.fetchPreview(shared) { app.ensureEngineReady() }
                } else {
                    app.downloadController.clearPreview()
                }
                pickerUrls = listOf(shared)
            }

            LaunchedEffect(pendingSharedMultipleUrls) {
                val urls = pendingSharedMultipleUrls ?: return@LaunchedEffect
                pendingSharedMultipleUrls = null
                if (urls.isNotEmpty()) {
                    urlInput = urls.joinToString("\n")
                    currentTab = AppTab.DOWNLOAD
                    isFullPlayerOpen = false
                    pickerUrls = urls
                }
            }

            LaunchedEffect(openFullPlayerNonce, playerState.currentEntry?.id) {
                if (openFullPlayerNonce > 0) {
                    if (playerState.currentEntry != null) {
                        isFullPlayerOpen = true
                        openFullPlayerNonce = 0
                    } else {
                        delay(1200L)
                        openFullPlayerNonce = 0
                    }
                }
            }

            // Debounced metadata preview on typing
            LaunchedEffect(urlInput) {
                val urls = UrlValidator.parseUrls(urlInput)
                if (urls.size == 1 && !UrlValidator.isPurePlaylistUrl(urls.first())) {
                    delay(500L)
                    app.downloadController.fetchPreview(urls.first()) { app.ensureEngineReady() }
                } else {
                    app.downloadController.clearPreview()
                }
            }

            val tabStateHolder = rememberSaveableStateHolder()
            YTPlayerTheme(themeMode = settings.themeMode) {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (!isInPipState) {
                        val activeChannelTitle = if (currentTab == AppTab.SEARCH) {
                            when (val cp = channelProfileState) {
                                is ChannelProfileUiState.Loaded -> cp.profile.title
                                is ChannelProfileUiState.Loading -> cp.preview.title
                                is ChannelProfileUiState.Error -> cp.preview.title
                                ChannelProfileUiState.Closed -> null
                            }
                        } else null

                        val activeMusicArtistTitle = if (currentTab == AppTab.SEARCH) {
                            when (val ma = musicArtistState) {
                                is MusicArtistUiState.Loaded -> ma.selectedAlbum?.summary?.title ?: ma.profile.summary.name
                                is MusicArtistUiState.Loading -> ma.summary.name
                                is MusicArtistUiState.Error -> ma.summary.name
                                MusicArtistUiState.Closed -> null
                            }
                        } else null

                        val overlayHeaderTitle = activeChannelTitle ?: activeMusicArtistTitle
                        LaunchedEffect(currentTab, overlayHeaderTitle) {
                            if (currentTab != AppTab.SEARCH || overlayHeaderTitle != null) {
                                wasSearchFieldFocused = false
                                isSearchHistoryOpen = false
                            }
                        }
                        val handleSearchOverlayBack: () -> Unit = {
                            if (activeChannelTitle != null) {
                                app.downloadController.closeChannelProfile()
                            } else {
                                val loadedMa = musicArtistState as? MusicArtistUiState.Loaded
                                if (loadedMa?.selectedAlbum != null) {
                                    app.downloadController.closeMusicAlbum()
                                } else {
                                    app.downloadController.closeMusicArtistProfile()
                                }
                            }
                        }

                        BackHandler(enabled = overlayHeaderTitle != null && !isFullPlayerOpen) {
                            handleSearchOverlayBack()
                        }

                        Scaffold(
                            snackbarHost = {},
                            topBar = {
                                val appLabel = stringResource(R.string.app_name)
                                TopAppBar(
                                    navigationIcon = {
                                        if (overlayHeaderTitle != null) {
                                            IconButton(onClick = handleSearchOverlayBack) {
                                                Icon(
                                                    Icons.AutoMirrored.Filled.ArrowBack,
                                                    contentDescription = "Назад",
                                                )
                                            }
                                        }
                                    },
                                    title = {
                                        if (currentTab == AppTab.SEARCH && overlayHeaderTitle == null) {
                                            TopBarSearchField(
                                                query = searchQuery,
                                                placeholder = if (activeSection == AppSection.MUSIC) {
                                                    "Трек, артист или ссылка..."
                                                } else {
                                                    "Поиск видео или автора..."
                                                },
                                                isFocused = wasSearchFieldFocused,
                                                interactionSource = searchInteractionSource,
                                                onFocusChanged = { focused ->
                                                    if (!focused) {
                                                        isSearchHistoryOpen = false
                                                    } else if (!wasSearchFieldFocused && hasSearchHistory) {
                                                        isSearchHistoryOpen = true
                                                    }
                                                    wasSearchFieldFocused = focused
                                                },
                                                onQueryChange = { next ->
                                                    val cleanedNewlines = next.replace("\n", "").replace("\r", "")
                                                    val changed = cleanedNewlines != searchQuery
                                                    searchQuery = cleanedNewlines
                                                    if (changed && !isSearchHistoryOpen && hasSearchHistory) {
                                                        isSearchHistoryOpen = true
                                                    }
                                                },
                                                onClear = { searchQuery = "" },
                                                onSubmit = { submitSearchQuery() },
                                            )
                                        } else {
                                            Text(
                                                text = overlayHeaderTitle ?: when (currentTab) {
                                                    AppTab.DOWNLOAD -> appLabel
                                                    AppTab.SEARCH -> if (activeSection == AppSection.MUSIC) "Поиск музыки" else "Поиск видео"
                                                    AppTab.LIBRARY -> if (activeSection == AppSection.MUSIC) "Музыка" else "Видео"
                                                    AppTab.SETTINGS -> "Настройки"
                                                },
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                    actions = {
                                        if (activeSection == AppSection.MUSIC && overlayHeaderTitle == null) {
                                            IconButton(onClick = { isEqDialogOpen = true }) {
                                                Icon(
                                                    Icons.Default.Tune,
                                                    contentDescription = "Эквалайзер",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    },
                                    colors = TopAppBarDefaults.topAppBarColors(
                                        containerColor = MaterialTheme.colorScheme.surface,
                                        titleContentColor = MaterialTheme.colorScheme.primary,
                                    ),
                                )
                            },
                            bottomBar = {
                                Column {
                                    if (!isFullPlayerOpen) {
                                        MiniPlayerBar(
                                            state = playerState,
                                            positionMsFlow = app.playerController.positionMsFlow,
                                            onExpand = { isFullPlayerOpen = true },
                                            onTogglePlayPause = { app.playerController.togglePlayPause() },
                                            onNext = { app.playerController.skipNext() },
                                            onOpenEqualizer = { isEqDialogOpen = true },
                                            onClose = {
                                                pendingOpenPotokPlayer = false
                                                isFullPlayerOpen = false
                                                app.playerController.stopAndClear()
                                            },
                                        )
                                    }
                                    NavigationBar {
                                        AppTab.entries.forEach { tab ->
                                            NavigationBarItem(
                                                selected = currentTab == tab,
                                                onClick = { currentTab = tab },
                                                icon = { Icon(tab.icon, contentDescription = tab.title) },
                                                label = { Text(tab.title) },
                                            )
                                        }
                                    }
                                }
                            },
                        ) { innerPadding ->
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .imePadding(),
                            ) {
                                StreamResolveBanner(
                                    streamResolveState = streamResolveState,
                                    onDismiss = { app.downloadController.clearStreamResolveState() },
                                )
                                clipboardPromptUrl?.let { clipUrl ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        shape = MaterialTheme.shapes.medium,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 6.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Ссылка из буфера обмена",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                                Text(
                                                    text = clipUrl,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Button(
                                                onClick = {
                                                    lastPromptedClipboardUrl = clipUrl
                                                    clipboardPromptUrl = null
                                                    isFullPlayerOpen = false
                                                    urlInput = clipUrl
                                                    currentTab = AppTab.DOWNLOAD
                                                    app.downloadController.clearPlaylistState()
                                                    if (!UrlValidator.isPurePlaylistUrl(clipUrl)) {
                                                        app.downloadController.fetchPreview(clipUrl) { app.ensureEngineReady() }
                                                    } else {
                                                        app.downloadController.clearPreview()
                                                    }
                                                    pickerUrls = listOf(clipUrl)
                                                },
                                            ) {
                                                Text("Скачать")
                                            }
                                            IconButton(
                                                onClick = {
                                                    lastPromptedClipboardUrl = clipUrl
                                                    clipboardPromptUrl = null
                                                },
                                                modifier = Modifier.size(28.dp),
                                            ) {
                                                Icon(Icons.Default.Clear, contentDescription = "Скрыть", modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                                if (currentTab != AppTab.SETTINGS && overlayHeaderTitle == null) {
                                    SectionSwitcherBar(
                                        activeSection = activeSection,
                                        videoCount = videoLibCount,
                                        musicCount = musicLibCount,
                                        activeVideoDownloads = activeVideoDlCount,
                                        activeMusicDownloads = activeMusicDlCount,
                                        musicFormatLabel = settings.defaultMusicPreset.shortLabel,
                                        onSelectSection = { nextSection ->
                                            if (nextSection != activeSection) {
                                                scope.launch { app.settingsRepository.setActiveSection(nextSection) }
                                                app.downloadController.clearSearch()
                                                app.downloadController.closeChannelProfile()
                                                app.downloadController.closeMusicArtistProfile()
                                            }
                                        },
                                    )
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    tabStateHolder.SaveableStateProvider(currentTab) {
                                        when (currentTab) {
                                        AppTab.DOWNLOAD -> {
                                            DownloadTabScreen(
                                                activeSection = activeSection,
                                                urlText = urlInput,
                                                onUrlChange = { urlInput = it },
                                                onPasteClick = {
                                                    val clip = readClipboardText(this@MainActivity)
                                                    if (clip.isNullOrBlank()) {
                                                        scope.launch {
                                                            snackbarHostState.showSnackbar("Буфер обмена пуст")
                                                        }
                                                    } else {
                                                        urlInput = clip.trim()
                                                    }
                                                },
                                                onDownloadClick = {
                                                    val urls = UrlValidator.parseUrls(urlInput)
                                                    if (urls.isEmpty()) {
                                                        scope.launch {
                                                            snackbarHostState.showSnackbar("Введите корректную ссылку https://...")
                                                        }
                                                    } else {
                                                        app.downloadController.clearPlaylistState()
                                                        if (urls.size == 1 && !UrlValidator.isPurePlaylistUrl(urls.first())) {
                                                            app.downloadController.fetchPreview(urls.first()) { app.ensureEngineReady() }
                                                        }
                                                        pickerUrls = urls
                                                    }
                                                },
                                                onCancelClick = { app.downloadController.cancelAllActive() },
                                                onRemoveQueueItem = { id -> app.downloadController.removeItem(id) },
                                                onRetryQueueItem = { id ->
                                                    app.downloadController.retryQueueItem(id) { app.ensureEngineReady() }
                                                },
                                                onRetryExportItem = { id ->
                                                    app.downloadController.retryExport(id)
                                                },
                                                onRetryLyricsItem = { id ->
                                                    app.downloadController.retryLyricsImport(id)
                                                },
                                                retryingExportIds = retryingExportIds,
                                                retryingLyricsIds = retryingLyricsIds,
                                                onClearQueue = { section ->
                                                    app.downloadController.clearFinished(section)
                                                },
                                                onOpenSettings = { currentTab = AppTab.SETTINGS },
                                                settings = settings,
                                                engineState = engineState,
                                                previewState = previewState,
                                                progressState = progressState,
                                                queue = queue,
                                                historyEntries = historyEntries,
                                                onRetryHistoryEntry = { entry ->
                                                    app.downloadController.retryHistoryEntry(entry) { app.ensureEngineReady() }
                                                    scope.launch {
                                                        snackbarHostState.showSnackbar("Повтор: ${entry.title}")
                                                    }
                                                },
                                                onRemoveHistoryEntry = { hid ->
                                                    scope.launch { app.historyRepository.removeEntry(hid) }
                                                },
                                                onClearHistory = { section ->
                                                    scope.launch {
                                                        app.historyRepository.clearSection(section.id)
                                                        snackbarHostState.showSnackbar(
                                                            if (section == AppSection.MUSIC) {
                                                                "История музыки очищена"
                                                            } else {
                                                                "История видео очищена"
                                                            },
                                                        )
                                                    }
                                                },
                                            )
                                        }

                                        AppTab.SEARCH -> {
                                            SearchTabScreen(
                                                activeSection = activeSection,
                                                query = searchQuery,
                                                source = searchSource,
                                                isHistoryOpen = isSearchHistoryOpen,
                                                wasFieldFocused = wasSearchFieldFocused,
                                                searchState = searchState,
                                                channelProfileState = channelProfileState,
                                                musicArtistState = musicArtistState,
                                                streamResolveState = streamResolveState,
                                                recentQueries = settings.recentSearchQueries,
                                                customPresets = settings.customSearchPresets,
                                                subscribedChannels = settings.subscribedChannels,
                                                isCheckingSubscriptions = isCheckingSubscriptions,
                                                onSourceSelected = { nextSrc -> searchSource = nextSrc },
                                                onSearch = { q, src -> submitSearchQuery(q, src) },
                                                onDismissHistory = { dismissSearchChrome() },
                                                onProbeDownloadMusic = { entry ->
                                                    app.downloadController.probeTrackSourcesForDownload(entry)
                                                },
                                                onDownloadAllCollection = { tracks ->
                                                    val preset = settings.defaultMusicPreset
                                                    val useAudioSponsorBlock = settings.sponsorBlockEnabled &&
                                                        "music_offtopic" in settings.sponsorBlockCategories
                                                    val specs = tracks.map { entry ->
                                                        PendingDownloadSpec(
                                                            url = entry.url,
                                                            preset = preset,
                                                            audioCode = AudioLanguages.ORIGINAL,
                                                            title = entry.title,
                                                            artist = entry.artist,
                                                            album = entry.album,
                                                            thumbnailUrl = entry.thumbnailUrl,
                                                            durationSeconds = entry.durationSeconds,
                                                            section = AppSection.MUSIC,
                                                            sourceLabel = entry.source.badge,
                                                            metadataLocked = entry.source == MediaPlatform.SPOTIFY,
                                                            sponsorBlock = useAudioSponsorBlock,
                                                        )
                                                    }
                                                    val enqueuedCount = app.downloadController.enqueueSpecs(specs) { app.ensureEngineReady() }
                                                    if (enqueuedCount > 0) {
                                                        scope.launch {
                                                            snackbarHostState.showSnackbar("Добавлено треков (${preset.shortLabel}): $enqueuedCount")
                                                        }
                                                    }
                                                },
                                                onLoadSubscriptionsFeed = {
                                                    app.downloadController.loadSubscriptionsFeed()
                                                },
                                                onCheckSubscriptionsNow = {
                                                    scope.launch {
                                                        val res = app.downloadController.checkSubscriptionsNow()
                                                        val msg = res.fold(
                                                            onSuccess = { sum ->
                                                                when {
                                                                    sum.checkedChannels == 0 && sum.failedChannels > 0 ->
                                                                        "Не удалось проверить подписки (ошибок: ${sum.failedChannels}) — проверьте сеть"
                                                                    sum.newVideosCount > 0 ->
                                                                        "Найдено новых видео: ${sum.newVideosCount} (${sum.channelNames.joinToString()})"
                                                                    sum.failedChannels > 0 ->
                                                                        "Проверено каналов: ${sum.checkedChannels} (ошибок: ${sum.failedChannels}). Новых видео пока нет"
                                                                    else ->
                                                                        "Проверено каналов: ${sum.checkedChannels}. Новых видео пока нет"
                                                                }
                                                            },
                                                            onFailure = { err ->
                                                                "Ошибка проверки подписок: ${err.message ?: "неизвестно"}"
                                                            },
                                                        )
                                                        snackbarHostState.showSnackbar(msg)
                                                    }
                                                },
                                                onOpenChannel = { channel ->
                                                    app.downloadController.openChannelProfile(channel)
                                                },
                                                onCloseChannel = {
                                                    app.downloadController.closeChannelProfile()
                                                },
                                                onLoadPopularVideos = {
                                                    app.downloadController.loadChannelPopular()
                                                },
                                                onToggleSubscribeChannel = { sub ->
                                                    scope.launch {
                                                        val added = app.settingsRepository.toggleChannelSubscription(sub)
                                                        snackbarHostState.showSnackbar(
                                                            if (added) {
                                                                "Вы подписались на ${sub.title}"
                                                            } else {
                                                                "Подписка на ${sub.title} отменена"
                                                            },
                                                        )
                                                    }
                                                },
                                                onToggleChannelAutoDownload = { channelId, enabled ->
                                                    scope.launch {
                                                        app.settingsRepository.setChannelAutoDownload(channelId, enabled)
                                                    }
                                                },
                                                onOpenMusicArtist = { artist ->
                                                    app.downloadController.openMusicArtistProfile(artist)
                                                },
                                                onOpenMusicAlbum = { album ->
                                                    app.downloadController.openMusicAlbum(album)
                                                },
                                                onCloseMusicAlbum = {
                                                    app.downloadController.closeMusicAlbum()
                                                },
                                                onPlayOnline = { item ->
                                                    app.downloadController.resolveAndPlayOnline(
                                                        entry = item,
                                                        ensureReady = { app.ensureEngineReady() },
                                                    ) { remoteMedia ->
                                                        app.playerController.playRemoteStream(remoteMedia)
                                                        if (!remoteMedia.isAudioOnly) {
                                                            isFullPlayerOpen = true
                                                        }
                                                    }
                                                },
                                                onDismissStreamResolve = {
                                                    app.downloadController.clearStreamResolveState()
                                                },
                                                onRemoveRecentQuery = { old ->
                                                    scope.launch { app.settingsRepository.removeRecentSearch(old) }
                                                },
                                                onClearRecentQueries = {
                                                    scope.launch { app.settingsRepository.clearRecentSearches() }
                                                },
                                                onSaveCustomPresets = { updated ->
                                                    scope.launch { app.settingsRepository.setCustomSearchPresets(updated) }
                                                },
                                                onResetCustomPresets = {
                                                    scope.launch { app.settingsRepository.resetCustomSearchPresets() }
                                                },
                                                onPickToDownload = { item ->
                                                    app.downloadController.clearPlaylistState()
                                                    app.downloadController.fetchPreview(item.url) { app.ensureEngineReady() }
                                                    pickerUrls = listOf(item.url)
                                                },
                                                onCopyToUrlField = { item ->
                                                    urlInput = item.url
                                                    currentTab = AppTab.DOWNLOAD
                                                },
                                                onClearSearch = { app.downloadController.clearSearch() },
                                                onLaunchPotok = { mood ->
                                                    pendingOpenPotokPlayer = true
                                                    app.playerController.launchPotokFlow(mood)
                                                },
                                                isPotokLoading = playerState.waveLoading,
                                                onlineBookmarks = settings.onlineBookmarks,
                                                onToggleOnlineFavorite = { entry ->
                                                    scope.launch {
                                                        val nowFav = app.settingsRepository.toggleOnlineFavorite(entry)
                                                        snackbarHostState.showSnackbar(
                                                            if (nowFav) "В избранном: ${entry.title}" else "Убрано из избранного",
                                                        )
                                                    }
                                                },
                                                onAddOnlineToPlaylist = { entry ->
                                                    addOnlineToPlaylistTarget = entry
                                                },
                                            )
                                        }

                                        AppTab.LIBRARY -> {
                                            LibraryTabScreen(
                                                activeSection = activeSection,
                                                entries = libraryEntries,
                                                playlists = userPlaylists,
                                                activeMediaId = playerState.currentEntry?.id,
                                                onPlayFromList = { list, idx ->
                                                    val target = list.getOrNull(idx)
                                                    val needsResolve = target != null &&
                                                        target.isRemoteStream &&
                                                        target.streamUrl.isNullOrBlank() &&
                                                        target.filePath.isBlank()
                                                    if (needsResolve) {
                                                        scope.launch {
                                                            app.playerController.awaitPlayPlaylist(list, idx)
                                                            val playing = app.playerController.state.value.currentEntry
                                                            if (playing != null &&
                                                                (playing.id.removePrefix("stream_") == target.id.removePrefix("stream_") ||
                                                                    (target.sourceUrl.isNotBlank() && playing.sourceUrl == target.sourceUrl)) &&
                                                                (!playing.streamUrl.isNullOrBlank() || playing.filePath.isNotBlank())
                                                            ) {
                                                                isFullPlayerOpen = true
                                                            }
                                                        }
                                                    } else {
                                                        scope.launch {
                                                            app.playerController.awaitPlayPlaylist(list, idx)
                                                            if (app.playerController.state.value.currentEntry != null) {
                                                                isFullPlayerOpen = true
                                                            }
                                                        }
                                                    }
                                                },
                                                onPlayNext = { entry ->
                                                    app.playerController.playNext(entry)
                                                    scope.launch {
                                                        snackbarHostState.showSnackbar("Добавлено следующим: ${entry.title}")
                                                    }
                                                },
                                                onEnqueueEnd = { entry ->
                                                    app.playerController.enqueueToEnd(entry)
                                                    scope.launch {
                                                        snackbarHostState.showSnackbar("В конец очереди: ${entry.title}")
                                                    }
                                                },
                                                onToggleFavorite = { entry ->
                                                    scope.launch { app.libraryRepository.toggleFavorite(entry.id) }
                                                },
                                                onEditEntryTags = { entry, title, artist, album ->
                                                    scope.launch {
                                                        val ok = app.libraryRepository.updateEntryMetadata(entry.id, title, artist, album)
                                                        app.libraryRepository.entries.value.firstOrNull { it.id == entry.id }?.let { updated ->
                                                            app.playerController.refreshEntryMetadata(updated)
                                                        }
                                                        snackbarHostState.showSnackbar(
                                                            if (ok) "Теги обновлены" else "Каталог обновлён, но ffmpeg не пересобрал файл",
                                                        )
                                                    }
                                                },
                                                onEditEntryTagsExtended = { entry, title, artist, album, genre, year, trackNo, coverLocal ->
                                                    scope.launch {
                                                        val ok = app.libraryRepository.updateEntryMetadata(
                                                            entryId = entry.id,
                                                            title = title,
                                                            artist = artist,
                                                            album = album,
                                                            genre = genre,
                                                            year = year,
                                                            trackNumber = trackNo,
                                                            coverUrl = null,
                                                            coverLocalPath = coverLocal,
                                                        )
                                                        app.libraryRepository.entries.value.firstOrNull { it.id == entry.id }?.let { updated ->
                                                            app.playerController.refreshEntryMetadata(updated)
                                                        }
                                                        snackbarHostState.showSnackbar(
                                                            if (ok) "Теги и обложка обновлены" else "Каталог обновлён, но ffmpeg не пересобрал файл",
                                                        )
                                                    }
                                                },
                                                onPickCoverForEntry = { entryId ->
                                                    pendingCoverEntryId = entryId
                                                    pickCoverImageLauncher.launch(arrayOf("image/*"))
                                                },
                                                pickedCoverEvent = pickedCoverResult,
                                                onConsumePickedCover = { pickedCoverResult = null },
                                                onRemoveOnlineBookmarkFromPlaylist = { plId, bm ->
                                                    val sr = SearchResultEntry(
                                                        id = bm.id,
                                                        url = bm.url,
                                                        title = bm.title,
                                                        artist = bm.artist,
                                                        album = bm.album,
                                                        durationSeconds = bm.durationSeconds,
                                                        thumbnailUrl = bm.thumbnailUrl,
                                                        isMusic = true,
                                                        source = MediaPlatform.fromId(bm.platform),
                                                    )
                                                    scope.launch {
                                                        app.settingsRepository.toggleOnlineBookmarkInPlaylist(sr, plId)
                                                    }
                                                },
                                                onOpenEqualizer = { isEqDialogOpen = true },
                                                onShareEntry = { entry -> shareMediaEntry(app, entry) },
                                                onDeleteEntry = { entry ->
                                                    if (playerState.currentEntry?.id == entry.id) {
                                                        isFullPlayerOpen = false
                                                    }
                                                    app.playerController.removeEntryById(entry.id)
                                                    scope.launch {
                                                        app.libraryRepository.deleteEntry(entry.id)
                                                    }
                                                },
                                                onCreatePlaylist = { name ->
                                                    scope.launch { app.libraryRepository.createPlaylist(name) }
                                                },
                                                onDeletePlaylist = { plId ->
                                                    scope.launch {
                                                        app.libraryRepository.deletePlaylist(plId)
                                                        app.settingsRepository.removePlaylistFromBookmarks(plId)
                                                    }
                                                },
                                                onRenamePlaylist = { plId, name ->
                                                    scope.launch { app.libraryRepository.renamePlaylist(plId, name) }
                                                },
                                                onReorderPlaylistEntry = { plId, fromIdx, toIdx ->
                                                    scope.launch { app.libraryRepository.reorderPlaylistEntry(plId, fromIdx, toIdx) }
                                                },
                                                onExportPlaylistM3u = { plId ->
                                                    pendingExportM3uPlaylistId = plId
                                                    exportM3uLauncher.launch("playlist.m3u8")
                                                },
                                                onImportPlaylistM3u = {
                                                    importM3uLauncher.launch(arrayOf("audio/x-mpegurl", "audio/mpegurl", "text/*", "*/*"))
                                                },
                                                onAddEntryToPlaylist = { plId, entryId ->
                                                    scope.launch {
                                                        app.libraryRepository.addEntryToPlaylist(plId, entryId)
                                                        snackbarHostState.showSnackbar("Добавлено в плейлист")
                                                    }
                                                },
                                                onRemoveEntryFromPlaylist = { plId, entryId ->
                                                    scope.launch {
                                                        app.libraryRepository.removeEntryFromPlaylist(plId, entryId)
                                                    }
                                                },
                                                onOpenLanSync = { isLanSyncDialogOpen = true },
                                                onlineBookmarks = settings.onlineBookmarks,
                                                playStats = settings.playStats,
                                                listeningDays = settings.listeningDays,
                                                onPlayOnlineBookmark = { bm ->
                                                    val sr = SearchResultEntry(
                                                        id = bm.id,
                                                        url = bm.url,
                                                        title = bm.title,
                                                        artist = bm.artist,
                                                        album = bm.album,
                                                        durationSeconds = bm.durationSeconds,
                                                        thumbnailUrl = bm.thumbnailUrl,
                                                        isMusic = true,
                                                        source = MediaPlatform.fromId(bm.platform),
                                                    )
                                                    app.downloadController.resolveAndPlayOnline(sr, { app.ensureEngineReady() }) { remote ->
                                                        app.playerController.playRemoteStream(remote)
                                                    }
                                                },
                                                onToggleOnlineFavoriteBookmark = { bm ->
                                                    val sr = SearchResultEntry(
                                                        id = bm.id,
                                                        url = bm.url,
                                                        title = bm.title,
                                                        artist = bm.artist,
                                                        album = bm.album,
                                                        durationSeconds = bm.durationSeconds,
                                                        thumbnailUrl = bm.thumbnailUrl,
                                                        isMusic = true,
                                                        source = MediaPlatform.fromId(bm.platform),
                                                    )
                                                    scope.launch { app.settingsRepository.toggleOnlineFavorite(sr) }
                                                },
                                                onClearPlayStats = {
                                                    scope.launch { app.settingsRepository.clearPlayStats() }
                                                },
                                            )
                                        }

                                        AppTab.SETTINGS -> {
                                            SettingsTabScreen(
                                                settings = settings,
                                                appVersion = BuildConfig.VERSION_NAME,
                                                isDemoBuild = BuildConfig.IS_DEMO,
                                                updateState = updateState,
                                                isCheckingSubscriptions = isCheckingSubscriptions,
                                                onCheckAppUpdate = { app.checkForAppUpdates() },
                                                onDownloadAppUpdate = { rel ->
                                                    app.downloadAppUpdate(rel)
                                                },
                                                onInstallAppUpdate = { apkFile, readyRel ->
                                                    installApkSafely(app, apkFile, readyRel, isBackgroundCallback = false)
                                                },
                                                onVideoAudioSelected = { code ->
                                                    scope.launch { app.settingsRepository.setVideoAudioCode(code) }
                                                },
                                                onDefaultVideoPresetSelected = { preset ->
                                                    scope.launch { app.settingsRepository.setDefaultVideoPreset(preset) }
                                                },
                                                onDefaultMusicPresetSelected = { preset ->
                                                    scope.launch { app.settingsRepository.setDefaultMusicPreset(preset) }
                                                },
                                                onConcurrencySelected = { limit ->
                                                    scope.launch { app.settingsRepository.setMaxConcurrentDownloads(limit) }
                                                },
                                                onSubtitlesToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setDownloadSubtitles(enabled) }
                                                },
                                                onSponsorBlockToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setSponsorBlockEnabled(enabled) }
                                                },
                                                onAutoCheckSubsToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setAutoCheckSubscriptions(enabled) }
                                                },
                                                onAutoCheckIntervalSelected = { hours ->
                                                    scope.launch { app.settingsRepository.setAutoCheckIntervalHours(hours) }
                                                },
                                                onAutoCheckWifiToggle = { wifiOnly ->
                                                    scope.launch { app.settingsRepository.setAutoCheckWifiOnly(wifiOnly) }
                                                },
                                                onAutoDownloadSubsToggle = { autoDl ->
                                                    scope.launch { app.settingsRepository.setAutoDownloadSubscriptions(autoDl) }
                                                },
                                                onCheckSubscriptionsNow = {
                                                    app.appScope.async {
                                                        app.downloadController.checkSubscriptionsNow()
                                                    }.await()
                                                },
                                                onPickVideoFolder = { pickVideoTreeLauncher.launch(null) },
                                                onResetVideoFolder = {
                                                    scope.launch { app.settingsRepository.setVideoTreeUri(null) }
                                                },
                                                onPickMusicFolder = { pickMusicTreeLauncher.launch(null) },
                                                onResetMusicFolder = {
                                                    scope.launch { app.settingsRepository.setMusicTreeUri(null) }
                                                },
                                                onThemeSelected = { t ->
                                                    getSharedPreferences("yt_player_ui", MODE_PRIVATE)
                                                        .edit()
                                                        .putString("theme_mode", t.name)
                                                        .apply()
                                                    app.appScope.launch { app.settingsRepository.setThemeMode(t) }
                                                },
                                                onExportToggle = { enabled ->
                                                    scope.launch {
                                                        app.settingsRepository.setExportToPublicDownloads(enabled)
                                                    }
                                                },
                                                onPickCookiesFile = {
                                                    pickCookiesFileLauncher.launch(arrayOf("text/*", "*/*"))
                                                },
                                                onClearCookiesFile = {
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            File(filesDir, "cookies.txt").delete()
                                                        }
                                                        runCatching {
                                                            val cm = android.webkit.CookieManager.getInstance()
                                                            cm.removeAllCookies(null)
                                                            cm.flush()
                                                        }
                                                        app.settingsRepository.setHasCookiesFile(false)
                                                    }
                                                },
                                                onUpdateYtDlp = {
                                                    app.appScope.async { app.downloadController.updateYtDlp() }.await()
                                                },
                                                onSkipDuplicatesToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setSkipDuplicates(enabled) }
                                                },
                                                onAutoFetchLyricsToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setAutoFetchLyrics(enabled) }
                                                },
                                                onCrossfadeChanged = { sec ->
                                                    scope.launch { app.settingsRepository.setCrossfadeSeconds(sec) }
                                                },
                                                onAutoMixWaveToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setAutoMixWave(enabled) }
                                                },
                                                onSmartFoldersToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setSmartMusicFolders(enabled) }
                                                },
                                                onReorganizeMusicLibrary = {
                                                    app.startReorganizeMusicLibrary()
                                                },
                                                reorgState = reorgState,
                                                onClipboardPromptToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setClipboardQuickPrompt(enabled) }
                                                },
                                                onAutoCheckAppUpdatesToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setAutoCheckAppUpdates(enabled) }
                                                },
                                                onExportProfileJson = {
                                                    exportProfileLauncher.launch("yt-downloader-profile.json")
                                                },
                                                onImportProfileJson = {
                                                    importProfileLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
                                                },
                                                onOpenLanSync = { isLanSyncDialogOpen = true },
                                                onNormalizeVolumeToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setNormalizeVolume(enabled) }
                                                },
                                                onSponsorBlockCategoriesChanged = { cats ->
                                                    scope.launch { app.settingsRepository.setSponsorBlockCategories(cats) }
                                                },
                                                onEmbedChaptersToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setEmbedChapters(enabled) }
                                                },
                                                onSplitChaptersToggle = { enabled ->
                                                    scope.launch { app.settingsRepository.setSplitChapters(enabled) }
                                                },
                                                onPoTokenChanged = { tok ->
                                                    app.appScope.launch { app.settingsRepository.setPoToken(tok) }
                                                },
                                                onWidgetThemeSelected = { theme ->
                                                    scope.launch { app.settingsRepository.setWidgetTheme(theme) }
                                                },
                                                onOpenYouTubeWebLogin = { isYouTubeLoginOpen = true },
                                                onTestNetworkConnection = {
                                                    withContext(Dispatchers.IO) { YoutubeApiClient.testConnection() }
                                                },
                                            )
                                        }
                                    }
                                    }
                                }
                            }
                        }
                    }

                    pickerUrls?.takeIf { !isInPipState }?.let { urlsToPick ->
                        DownloadPickerSheet(
                            urls = urlsToPick,
                            settings = settings,
                            activeSection = activeSection,
                            previewState = previewState,
                            playlistState = playlistState,
                            onFetchPreview = { pUrl ->
                                app.downloadController.fetchPreview(pUrl) { app.ensureEngineReady() }
                            },
                            onLoadPlaylist = { plUrl ->
                                app.downloadController.loadPlaylistEntries(plUrl) { app.ensureEngineReady() }
                            },
                            onDismiss = {
                                pickerUrls = null
                                app.downloadController.clearPlaylistState()
                                val currentUrls = UrlValidator.parseUrls(urlInput)
                                if (currentUrls.size == 1 && !UrlValidator.isPurePlaylistUrl(currentUrls.first())) {
                                    app.downloadController.fetchPreview(currentUrls.first()) { app.ensureEngineReady() }
                                } else {
                                    app.downloadController.clearPreview()
                                }
                            },
                            onConfirm = { specs ->
                                pickerUrls = null
                                app.downloadController.clearPlaylistState()
                                app.downloadController.enqueueSpecs(specs) { app.ensureEngineReady() }
                                urlInput = ""
                                app.downloadController.clearPreview()
                            },
                        )
                    }

                    if (!isInPipState && musicSourceProbeState !is MusicSourceProbeState.Idle) {
                        MusicSourcePickerSheet(
                            state = musicSourceProbeState,
                            settings = settings,
                            onRetryProbe = { anchor ->
                                app.downloadController.probeTrackSourcesForDownload(anchor)
                            },
                            onPreviewSource = { candEntry ->
                                app.downloadController.resolveAndPlayOnline(
                                    entry = candEntry,
                                    ensureReady = { app.ensureEngineReady() },
                                ) { remoteMedia ->
                                    app.playerController.playRemoteStream(remoteMedia)
                                }
                            },
                            onConfirmDownload = { spec ->
                                app.downloadController.clearSourceProbe()
                                val enqueuedCount = app.downloadController.enqueueSpecs(listOf(spec)) { app.ensureEngineReady() }
                                if (enqueuedCount > 0) {
                                    scope.launch {
                                        snackbarHostState.showSnackbar("В очередь (${spec.sourceLabel} · ${spec.preset.shortLabel}): ${spec.title}")
                                    }
                                }
                            },
                            onDismiss = {
                                app.downloadController.clearSourceProbe()
                            },
                        )
                    }

                    if (!isInPipState && isEqDialogOpen) {
                        AudioEqualizerDialog(
                            state = playerState,
                            controller = app.playerController,
                            customPresets = settings.customEqPresets,
                            onDismiss = { isEqDialogOpen = false },
                        )
                    }

                    if (!isInPipState && isYouTubeLoginOpen) {
                        YouTubeWebLoginDialog(
                            onCookiesCaptured = { netscapeText ->
                                isYouTubeLoginOpen = false
                                scope.launch {
                                    val saved = withContext(Dispatchers.IO) {
                                        runCatching {
                                            File(filesDir, "cookies.txt").writeText(netscapeText, Charsets.UTF_8)
                                        }
                                    }
                                    if (saved.isSuccess) {
                                        app.settingsRepository.setHasCookiesFile(true)
                                        snackbarHostState.showSnackbar("YouTube cookies сохранены")
                                    } else {
                                        snackbarHostState.showSnackbar("Не удалось сохранить cookies: ${saved.exceptionOrNull()?.message ?: "ошибка"}")
                                    }
                                }
                            },
                            onDismiss = { isYouTubeLoginOpen = false },
                        )
                    }

                    addOnlineToPlaylistTarget?.takeIf { !isInPipState }?.let { targetOnline ->
                        AlertDialog(
                            onDismissRequest = { addOnlineToPlaylistTarget = null },
                            title = { Text("Добавить в плейлист") },
                            text = {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 320.dp)
                                        .verticalScroll(rememberScrollState()),
                                ) {
                                    if (userPlaylists.isEmpty()) {
                                        Text("Сначала создайте плейлист во вкладке Медиатека.")
                                    } else {
                                        userPlaylists.forEach { pl ->
                                            val inPl = settings.onlineBookmarks.any {
                                                (it.id == targetOnline.id || it.url == targetOnline.url) && pl.id in it.playlistIds
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        scope.launch {
                                                            val added = app.settingsRepository.toggleOnlineBookmarkInPlaylist(targetOnline, pl.id)
                                                            snackbarHostState.showSnackbar(
                                                                if (added) "Добавлено в «${pl.name}»" else "Убрано из «${pl.name}»",
                                                            )
                                                        }
                                                        addOnlineToPlaylistTarget = null
                                                    }
                                                    .padding(vertical = 10.dp),
                                            ) {
                                                Text(if (inPl) "✓ ${pl.name}" else pl.name)
                                            }
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = { addOnlineToPlaylistTarget = null }) { Text("Закрыть") }
                            },
                        )
                    }

                    if (!isInPipState && isLanSyncDialogOpen) {
                        LanSyncDialog(
                            settings = settings,
                            libraryRepository = app.libraryRepository,
                            settingsRepository = app.settingsRepository,
                            historyRepository = app.historyRepository,
                            lanSyncServer = app.lanSyncServer,
                            onDismiss = { isLanSyncDialogOpen = false },
                            onCompleted = { msg ->
                                pendingSnackbarMessage = System.currentTimeMillis() to msg
                            },
                        )
                    }

                    LaunchedEffect(updateState, autoUpdateInDialog) {
                        val us = updateState
                        if (autoUpdateInDialog && us is AppUpdateUiState.Error) {
                            autoUpdateInDialog = false
                            snackbarHostState.showSnackbar("Ошибка обновления: ${us.message}")
                        }
                    }

                    // Startup / Auto-detected App Update Dialog
                    val shouldShowAutoUpdatePopup = !BuildConfig.IS_DEMO &&
                        !isInPipState &&
                        !isFullPlayerOpen &&
                        !autoUpdateDialogDismissed &&
                        settings.autoCheckAppUpdates &&
                        currentTab != AppTab.SETTINGS &&
                        when (val us = updateState) {
                            is AppUpdateUiState.Available -> us.release.tagName != settings.dismissedUpdateTag
                            is AppUpdateUiState.Downloading -> autoUpdateInDialog
                            is AppUpdateUiState.ReadyToInstall -> autoUpdateInDialog
                            else -> false
                        }
                    if (shouldShowAutoUpdatePopup) {
                        when (val us = updateState) {
                            is AppUpdateUiState.Available -> {
                                val rel = us.release
                                AlertDialog(
                                    onDismissRequest = { autoUpdateDialogDismissed = true },
                                    title = { Text("Доступно обновление ${rel.tagName}") },
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("Вышла новая версия: ${rel.releaseName}")
                                            if (rel.apkSizeBytes > 0L) {
                                                Text(
                                                    "Размер APK: ${formatFileSize(rel.apkSizeBytes)}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            if (rel.notes.isNotBlank()) {
                                                Text(
                                                    rel.notes,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 6,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        Button(
                                            onClick = {
                                                autoUpdateInDialog = true
                                                app.downloadAppUpdate(rel)
                                            },
                                            enabled = !rel.apkUrl.isNullOrBlank(),
                                        ) {
                                            Text("Скачать и установить")
                                        }
                                    },
                                    dismissButton = {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            TextButton(onClick = {
                                                autoUpdateDialogDismissed = true
                                                scope.launch { app.settingsRepository.setDismissedUpdateTag(rel.tagName) }
                                            }) {
                                                Text("Пропустить")
                                            }
                                            TextButton(onClick = { autoUpdateDialogDismissed = true }) {
                                                Text("Позже")
                                            }
                                        }
                                    },
                                )
                            }
                            is AppUpdateUiState.Downloading -> {
                                AlertDialog(
                                    onDismissRequest = { },
                                    title = { Text("Скачивание ${us.release.tagName}") },
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("Загружаем APK: ${us.percent ?: 0}%")
                                            val pct = us.percent
                                            if (pct != null) {
                                                LinearProgressIndicator(
                                                    progress = { pct / 100f },
                                                    modifier = Modifier.fillMaxWidth(),
                                                )
                                            } else {
                                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                            }
                                        }
                                    },
                                    confirmButton = {},
                                    dismissButton = {
                                        TextButton(onClick = {
                                            autoUpdateDialogDismissed = true
                                            autoUpdateInDialog = false
                                            currentTab = AppTab.SETTINGS
                                        }) {
                                            Text("Свернуть в Настройки")
                                        }
                                    },
                                )
                            }
                            is AppUpdateUiState.ReadyToInstall -> {
                                AlertDialog(
                                    onDismissRequest = { autoUpdateDialogDismissed = true },
                                    title = { Text("Обновление готово") },
                                    text = { Text("APK ${us.release.tagName} загружен и готов к установке.") },
                                    confirmButton = {
                                        Button(onClick = {
                                            autoUpdateDialogDismissed = true
                                            installApkSafely(app, us.apkFile, us.release, isBackgroundCallback = false)
                                        }) {
                                            Text("Установить")
                                        }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { autoUpdateDialogDismissed = true }) {
                                            Text("Позже")
                                        }
                                    },
                                )
                            }
                            else -> Unit
                        }
                    }

                    if (isInPipState && playerState.currentEntry == null) {
                        Surface(
                            modifier = Modifier.fillMaxSize(),
                            color = MaterialTheme.colorScheme.surface,
                        ) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(
                                    text = "Воспроизведение остановлено",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else if ((isFullPlayerOpen || isInPipState) && playerState.currentEntry != null) {
                        FullPlayerOverlay(
                            state = playerState,
                            positionMsFlow = app.playerController.positionMsFlow,
                            playerInstance = playerInstance,
                            controller = app.playerController,
                            isInPictureInPicture = isInPipState,
                            onEnterPip = { enterVideoPipMode() },
                            onCollapse = { isFullPlayerOpen = false },
                            customEqPresets = settings.customEqPresets,
                            onDownloadRemoteStream = { media ->
                                val sourceUrl = media.sourceUrl.trim()
                                if (sourceUrl.isNotBlank()) {
                                    isFullPlayerOpen = false
                                    app.downloadController.clearPlaylistState()
                                    app.downloadController.fetchPreview(sourceUrl) { app.ensureEngineReady() }
                                    pickerUrls = listOf(sourceUrl)
                                }
                            },
                        )
                    }

                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 16.dp),
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isInPipState = isInPictureInPictureMode
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyPreferredHighRefreshRate()
            windowFocusTick++
        }
    }

    private fun installApkSafely(
        app: YTPlayerApplication,
        apkFile: File,
        release: com.pontropy.ytplayer.data.ReleaseUpdateInfo,
        isBackgroundCallback: Boolean,
    ) {
        if (isBackgroundCallback && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingUnknownSourcesInstall = apkFile to release
            savePendingUnknownSourcesInstall(apkFile, release)
            pendingSnackbarMessage = System.currentTimeMillis() to "Разрешите установку из этого источника в настройках"
            runCatching {
                unknownSourcesLauncher.launch(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName"),
                    ),
                )
            }
            return
        }
        if (isPreparingApkInstall) return
        isPreparingApkInstall = true
        lifecycleScope.launch {
            try {
                val intentRes = withContext(Dispatchers.IO) {
                    runCatching {
                        app.appUpdateManager.createInstallIntent(
                            apkFile = apkFile,
                            expectedSize = release.apkSizeBytes,
                            expectedSha256 = release.apkSha256,
                        )
                    }
                }
                intentRes.onSuccess { intent ->
                    runCatching { startActivity(intent) }.onFailure { err ->
                        val msg = "Не удалось открыть установщик: ${err.message ?: err.javaClass.simpleName}"
                        app.clearFailedReadyUpdate(msg)
                        pendingSnackbarMessage = System.currentTimeMillis() to msg
                    }
                }.onFailure { err ->
                    val msg = "Не удалось открыть установщик: ${err.message ?: err.javaClass.simpleName}"
                    app.clearFailedReadyUpdate(msg)
                    pendingSnackbarMessage = System.currentTimeMillis() to msg
                }
            } finally {
                isPreparingApkInstall = false
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun applyPreferredHighRefreshRate() {
        val currentDisplay: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display ?: windowManager.defaultDisplay
        } else {
            windowManager.defaultDisplay
        } ?: return

        val activeMode = currentDisplay.mode ?: return
        val bestMode = currentDisplay.supportedModes
            .filter {
                it.physicalWidth == activeMode.physicalWidth &&
                    it.physicalHeight == activeMode.physicalHeight
            }
            .maxByOrNull { it.refreshRate }
            ?: activeMode

        val attrs = window.attributes
        if (attrs.preferredDisplayModeId != bestMode.modeId || attrs.preferredRefreshRate != bestMode.refreshRate) {
            attrs.preferredDisplayModeId = bestMode.modeId
            attrs.preferredRefreshRate = bestMode.refreshRate
            window.attributes = attrs
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (activeVideoInFullPlayer) {
            enterVideoPipMode()
        }
    }

    private fun pipAction(iconRes: Int, title: String, code: Int): RemoteAction {
        val intent = Intent(ACTION_PIP_CONTROL).setPackage(packageName).putExtra(EXTRA_PIP_CONTROL_CODE, code)
        val pi = PendingIntent.getBroadcast(
            this,
            500 + code,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return RemoteAction(AndroidIcon.createWithResource(this, iconRes), title, title, pi)
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun buildVideoPipParams(playing: Boolean): PictureInPictureParams {
        val actions = listOf(
            pipAction(R.drawable.ic_widget_prev, "-10s", PIP_CONTROL_RW),
            pipAction(if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play, "Play/Pause", PIP_CONTROL_PLAY_PAUSE),
            pipAction(R.drawable.ic_widget_next, "+10s", PIP_CONTROL_FF),
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(actions)
            .build()
    }

    private fun enterVideoPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                val app = application as YTPlayerApplication
                val playing = app.playerController.state.value.isPlaying
                enterPictureInPictureMode(buildVideoPipParams(playing))
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(pipActionReceiver) }
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingCoverEntryId?.let { outState.putString(STATE_PENDING_COVER_ENTRY_ID, it) }
        pendingExportM3uPlaylistId?.let { outState.putString(STATE_PENDING_EXPORT_M3U_ID, it) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_OPEN_FULL_PLAYER, false)) {
            openFullPlayerNonce++
        }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val extracted = UrlValidator.parseUrls(text)
                if (extracted.size == 1) pendingSharedUrl = extracted.first()
                else if (extracted.size > 1) pendingSharedMultipleUrls = extracted
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val listTexts = intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)
                    ?.map { it.toString() }
                    ?: intent.getStringArrayListExtra(Intent.EXTRA_TEXT).orEmpty()
                val urls = listTexts.flatMap { UrlValidator.parseUrls(it) }.distinct()
                if (urls.size == 1) pendingSharedUrl = urls.first()
                else if (urls.size > 1) pendingSharedMultipleUrls = urls
            }
            Intent.ACTION_VIEW -> {
                val dataUri: Uri = intent.data ?: return
                val scheme = dataUri.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    val extracted = UrlValidator.parseUrls(dataUri.toString()).firstOrNull() ?: return
                    pendingSharedUrl = extracted
                } else {
                    val mime = contentResolver.getType(dataUri).orEmpty().lowercase()
                    val uriTail = dataUri.lastPathSegment.orEmpty().lowercase()
                    val uriExt = uriTail.substringAfterLast('.', "")
                        .takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
                    val mimeExt = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                    val ext = (mimeExt ?: uriExt ?: if (mime.startsWith("audio/")) "mp3" else "mp4").lowercase()
                    val isAudio = mime.startsWith("audio/") || ext in setOf("mp3", "flac", "m4a", "opus", "ogg", "wav", "aac")
                    val app = application as? YTPlayerApplication ?: return
                    lifecycleScope.launch(Dispatchers.IO) {
                        val cutoff = System.currentTimeMillis() - 3_600_000L
                        cacheDir.listFiles { f ->
                            f.isFile && f.name.startsWith("view_media_") && f.lastModified() < cutoff
                        }?.forEach { it.delete() }
                        val tmp = File(cacheDir, "view_media_${System.currentTimeMillis()}.$ext")
                        val ok = runCatching {
                            contentResolver.openInputStream(dataUri)?.use { input ->
                                tmp.outputStream().use { out -> input.copyTo(out) }
                            }
                            tmp.isFile && tmp.length() > 512L
                        }.getOrDefault(false)
                        if (ok) {
                            val entry = MediaEntry(
                                id = "ext_${System.currentTimeMillis()}",
                                title = dataUri.lastPathSegment?.substringAfterLast('/') ?: "Внешний файл",
                                artist = "Открыто в YT Downloader",
                                sourcePlatform = "local",
                                sourceUrl = dataUri.toString(),
                                filePath = tmp.absolutePath,
                                fileName = tmp.name,
                                qualityLabel = "Файл",
                                audioLabel = "Оригинал",
                                isAudioOnly = isAudio,
                                fileSizeBytes = tmp.length(),
                                createdAtMillis = System.currentTimeMillis(),
                            )
                            withContext(Dispatchers.Main) {
                                app.playerController.awaitPlayPlaylist(listOf(entry), 0)
                                openFullPlayerNonce++
                            }
                        } else {
                            tmp.delete()
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_FULL_PLAYER = "com.pontropy.ytplayer.OPEN_FULL_PLAYER"
        private const val STATE_PENDING_COVER_ENTRY_ID = "pending_cover_entry_id"
        private const val STATE_PENDING_EXPORT_M3U_ID = "pending_export_m3u_id"
        private const val ACTION_PIP_CONTROL = "com.pontropy.ytplayer.PIP_CONTROL"
        private const val EXTRA_PIP_CONTROL_CODE = "pip_code"
        private const val PIP_CONTROL_RW = 1
        private const val PIP_CONTROL_PLAY_PAUSE = 2
        private const val PIP_CONTROL_FF = 3
    }

    private fun readClipboardText(context: Context): String? {
        val manager = context.getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()
    }

    private fun shareMediaEntry(app: YTPlayerApplication, entry: MediaEntry) {
        if (entry.isRemoteStream || entry.filePath.isBlank() || !File(entry.filePath).isFile) {
            pendingSnackbarMessage = System.currentTimeMillis() to "Файл недоступен для отправки"
            return
        }
        runCatching {
            val uri = app.libraryRepository.getShareUri(entry)
            val mime = if (entry.isAudioOnly) "audio/*" else "video/*"
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, entry.title))
        }.onFailure { err ->
            pendingSnackbarMessage = System.currentTimeMillis() to "Не удалось поделиться файлом: ${err.message ?: "ошибка"}"
        }
    }

    private fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun TopBarSearchField(
    query: String,
    placeholder: String,
    isFocused: Boolean,
    interactionSource: MutableInteractionSource,
    onFocusChanged: (Boolean) -> Unit,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
) {
    val latestOnFocusChanged by rememberUpdatedState(onFocusChanged)
    DisposableEffect(Unit) {
        onDispose { latestOnFocusChanged(false) }
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(
            width = if (isFocused) 1.5.dp else 1.dp,
            color = if (isFocused) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    interactionSource = interactionSource,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { onFocusChanged(it.isFocused) },
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Default.Clear,
                        contentDescription = "Очистить",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(
                onClick = onSubmit,
                enabled = query.isNotBlank(),
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    Icons.Default.Search,
                    contentDescription = "Искать",
                    modifier = Modifier.size(20.dp),
                    tint = if (query.isNotBlank()) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

@Composable
private fun SectionSwitcherBar(
    activeSection: AppSection,
    videoCount: Int,
    musicCount: Int,
    activeVideoDownloads: Int,
    activeMusicDownloads: Int,
    musicFormatLabel: String,
    onSelectSection: (AppSection) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionSwitchCard(
            title = "ВИДЕО",
            subtitle = if (activeVideoDownloads > 0) "Качается: $activeVideoDownloads" else "YouTube · $videoCount",
            icon = Icons.Default.PlayCircleOutline,
            selected = activeSection == AppSection.VIDEO,
            onClick = { onSelectSection(AppSection.VIDEO) },
            modifier = Modifier.weight(1f),
        )
        SectionSwitchCard(
            title = "МУЗЫКА",
            subtitle = if (activeMusicDownloads > 0) "Качается: $activeMusicDownloads" else "Треков: $musicCount · $musicFormatLabel",
            icon = Icons.Default.MusicNote,
            selected = activeSection == AppSection.MUSIC,
            onClick = { onSelectSection(AppSection.MUSIC) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SectionSwitchCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
            },
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (selected) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
