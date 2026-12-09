package com.pontropy.ytplayer

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.pontropy.ytplayer.data.AppSection
import com.pontropy.ytplayer.data.AppSettings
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
import com.pontropy.ytplayer.data.SearchSource
import com.pontropy.ytplayer.data.UrlValidator
import com.pontropy.ytplayer.ui.download.DownloadPickerSheet
import com.pontropy.ytplayer.ui.download.DownloadTabScreen
import com.pontropy.ytplayer.ui.download.MusicSourcePickerSheet
import com.pontropy.ytplayer.ui.formatFileSize
import com.pontropy.ytplayer.ui.library.LibraryTabScreen
import com.pontropy.ytplayer.ui.player.AudioEqualizerDialog
import com.pontropy.ytplayer.ui.player.FullPlayerOverlay
import com.pontropy.ytplayer.ui.player.MiniPlayerBar
import com.pontropy.ytplayer.ui.search.SearchTabScreen
import com.pontropy.ytplayer.ui.settings.LanSyncDialog
import com.pontropy.ytplayer.ui.settings.SettingsTabScreen
import com.pontropy.ytplayer.ui.theme.YTPlayerTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

private enum class AppTab(val title: String, val icon: ImageVector) {
    DOWNLOAD("Загрузка", Icons.Default.Download),
    SEARCH("Поиск", Icons.Default.Search),
    LIBRARY("Медиатека", Icons.Default.VideoLibrary),
    SETTINGS("Настройки", Icons.Default.Settings),
}

class MainActivity : ComponentActivity() {

    private var pendingSharedUrl by mutableStateOf<String?>(null)
    private var isInPipState by mutableStateOf(false)
    private var activeVideoInFullPlayer = false
    private var pendingSnackbarMessage by mutableStateOf<Pair<Long, String>?>(null)
    private var windowFocusTick by mutableStateOf(0)

