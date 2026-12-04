"""Unit and backend integration tests for yt-tui v2.0.0 desktop features."""

from __future__ import annotations

import asyncio
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
from pathlib import Path
import threading
import time
import urllib.request

from yt_tui.config import DEFAULT_CUSTOM_PRESETS, AppConfig, load_config, save_config
from yt_tui.downloader import DownloadResult, VideoMetadata, build_ytdlp_command
from yt_tui.gui import GuiBackend
from yt_tui.presets import (
    AUDIO_ORIGINAL,
    QUALITY_1080P,
    QUALITY_AUDIO_MP3,
    DependencyStatus,
    get_ytdlp_preset_args,
)
from yt_tui.themes import DEFAULT_THEME
from yt_tui.youtube_api import (
    ChannelProfile,
    ChannelSearchEntry,
    ReleaseUpdateInfo,
    ResolvedStreamBundle,
    SearchResultEntry,
    YoutubeSearchPage,
    find_new_videos_since,
    format_relative_upload_date,
    is_remote_newer,
    parse_channel_browse_payload,
    parse_direct_stream_bundle,
    parse_github_release_json,
    parse_youtube_search_payload,
)


def _deps() -> DependencyStatus:
    return DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg", js_runtime="deno:deno.exe")


def test_presets_subtitles_and_sponsorblock_flags(tmp_path: Path) -> None:
    vid_args = get_ytdlp_preset_args(
        QUALITY_1080P,
        AUDIO_ORIGINAL,
        download_subtitles=True,
        sponsorblock=True,
    )
    assert "--write-subs" in vid_args
    assert "--write-auto-subs" in vid_args
    assert "ru,en" in vid_args
    assert "srt" in vid_args
    assert "--sponsorblock-remove" in vid_args
    assert "sponsor" in vid_args

    aud_args = get_ytdlp_preset_args(
        QUALITY_AUDIO_MP3,
        AUDIO_ORIGINAL,
        download_subtitles=True,
        sponsorblock=True,
    )
    assert "--write-subs" not in aud_args
    assert "--sponsorblock-remove" in aud_args

    cmd = build_ytdlp_command(
        yt_dlp_bin="yt-dlp",
        url="https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        quality=QUALITY_1080P,
        audio=AUDIO_ORIGINAL,
        output_dir=tmp_path,
        download_subtitles=True,
        sponsorblock=True,
    )
    assert "--write-subs" in cmd
    assert "--sponsorblock-remove" in cmd


def test_config_persists_v2_fields(tmp_path: Path) -> None:
    default_cfg = AppConfig()
    assert DEFAULT_CUSTOM_PRESETS == ("Музыка", "Подкасты", "Lo-Fi", "Игры", "Новинки")
    assert default_cfg.custom_search_presets == [
        "Музыка",
        "Подкасты",
        "Lo-Fi",
        "Игры",
        "Новинки",
    ]

    cfg_path = tmp_path / "config.json"
    cfg = AppConfig(
        download_subtitles=True,
        sponsorblock_enabled=True,
        recent_searches=["подкаст", "nothing phone"],
        custom_search_presets=["подкаст", "обзор"],
        subscribed_channels=[
            {
                "channel_id": "UC123456",
                "title": "TechDemo",
                "handle": "@techdemo",
                "avatar_url": "https://example.com/a.jpg",
                "subscriber_count_text": "500K подписчиков",
                "is_verified": True,
                "auto_download": True,
                "last_seen_video_id": "vid_001",
            }
        ],
        auto_check_subscriptions=False,
        auto_check_interval_hours=24,
        auto_download_subscriptions=True,
    )
    save_config(cfg, cfg_path)
    loaded, warn = load_config(cfg_path)
    assert warn is None
    assert loaded.theme == DEFAULT_THEME == "nothing-os"
    assert loaded.download_subtitles is True
    assert loaded.sponsorblock_enabled is True
    assert loaded.recent_searches == ["подкаст", "nothing phone"]
    assert loaded.custom_search_presets == ["подкаст", "обзор"]
    assert len(loaded.subscribed_channels) == 1
    assert loaded.subscribed_channels[0]["auto_download"] is True
    assert loaded.subscribed_channels[0]["last_seen_video_id"] == "vid_001"
    assert loaded.auto_check_subscriptions is False
    assert loaded.auto_check_interval_hours == 24
    assert loaded.auto_download_subscriptions is True


