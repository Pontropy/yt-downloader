"""End-to-end Textual TUI tests for dynamic format probing, monotonic progress, and settings."""

from __future__ import annotations

import asyncio
from pathlib import Path

import pytest
from textual.widgets import Button, Checkbox, Input, Label, Select, TabbedContent

from yt_tui.app import YouTubeDownloaderApp, _compute_monotonic_item_percent
from yt_tui.config import load_config
from yt_tui.downloader import (
    AudioTrackOption,
    DownloadResult,
    DownloadUpdate,
    PlaylistEntry,
    QueueItem,
    VideoMetadata,
)
from yt_tui.presets import (
    AUDIO_ORIGINAL,
    AUDIO_RU,
    QUALITY_1080P,
    QUALITY_1440P,
    QUALITY_2160P,
    QUALITY_360P,
    QUALITY_640X480,
    QUALITY_720P,
    QUALITY_AUDIO_FLAC,
    QUALITY_AUDIO_M4A,
    QUALITY_AUDIO_MP3,
    QUALITY_AUDIO_OPUS,
    QUALITY_MAX,
    DependencyStatus,
)
from yt_tui.screens import DownloadPromptScreen, SettingsScreen, UrlInput
from yt_tui.themes import VALID_THEMES


class _FakeDownloader:
    def __init__(
        self,
        results: list[DownloadResult] | DownloadResult | None = None,
        delay: float = 0.0,
        recorder: list[dict[str, object]] | None = None,
    ) -> None:
        if results is None:
            self._results = [DownloadResult(success=True, file_path=Path("out.mp4"))]
        elif isinstance(results, list):
            self._results = list(results)
        else:
            self._results = [results]
        self.calls: list[dict[str, object]] = recorder if recorder is not None else []
        self._delay = delay
        self.is_running = False

    async def download(
        self,
        yt_dlp_bin: str,
        url: str,
        quality: str,
        audio: str,
        output_dir: Path,
        on_update,
        format_suffix: str | None = None,
        use_staging: bool = True,
    ) -> DownloadResult:
        self.is_running = True
        self.calls.append(
            {
                "yt_dlp_bin": yt_dlp_bin,
                "url": url,
                "quality": quality,
                "audio": audio,
                "output_dir": output_dir,
                "format_suffix": format_suffix,
            }
        )
        on_update(DownloadUpdate(stage="downloading", stream_started=True, percent=0.0))
        on_update(
            DownloadUpdate(
                stage="downloading",
                percent=60.0,
                status_text="Скачивание: 60.0% • 4.0MiB/s",
                log_line=f"Источник [{quality}]",
                log_level="accent",
            )
        )
        if self._delay > 0:
            await asyncio.sleep(self._delay)
        on_update(
            DownloadUpdate(
                stage="merging",
                percent=None,
                status_text="Финализация...",
            )
        )
        self.is_running = False
        if len(self._results) > 1:
            return self._results.pop(0)
        return self._results[0]

    async def cancel(self) -> None:
        self.is_running = False


async def _no_meta(_bin: str, _url: str) -> tuple[VideoMetadata | None, str | None]:
    return None, "disabled"


def test_monotonic_item_percent_prevents_backward_jumps() -> None:
    item = QueueItem(item_id=1, url="u", quality=QUALITY_1080P, audio=AUDIO_ORIGINAL)
    item.stream_index = 1
    p1 = _compute_monotonic_item_percent(item, DownloadUpdate(stage="downloading", percent=80.0))
    assert p1 == pytest.approx(68.0)

    # Stream 2 starts at 0%: percent must NOT jump backwards from 68% to 0%!
    item.stream_index = 2
    p2 = _compute_monotonic_item_percent(item, DownloadUpdate(stage="downloading", percent=0.0))
    assert p2 == pytest.approx(85.0)
    assert p2 >= p1

    # Simulated VPN reconnect/retry at 10% inside stream 2 must not drop below 85%
    p3 = _compute_monotonic_item_percent(item, DownloadUpdate(stage="downloading", percent=10.0))
    assert p3 == pytest.approx(86.3)

    p4 = _compute_monotonic_item_percent(item, DownloadUpdate(stage="merging", percent=None))
    assert p4 == pytest.approx(99.0)


