package com.pontropy.ytplayer.data

import org.junit.Assert.*
import org.junit.Test

class UpdateMirrorMetadataTest {
    @Test
    fun officialAssetDigestAndOriginalTagArePreserved() {
        val hash = "a".repeat(64)
        val info = VersionComparator.parseGitHubReleaseJson("""
            {"tag_name":"v9.0.0","name":"Android v2.1.0","assets":[{
              "name":"YT-Downloader.apk","browser_download_url":"https://github.com/Pontropy/yt-downloader/releases/download/v9.0.0/YT-Downloader.apk",
              "size":12345,"digest":"sha256:$hash"
            }]}
        """.trimIndent(), "2.0.0")!!
        assertEquals("v2.1.0", info.tagName)
        assertTrue(info.apkUrl!!.contains("/v9.0.0/"))
        assertEquals(12345L, info.apkSizeBytes)
        assertEquals(hash, info.apkSha256)
    }

    @Test
    fun malformedDigestDoesNotAuthorizeMirrors() {
        val info = VersionComparator.parseGitHubReleaseJson("""
            {"tag_name":"v2.0.0","assets":[{"name":"YT-Downloader.apk","digest":"sha256:wrong"}]}
        """.trimIndent(), "1.0.0")!!
        assertNull(info.apkSha256)
    }
}
