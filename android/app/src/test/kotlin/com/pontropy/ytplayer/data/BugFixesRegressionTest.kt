package com.pontropy.ytplayer.data

import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

class BugFixesRegressionTest {

    private fun extractStagingDir(request: YoutubeDLRequest): File {
        val rawPath = request.getArguments("-P")?.firstOrNull().orEmpty()
        return File(rawPath)
    }

    private fun writeFakeMediaInRequestDir(request: YoutubeDLRequest, fileName: String, content: ByteArray) {
        val staging = extractStagingDir(request)
        staging.mkdirs()
        File(staging, fileName).writeBytes(content)
    }

    internal class FakePublicExporter(private val safTargetDir: File) : PublicFileExporter {
        var failSafWithRevoked: Boolean = false
        var failSafMidWrite: Boolean = false
        var failMediaStore: Boolean = false
        var exportCalls: Int = 0

        override fun exportToSafFolder(file: File, ext: String, treeUriString: String): PublicExportResult {
            exportCalls++
            if (failSafWithRevoked) {
                return PublicExportResult(
                    state = PublicExportState.FAILED,
                    errorMessage = "Доступ к выбранной папке отозван — выберите папку заново",
                )
            }
            safTargetDir.mkdirs()
            val target = File(safTargetDir, file.name)
            if (failSafMidWrite) {
                // Simulate creating and partially writing a file, then cleaning up ONLY the partial target copy.
                return try {
                    target.writeBytes(byteArrayOf(1, 2, 3))
                    throw IOException("I/O обрыв при записи")
                } catch (e: Throwable) {
                    target.delete()
                    PublicExportResult(
                        state = PublicExportState.FAILED,
                        errorMessage = friendlyExportErrorMessage(e),
                    )
                }
            }
            target.outputStream().use { out ->
                copyVerifiedBytes(file, out, file.length())
            }
            return PublicExportResult(PublicExportState.EXPORTED, destinationLabel = safTargetDir.name)
        }

