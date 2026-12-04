"""Quality/audio presets, yt-dlp flag builders, URL validation, and tool checks."""

from __future__ import annotations

from dataclasses import dataclass
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from typing import Any
from urllib.parse import parse_qs, urlparse


def win_no_window_kwargs() -> dict[str, Any]:
    """Return subprocess kwargs that hide console windows on Windows."""
    if sys.platform != "win32":
        return {}
    kwargs: dict[str, Any] = {
        "creationflags": getattr(subprocess, "CREATE_NO_WINDOW", 0x08000000),
    }
    startup_cls = getattr(subprocess, "STARTUPINFO", None)
    if startup_cls is not None:
        si = startup_cls()
        si.dwFlags |= getattr(subprocess, "STARTF_USESHOWWINDOW", 1)
        si.wShowWindow = 0  # SW_HIDE
        kwargs["startupinfo"] = si
    return kwargs

QUALITY_360P = "360p"
QUALITY_640X480 = "640x480"
QUALITY_720P = "720p"
QUALITY_1080P = "1080p"
QUALITY_1440P = "1440p"
QUALITY_2160P = "2160p"
QUALITY_MAX = "max"
QUALITY_AUDIO_MP3 = "audio_mp3"
QUALITY_AUDIO_FLAC = "audio_flac"
QUALITY_AUDIO_M4A = "audio_m4a"
QUALITY_AUDIO_OPUS = "audio_opus"

VIDEO_QUALITIES = (
    QUALITY_360P,
    QUALITY_640X480,
    QUALITY_720P,
    QUALITY_1080P,
    QUALITY_1440P,
    QUALITY_2160P,
    QUALITY_MAX,
)
MUSIC_QUALITIES = (
    QUALITY_AUDIO_MP3,
    QUALITY_AUDIO_FLAC,
    QUALITY_AUDIO_M4A,
    QUALITY_AUDIO_OPUS,
)
VALID_QUALITIES = (
    *VIDEO_QUALITIES,
    *MUSIC_QUALITIES,
)

AUDIO_ORIGINAL = "original"
AUDIO_RU = "ru"
VALID_AUDIO_MODES = (AUDIO_ORIGINAL, AUDIO_RU)

_AUDIO_LANG_RE = re.compile(r"^[a-z]{2,3}(?:-[a-z0-9]{2,8})?$")

LANGUAGE_NAMES: dict[str, str] = {
    "ru": "Русский",
    "en": "English",
    "uk": "Українська",
    "es": "Español",
    "de": "Deutsch",
    "fr": "Français",
    "ja": "日本語",
    "ko": "한국어",
    "zh": "中文",
    "pt": "Português",
    "it": "Italiano",
    "tr": "Türkçe",
    "pl": "Polski",
    "ar": "العربية",
    "hi": "हिन्दी",
}

QUALITY_LABELS: dict[str, str] = {
    QUALITY_360P: "Видео 360p (.mp4)",
    QUALITY_640X480: "Видео 640×480 (H.264/AAC)",
    QUALITY_720P: "Видео 720p HD (H.264/AAC)",
    QUALITY_1080P: "Видео 1080p FullHD (.mp4)",
    QUALITY_1440P: "Видео 2K 1440p (.mp4)",
    QUALITY_2160P: "Видео 4K 2160p (.mp4)",
    QUALITY_MAX: "Видео максимум (.mp4)",
    QUALITY_AUDIO_MP3: "Аудио MP3 (YT Music)",
    QUALITY_AUDIO_FLAC: "Аудио FLAC (YT Music)",
    QUALITY_AUDIO_M4A: "Аудио M4A / AAC (YT Music)",
    QUALITY_AUDIO_OPUS: "Аудио OPUS (YT Music)",
}

