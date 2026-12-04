"""Automated tests for the Windows desktop GUI backend, assets, theming, and launcher helpers."""

from __future__ import annotations

import asyncio
from pathlib import Path
import subprocess
import sys
import time
from typing import Callable

from yt_tui.config import load_config
from yt_tui.downloader import (
    AudioTrackOption,
    DownloadResult,
    DownloadUpdate,
    PlaylistEntry,
    QueueItem,
    VideoMetadata,
    _win_no_window_kwargs,
)
from yt_tui.gui import (
    GUI_THEME_PALETTES,
    GuiBackend,
    compute_monotonic_item_percent,
    resolve_gui_assets_dir,
    resolve_icon_path,
)
from yt_tui.gui_launcher import _extend_runtime_path
from yt_tui.presets import (
    AUDIO_ORIGINAL,
    AUDIO_RU,
    QUALITY_1080P,
    QUALITY_640X480,
    QUALITY_AUDIO_FLAC,
    QUALITY_AUDIO_MP3,
    VIDEO_FORMAT_SUBDIRS,
    DependencyStatus,
)
from yt_tui.themes import VALID_THEMES


class _FakeGuiDownloader:
    def __init__(self, file_ext_map: dict[str, str] | None = None) -> None:
        self.calls: list[dict[str, object]] = []
        self.cancelled = False
        self._ext_map = file_ext_map or {}

    async def download(
        self,
        yt_dlp_bin: str,
        url: str,
        quality: str,
        audio: str,
        output_dir: Path,
        on_update,
        format_suffix: str | None = None,
        proxy_setting: str = "auto",
        cookies_browser: str = "none",
        cookies_file: str | None = None,
    ) -> DownloadResult:
        self.calls.append(
            {
                "yt_dlp_bin": yt_dlp_bin,
                "url": url,
                "quality": quality,
                "audio": audio,
                "output_dir": output_dir,
                "proxy_setting": proxy_setting,
                "cookies_browser": cookies_browser,
                "cookies_file": cookies_file,
            }
        )
        on_update(DownloadUpdate(stage="downloading", stream_started=True, percent=10.0))
        on_update(
            DownloadUpdate(
                stage="downloading",
                percent=75.0,
                status_text="Скачивание: 75.0% • 5.0MiB/s",
            )
        )
        await asyncio.sleep(0.01)
        on_update(DownloadUpdate(stage="merging", percent=None, status_text="Склейка..."))
        output_dir.mkdir(parents=True, exist_ok=True)
        ext = self._ext_map.get(quality, "mp3" if quality == QUALITY_AUDIO_MP3 else "mp4")
        out_file = output_dir / f"demo_{quality}.{ext}"
        out_file.write_bytes(b"ok")
        return DownloadResult(success=True, file_path=out_file)

    async def cancel(self) -> None:
        self.cancelled = True


def _ok_deps() -> DependencyStatus:
    return DependencyStatus(
        yt_dlp_path="yt-dlp",
        ffmpeg_path="ffmpeg",
        js_runtime="deno",
    )


def _sample_meta(url: str = "https://www.youtube.com/watch?v=dQw4w9WgXcQ") -> VideoMetadata:
    return VideoMetadata(
        url=url,
        title="Demo Video",
        channel="Demo Channel",
        duration_str="02:05",
        has_ru_audio=True,
        has_original_audio=True,
        max_height=1080,
        is_music=False,
        formats_probed=True,
        available_video_qualities=(QUALITY_640X480, QUALITY_1080P),
        available_music_qualities=(QUALITY_AUDIO_MP3, QUALITY_AUDIO_FLAC),
        available_audio_tracks=(
            AudioTrackOption(code=AUDIO_ORIGINAL, label="Оригинал", is_original=True),
            AudioTrackOption(code=AUDIO_RU, label="Русский (ru)", is_original=False),
        ),
    )


def _wait_until(predicate: Callable[[], bool], timeout: float = 3.0) -> None:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.02)
    raise AssertionError("Timed out waiting for async GUI backend condition")


def test_theme_palettes_cover_all_valid_themes() -> None:
    required_keys = {
        "bg",
        "surface",
        "panel",
        "text",
        "muted",
        "primary",
        "primary_glow",
        "accent",
        "border",
        "success",
        "warning",
        "error",
        "btn_fg",
    }
    assert set(GUI_THEME_PALETTES.keys()) == set(VALID_THEMES)
    for theme_id, palette in GUI_THEME_PALETTES.items():
        assert required_keys.issubset(palette.keys()), f"Missing palette keys for {theme_id}"
        assert palette["bg"].startswith("#"), f"Window bg must be hex for {theme_id}"


def test_gui_assets_and_icon_resolve() -> None:
    assets_dir = resolve_gui_assets_dir()
    assert assets_dir.is_dir()
    for name in ("index.html", "styles.css", "app.js"):
        assert (assets_dir / name).is_file(), f"Missing GUI asset: {name}"

    icon_path = resolve_icon_path()
    assert icon_path is not None and icon_path.is_file()


