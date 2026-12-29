package com.pontropy.ytplayer.data

import com.pontropy.ytplayer.data.BugFixesRegressionTest.FakePublicExporter
import com.pontropy.ytplayer.player.PlaybackService
import com.pontropy.ytplayer.player.paginateLibraryItems
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
import java.util.concurrent.atomic.AtomicInteger

class SecurityAndAuditWave2Test {

    @Test
    fun playbackServiceKeepsStreamConfigPrivateAndCapsPagination() {
        PlaybackService.clearPrivateStreamConfigs()
        val entry = MediaEntry(
            id = "sec_track_1",
            title = "Auth Track",
            artist = "Tester",
            album = "",
            sourcePlatform = "ytmusic",
            sourceUrl = "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            filePath = "",
            fileName = "",
            thumbnailUrl = null,
            durationSeconds = 180,
            qualityLabel = "Stream",
            audioLabel = "orig",
            isAudioOnly = true,
            fileSizeBytes = 0L,
            createdAtMillis = 1L,
            streamUrl = "https://rr1.googlevideo.com/videoplayback",
            audioStreamUrl = "https://rr1.googlevideo.com/audioplayback",
            streamUserAgent = "CustomUA/1.0",
            streamHeaders = mapOf("Cookie" to "SAPISID=secret", "Authorization" to "Bearer secret"),
        )
        PlaybackService.registerPrivateStreamConfig(entry.id, entry)
        val cfg = PlaybackService.getPrivateStreamConfig(entry.id)
        assertNotNull(cfg)
        assertEquals("SAPISID=secret", cfg!!.headers["Cookie"])
        assertEquals("https://rr1.googlevideo.com/audioplayback", cfg.audioStreamUrl)

        val items = (0 until 120).toList()
        val capped = paginateLibraryItems(items, page = 0, pageSize = Int.MAX_VALUE)
        assertEquals(50, capped.size)
        assertTrue(paginateLibraryItems(items, page = -1, pageSize = 20).isEmpty())
        PlaybackService.clearPrivateStreamConfigs()
    }

    @Test
    fun cookiesParserPrioritizesYouTubeAndBlocksAccountOnlyCookies() {
        val raw = buildString {
            appendLine("# Netscape HTTP Cookie File")
            appendLine(".youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tyt_good_token")
            appendLine(".google.com\tTRUE\t/\tTRUE\t0\tSAPISID\tgoogle_wrong_token")
            appendLine(".google.com\tTRUE\t/\tTRUE\t0\tHSID\tgoogle_fallback_hsid")
            appendLine("accounts.google.com\tFALSE\t/\tTRUE\t0\tLEAK\taccounts_leak")
            appendLine(".google.com\tTRUE\t/\tTRUE\t0\tLSID\taccounts_lsid")
            appendLine(".google.com\tTRUE\t/\tTRUE\t0\t__Host-GAPS\taccounts_gaps")
            appendLine("music.youtube.com\tFALSE\t/\tTRUE\t0\tYTM\tmusic_ok")
        }
        val hdr = CookiesParser.parseNetscapeCookiesHeader(raw)
        assertTrue(hdr.contains("SAPISID=yt_good_token"))
        assertFalse(hdr.contains("google_wrong_token"))
        assertTrue(hdr.contains("HSID=google_fallback_hsid"))
        assertTrue(hdr.contains("YTM=music_ok"))
        assertFalse(hdr.contains("LEAK="))
        assertFalse(hdr.contains("LSID="))
        assertFalse(hdr.contains("__Host-GAPS="))
    }

    @Test
    fun appUpdaterExtractAndroidVersionMatchesStructuredAndIgnoresProse() {
        val structured = VersionComparator.extractAndroidVersion(
            tagName = "v1.3.6",
            releaseName = "YT Downloader v1.3.6",
            notes = "- **Desktop**: `1.3.6`\n- **Android**: `0.7.6` (`versionCode = 16`)\nFixed crash on Android 14.0.0",
        )
        assertEquals("v0.7.6", structured)

        val proseOnly = VersionComparator.extractAndroidVersion(
            tagName = "v1.3.6",
            releaseName = "YT Downloader v1.3.6",
            notes = "Fixed playback crash on Android 14.0.0 devices.",
        )
        assertEquals("v1.3.6", proseOnly)
    }