def test_relative_upload_date_formatting() -> None:
    assert format_relative_upload_date(published_text="3 days ago") == "3 дн. назад"
    assert format_relative_upload_date(published_text="2 weeks ago") == "2 нед. назад"
    assert format_relative_upload_date(published_text="5 months ago") == "5 мес. назад"
    assert format_relative_upload_date(published_text="1 year ago") == "1 год назад"
    assert format_relative_upload_date(published_text="2 years ago") == "2 года назад"
    assert format_relative_upload_date(is_live=True) == "В эфире"
    assert format_relative_upload_date(timestamp_seconds=1000.0, now_epoch=1000.0 + 8 * 86400) == "1 нед. назад"


def test_parse_youtube_search_and_channel_browse() -> None:
    sample_payload = {
        "contents": [
            {
                "channelRenderer": {
                    "channelId": "UCchan001",
                    "title": {"simpleText": "TechDemo"},
                    "subscriberCountText": {"simpleText": "@techdemo"},
                    "videoCountText": {"simpleText": "1.2M subscribers"},
                    "descriptionSnippet": {"runs": [{"text": "Tech & reviews"}]},
                    "ownerBadges": [{"metadataBadgeRenderer": {"style": "BADGE_STYLE_TYPE_VERIFIED"}}],
                }
            },
            {
                "videoRenderer": {
                    "videoId": "abcDEF12345",
                    "title": {"runs": [{"text": "Test Review"}]},
                    "ownerText": {"runs": [{"text": "TechDemo"}]},
                    "lengthText": {"simpleText": "10:15"},
                    "publishedTimeText": {"simpleText": "4 days ago"},
                    "shortViewCountText": {"simpleText": "250K views"},
                }
            },
            {
                "lockupViewModel": {
                    "contentId": "xyzXYZ98765",
                    "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                    "metadata": {
                        "lockupMetadataViewModel": {
                            "title": {"content": "Modern Lockup Video"},
                            "metadata": {
                                "contentMetadataViewModel": {
                                    "metadataRows": [
                                        {"metadataParts": [{"text": {"content": "CreatorTwo"}}]},
                                        {
                                            "metadataParts": [
                                                {"text": {"content": "50K views"}},
                                                {"text": {"content": "2 weeks ago"}},
                                            ]
                                        },
                                    ]
                                }
                            },
                        }
                    },
                }
            },
        ]
    }
    page = parse_youtube_search_payload(sample_payload)
    assert len(page.channels) == 1
    assert page.channels[0].channel_id == "UCchan001"
    assert page.channels[0].handle == "@techdemo"
    assert page.channels[0].is_verified is True

    assert len(page.videos) == 2
    assert page.videos[0].published_ago == "4 дн. назад"
    assert page.videos[1].published_ago == "2 нед. назад"

    browse_payload = {
        "header": {
            "pageHeaderRenderer": {
                "content": {
                    "pageHeaderViewModel": {
                        "title": {
                            "dynamicTextViewModel": {
                                "text": {"content": "TechDemo Official", "attachmentRuns": ["CHECK_CIRCLE"]}
                            }
                        },
                        "banner": {"imageBannerViewModel": {"image": {"sources": [{"url": "//cdn/b.jpg"}]}}},
                    }
                }
            }
        },
        "contents": [
            {
                "chipViewModel": {
                    "text": "Popular",
                    "tapCommand": {"innertubeCommand": {"continuationCommand": {"token": "POP_TOKEN_99"}}},
                }
            },
            *sample_payload["contents"][1:],
        ],
    }
    profile = parse_channel_browse_payload(browse_payload, page.channels[0])
    assert profile is not None
    assert profile.title == "TechDemo Official"
    assert profile.banner_url == "https://cdn/b.jpg"
    assert profile.popular_token == "POP_TOKEN_99"
    assert len(profile.latest_videos) == 2

    diff = find_new_videos_since(profile.latest_videos, last_seen_video_id="xyzXYZ98765")
    assert [v.id for v in diff] == ["abcDEF12345"]


