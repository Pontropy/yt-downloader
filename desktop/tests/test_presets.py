"""Tests for presets, yt-dlp flags, URL validation, and dependency checks."""

from __future__ import annotations

import pytest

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
    check_dependencies,
    find_js_runtime,
    format_audio_label,
    get_ytdlp_preset_args,
    is_playlist_url,
    is_youtube_url,
    normalize_cookies_browser,
    normalize_cookies_file,
    normalize_proxy_setting,
    parse_multiple_urls,
    resolve_effective_proxy,
    validate_video_url,
)


def test_preset_640x480_ru_flags() -> None:
    args = get_ytdlp_preset_args(QUALITY_640X480, AUDIO_RU)
    assert args == [
        "-f",
        "bv[width<=640][height<=480]+(ba[language^=ru]/ba)/b[width<=640][height<=480]",
        "-S",
        "vcodec:h264,acodec:aac",
        "--merge-output-format",
        "mp4",
    ]


def test_preset_640x480_original_flags() -> None:
    args = get_ytdlp_preset_args(QUALITY_640X480, AUDIO_ORIGINAL)
    assert args == [
        "-f",
        "bv[width<=640][height<=480]+(ba[format_note*=original]/ba)/b[width<=640][height<=480]",
        "-S",
        "vcodec:h264,acodec:aac",
        "--merge-output-format",
        "mp4",
    ]


def test_preset_max_ru_flags() -> None:
    args = get_ytdlp_preset_args(QUALITY_MAX, AUDIO_RU)
    assert args == [
        "-f",
        "bv*[vcodec!*=av01]+(ba[language^=ru]/ba)/bv*+(ba[language^=ru]/ba)/b",
        "--merge-output-format",
        "mp4",
    ]


def test_preset_max_original_flags() -> None:
    args = get_ytdlp_preset_args(QUALITY_MAX, AUDIO_ORIGINAL)
    assert args == [
        "-f",
        "bv*[vcodec!*=av01]+(ba[format_note*=original]/ba)/bv*+(ba[format_note*=original]/ba)/b",
        "--merge-output-format",
        "mp4",
    ]


def test_preset_audio_mp3_and_flac_flags() -> None:
    mp3_ru = get_ytdlp_preset_args(QUALITY_AUDIO_MP3, AUDIO_RU)
    assert mp3_ru == [
        "-f",
        "(ba[language^=ru]/ba)/b",
        "-x",
        "--audio-format",
        "mp3",
        "--audio-quality",
        "0",
        "--embed-metadata",
        "--embed-thumbnail",
    ]

    flac_orig = get_ytdlp_preset_args(QUALITY_AUDIO_FLAC, AUDIO_ORIGINAL)
    assert flac_orig == [
        "-f",
        "(ba[format_note*=original]/ba)/b",
        "-x",
        "--audio-format",
        "flac",
        "--embed-metadata",
        "--embed-thumbnail",
    ]


def test_is_youtube_url_and_parse_multiple_urls() -> None:
    assert is_youtube_url("https://music.youtube.com/watch?v=abc123") is True
    assert is_youtube_url("https://youtu.be/abc123") is True
    assert is_youtube_url("https://example.com/video") is False

    urls, err = parse_multiple_urls(
        "https://youtu.be/one\nhttps://music.youtube.com/watch?v=two"
    )
    assert err is None
    assert urls == [
        "https://youtu.be/one",
        "https://music.youtube.com/watch?v=two",
    ]

    bad_urls, bad_err = parse_multiple_urls("https://youtu.be/one not_a_url")
    assert bad_urls == []
    assert bad_err is not None


