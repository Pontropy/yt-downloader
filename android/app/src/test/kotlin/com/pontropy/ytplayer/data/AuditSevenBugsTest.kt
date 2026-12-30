package com.pontropy.ytplayer.data

import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AuditSevenBugsTest {

    private fun noOpExporter() = object : PublicFileExporter {
        override fun exportToSafFolder(file: File, ext: String, treeUriString: String) =
            PublicExportResult(PublicExportState.INTERNAL_ONLY)
        override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean) =
            PublicExportResult(PublicExportState.INTERNAL_ONLY)
    }

    private fun stagingDirOf(request: YoutubeDLRequest): File =
        File(request.getArguments("-P")?.firstOrNull().orEmpty())

    @Test
    fun bug1_cancelWhileWaitingForSubtitlesCancelsAtomicallyClosesNotificationAndStopsDispatcher() = runBlocking {
        withTimeout(15_000L) {
            val rootDir = Files.createTempDirectory("ytd_bug1_subcancel_").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val settings = MutableStateFlow(AppSettings(maxConcurrentDownloads = 1, exportToPublicDownloads = false))
                val libRepo = MediaLibraryRepository(rootDir, noOpExporter())
                val histRepo = DownloadHistoryRepository(rootDir)
                val subStarted = CompletableDeferred<Unit>()
                val blockSubsForever = CompletableDeferred<Unit>()
                val stopNotifCount = AtomicInteger(0)
                val ensureReadyCalls = AtomicInteger(0)

                val controller = DownloadController(
                    context = null,
                    settingsRepository = null,
                    libraryRepository = libRepo,
                    appScope = scope,
                    historyRepository = histRepo,
                    stopForegroundServiceCallback = { stopNotifCount.incrementAndGet() },
                    ytdlpExecutor = { req, _pid, _cb ->
                        val isSubPass = req.buildCommand().contains("--skip-download")
                        if (isSubPass) {
                            subStarted.complete(Unit)
                            blockSubsForever.await()
                            ProcessExecResult()
                        } else {
                            val dir = stagingDirOf(req).apply { mkdirs() }
                            File(dir, "video.mp4").writeBytes("FAKE_VIDEO_DATA".toByteArray())
                            ProcessExecResult()
                        }
                    },
                    customSettingsFlow = settings,
                    storageDirOverride = rootDir,
                )

                controller.enqueueSpecs(
                    specs = listOf(
                        PendingDownloadSpec(
                            url = "https://youtube.com/watch?v=subcancel01",
                            preset = QualityPreset.VIDEO_720P,
                            audioCode = AudioLanguages.ORIGINAL,
                            title = "Cancel During Subs",
                            section = AppSection.VIDEO,
                            downloadSubtitles = true,
                        )
                    ),
                    startForegroundService = false,
                    forceRedownload = true,
                ) {
                    ensureReadyCalls.incrementAndGet()
                    true
                }

                // Wait until video finished and subtitle job is actively blocking.
                subStarted.await()

                controller.cancelAllActive()
                controller.awaitIdleQueue()

                val item = controller.queue.value.single()
                assertEquals("Task must not remain DOWNLOADING", QueueItemStatus.CANCELLED, item.status)
                assertFalse("Progress must be inactive after cancel", controller.progress.value.isActive)
                assertTrue("Notification must be closed after cancel", stopNotifCount.get() >= 1)
                assertEquals("Dispatcher must NOT relaunch without PENDING work", 1, ensureReadyCalls.get())
                assertTrue("Cancelled download must not import into library", libRepo.entries.value.isEmpty())
            } finally {
                scope.cancel()
                rootDir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug2_favoriteToggledDuringReorganizeIsPreserved() = runBlocking {
        withTimeout(15_000L) {
            val dir = Files.createTempDirectory("ytd_bug2_fav_reorg_").toFile()
            try {
                val seedRepo = MediaLibraryRepository(dir, noOpExporter())
                val staged = File(dir, "FavTrack.mp3").apply { writeBytes("AUDIO_FAV".toByteArray()) }
                val entry = seedRepo.importDownloadedFileWithExportStatus(
                    stagedFile = staged,
                    title = "FavTrack",
                    artist = "FavArtist",
                    album = "FavAlbum",
                    sourceUrl = "https://music.youtube.com/watch?v=favtrack001",
                    thumbnailUrl = null,
                    durationSeconds = 120,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = AudioLanguages.ORIGINAL,
                    exportPublic = false,
                    smartFolders = false,
                ).entry
                assertFalse(entry.isFavorite)

                val copyPaused = CompletableDeferred<Unit>()
                val allowCopyFinish = CompletableDeferred<Unit>()
                val reorgRepo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = dir,
                    publicExporterOverride = noOpExporter(),
                    copyFileOverride = { src, dst ->
                        dst.parentFile?.mkdirs()
                        copyPaused.complete(Unit)
                        runBlocking { allowCopyFinish.await() }
                        src.copyTo(dst, overwrite = false)
                    },
                )

                val reorgJob = async { reorgRepo.reorganizeMusicLibraryDetailed() }
                copyPaused.await()

                // Toggle favorite WHILE reorganize copy is in progress!
                reorgRepo.toggleFavorite(entry.id)
                assertTrue(reorgRepo.entries.value.single().isFavorite)

                allowCopyFinish.complete(Unit)
                val report = reorgJob.await()
                assertEquals(1, report.moved)
                assertTrue(report.errors.isEmpty())

                val after = reorgRepo.entries.value.single()
                assertTrue("Favorite mark toggled during reorganize must survive!", after.isFavorite)
                assertTrue(after.filePath.contains("FavArtist"))

                // Reload from library.json to prove persistence as well.
                val reloaded = MediaLibraryRepository(dir, noOpExporter())
                assertTrue(reloaded.entries.value.single().isFavorite)
                assertEquals(after.filePath, reloaded.entries.value.single().filePath)
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug5_failedLyricsImportPreservesBackupWarnsSeparatelyAndSupportsRetry() = checkLyricsBackup("retry")

    @Test
    fun pendingLyricsSurviveRemovingCard() = checkLyricsBackup("remove")

    @Test
    fun pendingLyricsSurviveClearingFinished() = checkLyricsBackup("clear")

    private fun checkLyricsBackup(action: String) = runBlocking {
        withTimeout(15_000L) {
            val rootDir = Files.createTempDirectory("ytd_bug5_lrc_warn_").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val failLrcMove = AtomicBoolean(true)
                val libRepo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = rootDir,
                    publicExporterOverride = noOpExporter(),
                    moveStagedFileOverride = { src, dst ->
                        if (failLrcMove.get() && dst.extension.equals("lrc", ignoreCase = true)) {
                            throw IOException("Simulated LRC write error")
                        }
                        dst.parentFile?.mkdirs()
                        src.copyTo(dst, overwrite = true)
                        src.delete()
                    },
                )
                val histRepo = DownloadHistoryRepository(rootDir)
                val settings = MutableStateFlow(
                    AppSettings(
                        maxConcurrentDownloads = 1,
                        exportToPublicDownloads = false,
                        autoFetchLyrics = true,
                    )
                )
                val controller = DownloadController(
                    context = null,
                    settingsRepository = null,
                    libraryRepository = libRepo,
                    appScope = scope,
                    historyRepository = histRepo,
                    ytdlpExecutor = { req, _pid, _cb ->
                        val dir = stagingDirOf(req).apply { mkdirs() }
                        File(dir, "LyricSong.mp3").writeBytes("MP3_LYRIC_DATA".toByteArray())
                        File(dir, "LyricSong.lrc").writeText("[00:05.00]Saved lyric line\n")
                        ProcessExecResult()
                    },
                    customSettingsFlow = settings,
                    storageDirOverride = rootDir,
                )

                controller.enqueueSpecs(
                    specs = listOf(
                        PendingDownloadSpec(
                            url = "https://music.youtube.com/watch?v=lyricsbug05",
                            preset = QualityPreset.AUDIO_MP3,
                            audioCode = AudioLanguages.ORIGINAL,
                            title = "LyricSong",
                            artist = "Singer",
                            section = AppSection.MUSIC,
                        )
                    ),
                    startForegroundService = false,
                    forceRedownload = true,
                ) { true }

                controller.awaitIdleQueue()

                val qItem = controller.queue.value.single()
                assertEquals(QueueItemStatus.DONE, qItem.status)
                assertTrue("Warning message must report failed lyrics import", qItem.warningMessage?.contains("Текст песни не сохранён") == true)
                assertNotNull("Backup .lrc path must be preserved after staging cleanup", qItem.pendingLyricsPath)
                val backupFile = File(qItem.pendingLyricsPath!!)
                assertTrue("Backup .lrc file must exist on disk", backupFile.isFile)
                assertTrue(backupFile.readText().contains("Saved lyric line"))
                assertNull("Entry must not point to nonexistent sidecar", libRepo.entries.value.single().lyricsPath)

                if (action != "retry") {
                    val id = libRepo.entries.value.single().id
                    if (action == "clear") controller.clearFinished(AppSection.MUSIC)
                    else controller.removeItem(qItem.id)
                    assertTrue(controller.queue.value.isEmpty())
                    assertTrue("Queue cleanup must preserve library lyrics", backupFile.isFile)
                    val restarted = MediaLibraryRepository(context = null, storageDirOverride = rootDir,
                        publicExporterOverride = noOpExporter())
                    assertEquals(id, restarted.entries.value.single().id)
                    val recovered = requireNotNull(restarted.pendingLyricsFor(id))
                    assertTrue(recovered.readText().contains("Saved lyric line"))
                    assertTrue(restarted.retryImportLyrics("other", recovered.absolutePath).isFailure)
                    assertTrue(restarted.retryImportLyrics(id, recovered.absolutePath).isSuccess)
                    assertTrue(File(restarted.entries.value.single().lyricsPath!!).readText().contains("Saved lyric line"))
                    assertFalse(backupFile.exists())
                    return@withTimeout
                }

                // Recover LRC writes and retry attaching lyrics without re-downloading audio.
                failLrcMove.set(false)
                val retryRes = controller.retryLyricsImportSuspend(qItem.id)
                assertTrue("Retry lyrics import must succeed: ${retryRes.exceptionOrNull()}", retryRes.isSuccess)
                val updatedEntry = libRepo.entries.value.single()
                assertNotNull(updatedEntry.lyricsPath)
                assertTrue(File(updatedEntry.lyricsPath!!).readText().contains("Saved lyric line"))
                val updatedItem = controller.queue.value.single()
                assertNull(updatedItem.warningMessage)
                assertNull(updatedItem.pendingLyricsPath)
                assertFalse("Backup should be deleted after successful retry", backupFile.exists())
            } finally {
                scope.cancel()
                rootDir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug6_reorganizeCommitsPerFileAndRecoversFromJournalAfterCrash() = runBlocking {
        withTimeout(15_000L) {
            // Part A: Per-file commit — first file's new path is saved to library.json BEFORE second file finishes copying.
            val dirA = Files.createTempDirectory("ytd_bug6_perfile_").toFile()
            try {
                val seed = MediaLibraryRepository(dirA, noOpExporter())
                val first = seed.importDownloadedFileWithExportStatus(
                    stagedFile = File(dirA, "First.mp3").apply { writeBytes("AAA".toByteArray()) },
                    title = "First", artist = "ArtA", album = "AlbA",
                    sourceUrl = "https://music.youtube.com/watch?v=first000001",
                    thumbnailUrl = null, durationSeconds = 60,
                    preset = QualityPreset.AUDIO_MP3, audioCode = AudioLanguages.ORIGINAL,
                    exportPublic = false, smartFolders = false,
                ).entry
                val second = seed.importDownloadedFileWithExportStatus(
                    stagedFile = File(dirA, "Second.mp3").apply { writeBytes("BBB".toByteArray()) },
                    title = "Second", artist = "ArtB", album = "AlbB",
                    sourceUrl = "https://music.youtube.com/watch?v=second00002",
                    thumbnailUrl = null, durationSeconds = 60,
                    preset = QualityPreset.AUDIO_MP3, audioCode = AudioLanguages.ORIGINAL,
                    exportPublic = false, smartFolders = false,
                ).entry

                val brokenJournal = File(dirA, "reorg_journal.json")
                assertTrue(brokenJournal.mkdir())
                assertEquals(0, seed.reorganizeMusicLibraryDetailed().moved)
                assertTrue(File(first.filePath).isFile && File(second.filePath).isFile)
                assertEquals(2, MediaLibraryRepository(dirA, noOpExporter()).entries.value.size)
                assertTrue(brokenJournal.delete())
                val secondCopyStarted = CompletableDeferred<Unit>()
                val allowSecondFinish = CompletableDeferred<Unit>()
                val reorgRepo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = dirA,
                    publicExporterOverride = noOpExporter(),
                    copyFileOverride = { src, dst ->
                        dst.parentFile?.mkdirs()
                        if (src.name == "First.mp3") {
                            secondCopyStarted.complete(Unit)
                            runBlocking { allowSecondFinish.await() }
                        }
                        src.copyTo(dst, overwrite = false)
                    },
                )
                // Entries are sorted newest-first, so "Second" moves first and "First" moves second!
                val reorgJob = async { reorgRepo.reorganizeMusicLibraryDetailed() }
                secondCopyStarted.await()

                val midJson = File(dirA, "library.json").readText()
                assertTrue("Moved track 'Second' must already be committed in library.json mid-run!", midJson.contains("ArtB"))
                assertTrue(midJson.contains(second.id))
                assertTrue(midJson.contains(first.id))

                allowSecondFinish.complete(Unit)
                val report = reorgJob.await()
                assertEquals(2, report.moved)
            } finally {
                dirA.deleteRecursively()
            }

            // Part B: Crash recovery from reorg_journal.json restores moved entry instead of dropping it.
            val dirB = Files.createTempDirectory("ytd_bug6_journal_").toFile()
            try {
                val repoInit = MediaLibraryRepository(dirB, noOpExporter())
                val orig = repoInit.importDownloadedFileWithExportStatus(
                    stagedFile = File(dirB, "CrashTrack.mp3").apply { writeBytes("CRASH_DATA".toByteArray()) },
                    lyricsFile = File(dirB, "crash.lrc").apply { writeText("[00:01.00]Survive") },
                    title = "CrashTrack", artist = "Survivor", album = "Recovery",
                    sourceUrl = "https://music.youtube.com/watch?v=crash000001",
                    thumbnailUrl = null, durationSeconds = 80,
                    preset = QualityPreset.AUDIO_MP3, audioCode = AudioLanguages.ORIGINAL,
                    exportPublic = false, smartFolders = false,
                ).entry

                // Simulate crash right AFTER src.delete() and BEFORE library.json update.
                val newDir = MediaLibraryRepository.smartMusicTargetDir(repoInit.mediaDir, "Survivor", "Recovery").apply { mkdirs() }
                val newAudio = File(newDir, "CrashTrack.mp3")
                val newLrc = File(newDir, "CrashTrack.lrc")
                File(orig.filePath).copyTo(newAudio, overwrite = true)
                File(orig.lyricsPath!!).copyTo(newLrc, overwrite = true)
                File(orig.filePath).delete()
                File(orig.lyricsPath!!).delete()

                val esc = { s: String -> s.replace("\\", "\\\\").replace("\"", "\\\"") }
                File(dirB, "reorg_journal.json").writeText(
                    """[{"entryId":"${orig.id}","oldFilePath":"${esc(orig.filePath)}","newFilePath":"${esc(newAudio.absolutePath)}","newFileName":"CrashTrack.mp3","newLyricsPath":"${esc(newLrc.absolutePath)}"}]"""
                )

                val stale = File(dirB, "reorg_journal.json").readText()
                val recovered = MediaLibraryRepository(dirB, noOpExporter())
                assertEquals(1, recovered.entries.value.size)
                val r = recovered.entries.value.single()
                assertEquals(newAudio.absolutePath, r.filePath)
                assertEquals(newLrc.absolutePath, r.lyricsPath)
                assertFalse("Journal must be deleted after recovery", File(dirB, "reorg_journal.json").exists())
                File(dirB, "reorg_journal.json").writeText(stale)
                repeat(2) {
                    val again = MediaLibraryRepository(dirB, noOpExporter())
                    assertEquals(newAudio.absolutePath, again.entries.value.single().filePath)
                    assertEquals("CRASH_DATA", newAudio.readText())
                    assertTrue(newLrc.readText().contains("Survive"))
                }
                File(orig.filePath).writeText("B")
                File(orig.lyricsPath!!).writeText("lyrics B")
                recovered.saveLyricsForEntry(orig.id, "draft A")
                assertEquals("draft A", newLrc.readText())
                assertEquals("lyrics B", File(orig.lyricsPath!!).readText())
                val backup = File(dirB, "pending_lyrics/${orig.id}.lrc")
                backup.parentFile!!.mkdirs()
                backup.writeText("old")
                assertTrue(recovered.retryImportLyrics(orig.id, backup.absolutePath).isFailure)
                assertEquals("draft A", newLrc.readText())
                assertTrue(backup.isFile)
                assertTrue(runCatching { recovered.saveLyricsForEntry(orig.id, "late", replace = false) }.isFailure)
                assertEquals("draft A", newLrc.readText())
            } finally {
                dirB.deleteRecursively()
            }
        }
    }

    @Test
    fun bug7_retryExportWithOneDeletedChapterReportsPartialExportInsteadOfDone() = runBlocking {
        withTimeout(15_000L) {
            val rootDir = Files.createTempDirectory("ytd_bug7_chapters_").toFile()
            val publicDir = File(rootDir, "public")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                var failExport = true
                val exporter = object : PublicFileExporter {
                    override fun exportToSafFolder(file: File, ext: String, treeUriString: String): PublicExportResult {
                        if (failExport) return PublicExportResult(PublicExportState.FAILED, "Access revoked")
                        publicDir.mkdirs()
                        file.copyTo(File(publicDir, file.name), overwrite = true)
                        return PublicExportResult(PublicExportState.EXPORTED, destinationLabel = "public")
                    }
                    override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean) =
                        PublicExportResult(PublicExportState.INTERNAL_ONLY)
                }
                val libRepo = MediaLibraryRepository(rootDir, exporter)
                val histRepo = DownloadHistoryRepository(rootDir)
                val settings = MutableStateFlow(
                    AppSettings(
                        maxConcurrentDownloads = 1,
                        exportToPublicDownloads = true,
                        splitChapters = true,
                        musicTreeUri = "content://fake/tree",
                    )
                )
                val controller = DownloadController(
                    context = null,
                    settingsRepository = null,
                    libraryRepository = libRepo,
                    appScope = scope,
                    historyRepository = histRepo,
                    ytdlpExecutor = { req, _pid, _cb ->
                        val dir = stagingDirOf(req).apply { mkdirs() }
                        File(dir, "Mix - 001 Intro [abc123def45].mp3").writeBytes("CH1_BYTES".toByteArray())
                        File(dir, "Mix - 002 Outro [abc123def45].mp3").writeBytes("CH2_BYTES".toByteArray())
                        ProcessExecResult()
                    },
                    customSettingsFlow = settings,
                    storageDirOverride = rootDir,
                )

                controller.enqueueSpecs(
                    specs = listOf(
                        PendingDownloadSpec(
                            url = "https://music.youtube.com/watch?v=chapters007",
                            preset = QualityPreset.AUDIO_MP3,
                            audioCode = AudioLanguages.ORIGINAL,
                            title = "Mix",
                            section = AppSection.MUSIC,
                        )
                    ),
                    startForegroundService = false,
                    forceRedownload = true,
                ) { true }

                controller.awaitIdleQueue()
                val initial = controller.queue.value.single()
                assertEquals(QueueItemStatus.EXPORT_FAILED, initial.status)
                assertEquals(2, initial.savedEntryIds.size)
                assertEquals(2, initial.pendingExportEntryIds.size)

                // Delete chapter 1 from the library, then recover export target.
                val deletedId = initial.savedEntryIds.first()
                libRepo.deleteEntry(deletedId)
                failExport = false

                val retryRes = controller.retryExportSuspend(initial.id)
                assertEquals("Must NOT report full success when 1 chapter is missing", PublicExportState.FAILED, retryRes.state)
                val after = controller.queue.value.single()
                assertEquals(QueueItemStatus.EXPORT_FAILED, after.status)
                assertEquals("Частичный экспорт", after.stageLabel)
                assertTrue("Must report exported count 1 из 2: ${after.errorMessage}", after.errorMessage?.contains("1 из 2") == true)
                assertTrue("Must list missing chapter ID: ${after.errorMessage}", after.errorMessage?.contains(deletedId) == true)
                assertEquals(listOf(deletedId), after.pendingExportEntryIds)
                assertEquals(1, publicDir.listFiles()?.size ?: 0)
            } finally {
                scope.cancel()
                rootDir.deleteRecursively()
            }
        }
    }
}