def test_parse_direct_stream_bundle_1080p60_and_ota() -> None:
    dash_json = json.dumps(
        {
            "requested_formats": [
                {
                    "url": "https://cdn.example/video1080.mp4",
                    "vcodec": "avc1.64002a",
                    "acodec": "none",
                    "height": 1080,
                    "fps": 60,
                    "http_headers": {"User-Agent": "CustomAgent/1.0"},
                },
                {
                    "url": "https://cdn.example/audio.m4a",
                    "vcodec": "none",
                    "acodec": "mp4a.40.2",
                },
            ]
        }
    )
    bundle = parse_direct_stream_bundle(dash_json, is_audio_only=False)
    assert bundle is not None
    assert bundle.stream_url == "https://cdn.example/video1080.mp4"
    assert bundle.audio_stream_url == "https://cdn.example/audio.m4a"
    assert bundle.user_agent == "CustomAgent/1.0"
    assert bundle.height == 1080
    assert bundle.fps == 60

    audio_bundle = parse_direct_stream_bundle(dash_json, is_audio_only=True)
    assert audio_bundle is not None
    assert audio_bundle.stream_url == "https://cdn.example/audio.m4a"
    assert audio_bundle.audio_stream_url is None

    assert is_remote_newer("2.0.0", "v2.1.0") is True
    assert is_remote_newer("2.0.0", "v2.0.0") is False
    rel = parse_github_release_json(
        json.dumps(
            {
                "tag_name": "v2.1.0",
                "name": "Desktop v2.1.0",
                "body": "Changelog here",
                "html_url": "https://github.com/Pontropy/yt-downloader-desktop/releases/tag/v2.1.0",
                "assets": [
                    {
                        "name": "yt-tui-2.1.0.zip",
                        "browser_download_url": "https://github.com/x.zip",
                        "size": 100,
                    },
                    {
                        "name": "YT.Downloader.exe",
                        "browser_download_url": "https://github.com/YT.Downloader.exe",
                        "size": 5000,
                    },
                ],
            }
        ),
        "2.0.0",
    )
    assert rel is not None
    assert rel.is_newer_than_current is True
    assert rel.asset_name == "YT.Downloader.exe"