def test_tui_shows_missing_dependency_warning(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path=None, ffmpeg_path="/usr/bin/ffmpeg"),
    )

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=tmp_path / "config.json",
            video_dir=tmp_path / "YouTube",
            music_dir=tmp_path / "YouTube Music",
            metadata_fetcher=_no_meta,
            auto_clipboard=False,
        )
        async with app.run_test() as pilot:
            await pilot.pause()
            banner = app.screen.query_one("#dep-warning")
            assert banner.has_class("-visible")

    asyncio.run(_run())


def test_tui_settings_separate_video_music_folders_proxy_and_cookies(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg"),
    )
    cfg_path = tmp_path / "config.json"
    custom_video_dir = tmp_path / "MyVideoDir"
    custom_music_dir = tmp_path / "MyMusicDir"

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=cfg_path,
            metadata_fetcher=_no_meta,
            auto_clipboard=False,
        )
        async with app.run_test(size=(100, 30)) as pilot:
            await pilot.pause()
            # MainScreen no longer holds format checkboxes
            assert not app.screen.query("#chk-640x480")

            await pilot.press("escape", "s")
            await pilot.pause()
            assert isinstance(app.screen, SettingsScreen)
            assert not app.screen.query("#set-chk-640x480")

            app.screen.query_one("#set-video-audio", Select).value = AUDIO_RU
            app.screen.query_one("#set-video-dir-input", Input).value = str(custom_video_dir)

            tabs = app.screen.query_one("#settings-tabs", TabbedContent)
            tabs.active = "tab-music"
            await pilot.pause()
            app.screen.query_one("#set-music-dir-input", Input).value = str(custom_music_dir)

            tabs.active = "tab-general"
            await pilot.pause()
            app.screen.query_one("#settings-conc-select", Select).value = 4
            app.screen.query_one("#settings-theme-select", Select).value = "nothing-os"
            app.screen.query_one("#settings-proxy-input", Input).value = "http://127.0.0.1:8080"
            app.screen.query_one("#settings-cookies-select", Select).value = "chrome"
            await pilot.pause()

            await pilot.click("#settings-save-btn")
            await pilot.pause()

            assert app.theme == "nothing-os"
            assert str(custom_video_dir) in str(
                app.screen.query_one("#video-info-label", Label).content
            )
            assert str(custom_music_dir) in str(
                app.screen.query_one("#music-info-label", Label).content
            )

        saved, warn = load_config(cfg_path)
        assert warn is None
        assert saved.video_audio == AUDIO_RU
        assert saved.video_dir == str(custom_video_dir)
        assert saved.music_audio == AUDIO_ORIGINAL
        assert saved.music_dir == str(custom_music_dir)
        assert saved.max_concurrent == 4
        assert saved.theme == "nothing-os"
        assert saved.proxy == "http://127.0.0.1:8080"
        assert saved.cookies_browser == "chrome"

    asyncio.run(_run())


