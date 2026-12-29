"""Tests for persistent JSON config and separate Video/Music Desktop folders."""

from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace

import pytest

from yt_tui.config import (
    AppConfig,
    ensure_download_dir,
    get_desktop_dir,
    load_config,
    open_folder_in_os,
    resolve_item_output_dir,
    resolve_music_dir,
    resolve_video_dir,
    save_config,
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
)


def test_load_missing_config_returns_defaults(tmp_path: Path) -> None:
    cfg_path = tmp_path / "missing" / "config.json"
    cfg, warn = load_config(cfg_path)
    assert cfg == AppConfig(
        video_formats=[QUALITY_640X480],
        video_audio=AUDIO_ORIGINAL,
        music_formats=[],
        music_audio=AUDIO_ORIGINAL,
    )
    assert warn is None


def test_save_and_reload_separate_video_and_music_config(tmp_path: Path) -> None:
    cfg_path = tmp_path / ".config" / "yt-tui" / "config.json"
    original = AppConfig(
        video_formats=[QUALITY_640X480, QUALITY_MAX],
        video_audio=AUDIO_RU,
        video_dir=str(tmp_path / "MyVideos"),
        music_formats=[QUALITY_AUDIO_MP3, QUALITY_AUDIO_FLAC],
        music_audio=AUDIO_ORIGINAL,
        music_dir=str(tmp_path / "MySongs"),
        max_concurrent=4,
        theme="nothing-os",
    )
    saved_path = save_config(original, cfg_path)

    assert saved_path == cfg_path
    assert cfg_path.exists()

    loaded, warn = load_config(cfg_path)
    assert warn is None
    assert loaded == original


def test_legacy_config_migrates_cleanly(tmp_path: Path) -> None:
    cfg_path = tmp_path / "config.json"
    cfg_path.write_text(
        '{"default_quality": "audio_flac", "last_audio": "ru", "download_dir": "D:/Songs", "theme": "material-3"}',
        encoding="utf-8",
    )
    loaded, warn = load_config(cfg_path)
    assert warn is None
    assert loaded.video_formats == []
    assert loaded.music_formats == [QUALITY_AUDIO_FLAC]
    assert loaded.music_audio == AUDIO_RU
    assert loaded.music_dir == "D:/Songs"
    assert loaded.theme == "material-3"


def test_corrupt_json_config_falls_back_with_warning(tmp_path: Path) -> None:
    cfg_path = tmp_path / "config.json"
    cfg_path.write_text("{not valid json", encoding="utf-8")

    cfg, warn = load_config(cfg_path)
    assert cfg == AppConfig()
    assert warn is not None


def test_invalid_values_in_config_are_normalized(tmp_path: Path) -> None:
    cfg_path = tmp_path / "config.json"
    cfg_path.write_text(
        '{"video_formats": ["bogus_4k", "720p"], "music_formats": ["audio_opus"], "video_audio": "bad lang!", "music_audio": "en", "max_concurrent": 99, "theme": "unknown", "proxy": "", "cookies_browser": "safari", "cookies_file": "\\"C:/temp/cookies.txt\\""}',
        encoding="utf-8",
    )
    cfg, warn = load_config(cfg_path)
    assert warn is None
    assert cfg.video_formats == ["720p"]
    assert cfg.music_formats == ["audio_opus"]
    assert cfg.video_audio == AUDIO_ORIGINAL
    assert cfg.music_audio == "en"
    assert cfg.max_concurrent == 4
    assert cfg.theme == "nothing-os"
    assert cfg.proxy == "auto"
    assert cfg.cookies_browser == "none"
    assert cfg.cookies_file == "C:/temp/cookies.txt"