QUALITY_SHORT_LABELS: dict[str, str] = {
    QUALITY_360P: "360p",
    QUALITY_640X480: "640×480",
    QUALITY_720P: "720p",
    QUALITY_1080P: "1080p",
    QUALITY_1440P: "2K",
    QUALITY_2160P: "4K",
    QUALITY_MAX: "Макс MP4",
    QUALITY_AUDIO_MP3: "MP3",
    QUALITY_AUDIO_FLAC: "FLAC",
    QUALITY_AUDIO_M4A: "M4A",
    QUALITY_AUDIO_OPUS: "OPUS",
}

QUALITY_DESCRIPTIONS: dict[str, str] = {
    QUALITY_360P: "360p — компактный MP4",
    QUALITY_640X480: "640×480 — H.264 + AAC (.mp4)",
    QUALITY_720P: "720p HD — H.264 + AAC (.mp4)",
    QUALITY_1080P: "1080p FullHD — (.mp4)",
    QUALITY_1440P: "2K 1440p QHD — (.mp4)",
    QUALITY_2160P: "4K 2160p UltraHD — (.mp4)",
    QUALITY_MAX: "Максимум — лучшее качество (.mp4)",
    QUALITY_AUDIO_MP3: "MP3 — лучший VBR (~V0) + теги",
    QUALITY_AUDIO_FLAC: "FLAC — lossless + обложка и теги",
    QUALITY_AUDIO_M4A: "M4A (AAC) — лучший поток + теги",
    QUALITY_AUDIO_OPUS: "OPUS — макс. эффективность + теги",
}

VIDEO_FORMAT_SUBDIRS: dict[str, str] = {
    QUALITY_360P: "360p",
    QUALITY_640X480: "640x480",
    QUALITY_720P: "720p",
    QUALITY_1080P: "1080p",
    QUALITY_1440P: "2K (1440p)",
    QUALITY_2160P: "4K (2160p)",
    QUALITY_MAX: "Макс MP4",
}

AUDIO_LABELS: dict[str, str] = {
    AUDIO_ORIGINAL: "Оригинал (без автодубляжа)",
    AUDIO_RU: "Русская озвучка (ru)",
    "en": "English (en)",
    "uk": "Українська (uk)",
    "es": "Español (es)",
    "de": "Deutsch (de)",
    "fr": "Français (fr)",
    "ja": "日本語 (ja)",
}


def normalize_audio_mode(raw: str | None) -> str | None:
    """Normalize 'original' or a safe BCP-47 audio language code; return None if invalid."""
    if not isinstance(raw, str):
        return None
    cleaned = raw.strip().lower()
    if cleaned == AUDIO_ORIGINAL:
        return AUDIO_ORIGINAL
    if _AUDIO_LANG_RE.fullmatch(cleaned):
        return cleaned
    return None


def is_valid_audio_mode(audio: str) -> bool:
    """Return True if audio is 'original' or a valid audio language selector."""
    return normalize_audio_mode(audio) is not None


def format_audio_label(code: str, note: str = "") -> str:
    """Return human-readable label for 'original' or any ISO language code."""
    norm = normalize_audio_mode(code)
    if norm is None:
        return code
    if norm == AUDIO_ORIGINAL:
        return AUDIO_LABELS[AUDIO_ORIGINAL]
    base = norm.split("-")[0]
    name = LANGUAGE_NAMES.get(norm) or LANGUAGE_NAMES.get(base) or norm.upper()
    suffix = ""
    low_note = note.lower()
    if "original" in low_note:
        suffix = ", оригинал"
    elif "dub" in low_note:
        suffix = ", дубляж"
    return f"{name} ({norm}{suffix})"


def _audio_selector_expr(audio: str) -> str:
    norm = normalize_audio_mode(audio)
    if norm is None:
        raise ValueError(f"Unsupported audio mode: {audio!r}")
    if norm == AUDIO_ORIGINAL:
        return "(ba[format_note*=original]/ba)"
    return f"(ba[language^={norm}]/ba)"

_YOUTUBE_HOSTS = {
    "youtube.com",
    "www.youtube.com",
    "m.youtube.com",
    "music.youtube.com",
    "youtu.be",
    "www.youtu.be",
}