    private val exportProfileLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch {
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
                pendingSnackbarMessage = System.currentTimeMillis() to res.fold(
                    onSuccess = { "Профиль (подписки, плейлисты, история) экспортирован" },
                    onFailure = { "Ошибка экспорта: ${it.message}" },
                )
            }
        }
    }

    private val importProfileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch {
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
                pendingSnackbarMessage = System.currentTimeMillis() to res.fold(
                    onSuccess = { r ->
                        "Импортировано: подписок +${r.subscriptionsAdded}, плейлистов +${r.playlistsAdded}, истории +${r.historyAdded}"
                    },
                    onFailure = { "Ошибка импорта JSON: ${it.message}" },
                )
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
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val app = application as YTPlayerApplication
            lifecycleScope.launch { app.settingsRepository.setVideoTreeUri(uri.toString()) }
        }
    }

    private val pickMusicTreeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val app = application as YTPlayerApplication
            lifecycleScope.launch { app.settingsRepository.setMusicTreeUri(uri.toString()) }
        }
    }

    private val pickCookiesFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val app = application as YTPlayerApplication
            lifecycleScope.launch {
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
        enableEdgeToEdge()
        applyPreferredHighRefreshRate()
        handleIncomingIntent(intent)
        requestNotificationsIfNeeded()

        addOnPictureInPictureModeChangedListener { info ->
            isInPipState = info.isInPictureInPictureMode
        }

        val app = application as YTPlayerApplication

        setContent {
            val settings by app.settingsRepository.settingsFlow.collectAsStateWithLifecycle(
                initialValue = AppSettings()
            )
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
            val libraryEntries by app.libraryRepository.entries.collectAsStateWithLifecycle()
            val userPlaylists by app.libraryRepository.playlists.collectAsStateWithLifecycle()
            val historyEntries by app.historyRepository.entries.collectAsStateWithLifecycle()
            val enqueueNotice by app.downloadController.enqueueNotice.collectAsStateWithLifecycle()
            val playerState by app.playerController.state.collectAsStateWithLifecycle()
            val playerInstance by app.playerController.playerInstance.collectAsStateWithLifecycle()
            val updateState by app.updateState.collectAsStateWithLifecycle()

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
            var isEqDialogOpen by rememberSaveable { mutableStateOf(false) }
            var isLanSyncDialogOpen by remember { mutableStateOf(false) }
            var autoUpdateDialogDismissed by rememberSaveable { mutableStateOf(false) }
            var autoUpdateInDialog by remember { mutableStateOf(false) }
            var pickerUrls by remember { mutableStateOf<List<String>?>(null) }
            var clipboardPromptUrl by remember { mutableStateOf<String?>(null) }
            var lastPromptedClipboardUrl by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(windowFocusTick, settings.clipboardQuickPrompt) {
                if (!settings.clipboardQuickPrompt) {
                    clipboardPromptUrl = null
                    return@LaunchedEffect
                }
                delay(180L)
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
            LaunchedEffect(activeSection) {
                if (searchSource.section != activeSection) {
                    searchSource = SearchSource.defaultFor(activeSection)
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
            LaunchedEffect(enqueueNotice) {
                val note = enqueueNotice ?: return@LaunchedEffect
                snackbarHostState.showSnackbar(note.second)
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
                    searchQuery = cleaned
                    searchSource = targetSource
                    dismissSearchChrome()
                    scope.launch { app.settingsRepository.addRecentSearch(cleaned) }
                    app.downloadController.searchCatalog(cleaned, targetSource) {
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

            activeVideoInFullPlayer = isFullPlayerOpen &&
                playerState.currentEntry != null &&
                !playerState.currentEntry!!.isAudioOnly &&
                playerState.isPlaying

            // Handle shared URLs coming from YouTube / YouTube Music / SoundCloud / Spotify app
            LaunchedEffect(pendingSharedUrl) {
                val shared = pendingSharedUrl ?: return@LaunchedEffect
                urlInput = shared
                currentTab = AppTab.DOWNLOAD
                isFullPlayerOpen = false
                pendingSharedUrl = null
                val targetSection = if (UrlValidator.isMusicSectionUrl(shared)) AppSection.MUSIC else AppSection.VIDEO
                app.settingsRepository.setActiveSection(targetSection)
                app.downloadController.fetchPreview(shared) { app.ensureEngineReady() }
                app.downloadController.clearPlaylistState()
                pickerUrls = listOf(shared)
            }

            // Debounced metadata preview on typing
            LaunchedEffect(urlInput) {
                val urls = UrlValidator.parseUrls(urlInput)
                if (urls.size == 1) {
                    delay(500L)
                    app.downloadController.fetchPreview(urls.first()) { app.ensureEngineReady() }
                } else {
                    app.downloadController.clearPreview()
                }
            }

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
                            snackbarHost = { SnackbarHost(snackbarHostState) },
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
                                    .padding(innerPadding),
                            ) {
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
                                                    urlInput = clipUrl
                                                    currentTab = AppTab.DOWNLOAD
                                                    app.downloadController.fetchPreview(clipUrl) { app.ensureEngineReady() }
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
                                                        if (urls.size == 1) {
                                                            app.downloadController.fetchPreview(urls.first()) { app.ensureEngineReady() }
                                                        }
                                                        pickerUrls = urls
                                                    }
                                                },
                                                onCancelClick = { app.downloadController.cancelAllActive() },
                                                onRemoveQueueItem = { id -> app.downloadController.removeItem(id) },
                                                onClearQueue = { app.downloadController.clearFinished() },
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
                                                onClearHistory = {
                                                    scope.launch {
                                                        app.historyRepository.clearAll()
                                                        snackbarHostState.showSnackbar("История загрузок очищена")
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
                                                        )
                                                    }
                                                    app.downloadController.enqueueSpecs(specs) { app.ensureEngineReady() }
                                                    scope.launch {
                                                        snackbarHostState.showSnackbar("Добавлено треков (${preset.shortLabel}): ${specs.size}")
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
                                                                if (sum.newVideosCount > 0) {
                                                                    "Найдено новых видео: ${sum.newVideosCount} (${sum.channelNames.joinToString()})"
                                                                } else {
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
                                            )
                                        }

                                        AppTab.LIBRARY -> {
                                            LibraryTabScreen(
                                                activeSection = activeSection,
                                                entries = libraryEntries,
                                                playlists = userPlaylists,
                                                activeMediaId = playerState.currentEntry?.id,
                                                onPlayFromList = { list, idx ->
                                                    app.playerController.playPlaylist(list, idx)
                                                    isFullPlayerOpen = true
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
                                                        app.libraryRepository.updateEntryMetadata(entry.id, title, artist, album)
                                                        snackbarHostState.showSnackbar("Теги обновлены")
                                                    }
                                                },
                                                onOpenEqualizer = { isEqDialogOpen = true },
                                                onShareEntry = { entry -> shareMediaEntry(app, entry) },
                                                onDeleteEntry = { entry ->
                                                    if (playerState.currentEntry?.id == entry.id) {
                                                        isFullPlayerOpen = false
                                                        app.playerController.stopAndClear()
                                                    }
                                                    scope.launch {
                                                        app.libraryRepository.deleteEntry(entry.id)
                                                    }
                                                },
                                                onCreatePlaylist = { name ->
                                                    scope.launch { app.libraryRepository.createPlaylist(name) }
                                                },
                                                onDeletePlaylist = { plId ->
                                                    scope.launch { app.libraryRepository.deletePlaylist(plId) }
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
                                                    app.downloadAppUpdate(rel) { apkFile ->
                                                        runCatching {
                                                            startActivity(app.appUpdateManager.createInstallIntent(apkFile))
                                                        }
                                                    }
                                                },
                                                onInstallAppUpdate = { apkFile ->
                                                    runCatching {
                                                        startActivity(app.appUpdateManager.createInstallIntent(apkFile))
                                                    }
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
                                                    app.downloadController.checkSubscriptionsNow()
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
                                                    scope.launch { app.settingsRepository.setThemeMode(t) }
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
                                                    File(filesDir, "cookies.txt").delete()
                                                    scope.launch { app.settingsRepository.setHasCookiesFile(false) }
                                                },
                                                onUpdateYtDlp = { app.downloadController.updateYtDlp() },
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
                                                    runCatching { app.libraryRepository.reorganizeMusicLibrary() }
                                                },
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
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    pickerUrls?.let { urlsToPick ->
                        DownloadPickerSheet(
                            urls = urlsToPick,
                            settings = settings,
                            activeSection = activeSection,
                            previewState = previewState,
                            playlistState = playlistState,
                            onLoadPlaylist = { plUrl ->
                                app.downloadController.loadPlaylistEntries(plUrl) { app.ensureEngineReady() }
                            },
                            onDismiss = {
                                pickerUrls = null
                                app.downloadController.clearPlaylistState()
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

                    if (musicSourceProbeState !is MusicSourceProbeState.Idle) {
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
                                app.downloadController.enqueueSpecs(listOf(spec)) { app.ensureEngineReady() }
                                scope.launch {
                                    snackbarHostState.showSnackbar("В очередь (${spec.sourceLabel} · ${spec.preset.shortLabel}): ${spec.title}")
                                }
                            },
                            onDismiss = {
                                app.downloadController.clearSourceProbe()
                            },
                        )
                    }

                    if (isEqDialogOpen) {
                        AudioEqualizerDialog(
                            state = playerState,
                            controller = app.playerController,
                            onDismiss = { isEqDialogOpen = false },
                        )
                    }

                    if (isLanSyncDialogOpen) {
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

                    // Startup / Auto-detected App Update Dialog
                    val shouldShowAutoUpdatePopup = !autoUpdateDialogDismissed &&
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
                                                app.downloadAppUpdate(rel) { apkFile ->
                                                    runCatching {
                                                        startActivity(app.appUpdateManager.createInstallIntent(apkFile))
                                                    }
                                                }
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
                                        TextButton(onClick = { autoUpdateDialogDismissed = true }) {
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
                                            runCatching {
                                                startActivity(app.appUpdateManager.createInstallIntent(us.apkFile))
                                            }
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

                    if (isFullPlayerOpen && playerState.currentEntry != null) {
                        FullPlayerOverlay(
                            state = playerState,
                            positionMsFlow = app.playerController.positionMsFlow,
                            playerInstance = playerInstance,
                            controller = app.playerController,
                            isInPictureInPicture = isInPipState,
                            onEnterPip = { enterVideoPipMode() },
                            onCollapse = { isFullPlayerOpen = false },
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
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyPreferredHighRefreshRate()
            windowFocusTick++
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

    private fun enterVideoPipMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .build()
                enterPictureInPictureMode(params)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val extracted = UrlValidator.parseUrls(text).firstOrNull() ?: return
        pendingSharedUrl = extracted
    }

    private fun readClipboardText(context: Context): String? {
        val manager = context.getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        return clip.getItemAt(0).coerceToText(context)?.toString()
    }

    private fun shareMediaEntry(app: YTPlayerApplication, entry: MediaEntry) {
        val uri = app.libraryRepository.getShareUri(entry)
        val mime = if (entry.isAudioOnly) "audio/*" else "video/*"
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, entry.title))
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
