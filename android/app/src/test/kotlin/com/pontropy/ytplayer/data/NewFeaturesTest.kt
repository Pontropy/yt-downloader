package com.pontropy.ytplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NewFeaturesTest {

    @Test
    fun parseSearchResultsFiltersChannelTabsAndBuildsThumbnails() {
        val sampleJson = """
            {
              "id": "daft punk",
              "_type": "playlist",
              "entries": [
                {
                  "ie_key": "YoutubeTab",
                  "id": "UC_artist",
                  "url": "https://music.youtube.com/browse/UC_artist"
                },
                {
                  "ie_key": "Youtube",
                  "id": "5NV6Rdv1a3I",
                  "title": "Daft Punk - Get Lucky",
                  "uploader": "Daft Punk",
                  "duration": 249,
                  "view_count": 1250000
                },
                {
                  "ie_key": "Youtube",
                  "id": "dead1234567",
                  "title": "[Deleted video]"
                }
              ]
            }
        """.trimIndent()

        val results = MetadataJsonParser.parseSearchResults(sampleJson, isMusicSource = true)
        assertEquals(1, results.size)
        val first = results.first()
        assertEquals("5NV6Rdv1a3I", first.id)
        assertEquals("Daft Punk - Get Lucky", first.title)
        assertEquals("Daft Punk", first.artist)
        assertEquals(249, first.durationSeconds)
        assertTrue(first.isMusic)
        assertEquals("https://i.ytimg.com/vi/5NV6Rdv1a3I/hqdefault.jpg", first.thumbnailUrl)
        assertEquals("1.3M просмотров", first.viewCountText)
    }

    @Test
    fun versionComparatorHandlesDemoAndStableReleases() {
        assertFalse(VersionComparator.isRemoteNewer("0.2.0-beta-demo", "v0.1.0-beta"))
        assertFalse(VersionComparator.isRemoteNewer("0.2.0-beta-demo", "v0.2.0-beta"))
        assertTrue(VersionComparator.isRemoteNewer("0.2.0-beta-demo", "v0.2.0"))
        assertTrue(VersionComparator.isRemoteNewer("0.1.0-beta", "v0.2.0-beta"))
        assertTrue(VersionComparator.isRemoteNewer("0.2.0", "v0.2.1"))
    }

    @Test
    fun parseGitHubReleaseJsonExtractsApkAsset() {
        val raw = """
            {
              "tag_name": "v0.3.0",
              "name": "YT Downloader 0.3.0",
              "body": "Added search tab",
              "html_url": "https://github.com/Pontropy/yt-downloader-android/releases/tag/v0.3.0",
              "assets": [
                {
                  "name": "YT-Downloader.apk",
                  "size": 12345678,
                  "browser_download_url": "https://example.com/YT-Downloader.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = VersionComparator.parseGitHubReleaseJson(raw, currentVersion = "0.2.0-beta-demo")
        assertNotNull(parsed)
        assertEquals("v0.3.0", parsed?.tagName)
        assertEquals("YT-Downloader.apk", parsed?.apkName)
        assertEquals(12345678L, parsed?.apkSizeBytes)
        assertTrue(parsed?.isNewerThanCurrent == true)
    }

    @Test
    fun extractTagAndApkFromWebFallback() {
        val tag = VersionComparator.extractTagFromReleaseUrl(
            "https://github.com/Pontropy/yt-downloader-android/releases/tag/v0.1.0-beta"
        )
        assertEquals("v0.1.0-beta", tag)

        val html = """<li><a href="/Pontropy/yt-downloader-android/releases/download/v0.1.0-beta/YT-Downloader.apk">YT-Downloader.apk</a></li>"""
        assertEquals(
            "https://github.com/Pontropy/yt-downloader-android/releases/download/v0.1.0-beta/YT-Downloader.apk",
            VersionComparator.extractApkUrlFromAssetsHtml(html, "v0.1.0-beta"),
        )
    }

    @Test
    fun subtitleParserParsesSrtVttAndTracksActiveCue() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,500
            <i>Первая</i> строка

            2
            00:00:04,000 --> 00:00:07,200
            Вторая строка
        """.trimIndent()

        val cues = SubtitleParser.parse(srt)
        assertEquals(2, cues.size)
        assertEquals("Первая строка", cues[0].text)
        assertEquals(1000L, cues[0].startMs)
        assertEquals(3500L, cues[0].endMs)

        assertEquals(0, SubtitleParser.findActiveCueIndex(cues, 2000L))
        assertEquals(1, SubtitleParser.findActiveCueIndex(cues, 5000L))

        val vtt = """
            WEBVTT

            00:05.500 --> 00:08.000
            Rolling text

            00:08.100 --> 00:10.000
            Rolling text
        """.trimIndent()

        val vttCues = SubtitleParser.parse(vtt)
        assertEquals(1, vttCues.size)
        assertEquals(5500L, vttCues[0].startMs)
        assertEquals(10000L, vttCues[0].endMs)
    }

    @Test
    fun relativeDateFormatterRoundsWeeksMonthsAndYears() {
        assertEquals("5 дн. назад", RelativeDateFormatter.formatFromRaw("5 days ago"))
        assertEquals("2 нед. назад", RelativeDateFormatter.formatFromRaw("11d ago"))
        assertEquals("3 нед. назад", RelativeDateFormatter.formatFromRaw("3w ago"))
        assertEquals("1 мес. назад", RelativeDateFormatter.formatFromRaw("1mo ago"))
        assertEquals("1 год назад", RelativeDateFormatter.formatFromRaw("1 year ago"))
        assertEquals("2 года назад", RelativeDateFormatter.formatFromRaw("2 years ago"))
        assertEquals("5 лет назад", RelativeDateFormatter.formatFromRaw("5 years ago"))
        assertEquals("В эфире", RelativeDateFormatter.formatFromRaw(isLive = true))

        val baseNow = 1_764_500_000_000L
        val tenDaysAgo = (baseNow - 10L * 86_400_000L) / 1000L
        assertEquals("1 нед. назад", RelativeDateFormatter.formatFromRaw(timestampSeconds = tenDaysAgo, nowMillis = baseNow))
    }

    @Test
    fun parseYoutubeWebSearchHtmlExtractsDateViewsAndDuration() {
        val html = """
            <html><script>var ytInitialData = {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[{"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"nx32Ue0AAA0","title":{"runs":[{"text":"a rainy night lofi"}]},"ownerText":{"runs":[{"text":"Lofi Girl"}]},"publishedTimeText":{"simpleText":"11d ago"},"shortViewCountText":{"simpleText":"575K views"},"lengthText":{"simpleText":"8:00:00"},"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/nx32Ue0AAA0/hqdefault.jpg"}]}}}]}}]}}}}};</script></html>
        """.trimIndent()
        val items = MetadataJsonParser.parseYoutubeWebSearchHtml(html)
        assertEquals(1, items.size)
        val item = items.first()
        assertEquals("nx32Ue0AAA0", item.id)
        assertEquals("a rainy night lofi", item.title)
        assertEquals("Lofi Girl", item.artist)
        assertEquals("2 нед. назад", item.publishedAgo)
        assertEquals("575K просмотров", item.viewCountText)
        assertEquals(28800, item.durationSeconds)
    }

    @Test
    fun parseYoutubeSearchSupportsLockupViewModelAndSkipsChannels() {
        val rawJson = """
            {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "itemSectionRenderer": {
                            "contents": [
                              {
                                "lockupViewModel": {
                                  "contentId": "UCte_f4q6KbaibiXzJ7JwV-g",
                                  "contentType": "LOCKUP_CONTENT_TYPE_CHANNEL",
                                  "metadata": {
                                    "lockupMetadataViewModel": {
                                      "title": { "content": "FISPECKT" }
                                    }
                                  }
                                }
                              },
                              {
                                "lockupViewModel": {
                                  "contentId": "Ui1sL5GivpQ",
                                  "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                  "contentImage": {
                                    "thumbnailViewModel": {
                                      "image": {
                                        "sources": [{ "url": "https://i.ytimg.com/vi/Ui1sL5GivpQ/hq720.jpg" }]
                                      },
                                      "overlays": [
                                        {
                                          "thumbnailBottomOverlayViewModel": {
                                            "badges": [
                                              {
                                                "thumbnailBadgeViewModel": {
                                                  "text": "21:11",
                                                  "badgeStyle": "THUMBNAIL_OVERLAY_BADGE_STYLE_DEFAULT"
                                                }
                                              }
                                            ]
                                          }
                                        }
                                      ]
                                    }
                                  },
                                  "metadata": {
                                    "lockupMetadataViewModel": {
                                      "title": { "content": "Unusual Gaming Gear" },
                                      "metadata": {
                                        "contentMetadataViewModel": {
                                          "metadataRows": [
                                            {
                                              "lockupContentMetadataRowExtension": { "contentType": "METADATA_ROW_CONTENT_TYPE_BYLINE" },
                                              "metadataParts": [
                                                { "avatarStack": { "avatarStackViewModel": { "text": { "content": "FISPECKT" } } } },
                                                { "text": { "content": "353K" }, "accessibilityLabel": "353 thousand views" },
                                                { "text": { "content": "10d ago" }, "accessibilityLabel": "10 days ago" }
                                              ]
                                            },
                                            { "isSpacerRow": true },
                                            {
                                              "lockupContentMetadataRowExtension": { "contentType": "METADATA_ROW_CONTENT_TYPE_DESCRIPTION" },
                                              "metadataParts": [
                                                { "text": { "content": "Available for 2 days only" } }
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
                                "lockupViewModel": {
                                  "contentId": "jfKfPfyJRdk",
                                  "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                  "contentImage": {
                                    "thumbnailViewModel": {
                                      "overlays": [
                                        {
                                          "thumbnailBottomOverlayViewModel": {
                                            "badges": [
                                              {
                                                "thumbnailBadgeViewModel": {
                                                  "text": "LIVE",
                                                  "badgeStyle": "THUMBNAIL_OVERLAY_BADGE_STYLE_LIVE"
                                                }
                                              }
                                            ]
                                          }
                                        }
                                      ]
                                    }
                                  },
                                  "metadata": {
                                    "lockupMetadataViewModel": {
                                      "title": { "content": "lofi hip hop radio" },
                                      "metadata": {
                                        "contentMetadataViewModel": {
                                          "metadataRows": [
                                            {
                                              "metadataParts": [
                                                { "text": { "content": "Lofi Girl" } },
                                                { "text": { "content": "12K watching" } }
                                              ]
                                            }
                                          ]
                                        }
                                      }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val items = MetadataJsonParser.parseYoutubeSearchJson(rawJson)
        assertEquals(2, items.size)

        val vod = items[0]
        assertEquals("Ui1sL5GivpQ", vod.id)
        assertEquals("FISPECKT", vod.artist)
        assertEquals("353K просмотров", vod.viewCountText)
        assertEquals("1 нед. назад", vod.publishedAgo)
        assertEquals(1271, vod.durationSeconds)
        assertFalse(RelativeDateFormatter.looksLikeRelativeDate("Santiago"))

        val live = items[1]
        assertEquals("jfKfPfyJRdk", live.id)
        assertEquals("Lofi Girl", live.artist)
        assertEquals("12K смотрят", live.viewCountText)
        assertEquals("В эфире", live.publishedAgo)
    }

    @Test
    fun parseYoutubeSearchPayloadExtractsChannelRendererAndLockupChannels() {
        val rawJson = """
            {
              "contents": {
                "twoColumnSearchResultsRenderer": {
                  "primaryContents": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "itemSectionRenderer": {
                            "contents": [
                              {
                                "channelRenderer": {
                                  "channelId": "UCte_f4q6KbaibiXzJ7JwV-g",
                                  "title": { "simpleText": "FISPECKT" },
                                  "subscriberCountText": { "simpleText": "@FISPECKT" },
                                  "videoCountText": { "simpleText": "996K subscribers" },
                                  "thumbnail": { "thumbnails": [{ "url": "//yt3.ggpht.com/avatar1=s176" }] },
                                  "ownerBadges": [{ "metadataBadgeRenderer": { "style": "BADGE_STYLE_TYPE_VERIFIED" } }],
                                  "descriptionSnippet": { "runs": [{ "text": "Gaming gear" }] }
                                }
                              },
                              {
                                "lockupViewModel": {
                                  "contentId": "UCMHpfbgM3uU1LX5Py6WUJig",
                                  "contentType": "LOCKUP_CONTENT_TYPE_CHANNEL",
                                  "contentImage": {
                                    "decoratedAvatarViewModel": {
                                      "avatar": {
                                        "avatarViewModel": {
                                          "image": { "sources": [{ "url": "//yt3.ggpht.com/avatar2=s176" }] }
                                        }
                                      }
                                    }
                                  },
                                  "metadata": {
                                    "lockupMetadataViewModel": {
                                      "title": { "content": "FISPECKTYS" },
                                      "metadata": {
                                        "contentMetadataViewModel": {
                                          "metadataRows": [
                                            {
                                              "metadataParts": [
                                                { "text": { "content": "@FISPECKTYS" } },
                                                { "text": { "content": "73.4K subscribers" } }
                                              ]
                                            }
                                          ]
                                        }
                                      }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      ]
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val page = MetadataJsonParser.parseYoutubeSearchPayloadJson(rawJson)
        assertEquals(2, page.channels.size)

        val first = page.channels[0]
        assertEquals("UCte_f4q6KbaibiXzJ7JwV-g", first.channelId)
        assertEquals("FISPECKT", first.title)
        assertEquals("@FISPECKT", first.handle)
        assertEquals("996K подписчиков", first.subscriberCountText)
        assertEquals("https://yt3.ggpht.com/avatar1=s176", first.avatarUrl)
        assertTrue(first.isVerified)
        assertEquals("Gaming gear", first.description)

        val second = page.channels[1]
        assertEquals("UCMHpfbgM3uU1LX5Py6WUJig", second.channelId)
        assertEquals("@FISPECKTYS", second.handle)
        assertEquals("73.4K подписчиков", second.subscriberCountText)
        assertEquals("https://yt3.ggpht.com/avatar2=s176", second.avatarUrl)
    }

    @Test
    fun parseChannelBrowseJsonExtractsHeaderBannerLatestAndPopularToken() {
        val rawBrowse = """
            {
              "header": {
                "pageHeaderRenderer": {
                  "content": {
                    "pageHeaderViewModel": {
                      "title": {
                        "dynamicTextViewModel": {
                          "text": {
                            "content": "FISPECKT",
                            "attachmentRuns": [{ "element": { "type": { "imageType": { "image": { "sources": [{ "clientResource": { "imageName": "CHECK_CIRCLE_FILLED" } }] } } } } }]
                          }
                        }
                      },
                      "banner": {
                        "imageBannerViewModel": {
                          "image": {
                            "sources": [
                              { "url": "https://yt3.googleusercontent.com/banner_small" },
                              { "url": "https://yt3.googleusercontent.com/banner_med" },
                              { "url": "https://yt3.googleusercontent.com/banner_hd" }
                            ]
                          }
                        }
                      },
                      "image": {
                        "decoratedAvatarViewModel": {
                          "avatar": {
                            "avatarViewModel": {
                              "image": { "sources": [{ "url": "https://yt3.googleusercontent.com/avatar_hd" }] }
                            }
                          }
                        }
                      },
                      "metadata": {
                        "contentMetadataViewModel": {
                          "metadataRows": [
                            { "metadataParts": [{ "text": { "content": "@FISPECKT" } }] },
                            { "metadataParts": [{ "text": { "content": "996K subscribers" } }, { "text": { "content": "185 videos" } }] }
                          ]
                        }
                      }
                    }
                  }
                }
              },
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [
                    {
                      "tabRenderer": {
                        "title": "Videos",
                        "selected": true,
                        "endpoint": { "browseEndpoint": { "params": "EgZ2aWRlb3PyBgQKAjoA" } },
                        "content": {
                          "richGridRenderer": {
                            "header": {
                              "chipBarViewModel": {
                                "chips": [
                                  { "chipViewModel": { "text": "Latest", "selected": true } },
                                  {
                                    "chipViewModel": {
                                      "text": "Popular",
                                      "selected": false,
                                      "tapCommand": {
                                        "innertubeCommand": {
                                          "continuationCommand": { "token": "POPULAR_TOKEN_123" }
                                        }
                                      }
                                    }
                                  }
                                ]
                              }
                            },
                            "contents": [
                              {
                                "richItemRenderer": {
                                  "content": {
                                    "lockupViewModel": {
                                      "contentId": "PSnYU7nPn8A",
                                      "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                      "contentImage": {
                                        "thumbnailViewModel": {
                                          "overlays": [
                                            {
                                              "thumbnailBottomOverlayViewModel": {
                                                "badges": [
                                                  { "thumbnailBadgeViewModel": { "text": "19:01", "badgeStyle": "THUMBNAIL_OVERLAY_BADGE_STYLE_DEFAULT" } }
                                                ]
                                              }
                                            }
                                          ]
                                        }
                                      },
                                      "metadata": {
                                        "lockupMetadataViewModel": {
                                          "title": { "content": "RANDOM Gaming Gear" },
                                          "metadata": {
                                            "contentMetadataViewModel": {
                                              "metadataRows": [
                                                {
                                                  "metadataParts": [
                                                    { "text": { "content": "37K views" } },
                                                    { "text": { "content": "4 hours ago" } }
                                                  ]
                                                }
                                              ]
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }
                                }
                              }
                            ]
                          }
                        }
                      }
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val preview = ChannelSearchEntry(channelId = "UCte_f4q6KbaibiXzJ7JwV-g", title = "FISPECKT")
        val profile = MetadataJsonParser.parseChannelBrowseJson(rawBrowse, preview)
        assertNotNull(profile)
        assertEquals("FISPECKT", profile?.title)
        assertEquals("@FISPECKT", profile?.handle)
        assertEquals("996K подписчиков", profile?.subscriberCountText)
        assertEquals("185 видео", profile?.videoCountText)
        assertEquals("https://yt3.googleusercontent.com/banner_hd", profile?.bannerUrl)
        assertEquals("https://yt3.googleusercontent.com/avatar_hd", profile?.avatarUrl)
        assertTrue(profile?.isVerified == true)
        assertEquals("POPULAR_TOKEN_123", profile?.popularToken)
        assertEquals(1, profile?.latestVideos?.size)

        val video = profile?.latestVideos?.first()
        assertEquals("PSnYU7nPn8A", video?.id)
        assertEquals("FISPECKT", video?.artist)
        assertEquals("37K просмотров", video?.viewCountText)
        assertEquals("4 ч. назад", video?.publishedAgo)
        assertEquals(1141, video?.durationSeconds)
    }

    @Test
    fun defaultThemeIsNothingOsAndReleaseVersionProgressionWorks() {
        assertEquals(AppThemeMode.NOTHING_OS, AppSettings().themeMode)
        assertEquals(AppThemeMode.NOTHING_OS, AppThemeMode.fromId(null))
        assertTrue(VersionComparator.isRemoteNewer("0.1.0-beta", "v0.2.0"))
        assertTrue(VersionComparator.isRemoteNewer("0.1.1-beta", "v0.2.0"))
        assertFalse(VersionComparator.isRemoteNewer("0.2.0", "v0.2.0"))
        assertTrue(VersionComparator.isRemoteNewer("0.2.0", "v0.3.0"))
        assertFalse(VersionComparator.isRemoteNewer("0.3.0", "v0.3.0"))
    }

    @Test
    fun presetFlagBuilderAddsSponsorBlockFlagOnlyWhenRequested() {
        val withoutSb = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.VIDEO_1080P,
            audioCode = "ru",
            sponsorBlockRemoveSponsor = false,
        )
        assertFalse(withoutSb.any { it.first == "--sponsorblock-remove" })

        val withSb = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.VIDEO_1080P,
            audioCode = "ru",
            sponsorBlockRemoveSponsor = true,
        )
        assertTrue(withSb.contains("--sponsorblock-remove" to "sponsor"))
    }

    @Test
    fun subscriptionDiffFindsOnlyUnseenLeadingVideos() {
        val feed = listOf("v5", "v4", "v3", "v2", "v1").map { id ->
            SearchResultEntry(
                id = id,
                url = "https://www.youtube.com/watch?v=$id",
                title = "Video $id",
                artist = "Creator",
                durationSeconds = 120,
            )
        }

        assertTrue(SubscriptionDiff.findNewVideosSince(feed, lastSeenVideoId = null).isEmpty())
        assertTrue(SubscriptionDiff.findNewVideosSince(feed, lastSeenVideoId = "v5").isEmpty())

        val unseen = SubscriptionDiff.findNewVideosSince(feed, lastSeenVideoId = "v2", maxItems = 2)
        assertEquals(listOf("v5", "v4"), unseen.map { it.id })

        val unseenBeforeV3 = SubscriptionDiff.findNewVideosSince(feed, lastSeenVideoId = "v3", maxItems = 5)
        assertEquals(listOf("v5", "v4"), unseenBeforeV3.map { it.id })
    }

    @Test
    fun parseDirectStreamUrlPrefersTopLevelUrlAndFallsBackToFormats() {
        val topLevelJson = """
            {
              "url": "https://rr1---sn.googlevideo.com/videoplayback?id=top",
              "formats": [
                { "url": "https://fallback", "acodec": "mp4a.40.2", "vcodec": "avc1" }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://rr1---sn.googlevideo.com/videoplayback?id=top",
            MetadataJsonParser.parseDirectStreamUrl(topLevelJson, isAudioOnly = false),
        )

        val formatsJson = """
            {
              "formats": [
                { "url": "https://audio-only", "acodec": "mp4a.40.2", "vcodec": "none" },
                { "url": "https://video-only", "acodec": "none", "vcodec": "avc1.64001f" },
                { "url": "https://muxed-720p", "acodec": "mp4a.40.2", "vcodec": "avc1.64001f" }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://muxed-720p",
            MetadataJsonParser.parseDirectStreamUrl(formatsJson, isAudioOnly = false),
        )
        assertEquals(
            "https://muxed-720p",
            MetadataJsonParser.parseDirectStreamUrl(formatsJson, isAudioOnly = true),
        )

        val audioOnlyFormatsJson = """
            {
              "formats": [
                { "url": "https://audio-only-opus", "acodec": "opus", "vcodec": "none" },
                { "url": "https://video-no-audio", "acodec": "none", "vcodec": "vp9" }
              ]
            }
        """.trimIndent()
        assertEquals(
            null,
            MetadataJsonParser.parseDirectStreamUrl(audioOnlyFormatsJson, isAudioOnly = false),
        )
        assertEquals(
            "https://audio-only-opus",
            MetadataJsonParser.parseDirectStreamUrl(audioOnlyFormatsJson, isAudioOnly = true),
        )
    }

    @Test
    fun mediaEntryRemoteStreamExtensionReflectsStreamType() {
        val remoteVideo = MediaEntry(
            id = "stream-1",
            title = "Live Stream Test",
            sourceUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            filePath = "",
            fileName = "",
            qualityLabel = "Онлайн",
            audioLabel = "Поток",
            isAudioOnly = false,
            fileSizeBytes = 0L,
            createdAtMillis = 0L,
            streamUrl = "https://example.com/video.mp4",
            isRemoteStream = true,
        )
        assertEquals("ONLINE", remoteVideo.extension)

        val remoteAudio = remoteVideo.copy(isAudioOnly = true)
        assertEquals("STREAM", remoteAudio.extension)
    }

    @Test
    fun parseDirectStreamBundleExtractsDashSplitStreamsAndFpsMetadata() {
        val dashJson = """
            {
              "http_headers": { "User-Agent": "RootUA/1.0" },
              "requested_formats": [
                {
                  "url": "https://rr2---sn.googlevideo.com/videoplayback?mime=video/mp4",
                  "vcodec": "avc1.64002a",
                  "acodec": "none",
                  "height": 1080,
                  "fps": 60,
                  "http_headers": { "User-Agent": "ExoDashUA/2.0" }
                },
                {
                  "url": "https://rr2---sn.googlevideo.com/videoplayback?mime=audio/mp4",
                  "vcodec": "none",
                  "acodec": "mp4a.40.2",
                  "http_headers": { "User-Agent": "ExoDashUA/2.0" }
                }
              ]
            }
        """.trimIndent()

        val bundle = MetadataJsonParser.parseDirectStreamBundle(dashJson, isAudioOnly = false)
        assertNotNull(bundle)
        assertEquals("https://rr2---sn.googlevideo.com/videoplayback?mime=video/mp4", bundle?.streamUrl)
        assertEquals("https://rr2---sn.googlevideo.com/videoplayback?mime=audio/mp4", bundle?.audioStreamUrl)
        assertEquals("ExoDashUA/2.0", bundle?.userAgent)
        assertEquals(1080, bundle?.height)
        assertEquals(60f, bundle?.fps)
    }

    @Test
    fun soundCloudCollectionParserExtractsProgressiveTranscodingAndHiResCover() {
        val raw = """
            {
              "collection": [
                {
                  "id": 987654321,
                  "title": "Midnight Drive",
                  "permalink_url": "https://soundcloud.com/artist/midnight-drive",
                  "duration": 185000,
                  "playback_count": 42500,
                  "artwork_url": "https://i1.sndcdn.com/artworks-abc-large.jpg",
                  "user": { "username": "DJ Synth" },
                  "media": {
                    "transcodings": [
                      { "url": "https://api-v2.soundcloud.com/media/1/stream/hls", "format": { "protocol": "hls" } },
                      { "url": "https://api-v2.soundcloud.com/media/1/stream/progressive", "format": { "protocol": "progressive" } }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val tracks = SoundCloudApiClient.parseCollectionJson(raw)
        assertEquals(1, tracks.size)
        val t = tracks.first()
        assertEquals("sc_987654321", t.id)
        assertEquals("Midnight Drive", t.title)
        assertEquals("DJ Synth", t.artist)
        assertEquals(185, t.durationSeconds)
        assertEquals(MediaPlatform.SOUNDCLOUD, t.source)
        assertEquals("https://i1.sndcdn.com/artworks-abc-t500x500.jpg", t.thumbnailUrl)
        assertEquals("sc_transcoding:https://api-v2.soundcloud.com/media/1/stream/progressive", t.streamHint)
    }

    @Test
    fun spotifyParserHandlesLinksTracksAndPlaylists() {
        val trackTarget = SpotifyApiClient.parseSpotifyTarget("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT?si=xyz")
        assertEquals(SpotifyTarget("track", "4cOdK2wGLETKBW3PvgPWqT"), trackTarget)

        val uriTarget = SpotifyApiClient.parseSpotifyTarget("spotify:album:1A2B3C4D")
        assertEquals(SpotifyTarget("album", "1A2B3C4D"), uriTarget)

        val embedHtml = """
            <html><script id="__NEXT_DATA__" type="application/json">
            {"props":{"pageProps":{"state":{"data":{"entity":{"name":"Night Playlist","subtitle":"Curated","trackList":[{"uid":"u1","title":"Song One","subtitle":"Artist A","duration":200500,"uri":"spotify:track:AAA111"}]}}}}}}
            </script></html>
        """.trimIndent()
        val col = SpotifyApiClient.parseSpotifyEmbedHtml("playlist", "PL1", embedHtml, "https://img/cover.jpg")
        assertNotNull(col)
        assertEquals("Night Playlist", col?.title)
        assertEquals(1, col?.tracks?.size)
        val first = col?.tracks?.first()
        assertEquals("Song One", first?.title)
        assertEquals("Artist A", first?.artist)
        assertEquals(200, first?.durationSeconds)
        assertEquals("https://open.spotify.com/track/AAA111", first?.url)
        assertEquals(MediaPlatform.SPOTIFY, first?.source)
    }

    @Test
    fun ytMusicInnerTubeParserExtractsSongsAndDurations() {
        val raw = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicShelfRenderer": {
                              "contents": [{
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "5NV6Rdv1a3I" },
                                  "flexColumns": [
                                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Get Lucky"}]}}},
                                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Song • Daft Punk • 6:10"}]}}},
                                    {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "1.2B plays"}]}}}
                                  ]
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()
        val tracks = MetadataJsonParser.parseYtMusicInnerTubeJson(raw)
        assertEquals(1, tracks.size)
        val t = tracks.first()
        assertEquals("5NV6Rdv1a3I", t.id)
        assertEquals("https://music.youtube.com/watch?v=5NV6Rdv1a3I", t.url)
        assertEquals("Get Lucky", t.title)
        assertEquals("Daft Punk", t.artist)
        assertEquals(370, t.durationSeconds)
        assertEquals(MediaPlatform.YOUTUBE_MUSIC, t.source)
    }

    @Test
    fun urlClassifierAndMetadataPreferBestFpsPerBucket() {
        assertEquals(UrlKind.SPOTIFY, UrlValidator.classifyUrl("spotify:track:4cOdK2wGLETKBW3PvgPWqT"))
        assertEquals(UrlKind.SOUNDCLOUD, UrlValidator.classifyUrl("https://soundcloud.com/user/song"))
        assertEquals(UrlKind.YOUTUBE_MUSIC, UrlValidator.classifyUrl("https://music.youtube.com/watch?v=123"))
        assertTrue(UrlValidator.isMusicSectionUrl("https://open.spotify.com/playlist/abc"))
        assertFalse(UrlValidator.isMusicSectionUrl("https://www.youtube.com/watch?v=abc"))

        val videoSources = SearchSource.forSection(AppSection.VIDEO)
        val musicSources = SearchSource.forSection(AppSection.MUSIC)
        assertEquals(listOf(SearchSource.YOUTUBE, SearchSource.AUTHORS, SearchSource.SUBSCRIPTIONS), videoSources)
        assertEquals(
            listOf(
                SearchSource.MUSIC_ALL,
                SearchSource.MUSIC_TRACKS,
                SearchSource.MUSIC_ARTISTS,
                SearchSource.MUSIC_ALBUMS,
            ),
            musicSources,
        )

        val metaJson = """
            {
              "title": "60fps Test",
              "formats": [
                { "vcodec": "vp9", "acodec": "none", "width": 1920, "height": 1080, "fps": 60 },
                { "vcodec": "av01", "acodec": "none", "width": 1920, "height": 1080, "fps": 25 },
                { "vcodec": "none", "acodec": "mp4a.40.2", "abr": 128 }
              ]
            }
        """.trimIndent()
        val preview = MetadataJsonParser.parseSingleVideo(metaJson, "https://www.youtube.com/watch?v=xyz")
        assertNotNull(preview)
        assertEquals("1080p 60fps", preview?.videoFormatNotes?.get(QualityPreset.VIDEO_1080P))
        assertEquals("1080p 60fps", preview?.videoFormatNotes?.get(QualityPreset.VIDEO_MAX))
    }

    @Test
    fun unifiedMusicSearchExtractsArtistCardStatsAlbumsAndTracks() {
        val raw = """
            {
              "contents": {
                "tabbedSearchResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicCardShelfRenderer": {
                                "title": {"runs": [{"text": "Daft Punk"}]},
                                "subtitle": {"runs": [{"text": "Исполнитель • 66,4\u00A0млн слушателей в месяц • 7,23\u00A0млн подписчиков"}]},
                                "onTap": {"browseEndpoint": {"browseId": "UC_kRDKYrUEZrbCnSApGmWMQ"}},
                                "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "https://lh3.googleusercontent.com/dp=w226-h226"}]}}}
                              }
                            },
                            {
                              "musicShelfRenderer": {
                                "contents": [
                                  {
                                    "musicResponsiveListItemRenderer": {
                                      "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_K8qWMWVqXGi"}},
                                      "flexColumns": [
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Random Access Memories"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Альбом • Daft Punk • 2013"}]}}}
                                      ]
                                    }
                                  },
                                  {
                                    "musicResponsiveListItemRenderer": {
                                      "playlistItemData": {"videoId": "5NV6Rdv1a3I"},
                                      "flexColumns": [
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Get Lucky"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Трек • Daft Punk • 6:10"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "1,2\u00A0млрд прослушиваний"}]}}}
                                      ]
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val page = MusicDiscoveryClient.parseUnifiedMusicSearchJson(raw)
        assertEquals(1, page.artists.size)
        val artist = page.artists.first()
        assertEquals("UC_kRDKYrUEZrbCnSApGmWMQ", artist.id)
        assertEquals("Daft Punk", artist.name)
        assertEquals("66,4 млн слушателей в месяц", artist.monthlyListenersText)
        assertEquals("7,23 млн подписчиков", artist.subscriberCountText)

        assertEquals(1, page.albums.size)
        assertEquals("MPREb_K8qWMWVqXGi", page.albums.first().browseId)
        assertEquals("Random Access Memories", page.albums.first().title)
        assertEquals("2013", page.albums.first().yearText)

        assertEquals(1, page.tracks.size)
        assertEquals("Get Lucky", page.tracks.first().title)
        assertEquals("1,2 млрд просл.", page.tracks.first().viewCountText)
    }

    @Test
    fun artistBrowseExtractsMonthlyListenersPopularTopPlaylistAndAlbums() {
        val raw = """
            {
              "header": {
                "musicImmersiveHeaderRenderer": {
                  "title": {"runs": [{"text": "Daft Punk"}]},
                  "monthlyListenerCount": {"runs": [{"text": "66,4\u00A0млн слушателей в месяц"}]},
                  "description": {"runs": [{"text": "French electronic duo."}]},
                  "subscriptionButton": {
                    "subscribeButtonRenderer": {
                      "subscriberCountText": {"runs": [{"text": "7,23\u00A0млн подписчиков"}]}
                    }
                  }
                }
              },
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicShelfRenderer": {
                                "title": {"runs": [{"text": "Топ треков"}]},
                                "bottomEndpoint": {"browseEndpoint": {"browseId": "VLOLAK5uy_top100"}},
                                "contents": [
                                  {
                                    "musicResponsiveListItemRenderer": {
                                      "playlistItemData": {"videoId": "abc123"},
                                      "flexColumns": [
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Instant Crush"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Daft Punk"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "950 млн прослушиваний"}]}}}
                                      ]
                                    }
                                  }
                                ]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": {"musicCarouselShelfBasicHeaderRenderer": {"title": {"runs": [{"text": "Альбомы"}]}}},
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": {"runs": [{"text": "Discovery"}]},
                                      "subtitle": {"runs": [{"text": "2001"}]},
                                      "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_7ltM34kr0mH"}}
                                    }
                                  }
                                ]
                              }
                            },
                            {
                              "musicCarouselShelfRenderer": {
                                "header": {"musicCarouselShelfBasicHeaderRenderer": {"title": {"runs": [{"text": "Синглы и выпуски"}]}}},
                                "contents": [
                                  {
                                    "musicTwoRowItemRenderer": {
                                      "title": {"runs": [{"text": "One More Time (Single)"}]},
                                      "subtitle": {"runs": [{"text": "Сингл • 2000"}]},
                                      "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREb_single1"}}
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val fallback = MusicArtistSummary(id = "UC_kRDKYrUEZrbCnSApGmWMQ", name = "Daft Punk")
        val parsed = MusicDiscoveryClient.parseArtistBrowseJson(raw, fallback)
        assertEquals("66,4 млн слушателей в месяц", parsed.profile.summary.monthlyListenersText)
        assertEquals("7,23 млн подписчиков", parsed.profile.summary.subscriberCountText)
        assertEquals("VLOLAK5uy_top100", parsed.topSongsPlaylistId)
        assertEquals(1, parsed.profile.popularTracks.size)
        assertEquals("Instant Crush", parsed.profile.popularTracks.first().title)
        assertEquals(1, parsed.profile.albums.size)
        assertEquals("Discovery", parsed.profile.albums.first().title)
        assertEquals(1, parsed.profile.latestReleases.size)
        assertTrue(parsed.profile.latestReleases.first().isSingleOrEp)
    }

    @Test
    fun albumBrowseExtractsNestedHeaderAndNumberedTracks() {
        val raw = """
            {
              "contents": {
                "twoColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [
                            {
                              "musicResponsiveHeaderRenderer": {
                                "title": {"runs": [{"text": "Random Access Memories"}]},
                                "subtitle": {"runs": [{"text": "Альбом • Daft Punk • 2013"}]},
                                "secondSubtitle": {"runs": [{"text": "13 треков • 1 час 14 минут"}]}
                              }
                            },
                            {
                              "musicShelfRenderer": {
                                "contents": [
                                  {
                                    "musicResponsiveListItemRenderer": {
                                      "playlistItemData": {"videoId": "tr01"},
                                      "fixedColumns": [
                                        {"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "4:36"}]}}}
                                      ],
                                      "flexColumns": [
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Give Life Back to Music"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Daft Punk"}]}}},
                                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "55 млн прослушиваний"}]}}}
                                      ]
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                  }]
                }
              }
            }
        """.trimIndent()

        val stub = MusicAlbumSummary(id = "MPREb_K8qWMWVqXGi", browseId = "MPREb_K8qWMWVqXGi", title = "Random Access Memories")
        val albumProfile = MusicDiscoveryClient.parseAlbumBrowseJson(raw, stub)
        assertEquals("Daft Punk", albumProfile.summary.artist)
        assertEquals("2013", albumProfile.summary.yearText)
        assertEquals("13 треков • 1 час 14 минут", albumProfile.summary.trackCountText)
        assertEquals(1, albumProfile.tracks.size)
        assertEquals("Give Life Back to Music", albumProfile.tracks.first().title)
        assertEquals(276, albumProfile.tracks.first().durationSeconds)
        assertEquals("55 млн просл.", albumProfile.tracks.first().viewCountText)
    }

    @Test
    fun sourceCandidateRankerPrefersExactMatchesAndPenalizesKaraoke() {
        val anchor = SearchResultEntry(
            id = "anchor",
            url = "https://music.youtube.com/watch?v=5NV6Rdv1a3I",
            title = "Get Lucky",
            artist = "Daft Punk",
            durationSeconds = 248,
            isMusic = true,
            source = MediaPlatform.YOUTUBE_MUSIC,
        )
        val exactSc = SearchResultEntry(
            id = "sc1",
            url = "https://soundcloud.com/daft-punk/get-lucky",
            title = "Get Lucky (Radio Edit)",
            artist = "Daft Punk",
            durationSeconds = 248,
            isMusic = true,
            source = MediaPlatform.SOUNDCLOUD,
        )
        val karaoke = SearchResultEntry(
            id = "sc2",
            url = "https://soundcloud.com/karaoke/get-lucky",
            title = "Get Lucky (Karaoke Version)",
            artist = "Karaoke Band",
            durationSeconds = 250,
            isMusic = true,
            source = MediaPlatform.SOUNDCLOUD,
        )
        val ranked = MusicDiscoveryClient.rankCandidates(anchor, listOf(karaoke, exactSc))
        assertEquals(exactSc.url, ranked.first().first.url)
        assertTrue(ranked.first().second > 75)

        val wrongSong = SearchResultEntry(
            id = "other",
            url = "https://music.youtube.com/watch?v=wrong",
            title = "Completely Different Song",
            artist = "Daft Punk",
            durationSeconds = 248,
            isMusic = true,
            source = MediaPlatform.YOUTUBE_MUSIC,
        )
        assertTrue(MusicDiscoveryClient.rankCandidates(anchor, listOf(wrongSong)).isEmpty())

        val fakeCover = SearchResultEntry(
            id = "fake_cat",
            url = "spotify-match://fake",
            title = "Get Lucky Remix",
            artist = "Random DJ",
            album = "Daft Punk Tribute",
            durationSeconds = 248,
            isMusic = true,
            source = MediaPlatform.SPOTIFY,
        )
        assertEquals(null, MusicDiscoveryClient.pickBestCatalogMetadata(anchor, listOf(fakeCover)))

        val scRaw = """
            {
              "collection": [
                {
                  "id": 2324976944,
                  "title": "Дом",
                  "permalink_url": "https://soundcloud.com/miyagi/dom-drm",
                  "duration": 197000,
                  "policy": "MONETIZE",
                  "user": {"username": "Miyagi"},
                  "media": {
                    "transcodings": [
                      {"url": "https://api-v2.soundcloud.com/media/drm/stream", "snipped": false, "format": {"protocol": "cbc-encrypted-hls"}},
                      {"url": "https://api-v2.soundcloud.com/media/drm2/stream", "snipped": false, "format": {"protocol": "ctr-encrypted-hls"}}
                    ]
                  }
                },
                {
                  "id": 2438280756,
                  "title": "На дне",
                  "permalink_url": "https://soundcloud.com/user/na-dne",
                  "duration": 86000,
                  "policy": "MONETIZE",
                  "user": {"username": "Miyagi"},
                  "media": {
                    "transcodings": [
                      {"url": "https://api-v2.soundcloud.com/media/open/stream/hls", "snipped": false, "format": {"protocol": "hls"}}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val scParsed = SoundCloudApiClient.parseCollectionJson(scRaw)
        assertEquals(1, scParsed.size)
        assertEquals("sc_2438280756", scParsed.first().id)
    }

    @Test
    fun appSettingsDefaultsAndSponsorBlockScope() {
        val defaults = AppSettings()
        assertEquals(QualityPreset.VIDEO_MAX, defaults.defaultVideoPreset)
        assertEquals(QualityPreset.AUDIO_MP3, defaults.defaultMusicPreset)
        assertEquals(1, defaults.maxConcurrentDownloads)
        assertTrue(defaults.sponsorBlockEnabled)
        assertEquals(QualityPreset.VIDEO_MAX, QualityPreset.fromId(null))

        val musicSb = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.AUDIO_MP3,
            audioCode = AudioLanguages.ORIGINAL,
            downloadSubtitles = false,
            sponsorBlockRemoveSponsor = true,
        )
        assertFalse(musicSb.any { it.first == "--sponsorblock-remove" })

        val videoSb = PresetFlagBuilder.buildArgs(
            quality = QualityPreset.VIDEO_MAX,
            audioCode = AudioLanguages.ORIGINAL,
            downloadSubtitles = false,
            sponsorBlockRemoveSponsor = true,
        )
        assertTrue(videoSb.contains("--merge-output-format" to "mp4"))
        assertTrue(videoSb.contains("--sponsorblock-remove" to "sponsor"))
    }

    @Test
    fun unifiedReleaseUpdateParserReadsAndroidVersionFromTitle() {
        val raw = """
            {
              "tag_name": "v1.0.0",
              "name": "YT Downloader — Desktop v1.0.0 & Android v0.4.0",
              "body": "Desktop v1.0.0 and Android v0.4.0",
              "html_url": "https://github.com/Pontropy/yt-downloader/releases/tag/v1.0.0",
              "assets": [
                {"name": "YT.Downloader.exe", "size": 100815360, "browser_download_url": "https://github.com/Pontropy/yt-downloader/releases/download/v1.0.0/YT.Downloader.exe"},
                {"name": "YT-Downloader.apk", "size": 218158616, "browser_download_url": "https://github.com/Pontropy/yt-downloader/releases/download/v1.0.0/YT-Downloader.apk"}
              ]
            }
        """.trimIndent()
        val infoSame = VersionComparator.parseGitHubReleaseJson(raw, "0.4.0")!!
        assertEquals("v0.4.0", infoSame.tagName)
        assertEquals("YT-Downloader.apk", infoSame.apkName)
        assertFalse(infoSame.isNewerThanCurrent)

        val infoOlder = VersionComparator.parseGitHubReleaseJson(raw, "0.3.0")!!
        assertTrue(infoOlder.isNewerThanCurrent)
    }

    @Test
    fun playerFallbackEqBandsExistBeforePlaybackAndFollowPresets() {
        val initial = com.pontropy.ytplayer.player.PlayerController.buildFallbackEqBands(
            preset = com.pontropy.ytplayer.player.EqPresetMode.NORMAL,
        )
        assertEquals(5, initial.size)
        assertEquals(listOf("60 Hz", "230 Hz", "910 Hz", "3.6 kHz", "14 kHz"), initial.map { it.label })
        assertTrue(initial.all { it.levelMb == 0 })

        val bass = com.pontropy.ytplayer.player.PlayerController.buildFallbackEqBands(
            preset = com.pontropy.ytplayer.player.EqPresetMode.BASS_BOOST,
        )
        assertEquals(5, bass.size)
        assertTrue(bass[0].levelMb > 1000)
        assertTrue(bass[1].levelMb > 500)
        assertEquals(0, bass[3].levelMb)

        val custom = com.pontropy.ytplayer.player.PlayerController.buildFallbackEqBands(
            preset = com.pontropy.ytplayer.player.EqPresetMode.BASS_BOOST,
            isCustomEq = true,
            customBandLevelsMb = mapOf(0 to 900, 2 to -400),
        )
        assertEquals(900, custom[0].levelMb)
        assertEquals(0, custom[1].levelMb)
        assertEquals(-400, custom[2].levelMb)
    }
}