def test_tui_per_video_format_check_filters_unavailable_and_downloads_parallel(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg"),
    )
    cfg_path = tmp_path / "config.json"
    v_dir = tmp_path / "Videos"
    m_dir = tmp_path / "Music"

    calls: list[dict[str, object]] = []
    active_counter = 0
    peak_concurrent = 0

    class _ConcurrentFakeDownloader(_FakeDownloader):
        async def download(
            self,
            yt_dlp_bin: str,
            url: str,
            quality: str,
            audio: str,
            output_dir: Path,
            on_update,
            format_suffix: str | None = None,
            use_staging: bool = True,
        ) -> DownloadResult:
            nonlocal active_counter, peak_concurrent
            active_counter += 1
            peak_concurrent = max(peak_concurrent, active_counter)
            try:
                await super().download(
                    yt_dlp_bin, url, quality, audio, output_dir, on_update, format_suffix, use_staging
                )
                return DownloadResult(success=True, file_path=output_dir / f"demo_{quality}.dat")
            finally:
                active_counter -= 1

    async def _multi_lang_meta(_bin: str, url: str) -> tuple[VideoMetadata | None, str | None]:
        return (
            VideoMetadata(
                url=url,
                title="Multi Lang Video",
                channel="Creator",
                duration_str="01:30",
                has_ru_audio=True,
                has_original_audio=True,
                max_height=1080,
                available_audio_tracks=(
                    AudioTrackOption("original", "Оригинал", is_original=True),
                    AudioTrackOption("en", "English (en, оригинал)", is_original=True),
                    AudioTrackOption("es", "Español (es, дубляж)", is_original=False),
                    AudioTrackOption("ru", "Русский (ru)", is_original=False),
                ),
                available_video_qualities=(
                    QUALITY_360P,
                    QUALITY_640X480,
                    QUALITY_720P,
                    QUALITY_1080P,
                    QUALITY_MAX,
                ),
                available_music_qualities=(
                    QUALITY_AUDIO_MP3,
                    QUALITY_AUDIO_FLAC,
                    QUALITY_AUDIO_M4A,
                    QUALITY_AUDIO_OPUS,
                ),
                video_format_notes=((QUALITY_MAX, "до 1080p"),),
                music_format_notes=(
                    (QUALITY_AUDIO_M4A, "AAC 128k"),
                    (QUALITY_AUDIO_OPUS, "154k"),
                ),
                formats_probed=True,
            ),
            None,
        )

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=cfg_path,
            video_dir=v_dir,
            music_dir=m_dir,
            downloader_factory=lambda: _ConcurrentFakeDownloader(delay=0.06, recorder=calls),
            metadata_fetcher=_multi_lang_meta,
            auto_clipboard=False,
        )
        app._config.video_audio = AUDIO_RU
        app._config.music_audio = AUDIO_ORIGINAL
        app._config.max_concurrent = 4

        async with app.run_test(size=(100, 30)) as pilot:
            await pilot.pause()

            url_input = app.screen.query_one("#url-input", UrlInput)
            url_input.focus()
            url_input.value = "https://www.youtube.com/watch?v=multi"
            await asyncio.sleep(0.75)
            await pilot.pause()
            await pilot.press("enter")
            await pilot.pause()

            assert isinstance(app.screen, DownloadPromptScreen)
            # 2K/4K must be hidden because video max_height=1080
            assert app.screen.query_one("#pm-chk-1080p", Checkbox).display is True
            assert app.screen.query_one("#pm-chk-1440p", Checkbox).display is False
            assert app.screen.query_one("#pm-chk-2160p", Checkbox).display is False
            # Audio format label shows probed AAC bitrate
            assert "AAC 128k" in str(app.screen.query_one("#pm-chk-m4a", Checkbox).label)

            app.screen.query_one("#pm-chk-640x480", Checkbox).value = True
            app.screen.query_one("#pm-chk-720p", Checkbox).value = True
            app.screen.query_one("#pm-chk-1080p", Checkbox).value = True
            app.screen.query_one("#pm-chk-max", Checkbox).value = True
            app.screen.query_one("#pm-chk-mp3", Checkbox).value = True
            app.screen.query_one("#pm-chk-flac", Checkbox).value = True
            app.screen.query_one("#pm-chk-m4a", Checkbox).value = True

            audio_select = app.screen.query_one("#prompt-audio-select", Select)
            audio_select.value = "es"
            await pilot.click("#prompt-start-btn")
            await pilot.pause()

            for _ in range(30):
                await asyncio.sleep(0.03)
                await pilot.pause()
                if not app.is_downloading:
                    break

            assert len(calls) == 7
            assert peak_concurrent >= 2

            by_quality = {c["quality"]: c for c in calls}
            assert by_quality[QUALITY_640X480]["output_dir"] == v_dir / "640x480"
            assert (v_dir / "640x480").is_dir()
            assert by_quality[QUALITY_640X480]["audio"] == "es"
            assert by_quality[QUALITY_640X480]["format_suffix"] is None

            assert by_quality[QUALITY_720P]["output_dir"] == v_dir / "720p"
            assert (v_dir / "720p").is_dir()
            assert by_quality[QUALITY_1080P]["output_dir"] == v_dir / "1080p"
            assert (v_dir / "1080p").is_dir()
            assert by_quality[QUALITY_1080P]["format_suffix"] is None
            assert by_quality[QUALITY_MAX]["output_dir"] == v_dir / "Макс MP4"
            assert (v_dir / "Макс MP4").is_dir()

            assert by_quality[QUALITY_AUDIO_M4A]["output_dir"] == m_dir
            assert by_quality[QUALITY_AUDIO_M4A]["audio"] == "es"

            assert len(app.queue_items) == 7
            assert all(it.status == "done" for it in app.queue_items)

    asyncio.run(_run())


