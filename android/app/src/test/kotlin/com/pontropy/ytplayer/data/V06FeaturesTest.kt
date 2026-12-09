package com.pontropy.ytplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class V06FeaturesTest {

    @Test
    fun parsesYtMusicRadioJsonAndExtractsVideoId() {
        assertEquals(
            "dQw4w9WgXcQ",
            MetadataJsonParser.extractYouTubeVideoId("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ"),
        )
        assertEquals(
            "abcDEF12345",
            MetadataJsonParser.extractYouTubeVideoId("https://youtu.be/abcDEF12345"),
        )

        val rawNextJson = """
            {
              "contents": {
                "singleColumnMusicWatchNextResultsRenderer": {
                  "tabbedRenderer": {
                    "watchNextTabbedResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "musicQueueRenderer": {
                              "content": {
                                "playlistPanelRenderer": {
                                  "contents": [
                                    {
                                      "playlistPanelVideoRenderer": {
                                        "videoId": "seed1111111",
                                        "title": {"runs": [{"text": "Seed Track"}]},
                                        "longBylineText": {"runs": [{"text": "Artist A • Album X • 2024"}]},
                                        "lengthText": {"runs": [{"text": "2:30"}]}
                                      }
                                    },
                                    {
                                      "playlistPanelVideoRenderer": {
                                        "videoId": "wave2222222",
                                        "title": {"runs": [{"text": "Midnight Wave"}]},
                                        "longBylineText": {"runs": [{"text": "Artist B • Neon LP • 2025"}]},
                                        "lengthText": {"runs": [{"text": "3:15"}]}
                                      }
                                    }
                                  ]
                                }
                              }
                            }
                          }
                        }
                      }]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val items = MetadataJsonParser.parseYtMusicRadioJson(rawNextJson, excludeVideoId = "seed1111111", limit = 10)
        assertEquals(1, items.size)
        assertEquals("wave2222222", items[0].id)
        assertEquals("Midnight Wave", items[0].title)
        assertEquals("Artist B", items[0].artist)
        assertEquals("Neon LP", items[0].album)
        assertEquals(195, items[0].durationSeconds)
    }

    @Test
    fun formatLrcTimestampAndSaveLocalLrcRoundtrip() {
        assertEquals("[01:05.25]", LyricsClient.formatLrcTimestamp(65_250L))
        assertEquals("[00:00.00]", LyricsClient.formatLrcTimestamp(-5L))

        val dir = createTempDirectory("yt_lrc_test").toFile()
        try {
            val mp3 = File(dir, "Song.mp3").apply { writeText("audio") }
            val saved = LyricsClient.saveLocalLrc(mp3, "[00:01.00] First\n[00:05.50] Second\n")
            assertTrue(saved.isFile)
            assertEquals("Song.lrc", saved.name)
            val parsed = LyricsClient.parseLrc(saved.readText())
            assertEquals(2, parsed.size)
            assertEquals(1000L, parsed[0].timeMs)
            assertEquals("Second", parsed[1].text)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun smartFolderSanitizationBuildsCleanArtistAlbumPath() {
        val root = File("/tmp/music")
        val target = MediaLibraryRepository.smartMusicTargetDir(root, "Artist: X / Y?", "")
        assertEquals("Artist_ X _ Y_", target.parentFile?.name)
        assertEquals("Синглы", target.name)
    }

    @Test
    fun profileBackupRoundtripIncludesV06SettingsAndBackwardCompat() {
        val v06Backup = PortableProfileBackup(
            crossfadeSeconds = 4,
            autoMixWave = false,
            smartFolders = true,
            clipboardWatch = true,
        )
        val encoded = ProfileBackupManager.encodeBackup(v06Backup)
        val decoded = ProfileBackupManager.decodeBackup(encoded)
        assertEquals(4, decoded.crossfadeSeconds)
        assertEquals(false, decoded.autoMixWave)
        assertEquals(true, decoded.smartFolders)
        assertEquals(true, decoded.clipboardWatch)

        val legacyDecoded = ProfileBackupManager.decodeBackup("""{"theme":"nothing-os"}""")
        assertEquals(0, legacyDecoded.crossfadeSeconds)
        assertEquals(true, legacyDecoded.autoMixWave)
        assertEquals(false, legacyDecoded.smartFolders)
        assertEquals(true, legacyDecoded.clipboardWatch)
    }

    @Test
    fun lanServerDetectsLocalAddressesWithoutThrowing() {
        val ips = LanSyncServer.detectLanIpv4Addresses()
        assertTrue(ips.all { it.contains('.') && !it.startsWith("127.") })
    }
}