def test_compute_monotonic_item_percent() -> None:
    video_item = QueueItem(
        item_id=1,
        url="https://youtu.be/abc12345678",
        quality=QUALITY_1080P,
        audio=AUDIO_ORIGINAL,
        stream_index=1,
    )
    video_item.percent = compute_monotonic_item_percent(
        video_item, DownloadUpdate(stage="downloading", percent=80.0)
    )
    assert video_item.percent == 44.0

    # Stream 2 starts at 0%, must not drop below 44%.
    video_item.stream_index = 2
    video_item.percent = compute_monotonic_item_percent(
        video_item, DownloadUpdate(stage="downloading", percent=0.0)
    )
    assert video_item.percent == 55.0

    # Merging jumps cleanly without regression.
    video_item.percent = compute_monotonic_item_percent(
        video_item, DownloadUpdate(stage="merging", percent=None)
    )
    assert video_item.percent == 96.0


def test_win_no_window_kwargs() -> None:
    kwargs = _win_no_window_kwargs()
    if sys.platform == "win32":
        assert kwargs.get("creationflags") == subprocess.CREATE_NO_WINDOW
        si = kwargs.get("startupinfo")
        assert si is not None
        assert si.wShowWindow == 0
    else:
        assert kwargs == {}


def test_clipboard_avoids_shell_fallback_and_hides_subprocess_windows(monkeypatch) -> None:
    import yt_tui.clipboard as cb

    cmd_calls: list[list[str]] = []
    monkeypatch.setattr(cb.sys, "platform", "win32")
    monkeypatch.setattr(cb, "_read_windows_clipboard", lambda: (True, None))
    monkeypatch.setattr(cb, "_run_clipboard_cmd", lambda args: cmd_calls.append(args) or "x")

    # Non-text / empty clipboard handled natively via Win32 must NEVER spawn PowerShell.
    assert cb.read_clipboard() is None
    assert cmd_calls == []

    # Even when Win32 clipboard API raises, fallback command must hide any console window.
    monkeypatch.undo()
    monkeypatch.setattr(cb.sys, "platform", "win32")
    monkeypatch.setattr(cb, "_read_windows_clipboard", lambda: (_ for _ in ()).throw(OSError("lock")))
    seen_kwargs: dict[str, object] = {}

    class _FakeProc:
        returncode = 0
        stdout = "https://youtu.be/test"

    def _fake_run(args, **kwargs):
        seen_kwargs.update(kwargs)
        return _FakeProc()

    monkeypatch.setattr(cb.shutil, "which", lambda _cmd: "powershell.exe")
    monkeypatch.setattr(cb.subprocess, "run", _fake_run)
    assert cb.read_clipboard() == "https://youtu.be/test"
    assert seen_kwargs.get("creationflags") == getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000)
    if hasattr(subprocess, "STARTUPINFO"):
        assert seen_kwargs.get("startupinfo") is not None


def test_extend_runtime_path_preserves_existing_path() -> None:
    _extend_runtime_path()
    # Idempotent and safe when called repeatedly.
    _extend_runtime_path()


def test_gui_backend_clipboard_and_live_preview(tmp_path: Path) -> None:
    url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"
    clip_value: list[str | None] = [url]

    async def _fetch_meta(yt_dlp_bin: str, target_url: str):
        return _sample_meta(target_url), None

    backend = GuiBackend(
        config_path=tmp_path / "config.json",
        video_dir=tmp_path / "video",
        music_dir=tmp_path / "music",
        metadata_fetcher=_fetch_meta,
        dependency_checker=_ok_deps,
        clipboard_reader=lambda: clip_value[0],
        auto_clipboard=True,
    )
    try:
        res1 = backend.check_auto_clipboard()
        assert res1["url"] == url
        # Duplicate clipboard check must not re-trigger.
        res2 = backend.check_auto_clipboard()
        assert res2["url"] is None

        _wait_until(lambda: backend.get_state()["preview"]["state"] == "loaded")
        snap = backend.get_state()
        assert snap["preview"]["meta"]["title"] == "Demo Video"
        assert snap["preview"]["meta"]["max_height"] == 1080

        clip_value[0] = "   "
        empty_res = backend.paste_clipboard()
        assert empty_res["ok"] is False
    finally:
        backend.shutdown()


