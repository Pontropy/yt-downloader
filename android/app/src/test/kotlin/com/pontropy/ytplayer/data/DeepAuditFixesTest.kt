package com.pontropy.ytplayer.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class DeepAuditFixesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun flexibleTrackNumberSerializerDecodesStringIntAndNull() {
        val fromString = json.decodeFromString<LanTrackManifestItem>(
            """{"index":0,"id":"1","filename":"a.mp3","title":"A","download_path":"/api/track/0","track_number":"03"}"""
        )
        assertEquals("03", fromString.trackNumber)

        val fromInt = json.decodeFromString<LanTrackManifestItem>(
            """{"index":1,"id":"2","filename":"b.mp3","title":"B","download_path":"/api/track/1","track_number":7}"""
        )
        assertEquals("7", fromInt.trackNumber)

        val fromNull = json.decodeFromString<LanTrackManifestItem>(
            """{"index":2,"id":"3","filename":"c.mp3","title":"C","download_path":"/api/track/2","track_number":null}"""
        )
        assertEquals("", fromNull.trackNumber)
    }

    @Test
    fun lanSyncParseTargetPreservesHttpsAndRejectsUnsafePaths() {
        val httpsTarget = LanSyncClient.parseTarget("https://192.168.1.50:8443/some/path?x=1", "123456")
        assertNotNull(httpsTarget)
        assertEquals("https://192.168.1.50:8443", httpsTarget!!.baseUrl)

        val httpTarget = LanSyncClient.parseTarget("192.168.1.51:8765/ignored", "654321")
        assertNotNull(httpTarget)
        assertEquals("http://192.168.1.51:8765", httpTarget!!.baseUrl)

        assertEquals(
            "http://192.168.1.51:8765/api/track/0?token=654321",
            LanSyncClient.buildTokenUrl("http://192.168.1.51:8765", "/api/track/0", "654321"),
        )
        val badPaths = listOf("//evil.com/x", "/api/track/0?evil=1", "/api/track/0#frag", "/api\\track", "api/track/0", "/ok@evil")
        for (bad in badPaths) {
            try {
                LanSyncClient.buildTokenUrl("http://192.168.1.51:8765", bad, "654321")
                fail("Expected IllegalArgumentException for unsafe path: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun spotifyApiClientParsesPlaySpotifyCom() {
        val parsed = SpotifyApiClient.parseSpotifyTarget("https://play.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=abc")
        assertNotNull(parsed)
        assertEquals("track", parsed!!.kind)
        assertEquals("4cOdK2wGLETKBW3PvgPWqT", parsed.id)
    }

    @Test
    fun appUpdaterAbortsMirrorRetryWhenDigestMatchedAndSignerFailed() = runBlocking {
        val body = ByteArray(2048) { (it % 251).toByte() }
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(body)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val pool = Executors.newCachedThreadPool()
        val getHits = AtomicInteger(0)
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        pool.execute {
            while (running.get()) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                pool.execute {
                    sock.use { s ->
                        val buf = ByteArray(1024)
                        val n = runCatching { s.getInputStream().read(buf) }.getOrDefault(-1)
                        if (n <= 0) return@use
                        val req = String(buf, 0, n, Charsets.US_ASCII)
                        val isHead = req.startsWith("HEAD ")
                        if (!isHead) getHits.incrementAndGet()
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        if (!isHead) out.write(body)
                        out.flush()
                    }
                }
            }
        }
        val tmpDir = Files.createTempDirectory("ytd_no_retry_").toFile()
        try {
            val url = URL("http://127.0.0.1:${server.localPort}/YT-Downloader.apk")
            val mgr = AppUpdateManager(
                context = null,
                apkVerifierOverride = { throw IllegalArgumentException("APK signing certificate mismatch") },
            )
            val res = mgr.downloadApkWithSources(
                updatesDir = tmpDir,
                mirrorUrls = listOf(url),
                officialUrl = url,
                fileName = "YT-Downloader.apk",
                expectedSize = body.size.toLong(),
                expectedSha256 = expectedSha,
                probeTimeoutMs = 500,
                connectTimeoutMs = 500,
                readTimeoutMs = 500,
                allowLoopbackHttp = true,
                onProgress = {},
            )
            assertTrue(res.isFailure)
            assertEquals("Must abort immediately when SHA-256 matched and signer failed", 1, getHits.get())
        } finally {
            running.set(false)
            runCatching { server.close() }
            pool.shutdownNow()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun exportM3uIncludesOnlineBookmarkUrlAndImportMovesFileAtomically() = runBlocking {
        val dir = Files.createTempDirectory("ytd_m3u_repo_").toFile()
        try {
            val exporter = object : PublicFileExporter {
                override fun exportToSafFolder(file: File, ext: String, treeUriString: String) =
                    PublicExportResult(PublicExportState.INTERNAL_ONLY)
                override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean) =
                    PublicExportResult(PublicExportState.INTERNAL_ONLY)
            }
            val repo = MediaLibraryRepository(dir, exporter)
            val staged = File(dir, "staged_song.mp3").apply { writeBytes(ByteArray(128) { 42 }) }
            val imported = repo.importDownloadedFileWithExportStatus(
                stagedFile = staged,
                title = "Atomic Song",
                artist = "Tester",
                sourceUrl = "https://music.youtube.com/watch?v=abc123def45",
                thumbnailUrl = null,
                durationSeconds = 95,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            )
            assertTrue(File(imported.entry.filePath).isFile)
            assertEquals(128L, imported.entry.fileSizeBytes)
            assertTrue(!staged.exists())

            val pl = repo.createPlaylist("Mix")
            assertNotNull(pl)
            repo.addEntryToPlaylist(pl!!.id, imported.entry.id)
            val m3u = repo.exportM3uPlaylist(pl.id)
            assertTrue(m3u.contains("#EXTM3U"))
            assertTrue(m3u.contains(imported.entry.filePath))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun noOpExporter() = object : PublicFileExporter {
        override fun exportToSafFolder(file: File, ext: String, treeUriString: String) =
            PublicExportResult(PublicExportState.INTERNAL_ONLY)
        override fun exportToMediaStore(file: File, ext: String, isAudio: Boolean) =
            PublicExportResult(PublicExportState.INTERNAL_ONLY)
    }

    @Test
    fun importMp3AndM4aCollisionAndOrphanLrcPreserveSeparatePairs() = runBlocking {
        val dir = Files.createTempDirectory("ytd_mp3_m4a_lrc_").toFile()
        try {
            val repo = MediaLibraryRepository(dir, noOpExporter())

            // 1. Orphan foreign .lrc in mediaDir must remain untouched.
            val orphanLrc = File(repo.mediaDir, "Orphan.lrc").apply { writeText("[00:01.00]FOREIGN ORPHAN") }
            val stagedOrphan = File(dir, "Orphan.mp3").apply { writeBytes(ByteArray(64) { 1 }) }
            val stagedOrphanLrc = File(dir, "Orphan_src.lrc").apply { writeText("[00:01.00]NEW ORPHAN") }
            val orphanImported = repo.importDownloadedFileWithExportStatus(
                stagedFile = stagedOrphan,
                lyricsFile = stagedOrphanLrc,
                title = "Orphan",
                artist = "Art",
                sourceUrl = "https://music.youtube.com/watch?v=orphan00001",
                thumbnailUrl = null,
                durationSeconds = 60,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            ).entry
            assertEquals("[00:01.00]FOREIGN ORPHAN", orphanLrc.readText())
            assertEquals("Orphan_1.mp3", orphanImported.fileName)
            assertNotNull(orphanImported.lyricsPath)
            assertEquals("Orphan_1.lrc", File(orphanImported.lyricsPath!!).name)
            assertEquals("[00:01.00]NEW ORPHAN", File(orphanImported.lyricsPath!!).readText())

            // 2. Song.mp3 + Song.lrc followed by Song.m4a + Song.lrc must NOT overwrite Song.lrc.
            val stagedMp3 = File(dir, "Song.mp3").apply { writeBytes("MP3_BYTES".toByteArray()) }
            val stagedMp3Lrc = File(dir, "song_mp3.lrc").apply { writeText("[00:02.00]MP3 LYRICS") }
            val mp3Entry = repo.importDownloadedFileWithExportStatus(
                stagedFile = stagedMp3,
                lyricsFile = stagedMp3Lrc,
                title = "Song",
                artist = "Band",
                sourceUrl = "https://music.youtube.com/watch?v=song0000001",
                thumbnailUrl = null,
                durationSeconds = 120,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            ).entry

            val stagedM4a = File(dir, "Song.m4a").apply { writeBytes("M4A_BYTES".toByteArray()) }
            val stagedM4aLrc = File(dir, "song_m4a.lrc").apply { writeText("[00:02.00]M4A LYRICS") }
            val m4aEntry = repo.importDownloadedFileWithExportStatus(
                stagedFile = stagedM4a,
                lyricsFile = stagedM4aLrc,
                title = "Song",
                artist = "Band",
                sourceUrl = "https://music.youtube.com/watch?v=song0000001",
                thumbnailUrl = null,
                durationSeconds = 120,
                preset = QualityPreset.AUDIO_M4A,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            ).entry

            assertEquals("Song.mp3", mp3Entry.fileName)
            assertEquals("Song_1.m4a", m4aEntry.fileName)
            assertNotEquals(mp3Entry.lyricsPath, m4aEntry.lyricsPath)
            assertEquals("[00:02.00]MP3 LYRICS", File(mp3Entry.lyricsPath!!).readText())
            assertEquals("[00:02.00]M4A LYRICS", File(m4aEntry.lyricsPath!!).readText())
            assertEquals("MP3_BYTES", File(mp3Entry.filePath).readText())
            assertEquals("M4A_BYTES", File(m4aEntry.filePath).readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reorganizeAvoidsLrcOnlyCollisionAndRollsBackOnLrcWriteFailure() = runBlocking {
        // Part A: foreign .lrc in destination folder -> both audio & .lrc receive matching suffix.
        val dirA = Files.createTempDirectory("ytd_reorg_coll_").toFile()
        try {
            val repo = MediaLibraryRepository(dirA, noOpExporter())
            val staged = File(dirA, "Track.mp3").apply { writeBytes("TRACK_DATA".toByteArray()) }
            val stagedLrc = File(dirA, "track_src.lrc").apply { writeText("[00:03.00]OWN LYRICS") }
            val entry = repo.importDownloadedFileWithExportStatus(
                stagedFile = staged,
                lyricsFile = stagedLrc,
                title = "Track",
                artist = "Artist",
                album = "Album",
                sourceUrl = "https://music.youtube.com/watch?v=reorg000001",
                thumbnailUrl = null,
                durationSeconds = 90,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
                smartFolders = false,
            ).entry

            val targetDir = MediaLibraryRepository.smartMusicTargetDir(repo.mediaDir, "Artist", "Album").apply { mkdirs() }
            val foreignLrc = File(targetDir, "Track.lrc").apply { writeText("[00:00.50]FOREIGN") }

            val report = repo.reorganizeMusicLibraryDetailed()
            assertEquals(1, report.moved)
            assertEquals(1, report.total)
            assertTrue("Unexpected errors: ${report.errors}", report.errors.isEmpty())
            assertEquals("[00:00.50]FOREIGN", foreignLrc.readText())
            assertFalse(File(entry.filePath).exists())
            assertFalse(File(entry.lyricsPath!!).exists())

            val movedEntry = repo.entries.value.single { it.id == entry.id }
            assertEquals("Track (2).mp3", movedEntry.fileName)
            assertEquals("Track (2).lrc", File(movedEntry.lyricsPath!!).name)
            assertEquals("TRACK_DATA", File(movedEntry.filePath).readText())
            assertEquals("[00:03.00]OWN LYRICS", File(movedEntry.lyricsPath!!).readText())
        } finally {
            dirA.deleteRecursively()
        }

        // Part B: .lrc copy failure during reorganize rolls back audio copy and keeps source audio & .lrc intact.
        val dirB = Files.createTempDirectory("ytd_reorg_fail_").toFile()
        try {
            val seedRepo = MediaLibraryRepository(dirB, noOpExporter())
            val staged = File(dirB, "FailLrc.mp3").apply { writeBytes("KEEP_ME_AUDIO".toByteArray()) }
            val stagedLrc = File(dirB, "faillrc_src.lrc").apply { writeText("[00:04.00]KEEP ME LRC") }
            val entry = seedRepo.importDownloadedFileWithExportStatus(
                stagedFile = staged,
                lyricsFile = stagedLrc,
                title = "FailLrc",
                artist = "Artist",
                album = "Album",
                sourceUrl = "https://music.youtube.com/watch?v=reorgfail01",
                thumbnailUrl = null,
                durationSeconds = 90,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
                smartFolders = false,
            ).entry

            val failingRepo = MediaLibraryRepository(
                context = null,
                storageDirOverride = dirB,
                publicExporterOverride = noOpExporter(),
                copyFileOverride = { src, dst ->
                    if (src.extension.equals("lrc", ignoreCase = true)) {
                        throw IOException("LRC disk denied")
                    }
                    dst.parentFile?.mkdirs()
                    src.copyTo(dst, overwrite = false)
                },
            )
            val targetDir = MediaLibraryRepository.smartMusicTargetDir(failingRepo.mediaDir, "Artist", "Album")
            val report = failingRepo.reorganizeMusicLibraryDetailed()
            assertEquals(0, report.moved)
            assertEquals(1, report.total)
            assertEquals(1, report.errors.size)
            assertTrue(report.errors.single().contains(entry.filePath))
            assertTrue(report.errors.single().contains(entry.lyricsPath!!))
            assertTrue("Source audio must survive .lrc failure", File(entry.filePath).isFile)
            assertTrue("Source .lrc must survive .lrc failure", File(entry.lyricsPath!!).isFile)
            assertEquals("KEEP_ME_AUDIO", File(entry.filePath).readText())
            assertEquals("[00:04.00]KEEP ME LRC", File(entry.lyricsPath!!).readText())
            assertFalse("Audio copy must be rolled back", File(targetDir, "FailLrc.mp3").exists())
            assertFalse(File(targetDir, "FailLrc.lrc").exists())
            assertEquals(entry.filePath, failingRepo.entries.value.single().filePath)

            // Part C: double failure (rollback delete fails) reports BOTH source, copy, and .lrc paths.
            val doubleFailRepo = MediaLibraryRepository(
                context = null,
                storageDirOverride = dirB,
                publicExporterOverride = noOpExporter(),
                copyFileOverride = { src, dst ->
                    if (src.extension.equals("lrc", ignoreCase = true)) {
                        throw IOException("LRC disk denied")
                    }
                    dst.parentFile?.mkdirs()
                    src.copyTo(dst, overwrite = false)
                },
                deleteFileOverride = { false },
            )
            val dblReport = doubleFailRepo.reorganizeMusicLibraryDetailed()
            assertEquals(0, dblReport.moved)
            val msg = dblReport.errors.single()
            assertTrue("Must mention source audio path: $msg", msg.contains(entry.filePath))
            assertTrue("Must mention copy audio path: $msg", msg.contains(File(targetDir, "FailLrc.mp3").absolutePath))
            assertTrue("Must mention source .lrc path: $msg", msg.contains(entry.lyricsPath!!))
            assertTrue(File(entry.filePath).isFile)
        } finally {
            dirB.deleteRecursively()
        }
    }

    @Test
    fun importLrcWriteFailureRemovesPlaceholderAndKeepsForeignLrc() = runBlocking {
        val dir = Files.createTempDirectory("ytd_imp_lrc_fail_").toFile()
        try {
            val repo = MediaLibraryRepository(
                context = null,
                storageDirOverride = dir,
                publicExporterOverride = noOpExporter(),
                moveStagedFileOverride = { src, dst ->
                    if (dst.extension.equals("lrc", ignoreCase = true)) {
                        throw IOException("LRC write denied")
                    }
                    dst.parentFile?.mkdirs()
                    src.copyTo(dst, overwrite = true)
                    src.delete()
                },
            )
            val foreignLrc = File(repo.mediaDir, "Safe.lrc").apply { writeText("[00:01.00]FOREIGN SAFE") }
            val stagedAudio = File(dir, "Safe.mp3").apply { writeBytes("AUDIO_OK".toByteArray()) }
            val stagedLrc = File(dir, "safe_src.lrc").apply { writeText("[00:01.00]FAILING LRC") }

            val entry = repo.importDownloadedFileWithExportStatus(
                stagedFile = stagedAudio,
                lyricsFile = stagedLrc,
                title = "Safe",
                artist = "Art",
                sourceUrl = "https://music.youtube.com/watch?v=safe0000001",
                thumbnailUrl = null,
                durationSeconds = 75,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            ).entry

            assertEquals("[00:01.00]FOREIGN SAFE", foreignLrc.readText())
            assertEquals("Safe_1.mp3", entry.fileName)
            assertEquals("AUDIO_OK", File(entry.filePath).readText())
            assertNull("Failed .lrc copy must not leave broken lyricsPath", entry.lyricsPath)
            assertFalse("Empty reserved .lrc placeholder must be deleted on failure", File(repo.mediaDir, "Safe_1.lrc").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun twoConcurrentImportsSameNameAndLrcReserveDistinctPathsWithoutGap() = runBlocking {
        kotlinx.coroutines.withTimeout(15_000L) {
        val dir = Files.createTempDirectory("ytd_concurrent_imp_").toFile()
        try {
            val firstInsideMove = CompletableDeferred<Unit>()
            val allowFirstFinish = CompletableDeferred<Unit>()
            val firstSawExistingPlaceholder = java.util.concurrent.atomic.AtomicBoolean(false)
            val firstDstRef = java.util.concurrent.atomic.AtomicReference<File?>()
            val pausedFirst = java.util.concurrent.atomic.AtomicBoolean(false)

            val repo = MediaLibraryRepository(
                context = null,
                storageDirOverride = dir,
                publicExporterOverride = noOpExporter(),
                moveStagedFileOverride = { src, dst ->
                    if (src.name == "TwinA.mp3" && pausedFirst.compareAndSet(false, true)) {
                        // Placeholder must still exist on disk when move begins (no pre-delete gap).
                        firstSawExistingPlaceholder.set(dst.exists())
                        firstDstRef.set(dst)
                        firstInsideMove.complete(Unit)
                        // Block until the concurrent second import finishes its own move.
                        runBlocking { allowFirstFinish.await() }
                    }
                    dst.parentFile?.mkdirs()
                    src.copyTo(dst, overwrite = true)
                    src.delete()
                },
            )

            // Both staged files share the same target filename stem via identical formatSuffix or copy name.
            val stageDirA = File(dir, "a").apply { mkdirs() }
            val stageDirB = File(dir, "b").apply { mkdirs() }
            val stagedA = File(stageDirA, "TwinA.mp3").apply { writeBytes("PAYLOAD_AAA".toByteArray()) }
            val stagedLrcA = File(stageDirA, "a.lrc").apply { writeText("[00:01.00]LYRIC_A") }
            val stagedB = File(stageDirB, "TwinA.mp3").apply { writeBytes("PAYLOAD_BBB".toByteArray()) }
            val stagedLrcB = File(stageDirB, "b.lrc").apply { writeText("[00:01.00]LYRIC_B") }

            val jobA = async {
                repo.importDownloadedFileWithExportStatus(
                    stagedFile = stagedA,
                    lyricsFile = stagedLrcA,
                    title = "Twin",
                    artist = "Duo",
                    sourceUrl = "https://music.youtube.com/watch?v=twin0000001",
                    thumbnailUrl = null,
                    durationSeconds = 100,
                    preset = QualityPreset.AUDIO_MP3,
                    audioCode = AudioLanguages.ORIGINAL,
                    exportPublic = false,
                ).entry
            }

            firstInsideMove.await()
            assertTrue("Reserved placeholder must NOT be deleted before move", firstSawExistingPlaceholder.get())
            assertTrue("Reserved audio placeholder must stay on disk during move", firstDstRef.get()!!.exists())

            val entryB = repo.importDownloadedFileWithExportStatus(
                stagedFile = stagedB,
                lyricsFile = stagedLrcB,
                title = "Twin",
                artist = "Duo",
                sourceUrl = "https://music.youtube.com/watch?v=twin0000001",
                thumbnailUrl = null,
                durationSeconds = 100,
                preset = QualityPreset.AUDIO_MP3,
                audioCode = AudioLanguages.ORIGINAL,
                exportPublic = false,
            ).entry

            allowFirstFinish.complete(Unit)
            val entryA = jobA.await()

            assertNotEquals("Concurrent imports must get distinct audio paths", entryA.filePath, entryB.filePath)
            assertNotNull(entryA.lyricsPath)
            assertNotNull(entryB.lyricsPath)
            assertNotEquals("Concurrent imports must get distinct .lrc paths", entryA.lyricsPath, entryB.lyricsPath)
            assertEquals("TwinA.mp3", entryA.fileName)
            assertEquals("TwinA_1.mp3", entryB.fileName)
            assertArrayEquals("PAYLOAD_AAA".toByteArray(), File(entryA.filePath).readBytes())
            assertArrayEquals("PAYLOAD_BBB".toByteArray(), File(entryB.filePath).readBytes())
            assertEquals("[00:01.00]LYRIC_A", File(entryA.lyricsPath!!).readText())
            assertEquals("[00:01.00]LYRIC_B", File(entryB.lyricsPath!!).readText())
            assertEquals(2, repo.entries.value.size)
        } finally {
            dir.deleteRecursively()
        }
        }
    }
}