def test_gui_backend_search_channels_and_subscription_autodownload(tmp_path: Path) -> None:
    cfg_path = tmp_path / "config.json"
    vid_dir = tmp_path / "Videos"
    mus_dir = tmp_path / "Music"

    ch = ChannelSearchEntry(
        channel_id="UCauto1",
        title="AutoChannel",
        handle="@autoch",
        subscriber_count_text="100K подписчиков",
    )
    old_vid = SearchResultEntry(
        id="oldVid12345",
        url="https://www.youtube.com/watch?v=oldVid12345",
        title="Old Episode",
        artist="AutoChannel",
        published_ago="2 нед. назад",
    )
    new_vid = SearchResultEntry(
        id="newVid12345",
        url="https://www.youtube.com/watch?v=newVid12345",
        title="Brand New Episode",
        artist="AutoChannel",
        published_ago="1 ч. назад",
    )
    popular_vid = SearchResultEntry(
        id="popVid12345",
        url="https://www.youtube.com/watch?v=popVid12345",
        title="Most Viewed Hit",
        artist="AutoChannel",
        published_ago="1 год назад",
    )

    check_count = 0

    def _fake_search(q: str, **kwargs):
        return YoutubeSearchPage(videos=[old_vid], channels=[ch])

    def _fake_channel(entry: ChannelSearchEntry, **kwargs):
        nonlocal check_count
        check_count += 1
        videos = [old_vid] if check_count == 1 else [new_vid, old_vid]
        return ChannelProfile(
            channel_id=entry.channel_id,
            title=entry.title,
            handle=entry.handle,
            latest_videos=videos,
            popular_token="POP123",
        )

    def _fake_popular(token: str, title: str, **kwargs):
        return [popular_vid]

    class _NoopDownloader:
        async def download(self, **kwargs):
            await asyncio.sleep(0.05)
            return DownloadResult(success=True, file_path=tmp_path / "out.mp4")

        async def cancel(self):
            return None

    backend = GuiBackend(
        config_path=cfg_path,
        video_dir=vid_dir,
        music_dir=mus_dir,
        downloader_factory=_NoopDownloader,
        dependency_checker=_deps,
        auto_clipboard=False,
        start_loop=True,
        search_fetcher=_fake_search,
        channel_fetcher=_fake_channel,
        channel_popular_fetcher=_fake_popular,
    )
    try:
        # 1. Search + history + custom tags
        backend.search_media("подкаст", mode="youtube")
        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline:
            st = backend.get_state()
            if not st["search"]["loading"] and st["search"]["videos"]:
                break
            time.sleep(0.02)
        assert st["config"]["recent_searches"] == ["подкаст"]
        assert len(st["search"]["channels"]) == 1

        backend.save_custom_search_presets(["подкаст", "тест"])
        assert backend.get_state()["config"]["custom_search_presets"] == ["подкаст", "тест"]
        backend.remove_search_history("подкаст")
        assert backend.get_state()["config"]["recent_searches"] == []

        # 2. Channel profile + popular tab
        backend.open_channel_profile(ch.to_dict())
        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline:
            st = backend.get_state()
            if not st["channel"]["loading"]:
                break
            time.sleep(0.02)
        assert st["channel"]["profile"]["latest_videos"][0]["id"] == "oldVid12345"

        backend.load_channel_popular()
        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline:
            st = backend.get_state()
            if st["channel"]["popular_videos"]:
                break
            time.sleep(0.02)
        assert st["channel"]["popular_videos"][0]["id"] == "popVid12345"

        # 3. Subscribe + toggle auto-download + detect new release -> enqueues 1080p
        backend.toggle_subscribe(st["channel"]["profile"])
        backend.toggle_channel_auto_download("UCauto1")
        backend.check_subscriptions_now()
        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline:
            st = backend.get_state()
            if not st["subscriptions"]["checking"] and st["queue"]:
                break
            time.sleep(0.02)
        assert any("newVid12345" in q["url"] and q["quality"] == "1080p" for q in st["queue"])
    finally:
        backend.shutdown()