@dataclass(frozen=True)
class DependencyStatus:
    """Availability of external CLI tools required by the application."""

    yt_dlp_path: str | None
    ffmpeg_path: str | None
    js_runtime: str | None = None

    @property
    def missing_tools(self) -> list[str]:
        missing: list[str] = []
        if not self.yt_dlp_path:
            missing.append("yt-dlp")
        if not self.ffmpeg_path:
            missing.append("ffmpeg")
        return missing

    @property
    def all_available(self) -> bool:
        return bool(self.yt_dlp_path and self.ffmpeg_path)


def find_js_runtime() -> tuple[str, str] | None:
    """Locate an external JavaScript runtime supported by yt-dlp EJS (deno/node/bun/quickjs)."""
    candidates: tuple[tuple[str, str], ...] = (
        ("deno", "deno"),
        ("node", "node"),
        ("bun", "bun"),
        ("qjs", "quickjs"),
        ("quickjs", "quickjs"),
    )
    for exe_name, rt_kind in candidates:
        found = shutil.which(exe_name)
        if found:
            return rt_kind, found

    if sys.platform.startswith("win"):
        local_app = Path(os.environ.get("LOCALAPPDATA") or (Path.home() / "AppData" / "Local"))
        prog_files = Path(os.environ.get("ProgramFiles") or r"C:\Program Files")
        from yt_tui.runtime_bundle import bundled_runtime_dir

        win_candidates: list[tuple[str, Path]] = [
            ("quickjs", bundled_runtime_dir() / "qjs.exe"),
            ("deno", local_app / "Microsoft" / "WinGet" / "Links" / "deno.exe"),
            ("deno", Path.home() / ".deno" / "bin" / "deno.exe"),
            ("node", prog_files / "nodejs" / "node.exe"),
            ("node", local_app / "Programs" / "nodejs" / "node.exe"),
            ("bun", Path.home() / ".bun" / "bin" / "bun.exe"),
        ]
        winget_pkgs = local_app / "Microsoft" / "WinGet" / "Packages"
        if winget_pkgs.is_dir():
            for pkg_exe in winget_pkgs.glob("DenoLand.Deno*/deno.exe"):
                win_candidates.insert(1, ("deno", pkg_exe))
        for rt_kind, path in win_candidates:
            if path.is_file():
                return rt_kind, str(path)
    return None


def check_dependencies() -> DependencyStatus:
    """Check whether yt-dlp, ffmpeg, and a JS runtime are discoverable."""
    js_rt = find_js_runtime()
    return DependencyStatus(
        yt_dlp_path=shutil.which("yt-dlp"),
        ffmpeg_path=shutil.which("ffmpeg"),
        js_runtime=f"{js_rt[0]}" if js_rt else None,
    )


def is_audio_quality(quality: str) -> bool:
    """Return True if the preset extracts audio-only (MP3/FLAC)."""
    return quality in MUSIC_QUALITIES


def is_video_quality(quality: str) -> bool:
    """Return True if the preset downloads video (640x480/max)."""
    return quality in VIDEO_QUALITIES


def format_output_subdir(quality: str) -> str | None:
    """Return the subfolder name inside the video directory for a video preset, or None."""
    return VIDEO_FORMAT_SUBDIRS.get(quality)