def test_desktop_dir_linux_xdg_user_dir(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    localized_desktop = tmp_path / "Рабочий стол"
    monkeypatch.setattr("yt_tui.config.sys.platform", "linux")
    monkeypatch.setattr(
        "yt_tui.config.subprocess.run",
        lambda *args, **kwargs: SimpleNamespace(
            returncode=0, stdout=f"{localized_desktop}\n"
        ),
    )

    assert get_desktop_dir() == localized_desktop


def test_desktop_dir_linux_fallback_when_xdg_missing(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr("yt_tui.config.sys.platform", "linux")
    monkeypatch.setattr("yt_tui.config.Path.home", lambda: tmp_path)

    def _raise_missing(*args, **kwargs):
        raise FileNotFoundError("xdg-user-dir")

    monkeypatch.setattr("yt_tui.config.subprocess.run", _raise_missing)
    assert get_desktop_dir() == tmp_path / "Desktop"


def test_desktop_dir_windows(monkeypatch: pytest.MonkeyPatch, tmp_path: Path) -> None:
    monkeypatch.setattr("yt_tui.config.sys.platform", "win32")
    monkeypatch.setattr("yt_tui.config.Path.home", lambda: tmp_path)
    assert get_desktop_dir() == tmp_path / "Desktop"


def test_separate_video_and_music_dirs_created(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr("yt_tui.config.sys.platform", "win32")
    monkeypatch.setattr("yt_tui.config.Path.home", lambda: tmp_path)

    cfg = AppConfig()
    v_dir, v_warn = resolve_video_dir(cfg)
    m_dir, m_warn = resolve_music_dir(cfg)

    assert v_warn is None and m_warn is None
    assert v_dir == tmp_path / "Desktop" / "YouTube"
    assert m_dir == tmp_path / "Desktop" / "YouTube Music"
    assert v_dir.is_dir() and m_dir.is_dir()

    custom_v = tmp_path / "CustomVid"
    custom_m = tmp_path / "CustomMus"
    cfg_custom = AppConfig(video_dir=str(custom_v), music_dir=str(custom_m))
    assert resolve_video_dir(cfg_custom)[0] == custom_v
    assert resolve_music_dir(cfg_custom)[0] == custom_m
    assert custom_v.is_dir() and custom_m.is_dir()


def test_ensure_download_dir_creates_youtube_folder(tmp_path: Path) -> None:
    desktop = tmp_path / "Desktop"
    target = ensure_download_dir(desktop_dir=desktop)
    assert target == desktop / "YouTube"
    assert target.is_dir()


def test_open_folder_in_os_invokes_platform_opener(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    opened: list[object] = []
    target = tmp_path / "MyVideos"

    monkeypatch.setattr("yt_tui.config.sys.platform", "win32")
    monkeypatch.setattr(
        "yt_tui.config.os.startfile", lambda p: opened.append(p), raising=False
    )
    ok, err = open_folder_in_os(target)
    assert ok is True
    assert err is None
    assert opened == [str(target)]
    assert target.is_dir()


def test_resolve_item_output_dir_splits_video_by_format_and_keeps_audio_flat(
    tmp_path: Path,
) -> None:
    video_root = tmp_path / "YouTube"
    music_root = tmp_path / "YouTube Music"

    expected_video_dirs = {
        QUALITY_360P: video_root / "360p",
        QUALITY_640X480: video_root / "640x480",
        QUALITY_720P: video_root / "720p",
        QUALITY_1080P: video_root / "1080p",
        QUALITY_1440P: video_root / "2K (1440p)",
        QUALITY_2160P: video_root / "4K (2160p)",
        QUALITY_MAX: video_root / "Макс MP4",
    }
    for quality, expected in expected_video_dirs.items():
        resolved = resolve_item_output_dir(video_root, quality)
        assert resolved == expected
        assert resolved.is_dir()

    for audio_quality in (
        QUALITY_AUDIO_MP3,
        QUALITY_AUDIO_FLAC,
        QUALITY_AUDIO_M4A,
        QUALITY_AUDIO_OPUS,
    ):
        resolved = resolve_item_output_dir(music_root, audio_quality)
        assert resolved == music_root
        assert resolved.is_dir()


def test_save_config_preserves_unknown_desktop_tauri_keys(tmp_path: Path) -> None:
    import json
    from dataclasses import replace

    cfg_path = tmp_path / "config.json"
    cfg_path.write_text(
        json.dumps(
            {
                "theme": "tokyo-night",
                "eq_bands": [1.0, 2.0, 3.0],
                "custom_desktop_key": {"keep": True},
            }
        ),
        encoding="utf-8",
    )
    loaded, warn = load_config(cfg_path)
    assert warn is None
    updated = replace(loaded, max_concurrent=2, sponsorblock_enabled=True, download_subtitles=True)
    save_config(updated, cfg_path)
    raw = json.loads(cfg_path.read_text(encoding="utf-8"))
    assert raw["max_concurrent"] == 2
    assert raw["sponsorblock_enabled"] is True
    assert raw["download_subtitles"] is True
    assert raw["eq_bands"] == [1.0, 2.0, 3.0]
    assert raw["custom_desktop_key"] == {"keep": True}
    # Verify replace() keeps existing list fields intact
    replaced = replace(updated, theme="crimson-black")
    assert replaced.sponsorblock_enabled is True
    assert replaced.download_subtitles is True
    assert replaced.custom_search_presets == updated.custom_search_presets
