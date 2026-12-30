package com.pontropy.ytplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V07FeaturesTest {

    @Test
    fun cleansPotokJunkArtistsAndScoresCandidates() {
        val cleanedLocal = YoutubeApiClient.cleanPotokSeedQuery(
            artist = "Локальная медиатека",
            title = "Мой Трек (Official Music Video) [dQw4w9WgXcQ] feat. Guest",
        )
        assertEquals("Мой Трек", cleanedLocal)

        val cleanedWithArtist = YoutubeApiClient.cleanPotokSeedQuery(
            artist = "Scriptonite",
            title = "Polozhenie [Official Audio]",
        )
        assertEquals("Scriptonite Polozhenie", cleanedWithArtist)

        val candidates = listOf(
            SearchResultEntry(
                id = "mix999",
                url = "https://youtube.com/watch?v=mix999",
                title = "Scriptonite Polozhenie 1 Hour Mix",
                artist = "Mix Channel",
                durationSeconds = 3600,
                isMusic = false,
                source = MediaPlatform.YOUTUBE,
            ),
            SearchResultEntry(
                id = "ytm123",
                url = "https://music.youtube.com/watch?v=ytm123",
                title = "Polozhenie",
                artist = "Scriptonite",
                durationSeconds = 215,
                isMusic = true,
                source = MediaPlatform.YOUTUBE_MUSIC,
            ),
        )
        val best = YoutubeApiClient.pickBestPotokCandidate(candidates, "Scriptonite Polozhenie")
        assertNotNull(best)
        assertEquals("ytm123", best?.id)
    }

    @Test
    fun parsesNetscapeCookiesHeaderForYouTubeDomains() {
        val sample = """
            # Netscape HTTP Cookie File
            .youtube.com	TRUE	/	TRUE	1800000000	SID	abc123
            #HttpOnly_.google.com	TRUE	/	TRUE	1800000000	SAPISID	xyz789
            .example.com	TRUE	/	FALSE	1800000000	OTHER	ignored
            music.youtube.com	FALSE	/	TRUE	1800000000	VISITOR_INFO1_LIVE	vinfo42
        """.trimIndent()
        val header = CookiesParser.parseNetscapeCookiesHeader(sample)
        assertTrue(header.contains("SID=abc123"))
        assertTrue(header.contains("SAPISID=xyz789"))
        assertTrue(header.contains("VISITOR_INFO1_LIVE=vinfo42"))
        assertFalse(header.contains("ignored"))
    }

    @Test
    fun buildsSponsorBlockCategoriesChaptersAndPoTokenArgs() {
        val args = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.VIDEO_1080P,
            audioCode = "ru",
            downloadSubtitles = false,
            sponsorBlockRemoveSponsor = true,
            sponsorBlockCategories = listOf("sponsor", "INVALID_CAT", "intro", "music_offtopic"),
            embedChapters = true,
            splitChapters = true,
            poToken = "web.gvs+token123",
        )
        assertTrue(args.any { it.first == "--sponsorblock-remove" && it.second == "sponsor,intro,music_offtopic" })
        assertTrue(args.any { it.first == "--embed-chapters" })
        assertTrue(args.any { it.first == "--split-chapters" })
        assertTrue(args.any { it.first == "--extractor-args" && it.second == "youtube:po_token=web.gvs+token123" })
    }

    @Test
    fun audioCodeForRespectsMusicAudioCodeAndVideoAudioCode() {
        val settings = AppSettings(
            videoAudioCode = "ru",
            musicAudioCode = "en",
        )
        assertEquals("ru", settings.audioCodeFor(QualityPreset.VIDEO_1080P))
        assertEquals("en", settings.audioCodeFor(QualityPreset.AUDIO_MP3))
    }

    @Test
    fun portableProfileBackupRoundtripsV07Fields() {
        val orig = PortableProfileBackup(
            schemaVersion = 1,
            sourcePlatform = "android",
            normalizeVolume = true,
            sponsorBlockCategories = listOf("sponsor", "outro"),
            embedChapters = true,
            splitChapters = true,
            poToken = "tok-xyz",
            customEqPresets = listOf(CustomEqPreset("id1", "Club", listOf(200, 100, 0, 100, 300), 400)),
            onlineFavorites = listOf(OnlineTrackBookmark("tr1", "https://music.youtube.com/watch?v=abc", "Song", "Artist", isFavorite = true)),
            savedLanPeers = listOf(SavedLanPeer("192.168.1.50", 48123, "MyPC")),
        )
        val encoded = ProfileBackupManager.encodeBackup(orig)
        val decoded = ProfileBackupManager.decodeBackup(encoded)
        assertTrue(decoded.normalizeVolume)
        assertEquals(listOf("sponsor", "outro"), decoded.sponsorBlockCategories)
        assertTrue(decoded.embedChapters)
        assertTrue(decoded.splitChapters)
        assertEquals("tok-xyz", decoded.poToken)
        assertEquals(1, decoded.customEqPresets.size)
        assertEquals("Club", decoded.customEqPresets.first().name)
        assertEquals(1, decoded.onlineFavorites.size)
        assertEquals("192.168.1.50", decoded.savedLanPeers.first().ip)
    }

    @Test
    fun buildsSponsorBlockDisabledOnAudioExcludesFlag() {
        val args = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.AUDIO_MP3,
            audioCode = "ru",
            downloadSubtitles = false,
            sponsorBlockRemoveSponsor = false,
            sponsorBlockCategories = listOf("sponsor", "music_offtopic"),
            embedChapters = false,
            splitChapters = false,
            poToken = "",
        )
        assertFalse(args.any { it.first == "--sponsorblock-remove" })
    }

    @Test
    fun cookiesParserBlocksLookalikeDomainsAndExpiredCookies() {
        val sample = """
            notyoutube.com	TRUE	/	TRUE	1800000000	SPOOF1	bad
            evilfakegoogle.com	TRUE	/	TRUE	1800000000	SPOOF2	bad
            .youtube.com	TRUE	/	TRUE	1000	EXPIRED_SID	old
            #httponly_.youtube.com	TRUE	/	TRUE	1800000000	SID	valid123
            music.youtube.com	FALSE	/	TRUE	1800000000	EMPTY_VAL	
        """.trimIndent()
        val header = CookiesParser.parseNetscapeCookiesHeader(sample)
        assertTrue(header.contains("SID=valid123"))
        assertFalse(header.contains("SPOOF1"))
        assertFalse(header.contains("SPOOF2"))
        assertFalse(header.contains("EXPIRED_SID"))
        assertFalse(header.contains("EMPTY_VAL"))
    }

    @Test
    fun subtitleParserSortsOutOfOrderCuesAndStripsAssTags() {
        val srt = """
            2
            00:00:08,000 --> 00:00:10,500
            <b>Second line</b>

            1
            00:00:02,000 --> 00:00:04,000
            {\an8}First line
        """.trimIndent()
        val cues = SubtitleParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals("First line", cues[0].text)
        assertEquals(2_000L, cues[0].startMs)
        assertEquals("Second line", cues[1].text)
        assertEquals(8_000L, cues[1].startMs)
    }

    @Test
    fun lyricsClientReadLocalLrcIgnoresMetadataOnlyFile() {
        val tmpDir = kotlin.io.path.createTempDirectory("lrc_meta_test").toFile()
        try {
            val audio = File(tmpDir, "demo.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val lrc = File(tmpDir, "demo.lrc").apply {
                writeText("[ti:Demo Title]\n[ar:Demo Artist]\n[al:Album]\n", Charsets.UTF_8)
            }
            assertTrue(lrc.isFile)
            assertNull(LyricsClient.readLocalLrc(audio, "Demo Title", "Demo Artist"))
            lrc.writeText("[00:05.00]Hello line\n[00:10.00]World line\n", Charsets.UTF_8)
            val parsed = LyricsClient.readLocalLrc(audio, "Demo Title", "Demo Artist")
            assertNotNull(parsed)
            assertTrue(parsed!!.synced)
            assertEquals(2, parsed.lines.size)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun profileBackupDecodesDesktopNullFieldsGracefully() {
        val raw = """
            {
              "schema_version": 1,
              "source_platform": "desktop",
              "sponsorblock_categories": null,
              "po_token": null,
              "custom_eq_presets": null,
              "online_favorites": null,
              "saved_lan_peers": null,
              "play_stats": null
            }
        """.trimIndent()
        val decoded = ProfileBackupManager.decodeBackup(raw)
        assertEquals("desktop", decoded.sourcePlatform)
        assertNotNull(decoded.sponsorBlockCategories)
        assertEquals("", decoded.poToken)
        assertTrue(decoded.customEqPresets.isEmpty())
        assertTrue(decoded.playStats.isEmpty())
    }

    @Test
    fun lanSyncClientParsesQrAndManualTargets() {
        val qr = LanSyncClient.parseTarget("ytdl-sync://192.168.1.10:54321?token=123456&name=PC")
        assertNotNull(qr)
        assertEquals("http://192.168.1.10:54321", qr?.baseUrl)
        assertEquals("123456", qr?.token)
        assertEquals("PC", qr?.hostLabel)

        val manual = LanSyncClient.parseTarget("192.168.1.10:54321", fallbackPin = "654321")
        assertNotNull(manual)
        assertEquals("http://192.168.1.10:54321", manual?.baseUrl)
        assertEquals("654321", manual?.token)

        assertNull(LanSyncClient.parseTarget("192.168.1.10:54321", fallbackPin = ""))
    }

    @Test
    fun cleanPotokSeedQueryPreservesNonIdBracketsAndMatchesWholeWord() {
        val acoustic = YoutubeApiClient.cleanPotokSeedQuery(
            artist = "Artist",
            title = "Song [Acoustic] [dQw4w9WgXcQ] [feat. Friend]",
        )
        assertTrue(acoustic.contains("[Acoustic]"))
        assertFalse(acoustic.contains("dQw4w9WgXcQ"))
        assertFalse(acoustic.contains("feat."))

        val wrongMix = SearchResultEntry(
            id = "mix1",
            url = "https://youtube.com/watch?v=mix1",
            title = "Track Remix",
            artist = "Unknown",
            durationSeconds = 200,
            isMusic = true,
            source = MediaPlatform.YOUTUBE_MUSIC,
        )
        val exactSong = SearchResultEntry(
            id = "ok1",
            url = "https://music.youtube.com/watch?v=ok1",
            title = "Mi Amor",
            artist = "Artist",
            durationSeconds = 200,
            isMusic = true,
            source = MediaPlatform.YOUTUBE_MUSIC,
        )
        val chosen = YoutubeApiClient.pickBestPotokCandidate(listOf(wrongMix, exactSong), "Artist Mi Amor")
        assertEquals("ok1", chosen?.id)
    }

    @Test
    fun parsesUnifiedGitHubReleaseJsonForAndroidUpdate() {
        val rawJson = """
            {
              "tag_name": "v1.3.0",
              "name": "YT Downloader — Desktop v1.3.0 & Android v0.7.0",
              "body": "Поток (Beta) and Cover LAN sync",
              "html_url": "https://github.com/Pontropy/yt-downloader/releases/tag/v1.3.0",
              "assets": [
                {
                  "name": "YT.Downloader.exe",
                  "browser_download_url": "https://example.com/YT.Downloader.exe",
                  "size": 104857600
                },
                {
                  "name": "YT-Downloader.apk",
                  "browser_download_url": "https://example.com/YT-Downloader.apk",
                  "size": 218000000
                }
              ]
            }
        """.trimIndent()
        val newer = VersionComparator.parseGitHubReleaseJson(rawJson, currentVersion = "0.6.0")
        assertNotNull(newer)
        assertEquals("v0.7.0", newer?.tagName)
        assertEquals("YT-Downloader.apk", newer?.apkName)
        assertEquals("https://example.com/YT-Downloader.apk", newer?.apkUrl)
        assertEquals(218000000L, newer?.apkSizeBytes)
        assertTrue(newer?.isNewerThanCurrent == true)

        val same = VersionComparator.parseGitHubReleaseJson(rawJson, currentVersion = "0.7.0")
        assertNotNull(same)
        assertFalse(same?.isNewerThanCurrent == true)
    }

    @Test
    fun buildsFlacAudioFlagsWithoutSubsAndFiltersMusicOfftopicSponsorBlock() {
        val withoutOfftopic = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.AUDIO_FLAC,
            audioCode = "en",
            downloadSubtitles = true,
            sponsorBlockRemoveSponsor = true,
            sponsorBlockCategories = listOf("sponsor", "intro"),
            embedChapters = true,
            splitChapters = false,
            poToken = "",
        )
        assertTrue(withoutOfftopic.any { it.first == "--audio-format" && it.second == "flac" })
        assertFalse(withoutOfftopic.any { it.first == "--write-subs" })
        assertFalse(withoutOfftopic.any { it.first == "--sponsorblock-remove" })
        assertTrue(withoutOfftopic.any { it.first == "--embed-chapters" })

        val withOfftopic = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.AUDIO_FLAC,
            audioCode = "ru",
            downloadSubtitles = true,
            sponsorBlockRemoveSponsor = true,
            sponsorBlockCategories = listOf("sponsor", "music_offtopic", "outro"),
            embedChapters = false,
            splitChapters = false,
            poToken = "",
        )
        assertTrue(withOfftopic.any { it.first == "--sponsorblock-remove" && it.second == "music_offtopic" })
    }

    @Test
    fun canonicalMediaKeyNormalizesYoutubeAndSpotifyUrls() {
        assertEquals(
            "yt:dQw4w9WgXcQ",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://youtu.be/dQw4w9WgXcQ?t=42", null, null),
        )
        assertEquals(
            "yt:jNQXAC9IVRw",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://music.youtube.com/watch?v=jNQXAC9IVRw&list=RD123", null, null),
        )
        assertEquals(
            "sp:track:4uLU6hMCjMI75M1A2tKUQC",
            MediaKeyNormalizer.extractCanonicalMediaKey("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC?si=abc", null, null),
        )
    }

    @Test
    fun buildBackupCollectsSettingsPlaylistsFavoritesAndHistory() {
        val settings = AppSettings(
            themeMode = AppThemeMode.CRIMSON_BLACK,
            crossfadeSeconds = 4,
            subscribedChannels = listOf(SubscribedChannel("UC_1", "Chan", "@chan", autoDownloadNew = true)),
        )
        val entries = listOf(
            MediaEntry(
                id = "e1",
                title = "Track One",
                artist = "Artist",
                sourceUrl = "https://youtu.be/dQw4w9WgXcQ",
                filePath = "/storage/Music/track1.mp3",
                fileName = "track1.mp3",
                qualityLabel = "MP3",
                audioLabel = "orig",
                isAudioOnly = true,
                fileSizeBytes = 1234L,
                createdAtMillis = 1000L,
                isFavorite = true,
            )
        )
        val playlists = listOf(UserPlaylist("pl1", "Driving", listOf("e1"), 1000L))
        val history = listOf(
            DownloadHistoryEntry("h1", "yt:dQw4w9WgXcQ", "https://youtu.be/dQw4w9WgXcQ", "Track One")
        )
        val backup = ProfileBackupManager.buildBackup(settings, entries, playlists, history)
        val decoded = ProfileBackupManager.decodeBackup(ProfileBackupManager.encodeBackup(backup))
        assertEquals("crimson-black", decoded.theme)
        assertEquals(4, decoded.crossfadeSeconds)
        assertEquals(1, decoded.subscribedChannels.size)
        assertEquals(listOf("track1.mp3"), decoded.favoriteFilenames)
        assertEquals(listOf("track1.mp3"), decoded.playlists.first().trackFilenames)
        assertEquals(1, decoded.downloadHistory.size)
    }

    @Test
    fun potokSeedCleanerHandlesUnknownArtistAndAvoidsKaraokeCover() {
        val cleaned = YoutubeApiClient.cleanPotokSeedQuery(
            artist = "Unknown Artist",
            title = "Starboy (2024 Remaster) [Official Video] [prod. Daft Punk]",
        )
        assertFalse(cleaned.contains("Unknown", ignoreCase = true))
        assertFalse(cleaned.contains("Official Video", ignoreCase = true))
        assertTrue(cleaned.contains("Starboy"))

        val karaoke = SearchResultEntry(
            id = "k1",
            url = "https://youtube.com/watch?v=k1",
            title = "Starboy (Karaoke Version)",
            artist = "Karaoke Studio",
            durationSeconds = 230,
            isMusic = false,
            source = MediaPlatform.YOUTUBE,
        )
        val orig = SearchResultEntry(
            id = "o1",
            url = "https://music.youtube.com/watch?v=o1",
            title = "Starboy",
            artist = "The Weeknd",
            durationSeconds = 230,
            isMusic = true,
            source = MediaPlatform.YOUTUBE_MUSIC,
        )
        val picked = YoutubeApiClient.pickBestPotokCandidate(listOf(karaoke, orig), "The Weeknd Starboy")
        assertEquals("o1", picked?.id)
    }

    @Test
    fun parseHttpRangeHeaderRejectsInvertedAndOutOfBoundsRanges() {
        assertNull(parseHttpRangeHeader("bytes=200-100", 1000L))
        assertNull(parseHttpRangeHeader("bytes=1000-1050", 1000L))
        assertNull(parseHttpRangeHeader("bytes=-10-50", 1000L))
        assertEquals(100L..199L, parseHttpRangeHeader("bytes=100-199", 1000L))
        assertEquals(500L..999L, parseHttpRangeHeader("bytes=500-", 1000L))
        assertEquals(0L..999L, parseHttpRangeHeader("bytes=0-5000", 1000L))
    }

    @Test
    fun lanSyncClientHandlesMalformedPercentEncodingGracefully() {
        val parsed = LanSyncClient.parseTarget("ytdl-sync://192.168.1.25:5000?token=999999&name=%ZZbad")
        assertNull(parsed)
    }

    @Test
    fun paginateLibraryItemsSlicesSafely() {
        val items = (0 until 25).toList()
        assertEquals(listOf(0, 1, 2, 3, 4), com.pontropy.ytplayer.player.paginateLibraryItems(items, 0, 5))
        assertEquals(listOf(20, 21, 22, 23, 24), com.pontropy.ytplayer.player.paginateLibraryItems(items, 4, 5))
        assertTrue(com.pontropy.ytplayer.player.paginateLibraryItems(items, 10, 5).isEmpty())
    }

    @Test
    fun spotifyApiClientParsesArtistUrlAndUri() {
        val fromUrl = SpotifyApiClient.parseSpotifyTarget("https://open.spotify.com/intl-ru/artist/1Xyo4u8uXC1ZmMpatF05PJ?si=abc")
        assertNotNull(fromUrl)
        assertEquals("artist", fromUrl?.kind)
        assertEquals("1Xyo4u8uXC1ZmMpatF05PJ", fromUrl?.id)

        val fromUri = SpotifyApiClient.parseSpotifyTarget("spotify:artist:3TVXtAsR1Inumwj472S9r4")
        assertNotNull(fromUri)
        assertEquals("artist", fromUri?.kind)
        assertEquals("3TVXtAsR1Inumwj472S9r4", fromUri?.id)
    }

    @Test
    fun versionComparatorHandlesJsonNullFieldsAndPrefersReleaseApk() {
        val raw = """
            {
              "tag_name": "v1.3.2",
              "name": null,
              "body": null,
              "html_url": null,
              "assets": [
                {
                  "name": "app-debug.apk",
                  "browser_download_url": "https://example.com/app-debug.apk",
                  "size": 100
                },
                {
                  "name": "YT-Downloader.apk",
                  "browser_download_url": "https://example.com/YT-Downloader.apk",
                  "size": 200
                }
              ]
            }
        """.trimIndent()
        val parsed = VersionComparator.parseGitHubReleaseJson(raw, currentVersion = "0.7.1")
        assertNotNull(parsed)
        assertEquals("", parsed?.tagName)
        assertEquals("v1.3.2", parsed?.releaseName)
        assertEquals("", parsed?.notes)
        assertEquals("YT-Downloader.apk", parsed?.apkName)
        assertEquals("https://example.com/YT-Downloader.apk", parsed?.apkUrl)
        assertEquals(200L, parsed?.apkSizeBytes)
        assertTrue("Desktop tag alone cannot trigger an Android update", parsed?.isNewerThanCurrent == false)
    }

    @Test
    fun metadataJsonParserSurvivesJsonNullThumbnailAndMetadataFields() {
        val raw = """
            {
              "contents": [
                {
                  "lockupViewModel": {
                    "contentId": "dQw4w9WgXcQ",
                    "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                    "contentImage": null,
                    "metadata": {
                      "lockupMetadataViewModel": {
                        "title": { "content": "Test Video Title" },
                        "metadata": {
                          "contentMetadataViewModel": {
                            "metadataRows": [
                              {
                                "isSpacerRow": false,
                                "lockupContentMetadataRowExtension": null,
                                "metadataParts": [
                                  {
                                    "text": { "content": "Test Channel" },
                                    "avatarStack": null,
                                    "leadingIcon": null
                                  }
                                ]
                              }
                            ]
                          }
                        }
                      }
                    }
                  }
                },
                {
                  "videoRenderer": {
                    "videoId": "9bZkp7q19f0",
                    "title": { "runs": [ { "text": "Legacy Video" } ] },
                    "thumbnail": null
                  }
                }
              ]
            }
        """.trimIndent()
        val page = MetadataJsonParser.parseYoutubeSearchPayloadJson(raw)
        assertEquals(2, page.videos.size)
        assertEquals("dQw4w9WgXcQ", page.videos[0].id)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", page.videos[0].thumbnailUrl)
        assertEquals("9bZkp7q19f0", page.videos[1].id)
        assertEquals("https://i.ytimg.com/vi/9bZkp7q19f0/hqdefault.jpg", page.videos[1].thumbnailUrl)
    }

    @Test
    fun fallbackClientRetryAppliesOnlyForYouTubeBotErrorsWithoutPoToken() {
        assertTrue(
            MetadataJsonParser.shouldRetryYouTubeFallbackClient(
                url = "https://music.youtube.com/watch?v=lYBUbBu4W08",
                poToken = "",
                errorMessage = "ERROR: [youtube] lYBUbBu4W08: Sign in to confirm you're not a bot.",
            ),
        )
        assertFalse(
            MetadataJsonParser.shouldRetryYouTubeFallbackClient(
                url = "https://music.youtube.com/watch?v=lYBUbBu4W08",
                poToken = "web.gvs+token",
                errorMessage = "Sign in to confirm you're not a bot",
            ),
        )
        assertFalse(
            MetadataJsonParser.shouldRetryYouTubeFallbackClient(
                url = "https://soundcloud.com/artist/track",
                poToken = "",
                errorMessage = "HTTP Error 403",
            ),
        )
    }

    @Test
    fun mimeTypeForExtensionCoversAllAudioAndVideoFormats() {
        assertEquals("audio/mpeg", MediaLibraryRepository.mimeTypeForExtension("mp3"))
        assertEquals("audio/flac", MediaLibraryRepository.mimeTypeForExtension("FLAC"))
        assertEquals("audio/mp4", MediaLibraryRepository.mimeTypeForExtension("m4a"))
        assertEquals("audio/aac", MediaLibraryRepository.mimeTypeForExtension("aac"))
        assertEquals("audio/ogg", MediaLibraryRepository.mimeTypeForExtension("ogg"))
        assertEquals("audio/ogg", MediaLibraryRepository.mimeTypeForExtension("opus"))
        assertEquals("audio/wav", MediaLibraryRepository.mimeTypeForExtension("wav"))
        assertEquals("video/mp4", MediaLibraryRepository.mimeTypeForExtension("mp4"))
        assertEquals("video/x-matroska", MediaLibraryRepository.mimeTypeForExtension("mkv"))
        assertEquals("video/webm", MediaLibraryRepository.mimeTypeForExtension("webm"))
        assertEquals("video/quicktime", MediaLibraryRepository.mimeTypeForExtension("mov"))
        assertEquals("application/octet-stream", MediaLibraryRepository.mimeTypeForExtension("bin"))
    }

    @Test
    fun parseDirectStreamBundlePreservesSafeHeadersAndSkipsHopByHop() {
        val raw = """
            {
              "url": "https://cdn.example.com/media.m4a",
              "http_headers": {
                "User-Agent": "TestUA/1.0",
                "Referer": "https://example.com/watch?v=1",
                "Cookie": "SID=abc",
                "Host": "evil.override",
                "Accept-Encoding": "gzip",
                "Range": "bytes=0-10"
              }
            }
        """.trimIndent()
        val bundle = MetadataJsonParser.parseDirectStreamBundle(raw, isAudioOnly = true)
        assertNotNull(bundle)
        assertEquals("TestUA/1.0", bundle!!.userAgent)
        assertEquals("https://example.com/watch?v=1", bundle.headers["Referer"])
        assertEquals("SID=abc", bundle.headers["Cookie"])
        assertFalse("Host" in bundle.headers)
        assertFalse("Accept-Encoding" in bundle.headers)
        assertFalse("Range" in bundle.headers)
    }

    @Test
    fun authenticatedYouTubeCookieCheckRejectsVisitorOnlyAndAcceptsSessionCookies() {
        assertFalse(com.pontropy.ytplayer.ui.settings.hasAuthenticatedYouTubeCookie(""))
        assertFalse(
            com.pontropy.ytplayer.ui.settings.hasAuthenticatedYouTubeCookie(
                "VISITOR_INFO1_LIVE=xyz; YSC=abc; NID=123",
            ),
        )
        assertTrue(
            com.pontropy.ytplayer.ui.settings.hasAuthenticatedYouTubeCookie(
                "VISITOR_INFO1_LIVE=xyz; SAPISID=hashval/123; SID=sidval",
            ),
        )
        assertTrue(
            com.pontropy.ytplayer.ui.settings.hasAuthenticatedYouTubeCookie(
                "LOGIN_INFO=AFmmF2swRQIhAL",
            ),
        )
    }

    @Test
    fun parseHttpRangeAndPaginationHandleEdgeCasesCleanly() {
        assertEquals(0L..99L, parseHttpRangeHeader("bytes=0-", 100L))
        assertEquals(10L..99L, parseHttpRangeHeader("bytes=10-999", 100L))
        assertNull(parseHttpRangeHeader("bytes=100-", 100L))
        assertNull(parseHttpRangeHeader("bytes=50-10", 100L))
        assertNull(parseHttpRangeHeader("bytes=0-10", 0L))
        assertNull(parseHttpRangeHeader("bytes=0-10, 20-30", 100L))
        assertNull(parseHttpRangeHeader("bytes=10-abc", 100L))
        assertNull(parseHttpRangeHeader("bytes=abc-10", 100L))

        val items = listOf("a", "b", "c", "d", "e")
        assertEquals(listOf("a", "b"), com.pontropy.ytplayer.player.paginateLibraryItems(items, 0, 2))
        assertEquals(listOf("c", "d"), com.pontropy.ytplayer.player.paginateLibraryItems(items, 1, 2))
        assertEquals(listOf("e"), com.pontropy.ytplayer.player.paginateLibraryItems(items, 2, 2))
        assertEquals(emptyList<String>(), com.pontropy.ytplayer.player.paginateLibraryItems(items, 5, 2))
    }

    @Test
    fun musicParsersIgnoreRussianTypeBadgesSongAndVideo() {
        val artistBrowseJson = """
            {
              "header": {"musicImmersiveHeaderRenderer": {"title": {"runs": [{"text": "Miyagi"}]}}},
              "contents": {
                "musicShelfRenderer": {
                  "title": {"runs": [{"text": "Топ песен"}]},
                  "contents": [{
                    "musicResponsiveListItemRenderer": {
                      "playlistItemData": {"videoId": "kx_3XFLkJn0"},
                      "flexColumns": [
                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Дом"}]}}},
                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Песня • Miyagi • 43 млн прослушиваний • 3:25"}]}}}
                      ]
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val parsedBrowse = MusicDiscoveryClient.parseArtistBrowseJson(
            artistBrowseJson,
            MusicArtistSummary(id = "UC123", name = "Miyagi"),
        )
        assertEquals(1, parsedBrowse.profile.popularTracks.size)
        assertEquals("Miyagi", parsedBrowse.profile.popularTracks.first().artist)
        assertEquals(205, parsedBrowse.profile.popularTracks.first().durationSeconds)

        val searchJson = """
            {
              "contents": [
                {
                  "musicResponsiveListItemRenderer": {
                    "playlistItemData": {"videoId": "dQw4w9WgXcQ"},
                    "flexColumns": [
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Never Gonna Give You Up"}]}}},
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Песня • Rick Astley • 3:33"}]}}}
                    ]
                  }
                },
                {
                  "musicResponsiveListItemRenderer": {
                    "playlistItemData": {"videoId": "jNQXAC9IVRw"},
                    "flexColumns": [
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Me at the zoo"}]}}},
                      {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Видео • jawed • 0:19"}]}}}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val searchOut = MetadataJsonParser.parseYtMusicInnerTubeJson(searchJson, 10)
        assertEquals(2, searchOut.size)
        assertEquals("Rick Astley", searchOut[0].artist)
        assertEquals("jawed", searchOut[1].artist)
    }

    @Test
    fun collectFavoriteIdsToEnableDeduplicatesBackupFilenames() {
        val entries = listOf(
            MediaEntry(
                id = "e1",
                title = "Midnight",
                sourceUrl = "https://youtube.com/watch?v=e1",
                filePath = "/tmp/Midnight.mp3",
                fileName = "Midnight.mp3",
                qualityLabel = "320",
                audioLabel = "Онлайн",
                isAudioOnly = true,
                fileSizeBytes = 100L,
                createdAtMillis = 1L,
                isFavorite = false,
            ),
            MediaEntry(
                id = "e2",
                title = "AlreadyFav",
                sourceUrl = "https://youtube.com/watch?v=e2",
                filePath = "/tmp/AlreadyFav.mp3",
                fileName = "AlreadyFav.mp3",
                qualityLabel = "320",
                audioLabel = "Онлайн",
                isAudioOnly = true,
                fileSizeBytes = 100L,
                createdAtMillis = 1L,
                isFavorite = true,
            ),
        )
        val toEnable = ProfileBackupManager.collectFavoriteIdsToEnable(
            entries = entries,
            favoriteFilenames = listOf("Midnight.mp3", "Midnight.flac", "Midnight", "AlreadyFav.mp3"),
        )
        assertEquals(listOf("e1"), toEnable)
    }

    @Test
    fun resolvePlayStatMediaKeyNormalizesRemoteStreamsConsistently() {
        val scEntry = MediaEntry(
            id = "stream_sc_1",
            title = "Neon Phonk",
            artist = "DJ Fox",
            sourcePlatform = "soundcloud",
            sourceUrl = "https://soundcloud.com/dj-fox/neon-phonk?si=ephemeral",
            filePath = "",
            fileName = "SOUNDCLOUD.mp3",
            qualityLabel = "SoundCloud",
            audioLabel = "Онлайн",
            isAudioOnly = true,
            fileSizeBytes = 0L,
            createdAtMillis = 1L,
            streamUrl = "https://cf-media.sndcdn.com/signed/abc.mp3",
            isRemoteStream = true,
        )
        assertEquals("sc:dj-fox/neon-phonk", com.pontropy.ytplayer.player.PlayerController.resolvePlayStatMediaKey(scEntry))

        val ytEntry = scEntry.copy(
            id = "stream_yt1",
            sourcePlatform = "ytmusic",
            sourceUrl = "https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=xyz",
        )
        assertEquals("dQw4w9WgXcQ", com.pontropy.ytplayer.player.PlayerController.resolvePlayStatMediaKey(ytEntry))

        val localEntry = scEntry.copy(
            id = "local_1",
            sourceUrl = "",
            filePath = "/storage/emulated/0/Music/track.mp3",
            fileName = "track.mp3",
            streamUrl = null,
            isRemoteStream = false,
        )
        assertEquals("track.mp3", com.pontropy.ytplayer.player.PlayerController.resolvePlayStatMediaKey(localEntry))
    }

    @Test
    fun extractApkUrlFromAssetsHtmlPrefersPrimaryApkAsset() {
        val html = """
            <a href="/Pontropy/yt-downloader/releases/download/v1.3.2/YT-Downloader-universal-extra.apk">extra</a>
            <a href="/Pontropy/yt-downloader/releases/download/v1.3.2/YT-Downloader.apk">main</a>
        """.trimIndent()
        assertEquals(
            "https://github.com/Pontropy/yt-downloader/releases/download/v1.3.2/YT-Downloader.apk",
            VersionComparator.extractApkUrlFromAssetsHtml(html, "v1.3.2"),
        )
    }
}