def test_gui_backend_online_player_and_local_range_proxy(tmp_path: Path) -> None:
    received_headers: list[tuple[str | None, str | None]] = []
    payload_bytes = b"0123456789ABCDEF"

    class _UpstreamHandler(BaseHTTPRequestHandler):
        def log_message(self, format, *args):
            return

        def do_GET(self):
            received_headers.append((self.headers.get("User-Agent"), self.headers.get("Range")))
            self.send_response(206)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Content-Range", "bytes 0-4/16")
            self.send_header("Content-Length", "5")
            self.end_headers()
            self.wfile.write(payload_bytes[:5])

    srv = HTTPServer(("127.0.0.1", 0), _UpstreamHandler)
    srv_thread = threading.Thread(target=srv.serve_forever, daemon=True)
    srv_thread.start()
    upstream_url = f"http://127.0.0.1:{srv.server_address[1]}/video.mp4"

    backend = GuiBackend(
        config_path=tmp_path / "cfg.json",
        video_dir=tmp_path / "V",
        music_dir=tmp_path / "M",
        dependency_checker=_deps,
        auto_clipboard=False,
        start_loop=False,
        stream_resolver=lambda yt_dlp_bin, url, **kw: ResolvedStreamBundle(
            stream_url=upstream_url,
            audio_stream_url=None,
            user_agent="TestPlayerUA/2.0",
            height=1080,
            fps=60.0,
        ),
    )
    try:
        backend.play_online({"url": "https://www.youtube.com/watch?v=dQw4w9WgXcQ", "title": "Clip"})
        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline:
            st = backend.get_state()
            if not st["player"]["loading"]:
                break
            time.sleep(0.02)
        proxy_url = st["player"]["stream_url"]
        assert proxy_url.startswith("http://127.0.0.1:")

        req = urllib.request.Request(proxy_url, headers={"Range": "bytes=0-4"})
        with urllib.request.urlopen(req, timeout=3.0) as resp:
            assert resp.status == 206
            assert resp.read() == b"01234"

        assert received_headers == [("TestPlayerUA/2.0", "bytes=0-4")]
    finally:
        backend.shutdown()
        srv.shutdown()
        srv.server_close()


def test_gui_backend_prompt_subtitles_sponsorblock_and_ota(tmp_path: Path) -> None:
    captured_calls: list[dict[str, object]] = []

    class _SpyDownloader:
        async def download(
            self,
            yt_dlp_bin,
            url,
            quality,
            audio,
            output_dir,
            on_update,
            format_suffix=None,
            download_subtitles=False,
            sponsorblock=False,
        ):
            captured_calls.append(
                {"download_subtitles": download_subtitles, "sponsorblock": sponsorblock}
            )
            return DownloadResult(success=True, file_path=output_dir / "clip.mp4")

        async def cancel(self):
            return None

    async def _fake_meta(yt_dlp_bin: str, url: str, **kwargs):
        return (
            VideoMetadata(
                url=url,
                title="Demo",
                max_height=1080,
                formats_probed=True,
                available_video_qualities=("1080p", "720p"),
            ),
            None,
        )

    backend = GuiBackend(
        config_path=tmp_path / "cfg.json",
        video_dir=tmp_path / "V",
        music_dir=tmp_path / "M",
        downloader=_SpyDownloader(),
        metadata_fetcher=_fake_meta,
        dependency_checker=_deps,
        auto_clipboard=False,
        start_loop=True,
        release_checker=lambda cur, repo, **kw: ReleaseUpdateInfo(
            tag_name="v2.1.0",
            release_name="Release 2.1.0",
            notes="New features",
            html_url="https://github.com/Pontropy/yt-downloader-desktop/releases/tag/v2.1.0",
            is_newer_than_current=True,
        ),
    )
    try:
        backend.open_download_prompt("https://www.youtube.com/watch?v=dQw4w9WgXcQ")
        backend.confirm_download(["1080p"], [], download_subtitles=True, sponsorblock=True)
        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline:
            if captured_calls:
                break
            time.sleep(0.02)
        assert captured_calls == [{"download_subtitles": True, "sponsorblock": True}]

        backend.check_app_updates()
        deadline = time.monotonic() + 3.0
        while time.monotonic() < deadline:
            st = backend.get_state()
            if not st["app_update"]["checking"] and st["app_update"]["latest"]:
                break
            time.sleep(0.02)
        assert st["app_update"]["available"] is True
        assert st["app_update"]["latest"]["tag_name"] == "v2.1.0"
    finally:
        backend.shutdown()