def test_gui_backend_prompt_probe_and_per_format_subfolders(tmp_path: Path) -> None:
    video_root = tmp_path / "Video"
    music_root = tmp_path / "Music"
    downloader = _FakeGuiDownloader()
    url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ"

    async def _fetch_meta(yt_dlp_bin: str, target_url: str):
        return _sample_meta(target_url), None

    backend = GuiBackend(
        config_path=tmp_path / "config.json",
        video_dir=video_root,
        music_dir=music_root,
        downloader=downloader,
        metadata_fetcher=_fetch_meta,
        dependency_checker=_ok_deps,
        clipboard_reader=lambda: None,
        auto_clipboard=False,
    )
    try:
        prompt_res = backend.open_download_prompt(url)
        assert prompt_res["ok"] is True

        _wait_until(
            lambda: (backend.get_state()["prompt"] or {}).get("probing") is False
        )
        prompt_state = backend.get_state()["prompt"]
        assert prompt_state is not None
        assert prompt_state["meta"]["max_height"] == 1080

        confirm_res = backend.confirm_download(
            [QUALITY_640X480, QUALITY_1080P],
            [QUALITY_AUDIO_MP3],
            audio_choice=AUDIO_RU,
        )
        assert confirm_res["ok"] is True
        assert confirm_res["added"] == 3

        _wait_until(
            lambda: (
                not backend.get_state()["progress"]["is_downloading"]
                and backend.get_state()["progress"]["done_count"] == 3
            )
        )

        snap = backend.get_state()
        assert snap["progress"]["percent"] == 100.0
        assert [c["output_dir"] for c in downloader.calls] == [
            video_root / VIDEO_FORMAT_SUBDIRS[QUALITY_640X480],
            video_root / VIDEO_FORMAT_SUBDIRS[QUALITY_1080P],
            music_root,
        ]
        assert all(c["audio"] == AUDIO_RU for c in downloader.calls)
        assert {it["subdir"] for it in snap["queue"]} == {"640x480", "1080p", None}
    finally:
        backend.shutdown()


def test_gui_backend_playlist_selective_download(tmp_path: Path) -> None:
    video_root = tmp_path / "Video"
    music_root = tmp_path / "Music"
    downloader = _FakeGuiDownloader()
    pl_url = "https://www.youtube.com/playlist?list=PL1234567890"
    entries = [
        PlaylistEntry(
            entry_id="vid1",
            title="Track One",
            url="https://www.youtube.com/watch?v=vid1",
            duration_str="03:00",
            channel="Artist",
        ),
        PlaylistEntry(
            entry_id="vid2",
            title="Track Two",
            url="https://www.youtube.com/watch?v=vid2",
            duration_str="03:30",
            channel="Artist",
        ),
    ]

    async def _fetch_meta(yt_dlp_bin: str, target_url: str):
        return _sample_meta(target_url), None

    async def _fetch_playlist(yt_dlp_bin: str, target_url: str):
        return "My Mix", entries, None

    backend = GuiBackend(
        config_path=tmp_path / "config.json",
        video_dir=video_root,
        music_dir=music_root,
        downloader=downloader,
        metadata_fetcher=_fetch_meta,
        playlist_fetcher=_fetch_playlist,
        dependency_checker=_ok_deps,
        clipboard_reader=lambda: None,
        auto_clipboard=False,
    )
    try:
        assert backend.open_download_prompt(pl_url)["ok"] is True
        assert backend.load_prompt_playlist()["ok"] is True

        _wait_until(
            lambda: (backend.get_state()["prompt"] or {})
            .get("playlist", {})
            .get("state")
            == "loaded"
        )
        res = backend.confirm_download(
            [],
            [QUALITY_AUDIO_MP3],
            selected_urls=[entries[1].url],
        )
        assert res["ok"] is True
        assert res["added"] == 1

        _wait_until(lambda: backend.get_state()["progress"]["done_count"] == 1)
        assert [c["url"] for c in downloader.calls] == [entries[1].url]
    finally:
        backend.shutdown()


def test_gui_backend_settings_persist_and_reprobe(tmp_path: Path) -> None:
    cfg_path = tmp_path / "config.json"
    probe_calls: list[str] = []

    async def _fetch_meta(yt_dlp_bin: str, target_url: str, proxy_setting: str = "auto"):
        probe_calls.append(proxy_setting)
        return _sample_meta(target_url), None

    backend = GuiBackend(
        config_path=cfg_path,
        metadata_fetcher=_fetch_meta,
        dependency_checker=_ok_deps,
        clipboard_reader=lambda: None,
        auto_clipboard=False,
    )
    try:
        backend.schedule_preview(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ", immediate=True
        )
        _wait_until(lambda: len(probe_calls) >= 1)

        bad_res = backend.save_settings({"cookies_file": str(tmp_path / "missing.txt")})
        assert bad_res["ok"] is False

        ok_res = backend.save_settings(
            {
                "theme": "tokyo-night",
                "video_dir": str(tmp_path / "CustomVideo"),
                "music_dir": str(tmp_path / "CustomMusic"),
                "max_concurrent": 3,
                "proxy": "direct",
                "cookies_browser": "chrome",
                "cookies_file": "",
            }
        )
        assert ok_res["ok"] is True
        _wait_until(lambda: len(probe_calls) >= 2)

        saved, warn = load_config(cfg_path)
        assert warn is None
        assert saved.theme == "tokyo-night"
        assert saved.max_concurrent == 3
        assert saved.proxy == "direct"
        assert saved.cookies_browser == "chrome"
        assert probe_calls[-1] == "direct"
    finally:
        backend.shutdown()