def test_tui_prompt_probes_music_on_demand_when_clicked_immediately(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg"),
    )
    calls: list[dict[str, object]] = []

    async def _audio_only_meta(_bin: str, url: str) -> tuple[VideoMetadata | None, str | None]:
        await asyncio.sleep(0.05)
        return (
            VideoMetadata(
                url=url,
                title="Only Audio Track",
                channel="Band",
                is_music=True,
                available_video_qualities=(),
                available_music_qualities=(QUALITY_AUDIO_MP3, QUALITY_AUDIO_M4A, QUALITY_AUDIO_OPUS),
                music_format_notes=((QUALITY_AUDIO_OPUS, "160k"),),
                formats_probed=True,
            ),
            None,
        )

    async def _run() -> None:
        m_dir = tmp_path / "YouTube Music"
        app = YouTubeDownloaderApp(
            config_path=tmp_path / "config.json",
            video_dir=tmp_path / "YouTube",
            music_dir=m_dir,
            downloader=_FakeDownloader(recorder=calls),  # type: ignore[arg-type]
            metadata_fetcher=_audio_only_meta,
            auto_clipboard=False,
        )
        async with app.run_test(size=(100, 30)) as pilot:
            await pilot.pause()
            url_input = app.screen.query_one("#url-input", UrlInput)
            url_input.value = "https://music.youtube.com/watch?v=track_now"
            # Immediately click Download before 550ms preview debounce finishes
            await pilot.click("#download-btn")
            await pilot.pause()
            assert isinstance(app.screen, DownloadPromptScreen)

            # Wait for on-demand probe inside DownloadPromptScreen
            await asyncio.sleep(0.15)
            await pilot.pause()

            # Video checkboxes hidden cleanly, OPUS visible, M4A pre-checked
            assert app.screen.query_one("#pm-chk-max", Checkbox).display is False
            assert app.screen.query_one("#pm-chk-opus", Checkbox).display is True
            assert "160k" in str(app.screen.query_one("#pm-chk-opus", Checkbox).label)

            await pilot.click("#prompt-start-btn")
            await pilot.pause()
            await asyncio.sleep(0.08)
            await pilot.pause()

            assert len(calls) == 1
            assert calls[0]["output_dir"] == m_dir
            assert calls[0]["quality"] in {QUALITY_AUDIO_M4A, QUALITY_AUDIO_MP3, QUALITY_AUDIO_OPUS}

    asyncio.run(_run())


def test_tui_open_both_folders_and_auto_clipboard_preview(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    opened_paths: list[Path] = []
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg"),
    )
    monkeypatch.setattr(
        "yt_tui.app.open_folder_in_os",
        lambda path: (opened_paths.append(path) or True, None),
    )
    monkeypatch.setattr(
        "yt_tui.app.read_clipboard",
        lambda: "https://music.youtube.com/watch?v=track1",
    )

    async def _fake_meta(_bin: str, url: str) -> tuple[VideoMetadata | None, str | None]:
        return (
            VideoMetadata(
                url=url,
                title="Midnight City [Official]",
                channel="M83",
                duration_str="04:04",
                has_ru_audio=False,
                has_original_audio=True,
                is_music=True,
            ),
            None,
        )

    v_dir = tmp_path / "YouTube"
    m_dir = tmp_path / "YouTube Music"

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=tmp_path / "config.json",
            video_dir=v_dir,
            music_dir=m_dir,
            downloader=_FakeDownloader(
                DownloadResult(success=False, error_message="ERROR: HTTP 403")
            ),  # type: ignore[arg-type]
            metadata_fetcher=_fake_meta,
            auto_clipboard=True,
        )
        async with app.run_test() as pilot:
            await pilot.pause()
            await asyncio.sleep(0.15)
            await pilot.pause()

            url_input = app.screen.query_one("#url-input", UrlInput)
            assert url_input.value == "https://music.youtube.com/watch?v=track1"
            assert "Midnight City [Official]" in str(
                app.screen.query_one("#preview-label", Label).content
            )

            await pilot.press("escape", "o", "m")
            await pilot.pause()
            assert opened_paths == [v_dir, m_dir]

            await pilot.click("#download-btn")
            await pilot.pause()
            assert isinstance(app.screen, DownloadPromptScreen)
            await pilot.click("#prompt-start-btn")
            await pilot.pause()
            await asyncio.sleep(0.05)
            await pilot.pause()
            assert app.queue_items[0].status == "error"

    asyncio.run(_run())