def test_parse_ytmusic_search_payload_and_stream_headers_forwarding(tmp_path: Path) -> None:
    from yt_tui.youtube_api import parse_ytmusic_search_payload

    sample = json.dumps(
        {
            "contents": [
                {
                    "musicResponsiveListItemRenderer": {
                        "playlistItemData": {"videoId": "khnokW3Mw24"},
                        "flexColumns": [
                            {
                                "musicResponsiveListItemFlexColumnRenderer": {
                                    "text": {"runs": [{"text": "Instant Crush"}]}
                                }
                            },
                            {
                                "musicResponsiveListItemFlexColumnRenderer": {
                                    "text": {"runs": [{"text": "Daft Punk • Random Access Memories • 5:38"}]}
                                }
                            },
                            {
                                "musicResponsiveListItemFlexColumnRenderer": {
                                    "text": {"runs": [{"text": "1.2B plays"}]}
                                }
                            },
                        ],
                        "thumbnail": {
                            "musicThumbnailRenderer": {
                                "thumbnail": {"thumbnails": [{"url": "https://img.example/cover.jpg"}]}
                            }
                        },
                    }
                }
            ]
        }
    )
    items = parse_ytmusic_search_payload(sample)
    assert len(items) == 1
    assert items[0].is_music is True
    assert items[0].artist == "Daft Punk"
    assert items[0].duration_seconds == 338
    assert items[0].view_count_text == "1.2B прослушиваний"
    assert items[0].thumbnail_url == "https://img.example/cover.jpg"

    bundle = parse_direct_stream_bundle(
        json.dumps(
            {
                "requested_formats": [
                    {
                        "url": "https://cdn.example/v.mp4",
                        "vcodec": "avc1.64002A",
                        "acodec": "none",
                        "height": 1080,
                        "fps": 60,
                        "http_headers": {
                            "User-Agent": "Chrome/157",
                            "Sec-Fetch-Mode": "navigate",
                        },
                    },
                    {
                        "url": "https://cdn.example/a.m4a",
                        "vcodec": "none",
                        "acodec": "mp4a.40.2",
                        "http_headers": {"User-Agent": "AudioUA/1"},
                    },
                ]
            }
        )
    )
    assert bundle is not None
    assert bundle.headers["Sec-Fetch-Mode"] == "navigate"
    assert bundle.audio_headers["User-Agent"] == "AudioUA/1"


def test_bundled_runtime_extraction_and_qjs_discovery(tmp_path: Path, monkeypatch) -> None:
    import os
    import tarfile
    from yt_tui.presets import check_dependencies, find_js_runtime
    from yt_tui.runtime_bundle import ensure_bundled_runtime_tools

    # Build a synthetic runtime_bundle.tar.xz archive with dummy tools
    stage = tmp_path / "src_tools"
    stage.mkdir()
    for name in ("yt-dlp.exe", "ffmpeg.exe", "ffprobe.exe", "qjs.exe"):
        (stage / name).write_bytes(b"MZ_TEST")
    archive = tmp_path / "runtime_bundle.tar.xz"
    with tarfile.open(archive, "w:xz") as tf:
        for f in stage.iterdir():
            tf.add(f, arcname=f.name)

    target_bin = tmp_path / "localapp" / "YT Downloader" / "bin"
    monkeypatch.setenv("PATH", "")

    extracted = ensure_bundled_runtime_tools(
        archive_path=archive,
        target_dir=target_bin,
        version="2.0.1",
    )
    assert extracted == target_bin
    assert (target_bin / ".bundle_version").read_text(encoding="utf-8") == "2.0.1"
    assert (target_bin / "yt-dlp.exe").is_file()
    assert (target_bin / "ffmpeg.exe").is_file()
    assert (target_bin / "ffprobe.exe").is_file()
    assert (target_bin / "qjs.exe").is_file()
    assert str(target_bin) in os.environ["PATH"]

    # Second invocation skips extraction cleanly if sentinel matches
    archive.unlink()
    reused = ensure_bundled_runtime_tools(
        archive_path=archive,
        target_dir=target_bin,
        version="2.0.1",
    )
    assert reused == target_bin

    # Presets dependency discovery detects all bundled executables cleanly on empty system PATH
    if os.name == "nt":
        deps = check_dependencies()
        assert deps.all_available is True
        assert deps.js_runtime == "quickjs"
        assert find_js_runtime() is not None
