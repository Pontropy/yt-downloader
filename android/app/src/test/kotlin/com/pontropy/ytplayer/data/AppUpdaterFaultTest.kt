package com.pontropy.ytplayer.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class AppUpdaterFaultTest {

    private sealed class Mode {
        data class Ok(val body: ByteArray, val headDelayMs: Long = 0L, val chunked: Boolean = false) : Mode()
        data object NotFound : Mode()
        data object Timeout : Mode()
        data class Truncated(val declaredLen: Int, val sendLen: Int) : Mode()
        data class WrongContentLength(val declaredLen: Int, val body: ByteArray) : Mode()
    }

    private class FixtureServer(private val mode: Mode) : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        private val running = AtomicBoolean(true)
        val getHits = AtomicInteger(0)
        val url: URL = URL("http://127.0.0.1:${server.localPort}/YT-Downloader.apk")

        init {
            pool.execute {
                while (running.get()) {
                    val sock = try {
                        server.accept()
                    } catch (_: Exception) {
                        break
                    }
                    pool.execute {
                        sock.use { s ->
                            val buf = ByteArray(4096)
                            val n = try {
                                s.getInputStream().read(buf)
                            } catch (_: Exception) {
                                -1
                            }
                            if (n <= 0) return@use
                            val req = String(buf, 0, n, Charsets.US_ASCII)
                            val isHead = req.startsWith("HEAD ")
                            if (!isHead) getHits.incrementAndGet()
                            val out = s.getOutputStream()
                            when (mode) {
                                is Mode.Ok -> {
                                    if (isHead) {
                                        if (mode.headDelayMs > 0) Thread.sleep(mode.headDelayMs)
                                        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${mode.body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                    } else if (mode.chunked) {
                                        out.write("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n".toByteArray())
                                        out.write("${mode.body.size.toString(16)}\r\n".toByteArray())
                                        out.write(mode.body)
                                        out.write("\r\n0\r\n\r\n".toByteArray())
                                    } else {
                                        out.write("HTTP/1.1 200 OK\r\nContent-Length: ${mode.body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                        out.write(mode.body)
                                    }
                                    out.flush()
                                }
                                is Mode.NotFound -> {
                                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\nConnection: close\r\n\r\nnot found".toByteArray())
                                    out.flush()
                                }
                                is Mode.Timeout -> {
                                    if (isHead) {
                                        out.write("HTTP/1.1 200 OK\r\nContent-Length: 4096\r\nConnection: close\r\n\r\n".toByteArray())
                                        out.flush()
                                    } else {
                                        Thread.sleep(2500)
                                    }
                                }
                                is Mode.Truncated -> {
                                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${mode.declaredLen}\r\nConnection: close\r\n\r\n".toByteArray())
                                    if (!isHead) {
                                        out.write(ByteArray(mode.sendLen) { 'T'.code.toByte() })
                                    }
                                    out.flush()
                                }
                                is Mode.WrongContentLength -> {
                                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${mode.declaredLen}\r\nConnection: close\r\n\r\n".toByteArray())
                                    if (!isHead) {
                                        out.write(mode.body)
                                    }
                                    out.flush()
                                }
                            }
                        }
                    }
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
            pool.shutdownNow()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun tempDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile()

    @Test
    fun parsesReleaseMetadataWithBothVersionsAndDigest() {
        val digest = "b".repeat(64)
        val raw = """
            {
              "tag_name": "v1.3.4",
              "name": "YT Downloader v1.3.4 | Desktop 1.3.4 | Android 0.7.4",
              "body": "Desktop 1.3.4, Android 0.7.4 (versionCode 14)",
              "html_url": "https://github.com/Pontropy/yt-downloader/releases/tag/v1.3.4",
              "assets": [
                {
                  "name": "YT-Downloader.apk",
                  "browser_download_url": "https://github.com/Pontropy/yt-downloader/releases/download/v1.3.4/YT-Downloader.apk",
                  "size": 218800000,
                  "digest": "sha256:$digest"
                }
              ]
            }
        """.trimIndent()
        val parsed = VersionComparator.parseGitHubReleaseJson(raw, "0.7.3")
        assertNotNull(parsed)
        assertEquals("v0.7.4", parsed!!.tagName)
        assertTrue(parsed.isNewerThanCurrent)
        assertEquals(218800000L, parsed.apkSizeBytes)
        assertEquals(digest, parsed.apkSha256)
        assertTrue(parsed.apkUrl!!.contains("/v1.3.4/YT-Downloader.apk"))
    }

    @Test
    fun picksFastestMirrorByHeadRtt() = runBlocking {
        val good = ByteArray(4096) { (it % 251).toByte() }
        val goodSha = sha256(good)
        val dir = tempDir("ytd_upd_fast_")
        val mgr = AppUpdateManager(context = null, apkVerifierOverride = {})
        try {
            FixtureServer(Mode.Ok(good, headDelayMs = 260L)).use { pl ->
                FixtureServer(Mode.Ok(good, headDelayMs = 0L)).use { nl ->
                    FixtureServer(Mode.Ok(good)).use { gh ->
                        val res = mgr.downloadApkWithSources(
                            updatesDir = dir,
                            mirrorUrls = listOf(pl.url, nl.url),
                            officialUrl = gh.url,
                            fileName = "YT-Downloader.apk",
                            expectedSize = good.size.toLong(),
                            expectedSha256 = goodSha,
                            probeTimeoutMs = 1500,
                            connectTimeoutMs = 1000,
                            readTimeoutMs = 1000,
                            allowLoopbackHttp = true,
                            onProgress = {},
                        )
                        assertTrue(res.isSuccess)
                        assertEquals(1, nl.getHits.get())
                        assertEquals(0, pl.getHits.get())
                        assertEquals(0, gh.getHits.get())
                    }
                }
            }
            FixtureServer(Mode.Ok(good, headDelayMs = 0L)).use { pl ->
                FixtureServer(Mode.Ok(good, headDelayMs = 260L)).use { nl ->
                    FixtureServer(Mode.Ok(good)).use { gh ->
                        val dir2 = tempDir("ytd_upd_fast_pl_")
                        try {
                            val res = mgr.downloadApkWithSources(
                                updatesDir = dir2,
                                mirrorUrls = listOf(pl.url, nl.url),
                                officialUrl = gh.url,
                                fileName = "YT-Downloader.apk",
                                expectedSize = good.size.toLong(),
                                expectedSha256 = goodSha,
                                probeTimeoutMs = 1500,
                                connectTimeoutMs = 1000,
                                readTimeoutMs = 1000,
                                allowLoopbackHttp = true,
                                onProgress = {},
                            )
                            assertTrue(res.isSuccess)
                            assertEquals(1, pl.getHits.get())
                            assertEquals(0, nl.getHits.get())
                            assertEquals(0, gh.getHits.get())
                        } finally {
                            dir2.deleteRecursively()
                        }
                    }
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fallsBackOn404TimeoutTruncatedWrongSizeAndWrongSha256() = runBlocking {
        val good = ByteArray(4096) { ((it * 7) % 251).toByte() }
        val goodSha = sha256(good)
        val badShaBody = good.copyOf().apply { this[123] = (this[123].toInt() xor 0xFF).toByte() }
        val oversized = ByteArray(good.size + 128) { 'O'.code.toByte() }

        val cases = listOf(
            "404" to Mode.NotFound,
            "timeout" to Mode.Timeout,
            "truncated" to Mode.Truncated(good.size, good.size / 2),
            "wrong_content_length" to Mode.WrongContentLength(good.size + 64, ByteArray(good.size + 64)),
            "wrong_chunked_size" to Mode.Ok(oversized, chunked = true),
            "wrong_sha256" to Mode.Ok(badShaBody),
        )

        val mgr = AppUpdateManager(context = null, apkVerifierOverride = {})
        for ((label, mirrorMode) in cases) {
            val dirOk = tempDir("ytd_fb_ok_${label}_")
            try {
                FixtureServer(mirrorMode).use { mirror ->
                    FixtureServer(Mode.Ok(good)).use { gh ->
                        val res = mgr.downloadApkWithSources(
                            updatesDir = dirOk,
                            mirrorUrls = listOf(mirror.url),
                            officialUrl = gh.url,
                            fileName = "YT-Downloader.apk",
                            expectedSize = good.size.toLong(),
                            expectedSha256 = goodSha,
                            probeTimeoutMs = 500,
                            connectTimeoutMs = 500,
                            readTimeoutMs = 350,
                            allowLoopbackHttp = true,
                            onProgress = {},
                        )
                        assertTrue("Expected GitHub fallback success for $label, got ${res.exceptionOrNull()}", res.isSuccess)
                        assertEquals("Expected GitHub hit for $label", 1, gh.getHits.get())
                        assertEquals(goodSha, sha256(res.getOrThrow().readBytes()))
                    }
                }
            } finally {
                dirOk.deleteRecursively()
            }

            val dirFail = tempDir("ytd_fb_fail_${label}_")
            try {
                FixtureServer(mirrorMode).use { mirror ->
                    FixtureServer(mirrorMode).use { gh ->
                        val res = mgr.downloadApkWithSources(
                            updatesDir = dirFail,
                            mirrorUrls = listOf(mirror.url),
                            officialUrl = gh.url,
                            fileName = "YT-Downloader.apk",
                            expectedSize = good.size.toLong(),
                            expectedSha256 = goodSha,
                            probeTimeoutMs = 500,
                            connectTimeoutMs = 500,
                            readTimeoutMs = 350,
                            allowLoopbackHttp = true,
                            onProgress = {},
                        )
                        assertTrue("Expected failure when all sources fail ($label)", res.isFailure)
                        assertFalse("No APK should remain staged ($label)", File(dirFail, "YT-Downloader.apk").exists())
                    }
                }
            } finally {
                dirFail.deleteRecursively()
            }
        }
    }

    @Test
    fun corruptedCacheAndForeignSignatureBlockInstallation() = runBlocking {
        val good = ByteArray(4096) { ((it * 13) % 251).toByte() }
        val goodSha = sha256(good)
        val tampered = good.copyOf().apply { this[42] = (this[42].toInt() xor 0xAA).toByte() }

        // 1. Corrupted cache is deleted on download refresh and blocked by verifyApkForInstall.
        val dir = tempDir("ytd_cache_bad_")
        val mgrOkSigner = AppUpdateManager(context = null, apkVerifierOverride = {})
        try {
            val cached = File(dir, "YT-Downloader.apk")
            cached.writeBytes(tampered)
            assertFalse(mgrOkSigner.isTrustedCachedApk(cached, good.size.toLong(), goodSha))

            FixtureServer(Mode.NotFound).use { fail ->
                val res = mgrOkSigner.downloadApkWithSources(
                    updatesDir = dir,
                    mirrorUrls = emptyList(),
                    officialUrl = fail.url,
                    fileName = "YT-Downloader.apk",
                    expectedSize = good.size.toLong(),
                    expectedSha256 = goodSha,
                    probeTimeoutMs = 400,
                    connectTimeoutMs = 400,
                    readTimeoutMs = 400,
                    allowLoopbackHttp = true,
                    onProgress = {},
                )
                assertTrue(res.isFailure)
                assertFalse("Corrupted cached APK must be deleted", cached.exists())
            }

            cached.writeBytes(tampered)
            val installErr = runCatching {
                mgrOkSigner.verifyApkForInstall(cached, good.size.toLong(), goodSha)
            }.exceptionOrNull()
            assertNotNull("Corrupted APK must fail install verification", installErr)
            assertFalse("Corrupted APK must be removed after failed install check", cached.exists())
        } finally {
            dir.deleteRecursively()
        }

        // 2. Foreign APK signer blocks both caching/download and install verification.
        val dirSig = tempDir("ytd_sig_bad_")
        val mgrBadSigner = AppUpdateManager(
            context = null,
            apkVerifierOverride = { throw IllegalArgumentException("APK signing certificate mismatch") },
        )
        try {
            FixtureServer(Mode.Ok(good)).use { server ->
                val res = mgrBadSigner.downloadApkWithSources(
                    updatesDir = dirSig,
                    mirrorUrls = listOf(server.url),
                    officialUrl = server.url,
                    fileName = "YT-Downloader.apk",
                    expectedSize = good.size.toLong(),
                    expectedSha256 = goodSha,
                    probeTimeoutMs = 400,
                    connectTimeoutMs = 400,
                    readTimeoutMs = 400,
                    allowLoopbackHttp = true,
                    onProgress = {},
                )
                assertTrue(res.isFailure)
                assertTrue(res.exceptionOrNull()?.message?.contains("signing certificate mismatch") == true)
                assertFalse(File(dirSig, "YT-Downloader.apk").exists())
            }

            val apkFile = File(dirSig, "foreign.apk").apply { writeBytes(good) }
            val err = runCatching {
                mgrBadSigner.verifyApkForInstall(apkFile, good.size.toLong(), goodSha)
            }.exceptionOrNull()
            assertNotNull(err)
            assertTrue(err!!.message!!.contains("signing certificate mismatch"))
            assertFalse("Foreign-signed APK must be deleted", apkFile.exists())
        } finally {
            dirSig.deleteRecursively()
        }
    }
}