def test_tui_layout_fits_80x24_and_typing_hotkeys_in_input(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg"),
    )

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=tmp_path / "config.json",
            video_dir=tmp_path / "YouTube",
            music_dir=tmp_path / "YouTube Music",
            metadata_fetcher=_no_meta,
            auto_clipboard=False,
        )
        async with app.run_test(size=(80, 24)) as pilot:
            await pilot.pause()

            hotkey_bar = app.screen.query_one("#hotkey-bar")
            hotkey_content = hotkey_bar.content
            assert hotkey_content.plain == (
                "[Enter] Скачать  [s] Настройки  [o] Видео  [m] Музыка  [q] Выход"
            )
            assert all(
                span.style not in ("s", "strike", "overline")
                for span in hotkey_content.spans
            )
            bottom_split = app.screen.query_one("#bottom-split")
            assert bottom_split.region.y + bottom_split.region.height <= hotkey_bar.region.y
            assert bottom_split.region.height >= 5

            await pilot.press("s", "t", "o", "m", "q")
            await pilot.pause()
            url_input = app.screen.query_one("#url-input", UrlInput)
            assert url_input.value == "stomq"
            assert not isinstance(app.screen, SettingsScreen)

            await pilot.press("escape", "s")
            await pilot.pause()
            assert isinstance(app.screen, SettingsScreen)
            dialog = app.screen.query_one("#settings-dialog")
            assert dialog.region.y >= 0
            assert dialog.region.y + dialog.region.height <= 24

            await pilot.press("escape")
            await pilot.pause()
            assert not isinstance(app.screen, SettingsScreen)

            url_input.value = "https://youtu.be/fit80x24"
            await pilot.click("#download-btn")
            await pilot.pause()
            assert isinstance(app.screen, DownloadPromptScreen)
            prompt_dialog = app.screen.query_one("#prompt-dialog")
            assert prompt_dialog.region.y >= 0
            assert prompt_dialog.region.y + prompt_dialog.region.height <= 24
            await pilot.press("escape")
            await pilot.pause()
            assert not isinstance(app.screen, DownloadPromptScreen)

    asyncio.run(_run())


def test_tui_theme_hidden_in_settings_with_preview_and_revert(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg"),
    )
    cfg_path = tmp_path / "config.json"

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=cfg_path,
            video_dir=tmp_path / "YouTube",
            music_dir=tmp_path / "YouTube Music",
            metadata_fetcher=_no_meta,
            auto_clipboard=False,
        )
        async with app.run_test(size=(100, 30)) as pilot:
            await pilot.pause()
            assert app.theme == "nothing-os"
            for theme_id in VALID_THEMES:
                assert theme_id in app.available_themes

            assert not app.screen.query("#theme-btn")
            assert str(app.screen.query_one("#brand-title", Label).content) == "◆ YT Downloader"

            await pilot.press("escape", "t")
            await pilot.pause()
            assert app.theme == "nothing-os"

            await pilot.press("s")
            await pilot.pause()
            assert isinstance(app.screen, SettingsScreen)
            app.screen.query_one("#settings-tabs", TabbedContent).active = "tab-general"
            await pilot.pause()
            app.screen.query_one("#settings-theme-select", Select).value = "material-3"
            await pilot.pause()
            assert app.theme == "material-3"

            await pilot.press("escape")
            await pilot.pause()
            assert app.theme == "nothing-os"

            await pilot.press("escape", "s")
            await pilot.pause()
            app.screen.query_one("#settings-tabs", TabbedContent).active = "tab-general"
            await pilot.pause()
            app.screen.query_one("#settings-theme-select", Select).value = "crimson-black"
            await pilot.pause()
            await pilot.click("#settings-save-btn")
            await pilot.pause()
            assert app.theme == "crimson-black"
            assert str(app.screen.query_one("#brand-title", Label).content) == "◆ YT Downloader"

        saved, warn = load_config(cfg_path)
        assert warn is None
        assert saved.theme == "crimson-black"

    asyncio.run(_run())