def test_extra_formats_and_dynamic_audio_languages() -> None:
    assert get_ytdlp_preset_args(QUALITY_360P, "en") == [
        "-f",
        "bv[height<=360][vcodec!*=av01]+(ba[language^=en]/ba)/bv[height<=360]+(ba[language^=en]/ba)/b[height<=360]",
        "--merge-output-format",
        "mp4",
    ]
    assert get_ytdlp_preset_args(QUALITY_720P, "de") == [
        "-f",
        "bv[height<=720]+(ba[language^=de]/ba)/b[height<=720]",
        "-S",
        "vcodec:h264,acodec:aac",
        "--merge-output-format",
        "mp4",
    ]
    assert get_ytdlp_preset_args(QUALITY_1080P, "es") == [
        "-f",
        "bv[height<=1080][vcodec!*=av01]+(ba[language^=es]/ba)/bv[height<=1080]+(ba[language^=es]/ba)/b[height<=1080]",
        "--merge-output-format",
        "mp4",
    ]
    assert get_ytdlp_preset_args(QUALITY_1440P, "ru") == [
        "-f",
        "bv[height<=1440][vcodec!*=av01]+(ba[language^=ru]/ba)/bv[height<=1440]+(ba[language^=ru]/ba)/b[height<=1440]",
        "--merge-output-format",
        "mp4",
    ]
    assert get_ytdlp_preset_args(QUALITY_2160P, AUDIO_ORIGINAL) == [
        "-f",
        "bv[height<=2160][vcodec!*=av01]+(ba[format_note*=original]/ba)/bv[height<=2160]+(ba[format_note*=original]/ba)/b[height<=2160]",
        "--merge-output-format",
        "mp4",
    ]
    assert get_ytdlp_preset_args(QUALITY_AUDIO_M4A, "ja") == [
        "-f",
        "(ba[language^=ja]/ba)/b",
        "-x",
        "--audio-format",
        "m4a",
        "--audio-quality",
        "0",
        "--embed-metadata",
        "--embed-thumbnail",
    ]
    assert get_ytdlp_preset_args(QUALITY_AUDIO_OPUS, AUDIO_ORIGINAL) == [
        "-f",
        "(ba[format_note*=original]/ba)/b",
        "-x",
        "--audio-format",
        "opus",
        "--audio-quality",
        "0",
        "--embed-metadata",
        "--embed-thumbnail",
    ]
    assert "English" in format_audio_label("en", "English original")


def test_invalid_preset_raises() -> None:
    with pytest.raises(ValueError):
        get_ytdlp_preset_args("4k_invalid", AUDIO_ORIGINAL)
    with pytest.raises(ValueError):
        get_ytdlp_preset_args(QUALITY_MAX, "bad language!")


@pytest.mark.parametrize(
    ("raw", "expected_ok"),
    [
        ("https://www.youtube.com/watch?v=dQw4w9WgXcQ", True),
        ("  http://youtu.be/dQw4w9WgXcQ  ", True),
        ("", False),
        ("   ", False),
        ("not a url", False),
        ("ftp://example.com/video.mp4", False),
        ("https://youtube.com/watch?v=123 extra", False),
    ],
)
def test_validate_video_url(raw: str, expected_ok: bool) -> None:
    ok, result = validate_video_url(raw)
    assert ok is expected_ok
    if expected_ok:
        assert result == raw.strip()
    else:
        assert len(result) > 0


def test_check_dependencies(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr(
        "yt_tui.presets.shutil.which",
        lambda name: f"/usr/bin/{name}" if name == "yt-dlp" else None,
    )
    status = check_dependencies()
    assert status.yt_dlp_path == "/usr/bin/yt-dlp"
    assert status.ffmpeg_path is None
    assert status.missing_tools == ["ffmpeg"]
    assert status.all_available is False


def test_proxy_and_cookies_normalization(monkeypatch: pytest.MonkeyPatch) -> None:
    assert normalize_cookies_browser("Chrome") == "chrome"
    assert normalize_cookies_browser("safari") == "none"
    assert normalize_cookies_browser(None) == "none"

    assert normalize_proxy_setting("") == "auto"
    assert normalize_proxy_setting("NONE") == "direct"
    assert normalize_proxy_setting("direct") == "direct"
    assert normalize_proxy_setting("127.0.0.1:8080") == "127.0.0.1:8080"

    assert resolve_effective_proxy("direct") == ""
    assert resolve_effective_proxy("127.0.0.1:8080") == "http://127.0.0.1:8080"
    assert resolve_effective_proxy("socks5://127.0.0.1:8081") == "socks5://127.0.0.1:8081"

    for key in ("HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy"):
        monkeypatch.delenv(key, raising=False)
    monkeypatch.setenv("HTTPS_PROXY", "127.0.0.1:8080")
    assert resolve_effective_proxy("auto") == "http://127.0.0.1:8080"

    assert normalize_cookies_file('  "C:/tmp/cookies.txt"  ') == "C:/tmp/cookies.txt"
    assert normalize_cookies_file("   ") is None
    assert is_playlist_url("https://www.youtube.com/playlist?list=PL123") is True
    assert is_playlist_url("https://www.youtube.com/watch?v=abc&list=PL123") is True
    assert is_playlist_url("https://www.youtube.com/watch?v=abc") is False

    rt = find_js_runtime()
    assert rt is None or rt[0] in {"deno", "node", "bun", "quickjs"}
