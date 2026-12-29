package com.pontropy.ytplayer.data

import com.pontropy.ytplayer.data.BugFixesRegressionTest.FakePublicExporter
import com.pontropy.ytplayer.player.PlayerController
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class Batch2AuditRegressionTest {

    private fun extractStagingDir(request: YoutubeDLRequest): File {
        val rawPath = request.getArguments("-P")?.firstOrNull().orEmpty()
        return File(rawPath)
    }

    @Test
    fun relativeDateFormatterRejectsCalendarDatesAndUnitsAndFormatsRealDates() {
        assertFalse(RelativeDateFormatter.looksLikeRelativeDate("15 Mar 2025"))
        assertFalse(RelativeDateFormatter.looksLikeRelativeDate("3D World"))
        assertFalse(RelativeDateFormatter.looksLikeRelativeDate("100MB"))
        assertEquals("15 Mar 2025", RelativeDateFormatter.normalizePublishedText("15 Mar 2025"))

        assertTrue(RelativeDateFormatter.looksLikeRelativeDate("5m ago"))
        assertEquals("5 мин. назад", RelativeDateFormatter.normalizePublishedText("5m ago"))
        assertEquals("2 ч. назад", RelativeDateFormatter.normalizePublishedText("2ч назад"))
        assertEquals("3 дн. назад", RelativeDateFormatter.normalizePublishedText("3 дня назад"))
        assertEquals("только что", RelativeDateFormatter.normalizePublishedText("48s"))
    }

    @Test
    fun customEqPresetDownsamplesDesktop10BandsToAndroid5Bands() {
        val json = Json { ignoreUnknownKeys = true }
        val desktopJson = """{"name":"Desktop10","bands":[4.0,2.0,0.0,2.0,-4.0,0.0,6.0,4.0,2.0,-2.0]}"""
        val preset = json.decodeFromString(CustomEqPreset.serializer(), desktopJson)
        assertEquals(5, preset.bandsDb.size)
        assertEquals(listOf(300, 100, -200, 500, 0), preset.bandsDb)
    }

    @Test
    fun profileBackupAllowsSpotifyMatchAndPreservesPlaylistOnlineTracks() {
        assertTrue(ProfileBackupManager.isAllowedOnlineBookmarkUrl("spotify-match://Daft%20Punk%20-%20One"))
        assertTrue(ProfileBackupManager.isAllowedOnlineBookmarkUrl("https://music.youtube.com/watch?v=abc"))
        assertFalse(ProfileBackupManager.isAllowedOnlineBookmarkUrl("file:///etc/passwd"))

        val backup = PortableProfileBackup(
            playlists = listOf(
                PortablePlaylistBackup(
                    id = "old_pl_1",
                    name = "Online Mix",
                    onlineTracks = listOf(
                        OnlineTrackBookmark(
                            id = "bm1",
                            url = "spotify-match://Artist%20-%20Track",
                            title = "Track",
                            artist = "Artist",
                            platform = "spotify",
                            playlistIds = listOf("old_pl_1"),
                        )
                    ),
                )
            ),
        )
        val encoded = ProfileBackupManager.encodeBackup(backup)
        val decoded = ProfileBackupManager.decodeBackup(encoded)
        assertEquals(1, decoded.playlists.size)
        assertEquals(1, decoded.playlists[0].onlineTracks.size)
        assertEquals("spotify-match://Artist%20-%20Track", decoded.playlists[0].onlineTracks[0].url)
    }

    @Test
    fun lanSyncServerExtractRequestTokenSupportsBearerHeader() {
        assertEquals(
            "654321",
            LanSyncServer.extractRequestToken(
                emptyMap(),
                mapOf("authorization" to "Bearer 654321"),
            ),
        )
        assertEquals(
            "111222",
            LanSyncServer.extractRequestToken(
                emptyMap(),
                mapOf("x-sync-token" to "111222", "authorization" to "Bearer 654321"),
            ),
        )
        assertEquals(
            "999888",
            LanSyncServer.extractRequestToken(
                mapOf("token" to "999888"),
                mapOf("authorization" to "Bearer 654321"),
            ),
        )
    }

    @Test
    fun subscriptionCheckSummaryTracksFailedChannels() {
        val summary = SubscriptionCheckSummary(
            checkedChannels = 0,
            newVideosCount = 0,
            autoEnqueuedCount = 0,
            channelNames = emptyList(),
            failedChannels = 3,
        )
        assertEquals(0, summary.checkedChannels)
        assertEquals(3, summary.failedChannels)
    }

    @Test
    fun resolveAudioLrcCandidateFallsBackToSidecarWhenLyricsPathIsStale() {
        val dir = Files.createTempDirectory("yt_b2_lrc").toFile()
        try {
            val audio = File(dir, "Song.mp3").apply { writeBytes("mp3".toByteArray()) }
            val sidecar = File(dir, "Song.lrc").apply { writeText("[00:01.00]Sidecar\n") }
            val entry = MediaEntry(
                id = "e1",
                title = "Song",
                artist = "Artist",
                album = "",
                sourcePlatform = "ytmusic",
                sourceUrl = "https://music.youtube.com/watch?v=12345678901",
                filePath = audio.absolutePath,
                fileName = audio.name,
                thumbnailUrl = null,
                durationSeconds = 120,
                qualityLabel = "MP3",
                audioLabel = "orig",
                isAudioOnly = true,
                fileSizeBytes = audio.length(),
                createdAtMillis = 1L,
                lyricsPath = File(dir, "deleted_stale.lrc").absolutePath,
            )
            val resolved = PlayerController.resolveAudioLrcCandidate(entry)
            assertNotNull(resolved)
            assertEquals(sidecar.canonicalPath, resolved!!.canonicalPath)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadControllerWakesIdleWorkerWhenSecondItemEnqueuedDuringFirst() = runBlocking {
        val rootDir = Files.createTempDirectory("yt_b2_wake").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val settings = MutableStateFlow(AppSettings(maxConcurrentDownloads = 2, exportToPublicDownloads = false))
            val libRepo = MediaLibraryRepository(rootDir, FakePublicExporter(File(rootDir, "public")))
            val histRepo = DownloadHistoryRepository(rootDir)

            val firstStarted = CompletableDeferred<Unit>()
            val secondStarted = CompletableDeferred<Unit>()
            val allowFinish = CompletableDeferred<Unit>()
            val activeCount = AtomicInteger(0)
            val maxConcurrentSeen = AtomicInteger(0)

            val controller = DownloadController(
                context = null,
                settingsRepository = null,
                libraryRepository = libRepo,
                appScope = scope,
                historyRepository = histRepo,
                ytdlpExecutor = { req, _pid, _cb ->
                    val cur = activeCount.incrementAndGet()
                    maxConcurrentSeen.updateAndGet { prev -> maxOf(prev, cur) }
                    try {
                        val cmd = req.buildCommand().joinToString(" ")
                        if ("v=first111111" in cmd) {
                            firstStarted.complete(Unit)
                            allowFinish.await()
                        } else if ("v=second22222" in cmd) {
                            secondStarted.complete(Unit)
                        }
                        val staging = extractStagingDir(req)
                        staging.mkdirs()
                        val fname = if ("v=first111111" in cmd) "first.mp4" else "second.mp4"
                        File(staging, fname).writeBytes("data".toByteArray())
                        ProcessExecResult()
                    } finally {
                        activeCount.decrementAndGet()
                    }
                },
                customSettingsFlow = settings,
                storageDirOverride = rootDir,
            )

            controller.enqueueSpecs(
                listOf(
                    PendingDownloadSpec(
                        url = "https://www.youtube.com/watch?v=first111111",
                        preset = QualityPreset.VIDEO_720P,
                        audioCode = AudioLanguages.ORIGINAL,
                        title = "First",
                    )
                ),
                startForegroundService = false,
                ensureReady = { true },
            )
            withTimeout(5_000L) { firstStarted.await() }

            // Enqueue 2nd item while 1st is still blocked; idle worker slot MUST pick it up concurrently!
            controller.enqueueSpecs(
                listOf(
                    PendingDownloadSpec(
                        url = "https://www.youtube.com/watch?v=second22222",
                        preset = QualityPreset.VIDEO_720P,
                        audioCode = AudioLanguages.ORIGINAL,
                        title = "Second",
                    )
                ),
                startForegroundService = false,
                ensureReady = { true },
            )
            withTimeout(5_000L) { secondStarted.await() }
            allowFinish.complete(Unit)
            withTimeout(5_000L) { controller.awaitIdleQueue() }

            assertTrue("Expected both items to run concurrently, maxConcurrentSeen=${maxConcurrentSeen.get()}", maxConcurrentSeen.get() >= 2)
            assertEquals(2, controller.queue.value.count { it.status == QueueItemStatus.DONE })
        } finally {
            scope.cancel()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun downloadPartsRespectsActiveDirsAndCleansCrashedSubsDir() {
        val cache = Files.createTempDirectory("yt_b2_parts").toFile()
        try {
            val activeDir = File(cache, "dl_job1_aaaa1111").apply { mkdirs() }
            File(activeDir, "live.mp4.part").writeText("LIVE")
            val crashedDir = File(cache, "dl_job1_bbbb2222").apply { mkdirs() }
            File(crashedDir, "old.mp4.part").writeText("OLD")
            File(crashedDir, "subs").apply { mkdirs() }
            File(crashedDir, "subs/ru.srt").writeText("sub")
            val newStage = File(cache, "dl_job1_cccc3333").apply { mkdirs() }

            // Must skip activeDir and resume only from crashedDir, deleting crashedDir afterwards.
            DownloadParts.resume(cache, "job1", newStage, activeDirs = setOf(activeDir))
            assertTrue("Active attempt's .part must stay untouched", File(activeDir, "live.mp4.part").isFile)
            assertEquals("OLD", File(newStage, "old.mp4.part").readText())
            assertFalse("Crashed dir with subs/ must be removed after resume", crashedDir.exists())

            // clear() must never delete an active staging dir.
            DownloadParts.clear(cache, "job1", activeDirs = setOf(activeDir, newStage))
            assertTrue(activeDir.exists())
            assertTrue(newStage.exists())
        } finally {
            cache.deleteRecursively()
        }
    }
}