        override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean): PublicExportResult {
            exportCalls++
            if (failMediaStore) {
                return PublicExportResult(
                    state = PublicExportState.FAILED,
                    errorMessage = "Не удалось экспортировать в публичную папку",
                )
            }
            safTargetDir.mkdirs()
            File(safTargetDir, file.name).writeBytes(file.readBytes())
            return PublicExportResult(PublicExportState.EXPORTED, destinationLabel = "Downloads")
        }
    }

    @Test
    fun bug1_clearFinishedDeletesOnlyFinishedCancelledFailedInCurrentSectionAndPreservesWaiting() = runBlocking {
        val rootDir = createTempDirectory("yt_bug1").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val activeStarted = CompletableDeferred<Unit>()
            val allowActiveFinish = CompletableDeferred<Unit>()
            val settings = MutableStateFlow(AppSettings(maxConcurrentDownloads = 1, exportToPublicDownloads = false))
            val exporter = FakePublicExporter(File(rootDir, "public"))
            val libRepo = MediaLibraryRepository(rootDir, exporter)
            val histRepo = DownloadHistoryRepository(rootDir)

            val controller = DownloadController(
                context = null,
                settingsRepository = null,
                libraryRepository = libRepo,
                appScope = scope,
                historyRepository = histRepo,
                ytdlpExecutor = { req, _pid, _cb ->
                    if (req.buildCommand().any { "v=active11111" in it }) {
                        activeStarted.complete(Unit)
                        allowActiveFinish.await()
                    }
                    writeFakeMediaInRequestDir(req, "sample.mp4", "media-bytes".toByteArray())
                    ProcessExecResult()
                },
                customSettingsFlow = settings,
                storageDirOverride = rootDir,
            )

            // 1 finished in VIDEO + 1 done in MUSIC (different section)
            controller.enqueueSpecs(
                specs = listOf(
                    PendingDownloadSpec("https://youtube.com/watch?v=donevid0001", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Done Video", section = AppSection.VIDEO),
                    PendingDownloadSpec("https://music.youtube.com/watch?v=donemus0001", QualityPreset.AUDIO_MP3, AudioLanguages.ORIGINAL, title = "Done Music", section = AppSection.MUSIC),
                ),
                startForegroundService = false,
                forceRedownload = true,
            ) { true }
            controller.awaitIdleQueue()

            // Wait item 1 becomes active, leaving two others PENDING in VIDEO, plus 1 PENDING in MUSIC
            controller.enqueueSpecs(
                specs = listOf(
                    PendingDownloadSpec("https://youtube.com/watch?v=active11111", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Active Video", section = AppSection.VIDEO),
                    PendingDownloadSpec("https://youtube.com/watch?v=waitvid0002", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Waiting Video 1", section = AppSection.VIDEO),
                    PendingDownloadSpec("https://youtube.com/watch?v=waitvid0003", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Waiting Video 2", section = AppSection.VIDEO),
                    PendingDownloadSpec("https://music.youtube.com/watch?v=waitmus0002", QualityPreset.AUDIO_MP3, AudioLanguages.ORIGINAL, title = "Waiting Music", section = AppSection.MUSIC),
                ),
                startForegroundService = false,
                forceRedownload = true,
            ) { true }

            activeStarted.await()

            // Press clear in VIDEO while finished + 1 active + 2 waiting + other section exist
            controller.clearFinished(AppSection.VIDEO)

            var q = controller.queue.value
            val videoItems = q.filter { it.section == AppSection.VIDEO }
            val musicItems = q.filter { it.section == AppSection.MUSIC }
            assertEquals("Done video must be removed while 3 active/waiting remain", 3, videoItems.size)
            assertEquals(1, videoItems.count { it.status == QueueItemStatus.DOWNLOADING })
            assertEquals(2, videoItems.count { it.status == QueueItemStatus.PENDING })
            assertEquals("Other section items must remain untouched", 2, musicItems.size)

            // Press clear in VIDEO a SECOND time when ZERO finished items exist in VIDEO -> all 3 MUST remain!
            controller.clearFinished(AppSection.VIDEO)
            q = controller.queue.value
            assertEquals(3, q.count { it.section == AppSection.VIDEO })
            assertEquals(2, q.count { it.section == AppSection.MUSIC })

            allowActiveFinish.complete(Unit)
            controller.awaitIdleQueue()
        } finally {
            scope.cancel()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun bug2_launchFailureMarksAffectedTasksErrorClosesNotificationAndRetryRecovers() = runBlocking {
        val rootDir = createTempDirectory("yt_bug2").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = MutableStateFlow(AppSettings(maxConcurrentDownloads = 1, exportToPublicDownloads = false))
            val libRepo = MediaLibraryRepository(rootDir, FakePublicExporter(File(rootDir, "public")))
            val histRepo = DownloadHistoryRepository(rootDir)
            var engineHealthy = false
            var processLaunchFails = true
            val stopNotifCount = AtomicInteger(0)

            val controller = DownloadController(
                context = null,
                settingsRepository = null,
                libraryRepository = libRepo,
                appScope = scope,
                historyRepository = histRepo,
                engineErrorReasonProvider = { "Бинарник yt-dlp/ffmpeg повреждён" },
                stopForegroundServiceCallback = { stopNotifCount.incrementAndGet() },
                ytdlpExecutor = { req, _pid, _cb ->
                    if (processLaunchFails) {
                        throw IOException("Cannot run program \"yt-dlp\": error=2, No such file or directory")
                    }
                    writeFakeMediaInRequestDir(req, "recovered.mp4", "ok-video-bytes".toByteArray())
                    ProcessExecResult()
                },
                customSettingsFlow = settings,
                storageDirOverride = rootDir,
            )

            // Part A: ensureReady fails
            controller.enqueueSpecs(
                specs = listOf(
                    PendingDownloadSpec("https://youtube.com/watch?v=failinit001", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Task 1"),
                    PendingDownloadSpec("https://youtube.com/watch?v=failinit002", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Task 2"),
                ),
                startForegroundService = false,
                forceRedownload = true,
            ) { engineHealthy }

            controller.awaitIdleQueue()
            var q = controller.queue.value
            assertTrue("No task may stay PENDING", q.none { it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING })
            assertEquals(2, q.count { it.status == QueueItemStatus.ERROR })
            assertTrue(q.all { it.errorMessage?.contains("yt-dlp", ignoreCase = true) == true })
            assertFalse(controller.progress.value.isActive)
            assertTrue("Notification must be closed when no active tasks remain", stopNotifCount.get() >= 1)

            // Recover ensureReady, but simulate process-level launch failure -> BOTH retried tasks must fail, NONE stuck PENDING
            engineHealthy = true
            stopNotifCount.set(0)
            q.forEach { controller.retryQueueItem(it.id, startForegroundService = false) { engineHealthy } }
            controller.awaitIdleQueue()
            q = controller.queue.value
            assertTrue(q.none { it.status == QueueItemStatus.PENDING || it.status == QueueItemStatus.DOWNLOADING })
            assertEquals(2, q.count { it.status == QueueItemStatus.ERROR })
            assertTrue(q.all { it.errorMessage?.contains("Cannot run program") == true })
            assertTrue("Notification must close after subprocess launch failure", stopNotifCount.get() >= 1)

            // Full recovery -> retry launches download cleanly to DONE
            processLaunchFails = false
            controller.retryQueueItem(q[0].id, startForegroundService = false) { engineHealthy }
            controller.awaitIdleQueue()
            val finishedItem = controller.queue.value.first { it.id == q[0].id }
            assertEquals(QueueItemStatus.DONE, finishedItem.status)
            assertTrue(libRepo.entries.value.isNotEmpty())
        } finally {
            scope.cancel()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun bug4_clearMusicHistoryLeavesVideoHistoryAndMediaFilesIntact() = runBlocking {
        val rootDir = createTempDirectory("yt_bug4").toFile()
        try {
            val videoFile = File(rootDir, "clip.mp4").apply { writeText("video-bytes") }
            val musicFile = File(rootDir, "song.mp3").apply { writeText("audio-bytes") }
            val histRepo = DownloadHistoryRepository(rootDir)

            histRepo.recordCompletedDownload(
                url = "https://youtube.com/watch?v=vid12345678",
                title = "Clip",
                artist = "Director",
                album = "",
                section = AppSection.VIDEO.id,
                qualityId = QualityPreset.VIDEO_1080P.id,
                audioCode = AudioLanguages.ORIGINAL,
                file = videoFile,
            )
            histRepo.recordCompletedDownload(
                url = "https://music.youtube.com/watch?v=mus12345678",
                title = "Song",
                artist = "Singer",
                album = "LP",
                section = AppSection.MUSIC.id,
                qualityId = QualityPreset.AUDIO_MP3.id,
                audioCode = AudioLanguages.ORIGINAL,
                file = musicFile,
            )

            assertEquals(2, histRepo.entries.value.size)

            histRepo.clearSection(AppSection.MUSIC.id)

            val remaining = histRepo.entries.value
            assertEquals(1, remaining.size)
            assertEquals(AppSection.VIDEO.id, remaining.single().section)
            assertEquals("Clip", remaining.single().title)
            assertTrue("Video file must stay on disk", videoFile.isFile)
            assertTrue("Music file must stay on disk", musicFile.isFile)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun bug5_duplicateGuardDistinguishesQualityAndChecksExistingFile() = runBlocking {
        val rootDir = createTempDirectory("yt_bug5").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = MutableStateFlow(AppSettings(skipDuplicates = true, exportToPublicDownloads = false))
            val libRepo = MediaLibraryRepository(rootDir, FakePublicExporter(File(rootDir, "public")))
            val histRepo = DownloadHistoryRepository(rootDir)
            val execCalls = AtomicInteger(0)

            val controller = DownloadController(
                context = null,
                settingsRepository = null,
                libraryRepository = libRepo,
                appScope = scope,
                historyRepository = histRepo,
                ytdlpExecutor = { req, _pid, _cb ->
                    execCalls.incrementAndGet()
                    writeFakeMediaInRequestDir(req, "Video.mp4", "payload".toByteArray())
                    ProcessExecResult()
                },
                customSettingsFlow = settings,
                storageDirOverride = rootDir,
            )

            // Wait briefly for cachedSkipDuplicates collector
            settings.first()
            val url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"

            // 1. Download 720p
            controller.enqueueSpecs(
                specs = listOf(PendingDownloadSpec(url, QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Clip")),
                startForegroundService = false,
            ) { true }
            controller.awaitIdleQueue()
            assertEquals(1, execCalls.get())
            assertEquals(1, histRepo.entries.value.size)

            // 2. Download same video in 1080p -> MUST NOT be skipped, BOTH files & BOTH history records stay
            controller.enqueueSpecs(
                specs = listOf(PendingDownloadSpec(url, QualityPreset.VIDEO_1080P, AudioLanguages.ORIGINAL, title = "Clip")),
                startForegroundService = false,
            ) { true }
            controller.awaitIdleQueue()
            assertEquals(2, execCalls.get())
            assertEquals(2, histRepo.entries.value.size)
            assertEquals(2, libRepo.entries.value.size)
            assertTrue(histRepo.entries.value.all { File(it.filePath).isFile })

            // 3. Repeat 1080p while 1080p file exists -> MUST be skipped
            controller.enqueueSpecs(
                specs = listOf(PendingDownloadSpec(url, QualityPreset.VIDEO_1080P, AudioLanguages.ORIGINAL, title = "Clip")),
                startForegroundService = false,
            ) { true }
            controller.awaitIdleQueue()
            assertEquals("Repeat 1080p must be skipped as duplicate", 2, execCalls.get())
            assertTrue(controller.enqueueNotice.value?.second?.contains("Уже скачано") == true)

            // 4. Delete 1080p file on disk -> 1080p is no longer duplicate while 720p still is
            val entry1080 = histRepo.entries.value.first { it.quality == QualityPreset.VIDEO_1080P.id }
            assertTrue(File(entry1080.filePath).delete())

            controller.enqueueSpecs(
                specs = listOf(PendingDownloadSpec(url, QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Clip")),
                startForegroundService = false,
            ) { true }
            assertEquals("720p with existing file stays blocked", 2, execCalls.get())

            controller.enqueueSpecs(
                specs = listOf(PendingDownloadSpec(url, QualityPreset.VIDEO_1080P, AudioLanguages.ORIGINAL, title = "Clip")),
                startForegroundService = false,
            ) { true }
            controller.awaitIdleQueue()
            assertEquals("Deleted 1080p file can be downloaded again", 3, execCalls.get())
        } finally {
            scope.cancel()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun bug6_exportFailureShowsSeparateStatusesCleansPartialCopyPreservesInternalAndRetriesExport() = runBlocking {
        val rootDir = createTempDirectory("yt_bug6").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Verify copyVerifiedBytes rejects incomplete write
            val srcCheck = File(rootDir, "check.bin").apply { writeBytes("0123456789".toByteArray()) }
            val failingOut = object : OutputStream() {
                private val inner = ByteArrayOutputStream()
                private var written = 0
                override fun write(b: Int) {
                    if (written >= 5) throw IOException("truncated stream")
                    written++
                    inner.write(b)
                }
            }
            var shortThrew = false
            try {
                copyVerifiedBytes(srcCheck, failingOut, srcCheck.length())
            } catch (_: IOException) {
                shortThrew = true
            }
            assertTrue("Truncated export stream must throw", shortThrew)

            val publicDir = File(rootDir, "public_folder").apply { mkdirs() }
            val unrelatedExisting = File(publicDir, "keep_me.txt").apply { writeText("foreign-data") }
            val exporter = FakePublicExporter(publicDir).apply { failSafMidWrite = true }
            val settings = MutableStateFlow(
                AppSettings(
                    exportToPublicDownloads = true,
                    videoTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMovies",
                )
            )
            val libRepo = MediaLibraryRepository(rootDir, exporter)
            val histRepo = DownloadHistoryRepository(rootDir)
            val execCalls = AtomicInteger(0)
            val expectedContent = "full-valid-video-payload-123456".toByteArray()

            val controller = DownloadController(
                context = null,
                settingsRepository = null,
                libraryRepository = libRepo,
                appScope = scope,
                historyRepository = histRepo,
                ytdlpExecutor = { req, _pid, _cb ->
                    execCalls.incrementAndGet()
                    writeFakeMediaInRequestDir(req, "DemoClip.mp4", expectedContent)
                    ProcessExecResult()
                },
                customSettingsFlow = settings,
                storageDirOverride = rootDir,
            )

            controller.enqueueSpecs(
                specs = listOf(
                    PendingDownloadSpec(
                        url = "https://youtube.com/watch?v=expfail0001",
                        preset = QualityPreset.VIDEO_1080P,
                        audioCode = AudioLanguages.ORIGINAL,
                        title = "DemoClip",
                    )
                ),
                startForegroundService = false,
            ) { true }
            controller.awaitIdleQueue()

            val item = controller.queue.value.single()
            assertEquals(QueueItemStatus.EXPORT_FAILED, item.status)
            assertEquals("Сохранено в приложении", item.stageLabel)
            assertTrue(item.savedInternally)
            assertFalse(item.errorMessage.isNullOrBlank())

            // Partial exported copy MUST be cleaned up, while unrelated files stay intact
            assertFalse("Incomplete target file must be deleted", File(publicDir, "DemoClip.mp4").exists())
            assertTrue("Existing unrelated files must remain untouched", unrelatedExisting.isFile)
            assertEquals("foreign-data", unrelatedExisting.readText())

            // Internal copy MUST exist in library & match exact downloaded bytes
            val libEntry = libRepo.entries.value.firstOrNull { it.id in item.savedEntryIds }
            assertNotNull(libEntry)
            val internalFile = File(libEntry!!.filePath)
            assertTrue(internalFile.isFile)
            assertArrayEquals(expectedContent, internalFile.readBytes())

            // Retry export after folder access/write recovers -> MUST NOT call ytdlp again!
            exporter.failSafMidWrite = false
            val retryResult = controller.retryExportSuspend(item.id)
            assertEquals(PublicExportState.EXPORTED, retryResult.state)
            assertEquals("Retry export must NOT re-download media", 1, execCalls.get())

            val updatedItem = controller.queue.value.single()
            assertEquals(QueueItemStatus.DONE, updatedItem.status)
            assertEquals("Готово", updatedItem.stageLabel)
            assertEquals(null, updatedItem.errorMessage)
            val exportedFile = File(publicDir, libEntry.fileName)
            assertTrue(exportedFile.isFile)
            assertArrayEquals(expectedContent, exportedFile.readBytes())
        } finally {
            scope.cancel()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun desktopToAndroidProfileBackupDecodesAllFlexibleFieldsAndRoundTripsSmallMbEq() {
        val desktopJson = """
            {
              "schema_version": 1,
              "source_platform": "desktop",
              "sponsorblock_categories": "sponsor,selfpromo",
              "po_token": null,
              "custom_eq_presets": [{"name": "Bass", "bands": [4.5, -2.0, 0.0]}],
              "play_stats": [{"key": "yt:abc", "title": "T", "artist": "A", "play_count": 3, "total_seconds": 420, "last_played_epoch": 1796600000}],
              "saved_lan_peers": [{"name": "PC", "target": "http://192.168.1.50:54321", "pin": "123456", "last_sync_epoch": 1796600000}],
              "online_favorites": [{"id": "1", "title": "Song", "url": "https://music.youtube.com/watch?v=12345678901", "source": "ytmusic"}]
            }
        """.trimIndent()
        val decoded = ProfileBackupManager.decodeBackup(desktopJson)
        assertEquals(listOf("sponsor", "selfpromo"), decoded.sponsorBlockCategories)
        assertTrue(decoded.customEqPresets[0].id.isNotBlank())
        assertEquals(listOf(450, -200, 0), decoded.customEqPresets[0].bandsDb)
        assertEquals("yt:abc", decoded.playStats[0].mediaKey)
        assertEquals(1796600000_000L, decoded.playStats[0].lastPlayedAtMillis)
        assertEquals("192.168.1.50", decoded.savedLanPeers[0].ip)
        assertEquals(54321, decoded.savedLanPeers[0].port)
        assertEquals("ytmusic", decoded.onlineFavorites[0].platform)

        val androidEq = CustomEqPreset(id = "eq_small", name = "Small", bandsDb = listOf(-15, 300), loudnessGainMb = 50)
        val encoded = ProfileBackupManager.encodeBackup(PortableProfileBackup(customEqPresets = listOf(androidEq)))
        val redecoded = ProfileBackupManager.decodeBackup(encoded)
        assertEquals(listOf(-15, 300), redecoded.customEqPresets[0].bandsDb)
    }

    @Test
    fun historyMergeAssignsUniqueIdsAndDeduplicatesSectionCaseInsensitively() = runBlocking {
        val rootDir = createTempDirectory("yt_hist_merge").toFile()
        try {
            val histRepo = DownloadHistoryRepository(rootDir)
            val incoming = listOf(
                DownloadHistoryEntry(
                    id = "",
                    mediaKey = "yt:vid00000001",
                    url = "https://youtu.be/vid00000001",
                    title = "One",
                    section = "Music",
                    quality = "audio_mp3",
                ),
                DownloadHistoryEntry(
                    id = "dup",
                    mediaKey = "yt:vid00000002",
                    url = "https://youtu.be/vid00000002",
                    title = "Two",
                    section = "video",
                    quality = "720p",
                ),
                DownloadHistoryEntry(
                    id = "dup",
                    mediaKey = "yt:vid00000003",
                    url = "https://youtu.be/vid00000003",
                    title = "Three",
                    section = "video",
                    quality = "1080p",
                ),
                DownloadHistoryEntry(
                    id = "dup2",
                    mediaKey = "yt:vid00000001",
                    url = "https://youtu.be/vid00000001",
                    title = "One Duplicate",
                    section = "music",
                    quality = "audio_mp3",
                ),
            )
            val added = histRepo.mergeEntries(incoming)
            assertEquals(3, added)
            val ids = histRepo.entries.value.map { it.id }
            assertTrue(ids.all { it.isNotBlank() })
            assertEquals(ids.size, ids.toSet().size)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun nonEngineIoExceptionDoesNotMassFailRemainingPendingTasksAndRetryExportGuardsDoubleTap() = runBlocking {
        val rootDir = createTempDirectory("yt_dl_guards").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = MutableStateFlow(
                AppSettings(
                    maxConcurrentDownloads = 1,
                    exportToPublicDownloads = true,
                    videoTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMovies",
                )
            )
            val exportCounter = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()
            val exporter = object : PublicFileExporter {
                override fun exportToSafFolder(file: File, ext: String, treeUriString: String): PublicExportResult {
                    val callIdx = exportCounter.incrementAndGet()
                    if (callIdx == 1) {
                        return PublicExportResult(PublicExportState.FAILED, "transient")
                    }
                    Thread.sleep(150L)
                    return PublicExportResult(PublicExportState.EXPORTED, "ok")
                }

                override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean): PublicExportResult =
                    PublicExportResult(PublicExportState.EXPORTED, "ok")
            }
            val libRepo = MediaLibraryRepository(rootDir, exporter)
            val histRepo = DownloadHistoryRepository(rootDir)
            var taskCount = 0
            val controller = DownloadController(
                context = null,
                settingsRepository = null,
                libraryRepository = libRepo,
                appScope = scope,
                historyRepository = histRepo,
                ytdlpExecutor = { req, _pid, _cb ->
                    taskCount++
                    if (taskCount == 1) {
                        // Succeed without writing any file -> IllegalStateException outside EngineProcessException
                        ProcessExecResult()
                    } else {
                        writeFakeMediaInRequestDir(req, "second.mp4", "bytes-ok".toByteArray())
                        ProcessExecResult()
                    }
                },
                customSettingsFlow = settings,
                storageDirOverride = rootDir,
            )

            controller.enqueueSpecs(
                specs = listOf(
                    PendingDownloadSpec("https://youtube.com/watch?v=task0000001", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "First"),
                    PendingDownloadSpec("https://youtube.com/watch?v=task0000002", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "Second"),
                ),
                startForegroundService = false,
                forceRedownload = true,
            ) { true }
            controller.awaitIdleQueue()

            val q = controller.queue.value
            val first = q.first { it.title == "First" }
            val second = q.first { it.title == "Second" }
            assertEquals(QueueItemStatus.ERROR, first.status)
            assertEquals(QueueItemStatus.EXPORT_FAILED, second.status)
            assertEquals(1, second.pendingExportEntryIds.size)

            // Double-tap retryExportSuspend concurrently -> only 1 export runs
            val callsBefore = exportCounter.get()
            val t1 = CompletableDeferred<PublicExportResult>()
            val t2 = CompletableDeferred<PublicExportResult>()
            val th1 = Thread { t1.complete(runBlocking { controller.retryExportSuspend(second.id) }) }
            val th2 = Thread { t2.complete(runBlocking { controller.retryExportSuspend(second.id) }) }
            th1.start()
            Thread.sleep(20L)
            th2.start()
            th1.join()
            th2.join()
            gate.complete(Unit)
            assertEquals(callsBefore + 1, exportCounter.get())
            assertEquals(QueueItemStatus.DONE, controller.queue.value.first { it.id == second.id }.status)
        } finally {
            scope.cancel()
            rootDir.deleteRecursively()
        }
    }
}
