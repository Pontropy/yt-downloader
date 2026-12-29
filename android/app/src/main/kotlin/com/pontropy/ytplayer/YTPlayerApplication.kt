package com.pontropy.ytplayer

import android.app.Application
import androidx.core.content.pm.PackageInfoCompat
import com.pontropy.ytplayer.data.AppSettingsRepository
import com.pontropy.ytplayer.data.AppUpdateManager
import com.pontropy.ytplayer.data.AppUpdateUiState
import com.pontropy.ytplayer.data.DownloadController
import com.pontropy.ytplayer.data.DownloadHistoryRepository
import com.pontropy.ytplayer.data.LanSyncServer
import com.pontropy.ytplayer.data.MediaLibraryRepository
import com.pontropy.ytplayer.data.MediaPlatform
import com.pontropy.ytplayer.data.ReleaseUpdateInfo
import com.pontropy.ytplayer.data.SearchResultEntry
import com.pontropy.ytplayer.data.SubscriptionSyncScheduler
import com.pontropy.ytplayer.data.YoutubeApiClient
import com.pontropy.ytplayer.player.PlayerController
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

sealed interface EngineInitState {
    data object Initializing : EngineInitState
    data object Ready : EngineInitState
    data class Error(val message: String) : EngineInitState
}

data class ReorgUiState(
    val busy: Boolean = false,
    val statusMsg: String? = null,
    val errorMsg: String? = null,
)

class YTPlayerApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var settingsRepository: AppSettingsRepository
        private set
    lateinit var libraryRepository: MediaLibraryRepository
        private set
    lateinit var historyRepository: DownloadHistoryRepository
        private set
    lateinit var downloadController: DownloadController
        private set
    lateinit var playerController: PlayerController
        private set
    lateinit var lanSyncServer: LanSyncServer
        private set
    lateinit var appUpdateManager: AppUpdateManager
        private set

    private val _engineInitState = MutableStateFlow<EngineInitState>(EngineInitState.Initializing)
    val engineInitState: StateFlow<EngineInitState> = _engineInitState.asStateFlow()

    private val _reorgState = MutableStateFlow(ReorgUiState())
    val reorgState: StateFlow<ReorgUiState> = _reorgState.asStateFlow()
    private val reorgLock = Any()

    private val _updateState = MutableStateFlow<AppUpdateUiState>(AppUpdateUiState.Idle)
    val updateState: StateFlow<AppUpdateUiState> = _updateState.asStateFlow()
    private val _pendingUpdateInstall = MutableStateFlow<Pair<File, ReleaseUpdateInfo>?>(null)
    val pendingUpdateInstall: StateFlow<Pair<File, ReleaseUpdateInfo>?> = _pendingUpdateInstall.asStateFlow()
    private val updateCheckLock = Any()
    private var updateCheckJob: kotlinx.coroutines.Job? = null
    private var updateDownloadJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var updateCheckQuietOnly: Boolean = true

    override fun onCreate() {
        super.onCreate()
        YoutubeApiClient.cookiesFileProvider = { File(filesDir, "cookies.txt") }
        settingsRepository = AppSettingsRepository(this)
        libraryRepository = MediaLibraryRepository(this)
        historyRepository = DownloadHistoryRepository(this)
        downloadController = DownloadController(
            context = this,
            settingsRepository = settingsRepository,
            libraryRepository = libraryRepository,
            appScope = appScope,
            historyRepository = historyRepository,
            engineErrorReasonProvider = { currentEngineError() },
        )
        playerController = PlayerController(
            context = this,
            scope = appScope,
            libraryRepository = libraryRepository,
            waveFetcher = { seed ->
                downloadController.fetchRadioWaveEntries(seed) { ensureEngineReady() }
            },
            streamResolver = { item ->
                try {
                    val sr = SearchResultEntry(
                        id = item.id.removePrefix("stream_"),
                        url = item.sourceUrl,
                        title = item.title,
                        artist = item.artist,
                        album = item.album,
                        durationSeconds = item.durationSeconds,
                        thumbnailUrl = item.thumbnailUrl,
                        isMusic = true,
                        source = MediaPlatform.fromId(item.sourcePlatform),
                    )
                    downloadController.resolveSearchEntryToMediaEntry(sr) { ensureEngineReady() }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            },
            settingsRepository = settingsRepository,
            potokFetcher = { seed, mood, excludeIds ->
                if (seed != null && mood.isBlank()) {
                    downloadController.fetchRadioWaveEntries(seed, mood, excludeIds) { ensureEngineReady() }
                        .ifEmpty {
                            downloadController.fetchPotokSeedlessEntries(mood, excludeIds) { ensureEngineReady() }
                        }
                } else {
                    downloadController.fetchPotokSeedlessEntries(mood, excludeIds) { ensureEngineReady() }
                }
            },
        )
        lanSyncServer = LanSyncServer(
            context = this,
            libraryRepository = libraryRepository,
            settingsRepository = settingsRepository,
            historyRepository = historyRepository,
        )
        appUpdateManager = AppUpdateManager(this)

        appScope.launch {
            settingsRepository.settingsFlow
                .distinctUntilChangedBy {
                    listOf(it.crossfadeSeconds, it.autoMixWave, it.normalizeVolume, it.widgetTheme)
                }
                .collect { s ->
                    playerController.updateSettings(
                        crossfadeSec = s.crossfadeSeconds,
                        waveEnabled = s.autoMixWave,
                        normalizeVol = s.normalizeVolume,
                        widgetTheme = s.widgetTheme,
                    )
                }
        }

        appScope.launch(Dispatchers.IO) {
            ensureEngineReady()
        }

        appScope.launch(Dispatchers.Default) {
            settingsRepository.settingsFlow
                .distinctUntilChangedBy { s ->
                    listOf(
                        s.autoCheckSubscriptions,
                        s.autoCheckIntervalHours,
                        s.autoCheckWifiOnly,
                        s.subscribedChannels.isNotEmpty(),
                    )
                }
                .collect { s ->
                    runCatching { SubscriptionSyncScheduler.syncSchedule(this@YTPlayerApplication, s) }
                }
        }

        appScope.launch(Dispatchers.IO) {
            delay(2_500L)
            if (BuildConfig.IS_DEMO || BuildConfig.APPLICATION_ID.endsWith(".preview")) return@launch
            val s = runCatching { settingsRepository.settingsFlow.first() }.getOrNull() ?: return@launch
            if (s.autoCheckAppUpdates) {
                checkForAppUpdates(quiet = true)
            }
        }
    }

    fun startReorganizeMusicLibrary() {
        synchronized(reorgLock) {
            if (_reorgState.value.busy) return
            _reorgState.value = ReorgUiState(busy = true, statusMsg = null, errorMsg = null)
        }
        appScope.launch {
            val res = runCatching {
                libraryRepository.reorganizeMusicLibraryDetailed { movedMap ->
                    historyRepository.updateMovedPaths(movedMap)
                    playerController.updateMovedPaths(movedMap)
                }
            }
            _reorgState.value = res.fold(
                onSuccess = { rep ->
                    ReorgUiState(
                        busy = false,
                        statusMsg = "Перемещено треков: ${rep.moved} из ${rep.total}",
                        errorMsg = rep.errors.takeIf { it.isNotEmpty() }?.joinToString("\n"),
                    )
                },
                onFailure = { e ->
                    ReorgUiState(
                        busy = false,
                        statusMsg = null,
                        errorMsg = "Ошибка: ${e.message}",
                    )
                },
            )
        }
    }

    fun consumePendingUpdateInstall(): Pair<File, ReleaseUpdateInfo>? {
        val pending = _pendingUpdateInstall.value
        if (pending != null) {
            _pendingUpdateInstall.value = null
        }
        return pending
    }

    fun checkForAppUpdates(quiet: Boolean = false) {
        if (BuildConfig.IS_DEMO) return
        synchronized(updateCheckLock) {
            val cur = _updateState.value
            if (cur is AppUpdateUiState.Downloading || cur is AppUpdateUiState.ReadyToInstall || updateDownloadJob?.isActive == true) {
                return
            }
            if (updateCheckJob?.isActive == true) {
                if (!quiet && updateCheckQuietOnly) {
                    updateCheckQuietOnly = false
                    _updateState.value = AppUpdateUiState.Checking
                }
                return
            }
            updateCheckQuietOnly = quiet
            if (!quiet) {
                _updateState.value = AppUpdateUiState.Checking
            }
            updateCheckJob = appScope.launch {
                try {
                    val res = appUpdateManager.checkLatestRelease(
                        currentVersion = BuildConfig.VERSION_NAME,
                        repoSlug = BuildConfig.GITHUB_REPO,
                    )
                    val isQuietNow = updateCheckQuietOnly
                    synchronized(updateCheckLock) {
                        val latest = _updateState.value
                        if (latest is AppUpdateUiState.Downloading || latest is AppUpdateUiState.ReadyToInstall) {
                            return@synchronized
                        }
                        res.onSuccess { rel ->
                            _updateState.value = if (rel.isNewerThanCurrent) {
                                AppUpdateUiState.Available(BuildConfig.VERSION_NAME, rel)
                            } else if (isQuietNow) {
                                if (latest is AppUpdateUiState.Idle || latest is AppUpdateUiState.Checking) {
                                    AppUpdateUiState.Idle
                                } else {
                                    latest
                                }
                            } else {
                                AppUpdateUiState.UpToDate(BuildConfig.VERSION_NAME, rel)
                            }
                        }.onFailure { err ->
                            if (!isQuietNow) {
                                _updateState.value = AppUpdateUiState.Error(
                                    err.message ?: "Не удалось проверить обновления",
                                )
                            }
                        }
                    }
                } finally {
                    synchronized(updateCheckLock) {
                        updateCheckJob = null
                    }
                }
            }
        }
    }

    fun clearFailedReadyUpdate(message: String) {
        _pendingUpdateInstall.value = null
        _updateState.value = AppUpdateUiState.Error(message)
    }

    fun downloadAppUpdate(
        release: ReleaseUpdateInfo,
    ) {
        if (BuildConfig.IS_DEMO) return
        val url = release.apkUrl
        if (url.isNullOrBlank()) {
            _updateState.value = AppUpdateUiState.Error("В этом релизе нет готового APK-файла")
            return
        }
        synchronized(updateCheckLock) {
            if (_updateState.value is AppUpdateUiState.Downloading || updateDownloadJob?.isActive == true) return
            updateCheckJob?.cancel()
            updateCheckJob = null
            _pendingUpdateInstall.value = null
            _updateState.value = AppUpdateUiState.Downloading(release, null)
            updateDownloadJob = appScope.launch {
                try {
                    val res = appUpdateManager.downloadApkToCache(
                        apkUrl = url,
                        fileName = release.apkName ?: "YT-Downloader-${release.tagName}.apk",
                        expectedSize = release.apkSizeBytes,
                        expectedSha256 = release.apkSha256,
                    ) { pct ->
                        _updateState.value = AppUpdateUiState.Downloading(release, pct)
                    }
                    res.onSuccess { apk ->
                        _updateState.value = AppUpdateUiState.ReadyToInstall(apk, release)
                        _pendingUpdateInstall.value = apk to release
                    }.onFailure { err ->
                        _updateState.value = AppUpdateUiState.Error(
                            err.message ?: "Ошибка скачивания обновления",
                        )
                    }
                } finally {
                    synchronized(updateCheckLock) {
                        updateDownloadJob = null
                    }
                }
            }
        }
    }

    fun currentEngineError(): String? =
        (_engineInitState.value as? EngineInitState.Error)?.message

    private fun initializeEngines() {
        synchronized(engineProcessLock) {
            if (_engineInitState.value is EngineInitState.Ready) return
            _engineInitState.value = EngineInitState.Initializing
            try {
                syncBundledYtDlpIfUpdated()
                YoutubeDL.getInstance().init(this)
                FFmpeg.getInstance().init(this)
                _engineInitState.value = EngineInitState.Ready
            } catch (t: Throwable) {
                _engineInitState.value = EngineInitState.Error(
                    t.message ?: "Не удалось инициализировать yt-dlp / ffmpeg"
                )
            }
        }
    }

    companion object {
        val engineProcessLock = Any()
    }

    private fun syncBundledYtDlpIfUpdated() {
        synchronized(engineProcessLock) {
            runCatching {
                val prefs = getSharedPreferences("yt_downloader_engine", MODE_PRIVATE)
                val pkgInfo = packageManager.getPackageInfo(packageName, 0)
                val stamp = "${PackageInfoCompat.getLongVersionCode(pkgInfo)}_${pkgInfo.lastUpdateTime}"
                val ytdlpDir = File(File(noBackupFilesDir, "youtubedl-android"), "yt-dlp")
                val ytdlpBin = File(ytdlpDir, "yt-dlp")
                val prevStamp = prefs.getString("bundled_ytdlp_stamp", null)
                if (prevStamp != stamp || !ytdlpBin.exists() || ytdlpBin.length() < 100_000L) {
                    ytdlpDir.mkdirs()
                    val tmp = File(ytdlpDir, "yt-dlp.tmp")
                    resources.openRawResource(R.raw.ytdlp).use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    }
                    tmp.setExecutable(true, false)
                    check(tmp.renameTo(ytdlpBin)) { "Failed to atomically replace yt-dlp" }
                    prefs.edit().putString("bundled_ytdlp_stamp", stamp).apply()
                }
            }
        }
    }

    private val engineInitMutex = Mutex()

    suspend fun ensureEngineReady(): Boolean {
        if (_engineInitState.value is EngineInitState.Ready) return true
        return engineInitMutex.withLock {
            if (_engineInitState.value is EngineInitState.Ready) return@withLock true
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                initializeEngines()
                _engineInitState.value is EngineInitState.Ready
            }
        }
    }
}