def test_tui_settings_cookies_file_and_playlist_enqueue(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg", js_runtime="deno"),
    )
    cookies_txt = tmp_path / "yt_cookies.txt"
    cookies_txt.write_text("# Netscape HTTP Cookie File\n", encoding="utf-8")
    cfg_path = tmp_path / "config.json"

    fake_dl = _FakeDownloader(results=[DownloadResult(success=True, file_path=tmp_path / "a.mp4")] * 2)

    async def _pl_fetch(_bin: str, _url: str, **_kwargs):
        return (
            "Test Playlist",
            [
                PlaylistEntry("p1", "Track One", "https://www.youtube.com/watch?v=p1", "01:00"),
                PlaylistEntry("p2", "Track Two", "https://www.youtube.com/watch?v=p2", "02:00"),
            ],
            None,
        )

    monkeypatch.setattr("yt_tui.app.fetch_playlist_entries", _pl_fetch)

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=cfg_path,
            video_dir=tmp_path / "V",
            music_dir=tmp_path / "M",
            downloader=fake_dl,  # type: ignore[arg-type]
            metadata_fetcher=_no_meta,
            auto_clipboard=False,
        )
        async with app.run_test(size=(100, 30)) as pilot:
            await pilot.pause()
            await pilot.press("escape", "s")
            await pilot.pause()
            assert isinstance(app.screen, SettingsScreen)
            app.screen.query_one("#settings-tabs", TabbedContent).active = "tab-general"
            await pilot.pause()
            app.screen.query_one("#settings-cookies-file-input", Input).value = str(cookies_txt)
            await pilot.click("#settings-save-btn")
            await pilot.pause()
            assert app.current_config.cookies_file == str(cookies_txt)

            url_input = app.screen.query_one("#url-input", UrlInput)
            url_input.value = "https://www.youtube.com/playlist?list=PLTEST"
            await pilot.click("#download-btn")
            await pilot.pause()
            assert isinstance(app.screen, DownloadPromptScreen)
            await pilot.click("#prompt-playlist-btn")
            for _ in range(15):
                await asyncio.sleep(0.02)
                await pilot.pause()
            await pilot.click("#prompt-start-btn")
            for _ in range(20):
                await asyncio.sleep(0.02)
                await pilot.pause()

            assert len(fake_dl.calls) == 2
            assert fake_dl.calls[0]["url"] == "https://www.youtube.com/watch?v=p1"
            assert fake_dl.calls[1]["url"] == "https://www.youtube.com/watch?v=p2"

    asyncio.run(_run())


def test_prompt_settings_shortcut_opens_general_tab_and_fits_80x24(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr(
        "yt_tui.app.check_dependencies",
        lambda: DependencyStatus(yt_dlp_path="yt-dlp", ffmpeg_path="ffmpeg", js_runtime="deno"),
    )

    async def _err_meta(_bin: str, _url: str, **_kwargs):
        return (
            None,
            "ERROR: [youtube] vid1: Sign in to confirm you\ufffdre not a bot. See https://github.com/yt-dlp/yt-dlp/wiki/FAQ",
        )

    async def _run() -> None:
        app = YouTubeDownloaderApp(
            config_path=tmp_path / "config.json",
            video_dir=tmp_path / "V",
            music_dir=tmp_path / "M",
            downloader=_FakeDownloader(),  # type: ignore[arg-type]
            metadata_fetcher=_err_meta,
            auto_clipboard=False,
        )
        async with app.run_test(size=(80, 24)) as pilot:
            await pilot.pause()
            url_input = app.screen.query_one("#url-input", UrlInput)
            url_input.value = "https://www.youtube.com/watch?v=vid1"
            await pilot.click("#download-btn")
            for _ in range(10):
                await asyncio.sleep(0.02)
                await pilot.pause()
            assert isinstance(app.screen, DownloadPromptScreen)

            probe_text = str(app.screen.query_one("#prompt-probe-status", Label).content)
            assert "https://" not in probe_text
            assert "cookies.txt" in probe_text

            start_reg = app.screen.query_one("#prompt-start-btn", Button).region
            set_reg = app.screen.query_one("#prompt-settings-btn", Button).region
            cancel_reg = app.screen.query_one("#prompt-cancel-btn", Button).region
            assert start_reg.y == set_reg.y == cancel_reg.y
            assert cancel_reg.right <= 80

            await pilot.click("#prompt-settings-btn")
            await pilot.pause()
            assert isinstance(app.screen, SettingsScreen)
            assert app.screen.query_one("#settings-tabs", TabbedContent).active == "tab-general"

    asyncio.run(_run())
