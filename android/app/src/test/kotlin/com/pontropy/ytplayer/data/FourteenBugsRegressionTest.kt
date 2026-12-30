package com.pontropy.ytplayer.data

import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import com.pontropy.ytplayer.player.PlayerController
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class FourteenBugsRegressionTest {

    private fun noOpExporter() = object : PublicFileExporter {
        override fun exportToSafFolder(file: File, ext: String, treeUriString: String) =
            PublicExportResult(PublicExportState.INTERNAL_ONLY)
        override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean) =
            PublicExportResult(PublicExportState.INTERNAL_ONLY)
    }

    private fun stagingDirOf(request: YoutubeDLRequest): File =
        File(request.getArguments("-P")?.firstOrNull().orEmpty())

    @Test
    fun bug1_reorgKeepsOldAndNewPairsReservedDuringConcurrentImportAndSurvivesRestart() = runBlocking {
        withTimeout(15_000L) {
            val dir = Files.createTempDirectory("ytd_14_bug1_").toFile()
            try {
                val seedRepo = MediaLibraryRepository(dir, noOpExporter())
                val stagedA = File(dir, "song.mp3").apply { writeBytes("AUDIO_A".toByteArray()) }
                val lrcA = File(dir, "song.lrc").apply { writeText("LRC_A") }
                val entryA = seedRepo.importDownloadedFileWithExportStatus(
                    stagedFile = stagedA,
                    lyricsFile = lrcA,
                    title = "Song A",
                    artist = "ArtistA",
                    album = "AlbumA",
                    sourceUrl = "https://youtube.com/watch?v=songA",
                    thumbnailUrl = null,
                    durationSeconds = 120,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                    smartFolders = false,
                ).entry
                val oldAPath = File(entryA.filePath)
                val oldALrcPath = File(requireNotNull(entryA.lyricsPath))
                assertTrue(oldAPath.isFile && oldALrcPath.isFile)

                val srcDeleted = CompletableDeferred<Unit>()
                val allowCommit = CompletableDeferred<Unit>()
                val triggered = AtomicBoolean(false)
                val repo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = dir,
                    publicExporterOverride = noOpExporter(),
                    deleteFileOverride = { file ->
                        val ok = file.delete()
                        if (triggered.compareAndSet(false, true) && file.absolutePath == oldAPath.absolutePath) {
                            srcDeleted.complete(Unit)
                            runBlocking { allowCommit.await() }
                        }
                        ok
                    },
                )

                val reorgJob = async(Dispatchers.IO) { repo.reorganizeMusicLibraryDetailed() }
                srcDeleted.await()

                // While A's original path is deleted and A has NOT committed library.json yet, import B with same name.
                val stagedB = File(dir, "song.mp3").apply { writeBytes("AUDIO_B".toByteArray()) }
                val lrcB = File(dir, "song.lrc").apply { writeText("LRC_B") }
                val entryB = repo.importDownloadedFileWithExportStatus(
                    stagedFile = stagedB,
                    lyricsFile = lrcB,
                    title = "Song B",
                    artist = "ArtistB",
                    album = "AlbumB",
                    sourceUrl = "https://youtube.com/watch?v=songB",
                    thumbnailUrl = null,
                    durationSeconds = 130,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                    smartFolders = false,
                ).entry

                assertNotEqualsPath(oldAPath, File(entryB.filePath))
                assertNotEqualsPath(oldALrcPath, File(requireNotNull(entryB.lyricsPath)))

                allowCommit.complete(Unit)
                val report = reorgJob.await()
                assertTrue("Expected zero reorg errors, got ${report.errors}", report.errors.isEmpty())
                assertEquals(1, report.moved)

                // Restart repository from disk and verify BOTH pairs and index entries survived.
                val restarted = MediaLibraryRepository(dir, noOpExporter())
                val aAfter = restarted.entries.value.firstOrNull { it.id == entryA.id }
                val bAfter = restarted.entries.value.firstOrNull { it.id == entryB.id }
                assertNotNull("Track A must exist after restart", aAfter)
                assertNotNull("Track B must exist after restart", bAfter)
                assertEquals("AUDIO_A", File(aAfter!!.filePath).readText())
                assertEquals("LRC_A", File(aAfter.lyricsPath!!).readText())
                assertEquals("AUDIO_B", File(bAfter!!.filePath).readText())
                assertEquals("LRC_B", File(bAfter.lyricsPath!!).readText())
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug1b_reorgCrashAfterSrcDeleteWithConcurrentImportRecoversBothEntries() = runBlocking {
        withTimeout(15_000L) {
            val dir = Files.createTempDirectory("ytd_14_bug1b_").toFile()
            try {
                val seedRepo = MediaLibraryRepository(dir, noOpExporter())
                val entryA = seedRepo.importDownloadedFileWithExportStatus(
                    stagedFile = File(dir, "song.mp3").apply { writeBytes("AUDIO_A".toByteArray()) },
                    lyricsFile = File(dir, "song.lrc").apply { writeText("LRC_A") },
                    title = "Song A",
                    artist = "ArtistA",
                    album = "AlbumA",
                    sourceUrl = "https://youtube.com/watch?v=songA_crash",
                    thumbnailUrl = null,
                    durationSeconds = 120,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                    smartFolders = false,
                ).entry
                val oldAPath = File(entryA.filePath)
                val srcDeleted = CompletableDeferred<Unit>()
                val neverRelease = CompletableDeferred<Unit>()
                val triggered = AtomicBoolean(false)
                val repo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = dir,
                    publicExporterOverride = noOpExporter(),
                    deleteFileOverride = { file ->
                        val ok = file.delete()
                        if (triggered.compareAndSet(false, true) && file.absolutePath == oldAPath.absolutePath) {
                            srcDeleted.complete(Unit)
                            runBlocking { neverRelease.await() }
                        }
                        ok
                    },
                )
                val reorgJob = async(Dispatchers.IO) { repo.reorganizeMusicLibraryDetailed() }
                srcDeleted.await()

                // Concurrent import B runs while A has deleted src and written reorg_journal.json, before index commit.
                val entryB = repo.importDownloadedFileWithExportStatus(
                    stagedFile = File(dir, "song.mp3").apply { writeBytes("AUDIO_B".toByteArray()) },
                    lyricsFile = File(dir, "song.lrc").apply { writeText("LRC_B") },
                    title = "Song B",
                    artist = "ArtistB",
                    album = "AlbumB",
                    sourceUrl = "https://youtube.com/watch?v=songB_crash",
                    thumbnailUrl = null,
                    durationSeconds = 130,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                    smartFolders = false,
                ).entry

                // Simulate crash right here: construct a brand-new repository from disk before A commits library.json.
                val restarted = MediaLibraryRepository(dir, noOpExporter())
                val aAfter = restarted.entries.value.firstOrNull { it.id == entryA.id }
                val bAfter = restarted.entries.value.firstOrNull { it.id == entryB.id }
                assertNotNull("Track A must recover from reorg journal", aAfter)
                assertNotNull("Track B must stay in index after recovery", bAfter)
                assertEquals("AUDIO_A", File(aAfter!!.filePath).readText())
                assertEquals("LRC_A", File(aAfter.lyricsPath!!).readText())
                assertEquals("AUDIO_B", File(bAfter!!.filePath).readText())
                assertEquals("LRC_B", File(bAfter.lyricsPath!!).readText())

                // Release blocked reorg coroutine cleanly.
                neverRelease.complete(Unit)
                reorgJob.await()
                Unit
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug1c_externalReplacementAtOldPathWithLrcAndTwoRestarts() = runBlocking {
        withTimeout(15_000L) {
            val dir = Files.createTempDirectory("ytd_14_bug1c_").toFile()
            try {
                suspend fun add(repo: MediaLibraryRepository, audio: String, lrc: String) =
                    repo.importDownloadedFileWithExportStatus(
                        stagedFile = File(dir, "Intro.mp3").apply { writeText(audio) },
                        lyricsFile = File(dir, "Intro.lrc").apply { writeText(lrc) },
                        title = "Intro",
                        artist = "Artist",
                        album = "Album",
                        sourceUrl = "test/$audio",
                        thumbnailUrl = null,
                        durationSeconds = 120,
                        preset = QualityPreset.AUDIO_MP3,
                        audioCode = AudioLanguages.ORIGINAL,
                        exportPublic = false,
                        smartFolders = false,
                    ).entry

                val a = add(MediaLibraryRepository(dir, noOpExporter()), "A", "LRC_A")
                val oldALrc = File(requireNotNull(a.lyricsPath))
                val barrier = CompletableDeferred<Unit>()
                val resume = CompletableDeferred<Unit>()
                val repo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = dir,
                    publicExporterOverride = noOpExporter(),
                    deleteFileOverride = { file ->
                        val ok = file.delete()
                        if (file.absolutePath == a.filePath) {
                            file.writeText("EXTERNAL")
                            oldALrc.writeText("EXTERNAL_LRC")
                            barrier.complete(Unit)
                            runBlocking { withTimeout(10_000L) { resume.await() } }
                        }
                        ok
                    },
                )
                val sortJob = async(Dispatchers.IO) { repo.reorganizeMusicLibraryDetailed() }
                barrier.await()
                val second = async(Dispatchers.IO) { add(repo, "B", "LRC_B") }
                try {
                    kotlinx.coroutines.withTimeoutOrNull(1_500L) { second.await() }
                } finally {
                    resume.complete(Unit)
                }
                val b = second.await()
                val report = sortJob.await()
                assertEquals(report.errors.toString(), 1, report.moved)
                assertTrue("Expected zero errors, got ${report.errors}", report.errors.isEmpty())

                repeat(2) {
                    val songs = MediaLibraryRepository(dir, noOpExporter()).entries.value
                    assertEquals(2, songs.size)
                    assertEquals("EXTERNAL", File(a.filePath).readText())
                    assertEquals("EXTERNAL_LRC", oldALrc.readText())
                    val aNow = songs.single { it.id == a.id }
                    val bNow = songs.single { it.id == b.id }
                    assertEquals("A", File(aNow.filePath).readText())
                    assertEquals("LRC_A", File(requireNotNull(aNow.lyricsPath)).readText())
                    assertEquals("B", File(bNow.filePath).readText())
                    assertEquals("LRC_B", File(requireNotNull(bNow.lyricsPath)).readText())
                }
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug1d_failedDeleteNeverLosesOnlyCopyOfAWhenReplacedOrMissing() = runBlocking {
        withTimeout(15_000L) {
            // Sub-case A: delete reports false AFTER unlinking A and creating EXTERNAL replacement.
            val dirReplaced = Files.createTempDirectory("ytd_14_bug1d_rep_").toFile()
            try {
                val a = MediaLibraryRepository(dirReplaced, noOpExporter()).importDownloadedFileWithExportStatus(
                    stagedFile = File(dirReplaced, "Solo.mp3").apply { writeText("SOLO_A") },
                    lyricsFile = File(dirReplaced, "Solo.lrc").apply { writeText("SOLO_LRC_A") },
                    title = "Solo",
                    artist = "Artist",
                    album = "Album",
                    sourceUrl = "test/soloA",
                    thumbnailUrl = null,
                    durationSeconds = 90,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = AudioLanguages.ORIGINAL,
                    exportPublic = false,
                    smartFolders = false,
                ).entry
                val oldLrc = File(requireNotNull(a.lyricsPath))
                val repo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = dirReplaced,
                    publicExporterOverride = noOpExporter(),
                    deleteFileOverride = { file ->
                        if (file.absolutePath == a.filePath) {
                            file.delete()
                            file.writeText("EXTERNAL")
                            oldLrc.writeText("EXTERNAL_LRC")
                            false
                        } else {
                            file.delete()
                        }
                    },
                )
                val report = repo.reorganizeMusicLibraryDetailed()
                assertEquals(1, report.moved)
                repeat(2) {
                    val songs = MediaLibraryRepository(dirReplaced, noOpExporter()).entries.value
                    val aNow = songs.single { it.id == a.id }
                    assertEquals("EXTERNAL", File(a.filePath).readText())
                    assertEquals("EXTERNAL_LRC", oldLrc.readText())
                    assertEquals("SOLO_A", File(aNow.filePath).readText())
                    assertEquals("SOLO_LRC_A", File(requireNotNull(aNow.lyricsPath)).readText())
                }
            } finally {
                dirReplaced.deleteRecursively()
            }

            // Sub-case B: delete genuinely fails while original A is still intact at src -> rollback copy, keep original.
            val dirIntact = Files.createTempDirectory("ytd_14_bug1d_int_").toFile()
            try {
                val a = MediaLibraryRepository(dirIntact, noOpExporter()).importDownloadedFileWithExportStatus(
                    stagedFile = File(dirIntact, "Solo.mp3").apply { writeText("SOLO_A") },
                    lyricsFile = File(dirIntact, "Solo.lrc").apply { writeText("SOLO_LRC_A") },
                    title = "Solo",
                    artist = "Artist",
                    album = "Album",
                    sourceUrl = "test/soloB",
                    thumbnailUrl = null,
                    durationSeconds = 90,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = AudioLanguages.ORIGINAL,
                    exportPublic = false,
                    smartFolders = false,
                ).entry
                val repo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = dirIntact,
                    publicExporterOverride = noOpExporter(),
                    deleteFileOverride = { file ->
                        if (file.absolutePath == a.filePath) false else file.delete()
                    },
                )
                val report = repo.reorganizeMusicLibraryDetailed()
                assertEquals(0, report.moved)
                assertEquals(1, report.errors.size)
                repeat(2) {
                    val songs = MediaLibraryRepository(dirIntact, noOpExporter()).entries.value
                    val aNow = songs.single { it.id == a.id }
                    assertEquals(a.filePath, aNow.filePath)
                    assertEquals("SOLO_A", File(aNow.filePath).readText())
                    assertEquals("SOLO_LRC_A", File(requireNotNull(aNow.lyricsPath)).readText())
                }
            } finally {
                dirIntact.deleteRecursively()
            }
        }
    }

    @Test
    fun bug2b_singleReadRevisionForSyncedAndUnsyncedLrcPreventsRaceOverwrite() = runBlocking {
        withTimeout(15_000L) {
            for ((label, initialText) in listOf(
                "synced" to "[00:01.00]Synced V1\n",
                "unsynced" to "Plain line one\nPlain line two\n",
            )) {
                val dir = Files.createTempDirectory("ytd_14_bug2b_${label}_").toFile()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val lib = MediaLibraryRepository(dir, noOpExporter())
                    val entry = lib.importDownloadedFileWithExportStatus(
                        stagedFile = File(dir, "track.mp3").apply { writeBytes("AUDIO".toByteArray()) },
                        lyricsFile = File(dir, "track.lrc").apply { writeText(initialText) },
                        title = "Track",
                        artist = "Artist",
                        sourceUrl = "https://youtube.com/watch?v=trk2b_$label",
                        thumbnailUrl = null,
                        durationSeconds = 90,
                        preset = QualityPreset.AUDIO_MP3,
                        audioCode = "orig",
                        exportPublic = false,
                    ).entry
                    val lrcFile = File(requireNotNull(entry.lyricsPath))
                    val injected = AtomicBoolean(false)
                    val ctx = createMinimalContext(dir)
                    val controller = PlayerController(ctx, scope, lib)
                    controller.onAfterLocalLrcReadForTest = {
                        if (injected.compareAndSet(false, true)) {
                            lrcFile.writeText("NEW_EXTERNAL", Charsets.UTF_8)
                        }
                    }

                    val player = FakePlayerState()
                    player.setItems(listOf(MediaItem.Builder().setMediaId(entry.id).build()))
                    controller.attachPlayerForTest(player.proxy, listOf(entry))

                    val waitStart = System.currentTimeMillis()
                    while ((controller.state.value.lyricsLoading || !injected.get()) &&
                        System.currentTimeMillis() - waitStart < 3_000L
                    ) {
                        delay(10L)
                    }
                    val snap = controller.prepareLyricsEditorOpen(entry)
                    assertNotNull("Editor should open after load ($label)", snap)
                    val expectedOldRev = MediaLibraryRepository.computeLyricsRevision(initialText.toByteArray(Charsets.UTF_8))
                    val newExtRev = MediaLibraryRepository.computeLyricsRevision("NEW_EXTERNAL".toByteArray(Charsets.UTF_8))
                    assertEquals("Revision must come from exact bytes read ($label)", expectedOldRev, snap!!.expectedRevision)
                    assertFalse(snap.expectedRevision == newExtRev)

                    val done = CompletableDeferred<Pair<Boolean, String>>()
                    controller.saveManualLyrics(
                        rawText = "USER_DRAFT_$label",
                        targetEntry = entry,
                        expectedRevision = snap.expectedRevision,
                    ) { ok, msg -> done.complete(ok to msg) }
                    val (ok, _) = done.await()
                    assertFalse("Save must detect conflict for $label LRC", ok)
                    assertEquals("NEW_EXTERNAL", lrcFile.readText(Charsets.UTF_8))
                    assertEquals("USER_DRAFT_$label", controller.state.value.lyricsDrafts[entry.id])

                    // When unmodified on disk, unsynced plain-text LRC saves cleanly.
                    if (label == "unsynced") {
                        while (controller.state.value.lyricsLoading) delay(10L)
                        val cleanRev = MediaLibraryRepository.computeLyricsRevision(lrcFile)
                        val okDone = CompletableDeferred<Pair<Boolean, String>>()
                        controller.saveManualLyrics("UPDATED_PLAIN", entry, cleanRev) { s, m -> okDone.complete(s to m) }
                        assertTrue("Clean unsynced save must succeed", okDone.await().first)
                        assertEquals("UPDATED_PLAIN", lrcFile.readText(Charsets.UTF_8))
                    }
                } finally {
                    scope.cancel()
                    dir.deleteRecursively()
                }
            }
        }
    }

    @Test
    fun bug2c_lrclibWriteFailureDoesNotInheritForeignFileRevision() = runBlocking {
        withTimeout(15_000L) {
            val dir = Files.createTempDirectory("ytd_14_bug2c_").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val lib = MediaLibraryRepository(dir, noOpExporter())
                val entry = lib.importDownloadedFileWithExportStatus(
                    stagedFile = File(dir, "manual.mp3").apply { writeBytes("AUDIO".toByteArray()) },
                    lyricsFile = File(dir, "manual.lrc").apply { writeText("MANUAL_EXISTING\n") },
                    title = "Manual",
                    artist = "Artist",
                    sourceUrl = "https://youtube.com/watch?v=trk2c",
                    thumbnailUrl = null,
                    durationSeconds = 90,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                ).entry
                val lrcFile = File(requireNotNull(entry.lyricsPath))
                val foreignRev = MediaLibraryRepository.computeLyricsRevision(lrcFile)
                val ctx = createMinimalContext(dir)
                val controller = PlayerController(ctx, scope, lib)
                controller.remoteLyricsFetcherForTest = { _, _ ->
                    Result.success(
                        LyricsResult(
                            source = "lrclib",
                            synced = false,
                            lines = listOf(LyricLine(0L, "LRCLIB_RESULT")),
                            plainText = "LRCLIB_RESULT\n",
                            rawLrc = null,
                            lrcPath = null,
                            savedToFile = false,
                            trackName = "Manual",
                            artistName = "Artist",
                        )
                    )
                }
                val player = FakePlayerState()
                player.setItems(listOf(MediaItem.Builder().setMediaId(entry.id).build()))
                controller.attachPlayerForTest(player.proxy, listOf(entry))
                val startWait = System.currentTimeMillis()
                while (controller.state.value.lyricsLoading && System.currentTimeMillis() - startWait < 3_000L) {
                    delay(10L)
                }

                controller.fetchLyricsForCurrentTrack(forceRefresh = true)
                val waitFetch = System.currentTimeMillis()
                while ((controller.state.value.lyricsLoading || controller.state.value.lyricsRawText != "LRCLIB_RESULT\n") &&
                    System.currentTimeMillis() - waitFetch < 3_000L
                ) {
                    delay(10L)
                }
                assertFalse("Save with replace=false must fail against existing manual LRC", controller.state.value.lyricsSavedToFile)
                assertEquals(
                    "Failed LRCLIB write must NOT inherit foreign file revision",
                    MediaLibraryRepository.ABSENT_LYRICS_REVISION,
                    controller.state.value.lyricsRevision,
                )
                assertFalse(controller.state.value.lyricsRevision == foreignRev)

                val done = CompletableDeferred<Pair<Boolean, String>>()
                controller.saveManualLyrics(
                    rawText = "LRCLIB_RESULT\n",
                    targetEntry = entry,
                    expectedRevision = controller.state.value.lyricsRevision,
                ) { ok, msg -> done.complete(ok to msg) }
                assertFalse("Saving LRCLIB text over existing manual LRC must fail with conflict", done.await().first)
                assertEquals("MANUAL_EXISTING\n", lrcFile.readText(Charsets.UTF_8))
                assertEquals("LRCLIB_RESULT\n", controller.state.value.lyricsDrafts[entry.id])
            } finally {
                scope.cancel()
                dir.deleteRecursively()
            }
        }
    }

    private fun assertNotEqualsPath(a: File, b: File) {
        assertFalse("Paths must differ: ${a.absolutePath} vs ${b.absolutePath}", a.canonicalPath == b.canonicalPath)
    }

    @Test
    fun bug2_editorBlockedWhileLoading_revisionConflictPreservesDraft_andLanDoesNotOverwrite() = runBlocking {
        withTimeout(15_000L) {
            val dir = Files.createTempDirectory("ytd_14_bug2_").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val lib = MediaLibraryRepository(dir, noOpExporter())
                val staged = File(dir, "track.mp3").apply { writeBytes("AUDIO".toByteArray()) }
                val lrc = File(dir, "track.lrc").apply { writeText("[00:01.00]Initial V1\n") }
                val entry = lib.importDownloadedFileWithExportStatus(
                    stagedFile = staged,
                    lyricsFile = lrc,
                    title = "Track",
                    artist = "Artist",
                    sourceUrl = "https://youtube.com/watch?v=trk02",
                    thumbnailUrl = null,
                    durationSeconds = 90,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                ).entry
                val rev1 = MediaLibraryRepository.computeLyricsRevision(File(entry.lyricsPath!!))

                val ctx = createMinimalContext(dir)
                val player = FakePlayerState()
                val controller = PlayerController(ctx, scope, lib)
                controller.attachPlayerForTest(player.proxy, listOf(entry))

                // Block editor opening when lyricsLoading is true / wrong lyricsEntryId.
                val loadingField = PlayerController::class.java.getDeclaredField("lyricsLoading").apply { isAccessible = true }
                val stateField = PlayerController::class.java.getDeclaredField("_state").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val stateFlow = stateField.get(controller) as MutableStateFlow<com.pontropy.ytplayer.player.PlayerUiState>
                val beforeWait = System.currentTimeMillis()
                while (stateFlow.value.lyricsLoading && System.currentTimeMillis() - beforeWait < 3000L) {
                    delay(10L)
                }
                loadingField.setBoolean(controller, true)
                stateFlow.value = stateFlow.value.copy(lyricsEntryId = entry.id, lyricsLoading = true)
                assertNull("Editor must not open while local LRC is still loading", controller.prepareLyricsEditorOpen(entry))
                stateFlow.value = stateFlow.value.copy(lyricsEntryId = "other-track", lyricsLoading = false)
                assertNull("Editor must not open for a different track's lyrics state", controller.prepareLyricsEditorOpen(entry))

                loadingField.setBoolean(controller, false)
                stateFlow.value = stateFlow.value.copy(
                    lyricsEntryId = entry.id,
                    lyricsLoading = false,
                    lyricsRawText = "[00:01.00]Initial V1\n",
                    lyricsRevision = rev1,
                )
                val snap = controller.prepareLyricsEditorOpen(entry)
                assertNotNull(snap)
                assertEquals(rev1, snap!!.expectedRevision)

                // External update changes file revision to V2 before user saves draft.
                lib.saveLyricsForEntry(entry.id, "[00:01.00]External V2\n", replace = true)

                val done = CompletableDeferred<Pair<Boolean, String>>()
                controller.saveManualLyrics(
                    rawText = "[00:01.00]User Draft\n",
                    targetEntry = entry,
                    expectedRevision = rev1,
                ) { ok, msg -> done.complete(ok to msg) }
                val (ok, msg) = done.await()
                assertFalse("Stale revision save must fail", ok)
                assertTrue("Message must report conflict: $msg", msg.contains("изменён"))
                assertEquals("[00:01.00]External V2\n", File(entry.lyricsPath!!).readText())
                assertEquals("[00:01.00]User Draft\n", controller.state.value.lyricsDrafts[entry.id])

                // LAN-style save with replace = false must NOT overwrite existing manual LRC.
                val lanOverwrite = runCatching {
                    lib.saveLyricsForEntry(entry.id, "[00:01.00]LAN Overwrite\n", replace = false)
                }
                assertTrue("replace=false must refuse overwrite", lanOverwrite.isFailure)
                assertEquals("[00:01.00]External V2\n", File(entry.lyricsPath!!).readText())

                // Next editor open restores user's preserved draft.
                while (controller.state.value.lyricsLoading) delay(10L)
                val reopened = controller.prepareLyricsEditorOpen(entry)
                assertEquals("[00:01.00]User Draft\n", reopened?.initialText)
            } finally {
                scope.cancel()
                dir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug3_lateErrorCannotOverwriteCancelledAfterBarrier() = runBlocking {
        withTimeout(15_000L) {
            for (launchFailure in listOf(false, true)) {
                val rootDir = Files.createTempDirectory("ytd_14_bug3_${launchFailure}_").toFile()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val libRepo = MediaLibraryRepository(rootDir, noOpExporter())
                    val histRepo = DownloadHistoryRepository(rootDir)
                    val settings = MutableStateFlow(AppSettings(maxConcurrentDownloads = 1, exportToPublicDownloads = false))
                    val reachedError = CompletableDeferred<Unit>()
                    val releaseError = CompletableDeferred<Unit>()
                    val controller = DownloadController(
                        context = null,
                        settingsRepository = null,
                        libraryRepository = libRepo,
                        appScope = scope,
                        historyRepository = histRepo,
                        ytdlpExecutor = { req, _pid, _cb ->
                            val stg = stagingDirOf(req).apply { mkdirs() }
                            File(stg, "partial.mp4.part").writeBytes("PART".toByteArray())
                            if (launchFailure) {
                                throw EngineProcessException(IOException("Cannot run program yt-dlp"))
                            } else {
                                throw IOException("late network error")
                            }
                        },
                        customSettingsFlow = settings,
                        storageDirOverride = rootDir,
                    )
                    controller.onBeforeRecordErrorForTest = {
                        reachedError.complete(Unit)
                        runBlocking { releaseError.await() }
                    }
                    controller.enqueueSpecs(
                        specs = listOf(
                            PendingDownloadSpec(
                                url = "https://youtube.com/watch?v=bug3_$launchFailure",
                                preset = QualityPreset.VIDEO_720P,
                                audioCode = AudioLanguages.ORIGINAL,
                                title = "Late Error",
                                section = AppSection.VIDEO,
                            )
                        ),
                        startForegroundService = false,
                        forceRedownload = true,
                    ) { true }

                    reachedError.await()
                    controller.cancelAllActive()
                    assertEquals(QueueItemStatus.CANCELLED, controller.queue.value.single().status)

                    releaseError.complete(Unit)
                    controller.awaitIdleQueue()

                    val finalItem = controller.queue.value.single()
                    assertEquals("Late ERROR must not overwrite CANCELLED", QueueItemStatus.CANCELLED, finalItem.status)
                    assertNull("CANCELLED item must not carry errorMessage", finalItem.errorMessage)
                } finally {
                    scope.cancel()
                    rootDir.deleteRecursively()
                }
            }
        }
    }

    @Test
    fun bug4_retryExportPersistsProgressPerChapterAndDoesNotDuplicateOnRestart() = runBlocking {
        withTimeout(15_000L) {
            val rootDir = Files.createTempDirectory("ytd_14_bug4_").toFile()
            val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val exportCounts = ConcurrentHashMap<String, AtomicInteger>()
            val failSecond = AtomicBoolean(true)
            val exporter = object : PublicFileExporter {
                override fun exportToSafFolder(file: File, ext: String, treeUriString: String): PublicExportResult =
                    record(file)
                override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean): PublicExportResult =
                    record(file)
                private fun record(file: File): PublicExportResult {
                    val count = exportCounts.computeIfAbsent(file.name) { AtomicInteger(0) }.incrementAndGet()
                    if (failSecond.get() && file.name.contains("ch2") && count == 1) {
                        throw kotlinx.coroutines.CancellationException("simulated crash on chapter 2")
                    }
                    return PublicExportResult(PublicExportState.EXPORTED, destinationLabel = "OK")
                }
            }
            try {
                val lib = MediaLibraryRepository(rootDir, exporter)
                val ch1 = lib.importDownloadedFileWithExportStatus(
                    stagedFile = File(rootDir, "ch1.mp3").apply { writeBytes("C1".toByteArray()) },
                    title = "Ch1",
                    artist = "A",
                    sourceUrl = "https://youtube.com/watch?v=ch1",
                    thumbnailUrl = null,
                    durationSeconds = 30,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                ).entry
                val ch2 = lib.importDownloadedFileWithExportStatus(
                    stagedFile = File(rootDir, "ch2.mp3").apply { writeBytes("C2".toByteArray()) },
                    title = "Ch2",
                    artist = "A",
                    sourceUrl = "https://youtube.com/watch?v=ch2",
                    thumbnailUrl = null,
                    durationSeconds = 30,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                ).entry

                val pendingItem = QueueItem(
                    id = "exp_chapters",
                    url = "",
                    title = "Chapters",
                    quality = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    section = AppSection.MUSIC,
                    status = QueueItemStatus.EXPORT_FAILED,
                    savedInternally = true,
                    savedEntryIds = listOf(ch1.id, ch2.id),
                    pendingExportEntryIds = listOf(ch1.id, ch2.id),
                )
                QueueRecovery(rootDir).store(listOf(pendingItem))

                val settings = MutableStateFlow(AppSettings(exportToPublicDownloads = true))
                val c1 = DownloadController(
                    context = null,
                    settingsRepository = null,
                    libraryRepository = lib,
                    appScope = scope1,
                    historyRepository = DownloadHistoryRepository(rootDir),
                    customSettingsFlow = settings,
                    storageDirOverride = rootDir,
                )
                val crashed = runCatching { c1.retryExportSuspend("exp_chapters") }
                assertTrue("Simulated crash should propagate cancellation", crashed.exceptionOrNull() is kotlinx.coroutines.CancellationException)

                // Restart controller from disk — ch1 must already be removed from pendingExportEntryIds!
                failSecond.set(false)
                val lib2 = MediaLibraryRepository(rootDir, exporter)
                val c2 = DownloadController(
                    context = null,
                    settingsRepository = null,
                    libraryRepository = lib2,
                    appScope = scope2,
                    historyRepository = DownloadHistoryRepository(rootDir),
                    customSettingsFlow = settings,
                    storageDirOverride = rootDir,
                )
                val restored = c2.queue.value.single { it.id == "exp_chapters" }
                assertEquals("ch1 must NOT remain pending after succeeding", listOf(ch2.id), restored.pendingExportEntryIds)

                val res = c2.retryExportSuspend("exp_chapters")
                assertEquals(PublicExportState.EXPORTED, res.state)
                assertEquals(QueueItemStatus.DONE, c2.queue.value.single { it.id == "exp_chapters" }.status)
                assertEquals("ch1 must be exported exactly once", 1, exportCounts[ch1.fileName]?.get() ?: 0)
                assertEquals("ch2 must be exported once on retry", 2, exportCounts[ch2.fileName]?.get() ?: 0)
            } finally {
                scope1.cancel()
                scope2.cancel()
                rootDir.deleteRecursively()
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun bug5_sleepTimerInvalidatesDeferredPotokAndExplicitPlayReRequestsCancelledUrl() = runBlocking {
        withTimeout(15_000L) {
            Dispatchers.setMain(Dispatchers.Unconfined)
            val rootDir = Files.createTempDirectory("ytd_14_bug5_").toFile()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val lib = MediaLibraryRepository(rootDir, noOpExporter())
                val ctx = createMinimalContext(rootDir)
                val fakePlayer = FakePlayerState()

                val potokStarted = CompletableDeferred<Unit>()
                val potokRelease = CompletableDeferred<List<MediaEntry>>()
                val lazy1Started = CompletableDeferred<Unit>()
                val lazy1Release = CompletableDeferred<MediaEntry?>()
                val resolveCalls = AtomicInteger(0)

                val controller = PlayerController(
                    context = ctx,
                    scope = scope,
                    libraryRepository = lib,
                    potokFetcher = { _, _, _ ->
                        potokStarted.complete(Unit)
                        potokRelease.await()
                    },
                    streamResolver = { item ->
                        val n = resolveCalls.incrementAndGet()
                        if (n == 1) {
                            lazy1Started.complete(Unit)
                            lazy1Release.await()
                        } else {
                            item.copy(streamUrl = "https://example.com/resolved-stream.mp3")
                        }
                    },
                )
                controller.sleepTickDelayMs = 10L
                controller.mediaItemBuilderForTest = { item -> MediaItem.Builder().setMediaId(item.id).build() }
                controller.attachPlayerForTest(fakePlayer.proxy)

                // Part A: Sleep timer fires while Potok response is in-flight -> deferred tracks MUST NOT start.
                controller.launchPotokFlow("focus")
                potokStarted.await()
                val sleepField = PlayerController::class.java.getDeclaredField("sleepRemainingMs").apply { isAccessible = true }
                controller.setSleepTimerMinutes(1)
                sleepField.set(controller, 500L)
                delay(80L)
                potokRelease.complete(
                    listOf(
                        MediaEntry(
                            id = "potok1",
                            title = "Late Potok",
                            sourceUrl = "https://youtube.com/watch?v=late01",
                            filePath = "",
                            fileName = "",
                            qualityLabel = "Stream",
                            audioLabel = "orig",
                            isAudioOnly = true,
                            fileSizeBytes = 0L,
                            createdAtMillis = 1L,
                            streamUrl = "https://example.com/late.mp3",
                            isRemoteStream = true,
                        )
                    )
                )
                delay(120L)
                assertEquals("Deferred Potok must not start playback after sleep timer", 0, fakePlayer.playCalls.get())
                assertFalse(controller.state.value.waveLoading)

                // Part B: Cancelled lazy URL resolve -> explicit Play MUST re-request URL instead of playing Uri.EMPTY.
                val lazyEntry = MediaEntry(
                    id = "lazy1",
                    title = "Lazy Stream",
                    sourceUrl = "https://youtube.com/watch?v=lazy01",
                    filePath = "",
                    fileName = "",
                    qualityLabel = "Stream",
                    audioLabel = "orig",
                    isAudioOnly = true,
                    fileSizeBytes = 0L,
                    createdAtMillis = 2L,
                    streamUrl = null,
                    isRemoteStream = true,
                )
                fakePlayer.setItems(listOf(MediaItem.Builder().setMediaId(lazyEntry.id).build()), playWhenReady = true)
                controller.attachPlayerForTest(fakePlayer.proxy, listOf(lazyEntry))
                val listenerField = PlayerController::class.java.getDeclaredField("playerListener").apply { isAccessible = true }
                val listener = listenerField.get(controller) as Player.Listener
                listener.onMediaItemTransition(fakePlayer.items.first(), Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
                lazy1Started.await()

                // Simulate pause / sleep cancelling the in-flight lazy request.
                fakePlayer.playWhenReady = true
                controller.togglePlayPause()
                assertEquals(1, resolveCalls.get())
                lazy1Release.complete(lazyEntry.copy(streamUrl = "https://example.com/stale.mp3"))
                delay(80L)

                // Explicit Play press must re-request URL (call #2) and then start playback.
                fakePlayer.playWhenReady = false
                controller.togglePlayPause()
                val startWait = System.currentTimeMillis()
                while (resolveCalls.get() < 2 && System.currentTimeMillis() - startWait < 3000L) delay(15L)
                while (fakePlayer.playCalls.get() < 1 && System.currentTimeMillis() - startWait < 3000L) delay(15L)
                assertEquals("Explicit Play must re-request cancelled lazy stream URL", 2, resolveCalls.get())
                assertTrue("Player.play() must be called after re-resolving URL", fakePlayer.playCalls.get() >= 1)
            } finally {
                scope.cancel()
                Dispatchers.resetMain()
                rootDir.deleteRecursively()
            }
        }
    }

    @Test
    fun bug6_bothLrcBackupsFail_preservesNestedStagingSource_survivesCleanupAndRestart_andRetryImportWorks() = runBlocking {
        withTimeout(15_000L) {
            val rootDir = Files.createTempDirectory("ytd_14_bug6_").toFile()
            val cacheDir = File(rootDir, "cache").apply { mkdirs() }
            try {
                val itemId = "lrc_retry_item"
                val stage = File(cacheDir, "dl_${itemId}_aabbccdd").apply { mkdirs() }
                File(stage, "temp.tmp").writeText("junk")
                val nested = File(stage, "nested/sub").apply { mkdirs() }
                File(nested, "junk.txt").writeText("junk")
                val nestedLrc = File(nested, "audio.lrc").apply { writeText("[00:05.00]Saved Nested Lyrics\n") }
                val stagedAudio = File(stage, "audio.mp3").apply { writeBytes("AUDIO_6".toByteArray()) }

                val repo = MediaLibraryRepository(
                    context = null,
                    storageDirOverride = rootDir,
                    publicExporterOverride = noOpExporter(),
                    moveStagedFileOverride = { src, dst ->
                        if (src.extension.equals("lrc", true)) throw IOException("lrc move failed")
                        dst.parentFile?.mkdirs()
                        src.copyTo(dst, overwrite = true)
                        src.delete()
                    },
                    backupLyricsWriteOverride = { _, _ -> throw IOException("both backups full") },
                )

                val importRes = repo.importDownloadedFileWithExportStatus(
                    stagedFile = stagedAudio,
                    lyricsFile = nestedLrc,
                    title = "Audio 6",
                    artist = "Artist",
                    sourceUrl = "https://youtube.com/watch?v=bug6",
                    thumbnailUrl = null,
                    durationSeconds = 60,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = "orig",
                    exportPublic = false,
                )
                assertNotNull(importRes.lyricsWarning)
                assertEquals(nestedLrc.canonicalPath, File(importRes.pendingLyricsBackupPath!!).canonicalPath)

                // Run cleanup & clear: junk removed, nested .lrc MUST stay intact!
                DownloadParts.retain(stage)
                DownloadParts.clear(cacheDir, itemId)
                assertFalse(File(stage, "temp.tmp").exists())
                assertFalse(File(nested, "junk.txt").exists())
                assertTrue("Nested .lrc must survive cleanup", nestedLrc.isFile)

                // Persist DONE item with pendingLyricsPath and simulate full restart.
                QueueRecovery(rootDir).store(
                    listOf(
                        QueueItem(
                            id = itemId,
                            url = "https://youtube.com/watch?v=bug6",
                            title = "Audio 6",
                            quality = QualityPreset.AUDIO_MP3,
                            audioCode = "orig",
                            section = AppSection.MUSIC,
                            status = QueueItemStatus.DONE,
                            savedInternally = true,
                            savedEntryIds = listOf(importRes.entry.id),
                            pendingLyricsPath = importRes.pendingLyricsBackupPath,
                            warningMessage = importRes.lyricsWarning,
                        )
                    )
                )

                val restartedRepo = MediaLibraryRepository(rootDir, noOpExporter())
                val foundPending = restartedRepo.pendingLyricsFor(importRes.entry.id)
                assertNotNull("Restarted repo must still locate nested fallback LRC", foundPending)
                assertEquals(nestedLrc.canonicalPath, foundPending!!.canonicalPath)

                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                try {
                    val restartedController = DownloadController(
                        context = null,
                        settingsRepository = null,
                        libraryRepository = restartedRepo,
                        appScope = scope,
                        historyRepository = DownloadHistoryRepository(rootDir),
                        customSettingsFlow = MutableStateFlow(AppSettings(exportToPublicDownloads = false)),
                        storageDirOverride = rootDir,
                    )
                    val retryRes = restartedController.retryLyricsImportSuspend(itemId)
                    assertTrue("Retry lyrics import must succeed: $retryRes", retryRes.isSuccess)
                    val sidecar = File(retryRes.getOrThrow())
                    assertEquals("[00:05.00]Saved Nested Lyrics\n", sidecar.readText())
                    val updatedEntry = restartedRepo.entries.value.single { it.id == importRes.entry.id }
                    assertEquals(sidecar.absolutePath, updatedEntry.lyricsPath)
                    assertNull(updatedEntry.pendingLyricsPath)
                    assertFalse("Original staging .lrc should be removed after successful import", nestedLrc.exists())
                    assertFalse("Empty staging dir should be pruned", stage.exists())
                } finally {
                    scope.cancel()
                }
            } finally {
                rootDir.deleteRecursively()
            }
        }
    }

    private fun createMinimalContext(dir: File): android.content.Context {
        val prefs = object : android.content.ContextWrapper(null) {
            override fun getFilesDir(): File = dir
            override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
            override fun getPackageName(): String = "com.pontropy.ytplayer.test"
            override fun getApplicationContext(): android.content.Context = this
        }
        return prefs
    }

    private class FakePlayerState {
        val items = CopyOnWriteArrayList<MediaItem>()
        @Volatile var playWhenReady: Boolean = false
        @Volatile var isPlaying: Boolean = false
        @Volatile var currentIndex: Int = 0
        @Volatile var playbackState: Int = Player.STATE_READY
        val playCalls = AtomicInteger(0)
        val pauseCalls = AtomicInteger(0)

        fun setItems(newItems: List<MediaItem>, playWhenReady: Boolean = false) {
            items.clear()
            items.addAll(newItems)
            currentIndex = 0
            this.playWhenReady = playWhenReady
            this.isPlaying = playWhenReady
        }

        val proxy: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "play" -> { playCalls.incrementAndGet(); playWhenReady = true; isPlaying = true; null }
                "pause" -> { pauseCalls.incrementAndGet(); playWhenReady = false; isPlaying = false; null }
                "prepare" -> null
                "isPlaying" -> isPlaying
                "getPlayWhenReady" -> playWhenReady
                "getPlaybackState" -> playbackState
                "getCurrentMediaItemIndex" -> currentIndex
                "getNextMediaItemIndex" -> if (currentIndex + 1 < items.size) currentIndex + 1 else -1
                "getMediaItemCount" -> items.size
                "getCurrentMediaItem" -> items.getOrNull(currentIndex)
                "getMediaItemAt" -> items[args!![0] as Int]
                "replaceMediaItem" -> { items[args!![0] as Int] = args[1] as MediaItem; null }
                "getCurrentPosition" -> 0L
                "getDuration" -> 120_000L
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getShuffleModeEnabled" -> false
                "hasNextMediaItem" -> currentIndex + 1 < items.size
                "hasPreviousMediaItem" -> currentIndex > 0
                "getCurrentTracks" -> Tracks.EMPTY
                "getTrackSelectionParameters" -> TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT
                "getCurrentTimeline" -> Timeline.EMPTY
                "getVideoSize" -> VideoSize.UNKNOWN
                "getSurfaceSize" -> Size.UNKNOWN
                "getCurrentCues" -> CueGroup.EMPTY_TIME_ZERO
                "getDeviceInfo" -> DeviceInfo.UNKNOWN
                "getAudioAttributes" -> AudioAttributes.DEFAULT
                "getVolume" -> 1f
                "addListener", "removeListener", "setTrackSelectionParameters", "seekTo" -> null
                "toString" -> "FakePlayer"
                "hashCode" -> System.identityHashCode(this)
                "equals" -> args?.getOrNull(0) === this
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    else -> null
                }
            }
        } as Player
    }
}
