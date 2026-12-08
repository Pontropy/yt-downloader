package com.pontropy.ytplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V05FeaturesTest {

    @Test
    fun canonicalMediaKeyNormalizesUrlsIdenticallyToDesktop() {
        assertEquals(
            "yt:dQw4w9WgXcQ",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://www.youtube.com/watch?v=dQw4w9WgXcQ&pp=ygUQ"),
        )
        assertEquals(
            "yt:dQw4w9WgXcQ",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD123"),
        )
        assertEquals(
            "yt:dQw4w9WgXcQ",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://youtu.be/dQw4w9WgXcQ?si=xyz"),
        )
        assertEquals(
            "yt:dQw4w9WgXcQ",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://www.youtube.com/shorts/dQw4w9WgXcQ"),
        )
        assertEquals(
            "sp:track:4cOdK2wGLETKBW3PvgPWqT",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://open.spotify.com/intl-ru/track/4cOdK2wGLETKBW3PvgPWqT?si=1"),
        )
        assertEquals(
            "sc:artist/track-one",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://soundcloud.com/Artist/Track-One?in=set"),
        )
    }

    @Test
    fun parseLrcHandlesMultiTimestampsOffsetAndQueryCleanup() {
        val raw = """
            [ar:Artist]
            [offset:500]
            [00:10.50][00:30.00]Chorus
            [00:01.20]First line
        """.trimIndent()
        val lines = LyricsClient.parseLrc(raw)
        assertEquals(3, lines.size)
        assertEquals(700L, lines[0].timeMs)
        assertEquals("First line", lines[0].text)
        assertEquals(10_000L, lines[1].timeMs)
        assertEquals("Chorus", lines[1].text)
        assertEquals(29_500L, lines[2].timeMs)

        val cues = LyricsClient.toSubtitleCues(lines)
        assertEquals(3, cues.size)
        assertEquals(9_999L, cues[0].endMs)

        val (t, a) = LyricsClient.normalizeTrackQuery("Daft Punk - Harder Better (feat. Guest) [HD]", "Локальная медиатека")
        assertEquals("Harder Better", t)
        assertEquals("Daft Punk", a)
    }

    @Test
    fun lanSyncTargetParserHandlesQrUriAndManualHost() {
        val qr = LanSyncClient.parseTarget("ytdl-sync://192.168.1.55:51234?token=654321&name=MyPC")
        assertNotNull(qr)
        assertEquals("http://192.168.1.55:51234", qr!!.baseUrl)
        assertEquals("654321", qr.token)
        assertEquals("MyPC", qr.hostLabel)

        val manual = LanSyncClient.parseTarget("10.0.2.2:51234", "112233")
        assertNotNull(manual)
        assertEquals("http://10.0.2.2:51234", manual!!.baseUrl)
        assertEquals("112233", manual.token)

        assertNull(LanSyncClient.parseTarget("10.0.2.2:51234", ""))
    }

    @Test
    fun portableProfileBackupRoundtripMatchesDesktopSchema() {
        val backup = PortableProfileBackup(
            sourcePlatform = "desktop",
            theme = "nothing-os",
            skipDuplicates = true,
            autoFetchLyrics = true,
            subscribedChannels = listOf(
                PortableSubscribedChannel(channelId = "UC1", title = "Demo Channel", autoDownload = true)
            ),
            playlists = listOf(
                PortablePlaylistBackup(id = "pl1", name = "Gym", trackFilenames = listOf("a.mp3"))
            ),
            downloadHistory = listOf(
                DownloadHistoryEntry(
                    id = "h1",
                    mediaKey = "yt:dQw4w9WgXcQ",
                    url = "https://youtu.be/dQw4w9WgXcQ",
                    title = "Track",
                    section = "music",
                    quality = "audio_mp3",
                )
            ),
        )
        val encoded = ProfileBackupManager.encodeBackup(backup)
        assertTrue(encoded.contains("\"skip_duplicates\""))
        assertTrue(encoded.contains("\"subscribed_channels\""))
        assertTrue(encoded.contains("\"download_history\""))
        val decoded = ProfileBackupManager.decodeBackup(encoded)
        assertEquals("UC1", decoded.subscribedChannels[0].channelId)
        assertEquals("Gym", decoded.playlists[0].name)
        assertEquals("yt:dQw4w9WgXcQ", decoded.downloadHistory[0].mediaKey)
    }
}