def get_ytdlp_preset_args(
    quality: str,
    audio: str,
    *,
    download_subtitles: bool = False,
    sponsorblock: bool = False,
) -> list[str]:
    """Return exact yt-dlp format, sorting, audio, subtitle, and SponsorBlock flags."""
    if quality not in VALID_QUALITIES:
        raise ValueError(f"Unsupported quality preset: {quality!r}")
    aud = _audio_selector_expr(audio)
    base_args: list[str]
    if quality == QUALITY_360P:
        base_args = [
            "-f",
            f"bv[height<=360][vcodec!*=av01]+{aud}/bv[height<=360]+{aud}/b[height<=360]",
            "--merge-output-format",
            "mp4",
        ]
    elif quality == QUALITY_640X480:
        base_args = [
            "-f",
            f"bv[width<=640][height<=480]+{aud}/b[width<=640][height<=480]",
            "-S",
            "vcodec:h264,acodec:aac",
            "--merge-output-format",
            "mp4",
        ]
    elif quality == QUALITY_720P:
        base_args = [
            "-f",
            f"bv[height<=720]+{aud}/b[height<=720]",
            "-S",
            "vcodec:h264,acodec:aac",
            "--merge-output-format",
            "mp4",
        ]
    elif quality == QUALITY_1080P:
        base_args = [
            "-f",
            f"bv[height<=1080][vcodec!*=av01]+{aud}/bv[height<=1080]+{aud}/b[height<=1080]",
            "--merge-output-format",
            "mp4",
        ]
    elif quality == QUALITY_1440P:
        base_args = [
            "-f",
            f"bv[height<=1440][vcodec!*=av01]+{aud}/bv[height<=1440]+{aud}/b[height<=1440]",
            "--merge-output-format",
            "mp4",
        ]
    elif quality == QUALITY_2160P:
        base_args = [
            "-f",
            f"bv[height<=2160][vcodec!*=av01]+{aud}/bv[height<=2160]+{aud}/b[height<=2160]",
            "--merge-output-format",
            "mp4",
        ]
    elif quality == QUALITY_MAX:
        base_args = [
            "-f",
            f"bv*[vcodec!*=av01]+{aud}/bv*+{aud}/b",
            "--merge-output-format",
            "mp4",
        ]
    elif quality == QUALITY_AUDIO_MP3:
        base_args = [
            "-f",
            f"{aud}/b",
            "-x",
            "--audio-format",
            "mp3",
            "--audio-quality",
            "0",
            "--embed-metadata",
            "--embed-thumbnail",
        ]
    elif quality == QUALITY_AUDIO_FLAC:
        base_args = [
            "-f",
            f"{aud}/b",
            "-x",
            "--audio-format",
            "flac",
            "--embed-metadata",
            "--embed-thumbnail",
        ]
    elif quality == QUALITY_AUDIO_M4A:
        base_args = [
            "-f",
            f"{aud}/b",
            "-x",
            "--audio-format",
            "m4a",
            "--audio-quality",
            "0",
            "--embed-metadata",
            "--embed-thumbnail",
        ]
    elif quality == QUALITY_AUDIO_OPUS:
        base_args = [
            "-f",
            f"{aud}/b",
            "-x",
            "--audio-format",
            "opus",
            "--audio-quality",
            "0",
            "--embed-metadata",
            "--embed-thumbnail",
        ]
    else:
        raise ValueError(f"Unsupported quality preset: {quality!r}")

    if download_subtitles and not is_audio_quality(quality):
        base_args.extend(
            [
                "--write-subs",
                "--write-auto-subs",
                "--sub-langs",
                "ru,en",
                "--convert-subs",
                "srt",
            ]
        )
    if sponsorblock:
        base_args.extend(["--sponsorblock-remove", "sponsor"])
    return base_args


def validate_video_url(raw_url: str) -> tuple[bool, str]:
    """Validate that user input looks like a safe HTTP(S) video or music URL.

    Returns (is_valid, cleaned_url_or_error_message).
    """
    url = raw_url.strip()
    if not url:
        return False, "Введите ссылку на видео или трек."
    if any(ch.isspace() for ch in url):
        return False, "Ссылка не должна содержать пробелы или переносы строк."

    parsed = urlparse(url)
    if parsed.scheme.lower() not in {"http", "https"} or not parsed.netloc:
        return False, "Некорректная ссылка: ожидается URL вида https://..."

    return True, url