    @Test
    fun lanSyncParseTargetExtractsQueryTokenFromHttpUrl() {
        val parsed = LanSyncClient.parseTarget("http://192.168.1.10:8765?token=123456", "")
        assertNotNull(parsed)
        assertEquals("http://192.168.1.10:8765", parsed!!.baseUrl)
        assertEquals("123456", parsed.token)

        val bare = LanSyncClient.parseTarget("192.168.1.10:8765?token=654321", "")
        assertNotNull(bare)
        assertEquals("http://192.168.1.10:8765", bare!!.baseUrl)
        assertEquals("654321", bare.token)
    }

    @Test
    fun deleteEntryOnVideoPreservesSameStemAudioLrc() = runBlocking {
        val rootDir = Files.createTempDirectory("yt_w2_vidlrc").toFile()
        try {
            val libRepo = MediaLibraryRepository(rootDir, FakePublicExporter(File(rootDir, "public")))
            val stagedMp3 = File(rootDir, "stage_same.mp3").apply { writeBytes("AUDIO".toByteArray()) }
            val stagedLrc = File(rootDir, "stage_same.lrc").apply { writeText("[00:01.00]Lyrics\n") }
            val audioEntry = libRepo.importDownloadedFileWithExportStatus(
                stagedFile = stagedMp3,
                subtitleFile = null,
                lyricsFile = stagedLrc,
                title = "SameTitle",
                artist = "Artist",
                album = "",
                sourcePlatform = "youtube",
                sourceUrl = "https://youtube.com/watch?v=same1234567",
                thumbnailUrl = null,
                durationSeconds = 60,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            ).entry

            val lrcFile = File(audioEntry.lyricsPath!!)
            assertTrue(lrcFile.isFile)
            val videoDir = File(audioEntry.filePath).parentFile!!
            val videoFile = File(videoDir, File(audioEntry.filePath).nameWithoutExtension + ".mp4").apply {
                writeBytes("VIDEO".toByteArray())
            }
            val videoEntry = libRepo.importDownloadedFileWithExportStatus(
                stagedFile = videoFile,
                subtitleFile = null,
                lyricsFile = null,
                title = "SameTitle",
                artist = "Artist",
                album = "",
                sourcePlatform = "youtube",
                sourceUrl = "https://youtube.com/watch?v=same1234567",
                thumbnailUrl = null,
                durationSeconds = 60,
                preset = QualityPreset.VIDEO_720P,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            ).entry
            // Force exact same stem to emulate pre-existing shared-stem MP3+MP4 in one folder.
            val sameStemMp4 = File(videoDir, File(audioEntry.filePath).nameWithoutExtension + ".mp4").apply {
                writeBytes("VIDEO_SAME_STEM".toByteArray())
            }
            libRepo.deleteEntry(videoEntry.id)
            // Re-import directly via update/re-insert test: ensure delete on non-audio entry leaves .lrc intact.
            val fakeVideo = audioEntry.copy(
                id = "vid_same_stem",
                filePath = sameStemMp4.absolutePath,
                fileName = sameStemMp4.name,
                isAudioOnly = false,
                lyricsPath = null,
                presetId = QualityPreset.VIDEO_720P.id,
            )
            // Verify by inserting via library.json reload
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            File(rootDir, "library.json").writeText(
                json.encodeToString(kotlinx.serialization.builtins.ListSerializer(MediaEntry.serializer()), listOf(audioEntry, fakeVideo))
            )
            val reloaded = MediaLibraryRepository(rootDir, FakePublicExporter(File(rootDir, "public")))
            reloaded.deleteEntry("vid_same_stem")
            assertTrue("Deleting video must NOT delete same-stem MP3's .lrc", lrcFile.isFile)
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun cancelAllActiveThenImmediateRetryIsNotOverwrittenByDyingOldAttempt() = runBlocking {
        withTimeout(15_000L) {
            val rootDir = Files.createTempDirectory("yt_w2_cancel_retry").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val settings = MutableStateFlow(AppSettings(maxConcurrentDownloads = 1, exportToPublicDownloads = false))
                val libRepo = MediaLibraryRepository(rootDir, FakePublicExporter(File(rootDir, "public")))
                val histRepo = DownloadHistoryRepository(rootDir)
                val firstEntered = CompletableDeferred<Unit>()
                val releaseFirst = CompletableDeferred<Unit>()
                val attemptCounter = AtomicInteger(0)

                val controller = DownloadController(
                    context = null,
                    settingsRepository = null,
                    libraryRepository = libRepo,
                    appScope = scope,
                    historyRepository = histRepo,
                    ytdlpExecutor = { req, _pid, _cb ->
                        val n = attemptCounter.incrementAndGet()
                        if (n == 1) {
                            firstEntered.complete(Unit)
                            releaseFirst.await()
                            throw IOException("killed by cancel")
                        }
                        val outDir = File(req.getOption("-P") ?: rootDir.absolutePath)
                        outDir.mkdirs()
                        File(outDir, "Retried.mp4").writeBytes("OK_BYTES".toByteArray())
                        ProcessExecResult()
                    },
                    customSettingsFlow = settings,
                    storageDirOverride = rootDir,
                )

                controller.enqueueSpecs(
                    specs = listOf(PendingDownloadSpec("https://youtube.com/watch?v=cr123456789", QualityPreset.VIDEO_720P, AudioLanguages.ORIGINAL, title = "CR")),
                    startForegroundService = false,
                    forceRedownload = true,
                ) { true }
                firstEntered.await()
                val itemId = controller.queue.value.first().id
                controller.cancelAllActive()
                assertEquals(QueueItemStatus.CANCELLED, controller.queue.value.first().status)

                // Immediately retry BEFORE the first attempt throws!
                controller.retryQueueItem(itemId, startForegroundService = false) { true }
                releaseFirst.complete(Unit)
                controller.awaitIdleQueue()

                val finalItem = controller.queue.value.first { it.id == itemId }
                assertEquals("Dying old attempt must not overwrite retried item with ERROR", QueueItemStatus.DONE, finalItem.status)
                assertNull(finalItem.errorMessage)
            } finally {
                scope.cancel()
                rootDir.deleteRecursively()
            }
        }
    }

    @Test
    fun reorgJournalPreDeleteCrashCleansUpOrphanCopy() = runBlocking {
        val rootDir = Files.createTempDirectory("yt_w2_reorg_orphan").toFile()
        try {
            val mediaDir = File(rootDir, "media").apply { mkdirs() }
            val orig = File(mediaDir, "Song.mp3").apply { writeBytes("ORIG".toByteArray()) }
            val orphanDir = File(mediaDir, "Artist/Album").apply { mkdirs() }
            val orphan = File(orphanDir, "Song.mp3").apply { writeBytes("COPY".toByteArray()) }
            val entry = MediaEntry(
                id = "j1",
                title = "Song",
                artist = "Artist",
                album = "Album",
                sourcePlatform = "ytmusic",
                sourceUrl = "https://music.youtube.com/watch?v=j1234567890",
                filePath = orig.absolutePath,
                fileName = orig.name,
                thumbnailUrl = null,
                durationSeconds = 120,
                qualityLabel = "MP3",
                audioLabel = "orig",
                isAudioOnly = true,
                fileSizeBytes = orig.length(),
                createdAtMillis = 1L,
            )
            val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            File(rootDir, "library.json").writeText(
                json.encodeToString(kotlinx.serialization.builtins.ListSerializer(MediaEntry.serializer()), listOf(entry))
            )
            File(rootDir, "reorg_journal.json").writeText(
                """[{"entryId":"j1","oldFilePath":${json.encodeToString(kotlinx.serialization.serializer<String>(), orig.absolutePath)},"newFilePath":${json.encodeToString(kotlinx.serialization.serializer<String>(), orphan.absolutePath)},"newFileName":"Song.mp3"}]"""
            )
            val repo = MediaLibraryRepository(rootDir, FakePublicExporter(File(rootDir, "public")))
            assertTrue(orig.isFile)
            assertFalse("Orphan copy created before delete must be cleaned up on recovery", orphan.isFile)
            assertFalse(File(rootDir, "reorg_journal.json").exists())
            assertEquals(orig.absolutePath, repo.entries.value.first().filePath)
        } finally {
            rootDir.deleteRecursively()
        }
    }
}