def parse_multiple_urls(raw_text: str) -> tuple[list[str], str | None]:
    """Parse one or more whitespace/newline-separated URLs from input text.

    Returns (valid_urls, error_message_if_invalid).
    """
    stripped = raw_text.strip()
    if not stripped:
        return [], "Введите ссылку на видео или трек."

    tokens = [tok.strip() for tok in stripped.split() if tok.strip()]
    urls: list[str] = []
    for tok in tokens:
        ok, res = validate_video_url(tok)
        if not ok:
            return [], f"Некорректная ссылка «{tok}»: ожидается URL вида https://..."
        urls.append(res)
    return urls, None


def is_youtube_url(raw_url: str) -> bool:
    """Return True if the text is a single valid YouTube or YouTube Music URL."""
    ok, cleaned = validate_video_url(raw_url)
    if not ok:
        return False
    host = (urlparse(cleaned).hostname or "").lower()
    return host in _YOUTUBE_HOSTS


def is_playlist_url(raw_url: str) -> bool:
    """Return True if the URL points to a playlist or video inside a list."""
    if not is_youtube_url(raw_url):
        return False
    parsed = urlparse(raw_url.strip())
    if "/playlist" in parsed.path.lower():
        return True
    query = parse_qs(parsed.query)
    list_vals = [val.strip() for val in query.get("list", []) if val.strip()]
    return bool(list_vals)


VALID_COOKIES_BROWSERS: tuple[str, ...] = (
    "none",
    "chrome",
    "edge",
    "firefox",
    "opera",
    "brave",
)

COOKIES_BROWSER_LABELS: dict[str, str] = {
    "none": "Не использовать",
    "chrome": "Google Chrome",
    "edge": "Microsoft Edge",
    "firefox": "Mozilla Firefox",
    "opera": "Opera",
    "brave": "Brave",
}


def normalize_cookies_browser(raw: object) -> str:
    cleaned = str(raw or "").strip().lower()
    return cleaned if cleaned in VALID_COOKIES_BROWSERS else "none"


def normalize_cookies_file(raw: object) -> str | None:
    if not isinstance(raw, str):
        return None
    cleaned = raw.strip()
    if len(cleaned) >= 2 and (
        (cleaned.startswith('"') and cleaned.endswith('"'))
        or (cleaned.startswith("'") and cleaned.endswith("'"))
    ):
        cleaned = cleaned[1:-1].strip()
    return cleaned or None


def normalize_proxy_setting(raw: object) -> str:
    if not isinstance(raw, str):
        return "auto"
    cleaned = raw.strip()
    if not cleaned:
        return "auto"
    low = cleaned.lower()
    if low in {"auto", "none", "direct"}:
        return "direct" if low in {"none", "direct"} else "auto"
    return cleaned


def resolve_effective_proxy(proxy_setting: str = "auto") -> str | None:
    """Resolve explicit proxy, standard proxy env vars, or Windows Registry system proxy."""
    norm = normalize_proxy_setting(proxy_setting)
    if norm == "direct":
        return ""
    if norm != "auto":
        return norm if "://" in norm else f"http://{norm}"

    for env_key in ("HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy"):
        val = os.environ.get(env_key, "").strip()
        if val:
            return val if "://" in val else f"http://{val}"

    if sys.platform.startswith("win"):
        try:
            import winreg

            with winreg.OpenKey(
                winreg.HKEY_CURRENT_USER,
                r"Software\Microsoft\Windows\CurrentVersion\Internet Settings",
            ) as key:
                enabled, _ = winreg.QueryValueEx(key, "ProxyEnable")
                if int(enabled) == 1:
                    server, _ = winreg.QueryValueEx(key, "ProxyServer")
                    raw_server = str(server or "").strip()
                    if raw_server:
                        selected = raw_server
                        if "=" in raw_server:
                            entries = dict(
                                part.split("=", 1)
                                for part in raw_server.split(";")
                                if "=" in part
                            )
                            selected = entries.get("https") or entries.get("http") or next(
                                iter(entries.values()), ""
                            )
                        selected = selected.strip()
                        if selected:
                            return selected if "://" in selected else f"http://{selected}"
        except Exception:
            pass
    return None
