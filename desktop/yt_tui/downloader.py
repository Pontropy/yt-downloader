"""Async yt-dlp runner, metadata preview fetcher, queue model, and output parser."""

from __future__ import annotations

import asyncio
from collections.abc import AsyncIterator, Callable
from dataclasses import dataclass, field
import json
import locale
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import uuid

from yt_tui.presets import (
    AUDIO_ORIGINAL,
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
    find_js_runtime,
    format_audio_label,
    get_ytdlp_preset_args,
    normalize_audio_mode,
    normalize_cookies_browser,
    normalize_cookies_file,
    resolve_effective_proxy,
    win_no_window_kwargs,
)

PROGRESS_PREFIX = "@@YT_DL@@|"
POSTPROCESS_PREFIX = "@@YT_PP@@|"
FILE_PREFIX = "@@YT_FILE@@|"

_STD_DOWNLOAD_RE = re.compile(
    r"^\[download\]\s+(?P<percent>\d+(?:\.\d+)?)%\s+of\s+.*?"
    r"(?:\s+at\s+(?P<speed>\S+))?(?:\s+ETA\s+(?P<eta>\S+))?\s*$"
)
_MERGER_RE = re.compile(r'^\[Merger\]\s+Merging formats into\s+"(?P<path>.+)"\s*$')
_EXTRACT_AUDIO_RE = re.compile(
    r"^\[ExtractAudio\]\s+Destination:\s+(?P<path>.+?)\s*$"
)
_ALREADY_RE = re.compile(
    r"^\[download\]\s+(?P<path>.+?)\s+has already been downloaded\s*$"
)
_DEST_RE = re.compile(r"^\[download\]\s+Destination:\s+(?P<path>.+?)\s*$")


@dataclass
class QueueItem:
    """Represents a single queued download task."""

    item_id: int
    url: str
    quality: str
    audio: str
    output_dir: Path | None = None
    format_suffix: str | None = None
    title: str | None = None
    duration_str: str = ""
    status: str = "pending"  # pending | downloading | done | error | cancelled
    percent: float | None = None
    stage_label: str = ""
    filename: str | None = None
    error: str | None = None
    stream_index: int = 0
    download_subtitles: bool = False
    sponsorblock: bool = False

    @property
    def display_title(self) -> str:
        if self.title:
            return self.title
        return self.url


@dataclass(frozen=True)
class AudioTrackOption:
    """Audio language track discovered in video metadata."""

    code: str
    label: str
    is_original: bool = False


@dataclass(frozen=True)
class PlaylistEntry:
    """Single item discovered via --flat-playlist extraction."""

    entry_id: str
    title: str
    url: str
    duration_str: str = ""
    channel: str = ""


@dataclass(frozen=True)
class VideoMetadata:
    """Lightweight video/track metadata fetched before downloading."""

    url: str
    title: str
    channel: str = ""
    duration_str: str = ""
    has_ru_audio: bool = False
    has_original_audio: bool = False
    max_height: int | None = None
    is_music: bool = False
    available_audio_tracks: tuple[AudioTrackOption, ...] = ()
    available_video_qualities: tuple[str, ...] = ()
    available_music_qualities: tuple[str, ...] = ()
    video_format_notes: tuple[tuple[str, str], ...] = ()
    music_format_notes: tuple[tuple[str, str], ...] = ()
    formats_probed: bool = False

    def video_detail(self, quality: str) -> str:
        for q, note in self.video_format_notes:
            if q == quality:
                return note
        return ""

    def music_detail(self, quality: str) -> str:
        for q, note in self.music_format_notes:
            if q == quality:
                return note
        return ""

    @property
    def summary_line(self) -> str:
        icon = "♪" if self.is_music else "▸"
        parts = [f"{icon} {self.title}"]
        if self.duration_str:
            parts.append(f"({self.duration_str})")
        if self.channel:
            parts.append(f"• {self.channel}")
        if not self.is_music and self.max_height:
            parts.append(f"• до {self.max_height}p")
        if self.has_ru_audio:
            parts.append("• RU озвучка: есть")
        elif self.has_original_audio:
            parts.append("• RU: нет (оригинал)")
        lang_codes = [t.code for t in self.available_audio_tracks if t.code != AUDIO_ORIGINAL]
        if len(lang_codes) > 1:
            parts.append(f"• Языки: {', '.join(lang_codes[:5])}")
        return " ".join(parts)


@dataclass(frozen=True)
class DownloadUpdate:
    """Single progress, status, or log event emitted while downloading."""

    stage: str | None = None
    percent: float | None = None
    speed: str = ""
    eta: str = ""
    status_text: str | None = None
    log_line: str | None = None
    log_level: str = "info"
    detected_file: str | None = None
    stream_started: bool = False


@dataclass
class DownloadState:
    """Mutable tracker aggregating parsed output lines for one yt-dlp invocation."""

    stream_index: int = 0
    last_destination: str | None = None
    final_file: str | None = None
    error_lines: list[str] = field(default_factory=list)


@dataclass(frozen=True)
class DownloadResult:
    """Final outcome of a download task."""

    success: bool
    cancelled: bool = False
    file_path: Path | None = None
    error_message: str | None = None

    @property
    def display_filename(self) -> str:
        if self.file_path is not None:
            return self.file_path.name
        return "файл"


_win_no_window_kwargs = win_no_window_kwargs


def _clean_subprocess_env() -> dict[str, str]:
    """Return UTF-8 subprocess env without IDE internal proxy overrides masking OS proxy."""
    env = os.environ.copy()
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONUTF8"] = "1"
    env.pop("AG_LS_PROXY", None)
    return env


def append_net_and_runtime_args(
    cmd: list[str],
    *,
    proxy_setting: str = "auto",
    cookies_browser: str = "none",
    cookies_file: str | None = None,
) -> None:
    """Append proxy, cookies, and JS runtime flags consistently for yt-dlp commands."""
    eff_proxy = resolve_effective_proxy(proxy_setting)
    if eff_proxy is not None:
        cmd.extend(["--proxy", eff_proxy])
    norm_file = normalize_cookies_file(cookies_file)
    if norm_file:
        cmd.extend(["--cookies", norm_file])
    else:
        norm_browser = normalize_cookies_browser(cookies_browser)
        if norm_browser != "none":
            cmd.extend(["--cookies-from-browser", norm_browser])
    js_rt = find_js_runtime()
    if js_rt is not None:
        cmd.extend(["--js-runtimes", f"{js_rt[0]}:{js_rt[1]}"])


def _decode_subprocess_bytes(raw: bytes) -> str:
    """Decode subprocess bytes trying UTF-8 first, then Windows ANSI/OEM codepages."""
    if not raw:
        return ""
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError:
        pass
    seen: set[str] = {"utf-8"}
    candidates = [locale.getpreferredencoding(False) or "", "cp1251", "cp1252"]
    for enc in candidates:
        norm = enc.strip().lower()
        if not norm or norm in seen:
            continue
        seen.add(norm)
        try:
            return raw.decode(enc)
        except (UnicodeDecodeError, LookupError):
            continue
    return raw.decode("utf-8", errors="replace")


def format_probe_error_short(err_text: str) -> str:
    """Condense noisy multi-line yt-dlp stderr into a concise Russian summary."""
    cleaned = err_text.replace("\ufffd", "'").strip()
    low = cleaned.lower()
    if (
        "could not copy" in low
        or "dpapi" in low
        or "failed to decrypt" in low
        or "cookie database" in low
    ):
        return (
            "Браузер заблокировал cookies (DPAPI) — выберите Firefox или cookies.txt в Настройках"
        )
    if "not a bot" in low or "sign in to confirm" in low or "login_required" in low:
        return (
            "YouTube просит подтверждение («не робот») на этом IP — задайте cookies.txt / Firefox или смените VPN"
        )
    if "invalid_session_id" in low or "sslerror" in low or "таймаут" in low or "timed out" in low:
        return "Ошибка сети/TLS — проверьте VPN или прокси в Настройках"
    if "video unavailable" in low or "private video" in low:
        return "Видео недоступно или скрыто автором"

    no_hint = cleaned.split(" | Подсказка:", 1)[0]
    no_hint = re.sub(r"^ERROR:\s*(?:\[[^\]]+\]\s*[^:\s]+:\s*)?", "", no_hint)
    no_hint = re.sub(r"\s+(?:Also\s+)?See\s+https?://\S+.*$", "", no_hint, flags=re.IGNORECASE)
    no_hint = re.sub(r"https?://\S+", "", no_hint)
    compact = re.sub(r"\s+", " ", no_hint).strip(" .;-")
    if len(compact) > 120:
        return compact[:117].rstrip() + "..."
    return compact or "неизвестная ошибка"


def friendly_error_hint(err_text: str) -> str:
    """Append actionable Russian guidance for common TLS, cookie DB, and bot-check failures."""
    low = err_text.lower()
    if "invalid_session_id" in low or "sslerror" in low:
        return f"{err_text} | Подсказка: включите VPN или укажите прокси в Настройках"
    if (
        "could not copy" in low
        or "dpapi" in low
        or "failed to decrypt" in low
        or "cookie database" in low
    ):
        return (
            f"{err_text} | Подсказка: закройте Chrome/Edge, либо выберите Firefox или "
            "файл cookies.txt в Настройках"
        )
    if "not a bot" in low or "sign in to confirm" in low or "login_required" in low:
        return (
            f"{err_text} | Подсказка: укажите файл cookies.txt / браузер в Настройках "
            "или смените VPN-сервер"
        )
    return err_text


def build_ytdlp_command(
    yt_dlp_bin: str,
    url: str,
    quality: str,
    audio: str,
    output_dir: Path,
    *,
    proxy_setting: str = "auto",
    cookies_browser: str = "none",
    cookies_file: str | None = None,
    download_subtitles: bool = False,
    sponsorblock: bool = False,
) -> list[str]:
    """Assemble the complete yt-dlp argument list."""
    preset_args = get_ytdlp_preset_args(
        quality=quality,
        audio=audio,
        download_subtitles=download_subtitles,
        sponsorblock=sponsorblock,
    )
    cmd = [yt_dlp_bin, *preset_args]
    append_net_and_runtime_args(
        cmd,
        proxy_setting=proxy_setting,
        cookies_browser=cookies_browser,
        cookies_file=cookies_file,
    )
    cmd.extend(
        [
            "--newline",
            "--progress",
            "--progress-delta",
            "0.2",
            "--color",
            "never",
            "--no-playlist",
            "--no-quiet",
            "--no-simulate",
            "--print",
            f"after_move:{FILE_PREFIX}%(filepath)s",
            "--progress-template",
            (
                f"download:{PROGRESS_PREFIX}%(progress.status)s|"
                "%(progress._percent_str)s|%(progress._speed_str)s|"
                "%(progress._eta_str)s|%(progress._downloaded_bytes_str)s"
            ),
            "--progress-template",
            f"postprocess:{POSTPROCESS_PREFIX}%(progress.status)s|%(progress.postprocessor)s",
            "-P",
            str(output_dir),
            url,
        ]
    )
    return cmd


def _format_duration(seconds_val: object, duration_str_val: object) -> str:
    if isinstance(seconds_val, (int, float)) and seconds_val >= 0:
        total = int(seconds_val)
        hours, rem = divmod(total, 3600)
        minutes, secs = divmod(rem, 60)
        if hours > 0:
            return f"{hours}:{minutes:02d}:{secs:02d}"
        return f"{minutes:02d}:{secs:02d}"
    if isinstance(duration_str_val, str) and duration_str_val.strip():
        return duration_str_val.strip()
    return ""


def parse_metadata_json(raw_json: str, url: str = "") -> VideoMetadata | None:
    """Parse yt-dlp --dump-single-json output into VideoMetadata."""
    try:
        data = json.loads(raw_json)
    except json.JSONDecodeError:
        return None
    if not isinstance(data, dict):
        return None

    title = str(data.get("track") or data.get("title") or "").strip()
    if not title:
        return None

    channel = str(
        data.get("artist") or data.get("channel") or data.get("uploader") or ""
    ).strip()
    duration_str = _format_duration(data.get("duration"), data.get("duration_string"))

    formats = data.get("formats")
    has_ru = False
    has_orig = False
    max_height: int | None = None
    best_abr: float = 0.0
    aac_abr: float = 0.0
    opus_abr: float = 0.0
    has_flac = False
    has_any_audio = False
    has_any_video = False
    tracks_by_code: dict[str, AudioTrackOption] = {}
    if isinstance(formats, list):
        for fmt in formats:
            if not isinstance(fmt, dict):
                continue
            acodec = fmt.get("acodec")
            vcodec = fmt.get("vcodec")
            ext = str(fmt.get("ext") or "").strip().lower()
            has_audio = acodec not in (None, "none")
            if has_audio:
                has_any_audio = True
                abr_raw = fmt.get("abr") or fmt.get("tbr")
                abr_val = float(abr_raw) if isinstance(abr_raw, (int, float)) else 0.0
                if abr_val > best_abr:
                    best_abr = abr_val
                acodec_low = str(acodec).lower()
                if ext == "m4a" or "mp4a" in acodec_low or "aac" in acodec_low:
                    aac_abr = max(aac_abr, abr_val)
                if "opus" in acodec_low or ext == "opus":
                    opus_abr = max(opus_abr, abr_val)
                if "flac" in acodec_low or ext == "flac":
                    has_flac = True

                raw_lang = str(fmt.get("language") or "").strip()
                norm_lang = normalize_audio_mode(raw_lang)
                note = str(fmt.get("format_note") or "").strip()
                note_low = note.lower()
                is_orig_fmt = "original" in note_low
                if norm_lang and norm_lang.startswith("ru"):
                    has_ru = True
                if is_orig_fmt:
                    has_orig = True
                if norm_lang and norm_lang != AUDIO_ORIGINAL:
                    existing = tracks_by_code.get(norm_lang)
                    if existing is None or (is_orig_fmt and not existing.is_original):
                        tracks_by_code[norm_lang] = AudioTrackOption(
                            code=norm_lang,
                            label=format_audio_label(norm_lang, note),
                            is_original=is_orig_fmt,
                        )
            height = fmt.get("height")
            if vcodec not in (None, "none") and isinstance(height, (int, float)):
                h_int = int(height)
                if h_int > 0:
                    has_any_video = True
                    if max_height is None or h_int > max_height:
                        max_height = h_int

    ordered_tracks: list[AudioTrackOption] = []
    if has_orig or tracks_by_code:
        ordered_tracks.append(
            AudioTrackOption(
                code=AUDIO_ORIGINAL,
                label=format_audio_label(AUDIO_ORIGINAL),
                is_original=True,
            )
        )
    for code, track in sorted(
        tracks_by_code.items(),
        key=lambda kv: (0 if kv[1].is_original else 1, 0 if kv[0] == "ru" else 1, kv[0]),
    ):
        ordered_tracks.append(track)

    webpage_url = str(data.get("webpage_url") or url).lower()
    is_music = "music.youtube.com" in webpage_url or bool(
        data.get("track") and data.get("artist")
    )

    formats_probed = isinstance(formats, list) and len(formats) > 0
    avail_video: list[str] = []
    video_notes: list[tuple[str, str]] = []
    avail_music: list[str] = []
    music_notes: list[tuple[str, str]] = []

    if formats_probed:
        if has_any_video and max_height is not None:
            if max_height >= 144:
                avail_video.append(QUALITY_360P)
                video_notes.append((QUALITY_360P, f"до {min(360, max_height)}p"))
            if max_height >= 400:
                avail_video.append(QUALITY_640X480)
                video_notes.append((QUALITY_640X480, "H.264/AAC"))
            if max_height >= 720:
                avail_video.append(QUALITY_720P)
                video_notes.append((QUALITY_720P, "HD"))
            if max_height >= 1080:
                avail_video.append(QUALITY_1080P)
                video_notes.append((QUALITY_1080P, "FHD"))
            if max_height >= 1440:
                avail_video.append(QUALITY_1440P)
                video_notes.append((QUALITY_1440P, "2K"))
            if max_height >= 2160:
                avail_video.append(QUALITY_2160P)
                video_notes.append((QUALITY_2160P, "4K"))
            avail_video.append(QUALITY_MAX)
            video_notes.append((QUALITY_MAX, f"до {max_height}p"))
        if has_any_audio:
            src_kbps = f"{int(round(best_abr))}k" if best_abr > 0 else "лучш."
            avail_music.extend([QUALITY_AUDIO_MP3, QUALITY_AUDIO_FLAC, QUALITY_AUDIO_M4A, QUALITY_AUDIO_OPUS])
            music_notes.append((QUALITY_AUDIO_MP3, f"~V0 ({src_kbps})"))
            music_notes.append((QUALITY_AUDIO_FLAC, "натив" if has_flac else f"из {src_kbps}"))
            music_notes.append((QUALITY_AUDIO_M4A, f"AAC {int(round(aac_abr))}k" if aac_abr > 0 else "AAC"))
            music_notes.append((QUALITY_AUDIO_OPUS, f"{int(round(opus_abr))}k" if opus_abr > 0 else "конверт."))
    else:
        avail_video = [] if is_music else [
            QUALITY_360P,
            QUALITY_640X480,
            QUALITY_720P,
            QUALITY_1080P,
            QUALITY_1440P,
            QUALITY_2160P,
            QUALITY_MAX,
        ]
        avail_music = [QUALITY_AUDIO_MP3, QUALITY_AUDIO_FLAC, QUALITY_AUDIO_M4A, QUALITY_AUDIO_OPUS]

    return VideoMetadata(
        url=url or str(data.get("webpage_url") or ""),
        title=title,
        channel=channel,
        duration_str=duration_str,
        has_ru_audio=has_ru,
        has_original_audio=has_orig,
        max_height=max_height,
        is_music=is_music,
        available_audio_tracks=tuple(ordered_tracks),
        available_video_qualities=tuple(avail_video),
        available_music_qualities=tuple(avail_music),
        video_format_notes=tuple(video_notes),
        music_format_notes=tuple(music_notes),
        formats_probed=formats_probed,
    )


def parse_playlist_json(raw_json: str) -> tuple[str, list[PlaylistEntry]] | None:
    """Parse yt-dlp --flat-playlist --dump-single-json output into track entries."""
    try:
        data = json.loads(raw_json)
    except json.JSONDecodeError:
        return None
    if not isinstance(data, dict):
        return None
    raw_entries = data.get("entries")
    if not isinstance(raw_entries, list):
        return None

    playlist_title = str(data.get("title") or "").strip() or "Плейлист"
    entries: list[PlaylistEntry] = []
    for idx, item in enumerate(raw_entries):
        if not isinstance(item, dict):
            continue
        title = str(item.get("title") or "").strip()
        if title in {"[Private video]", "[Deleted video]", "[Unavailable video]"}:
            continue
        entry_id = str(item.get("id") or f"item_{idx}").strip()
        raw_url = str(item.get("webpage_url") or item.get("url") or "").strip()
        if raw_url.lower().startswith(("http://", "https://")):
            entry_url = raw_url
        elif entry_id:
            entry_url = f"https://www.youtube.com/watch?v={entry_id}"
        else:
            continue
        channel = str(
            item.get("channel") or item.get("uploader") or item.get("artist") or ""
        ).strip()
        dur = _format_duration(item.get("duration"), item.get("duration_string"))
        entries.append(
            PlaylistEntry(
                entry_id=entry_id,
                title=title or entry_url,
                url=entry_url,
                duration_str=dur,
                channel=channel,
            )
        )
    return playlist_title, entries


def _terminate_process_tree(proc: asyncio.subprocess.Process) -> None:
    """Terminate a subprocess and its child processes cleanly across platforms."""
    if proc.returncode is not None:
        return
    if sys.platform == "win32" and proc.pid:
        try:
            subprocess.run(
                ["taskkill", "/PID", str(proc.pid), "/T", "/F"],
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=3.0,
                check=False,
                **_win_no_window_kwargs(),
            )
            return
        except (OSError, subprocess.SubprocessError):
            pass
    try:
        proc.terminate()
    except ProcessLookupError:
        pass


async def _run_ytdlp_json(
    cmd: list[str], timeout: float
) -> tuple[str | None, str | None]:
    proc: asyncio.subprocess.Process | None = None
    try:
        proc = await asyncio.create_subprocess_exec(
            *cmd,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            env=_clean_subprocess_env(),
            **_win_no_window_kwargs(),
        )
        stdout_b, stderr_b = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        if proc is not None and proc.returncode is None:
            _terminate_process_tree(proc)
            if proc.returncode is None:
                try:
                    proc.kill()
                except ProcessLookupError:
                    pass
            await proc.wait()
        return None, "Таймаут получения данных"
    except asyncio.CancelledError:
        if proc is not None and proc.returncode is None:
            _terminate_process_tree(proc)
            try:
                await asyncio.wait_for(proc.wait(), timeout=1.5)
            except asyncio.TimeoutError:
                try:
                    proc.kill()
                except ProcessLookupError:
                    pass
                await proc.wait()
        raise
    except OSError as exc:
        return None, f"Ошибка запуска yt-dlp: {exc}"

    if proc.returncode != 0:
        err_text = _decode_subprocess_bytes(stderr_b).strip()
        lines = [ln.strip() for ln in err_text.splitlines() if ln.strip()]
        err_line = next((ln for ln in reversed(lines) if "ERROR:" in ln), None) or (
            lines[-1] if lines else f"код {proc.returncode}"
        )
        return None, friendly_error_hint(err_line)

    return _decode_subprocess_bytes(stdout_b).strip(), None


async def fetch_video_metadata(
    yt_dlp_bin: str,
    url: str,
    timeout: float = 15.0,
    *,
    proxy_setting: str = "auto",
    cookies_browser: str = "none",
    cookies_file: str | None = None,
) -> tuple[VideoMetadata | None, str | None]:
    """Fetch video/track metadata asynchronously without downloading media."""
    cmd = [
        yt_dlp_bin,
        "--dump-single-json",
        "--no-playlist",
        "--skip-download",
        "--no-warnings",
        "--color",
        "never",
    ]
    append_net_and_runtime_args(
        cmd,
        proxy_setting=proxy_setting,
        cookies_browser=cookies_browser,
        cookies_file=cookies_file,
    )
    cmd.append(url)
    raw_json, err = await _run_ytdlp_json(cmd, timeout=timeout)
    if err or raw_json is None:
        return None, err or "Не удалось получить превью"
    meta = parse_metadata_json(raw_json, url=url)
    if meta is None:
        return None, "Не удалось разобрать метаданные"
    return meta, None


async def fetch_playlist_entries(
    yt_dlp_bin: str,
    url: str,
    timeout: float = 25.0,
    *,
    proxy_setting: str = "auto",
    cookies_browser: str = "none",
    cookies_file: str | None = None,
) -> tuple[str, list[PlaylistEntry], str | None]:
    """Fetch flat playlist entries asynchronously without downloading media."""
    cmd = [
        yt_dlp_bin,
        "--flat-playlist",
        "--dump-single-json",
        "--skip-download",
        "--no-warnings",
        "--color",
        "never",
    ]
    append_net_and_runtime_args(
        cmd,
        proxy_setting=proxy_setting,
        cookies_browser=cookies_browser,
        cookies_file=cookies_file,
    )
    cmd.append(url)
    raw_json, err = await _run_ytdlp_json(cmd, timeout=timeout)
    if err or raw_json is None:
        return "", [], err or "Не удалось загрузить плейлист"
    parsed = parse_playlist_json(raw_json)
    if parsed is None or not parsed[1]:
        return "", [], "Плейлист пуст или не распознан"
    return parsed[0], parsed[1], None


def _parse_percent(raw: str) -> float | None:
    cleaned = raw.strip().rstrip("%").strip()
    if not cleaned or cleaned.upper() == "N/A":
        return None
    try:
        value = float(cleaned)
    except ValueError:
        return None
    return max(0.0, min(100.0, value))


def _clean_metric(raw: str) -> str:
    cleaned = raw.strip()
    if not cleaned or cleaned.upper() in {"N/A", "UNKNOWN", "NONE"}:
        return ""
    return cleaned


def _format_download_status(
    stream_index: int,
    percent: float | None,
    speed: str,
    eta: str,
    downloaded: str = "",
) -> str:
    prefix = f"Скачивание (поток {stream_index})" if stream_index > 1 else "Скачивание"
    parts: list[str] = []
    if percent is not None:
        parts.append(f"{percent:.1f}%")
    elif downloaded:
        parts.append(downloaded)
    if speed:
        parts.append(speed)
    if eta:
        parts.append(f"ETA {eta}")
    if parts:
        return f"{prefix}: {' • '.join(parts)}"
    return f"{prefix}..."


def _postprocessor_status_label(pp_name: str) -> str:
    lowered = pp_name.lower()
    if "extractaudio" in lowered:
        return "Конвертация аудио (ffmpeg)..."
    if "metadata" in lowered:
        return "Запись тегов и метаданных..."
    if "thumbnail" in lowered:
        return "Обработка и встраивание обложки..."
    if "merger" in lowered or not pp_name:
        return "Склейка в MP4 (ffmpeg)..."
    return f"Постобработка ({pp_name})..."


def parse_ytdlp_line(line: str, state: DownloadState) -> DownloadUpdate | None:
    """Parse a single stdout/stderr line from yt-dlp into a DownloadUpdate."""
    stripped = line.strip()
    if not stripped:
        return None

    if stripped.startswith(FILE_PREFIX):
        filepath = stripped[len(FILE_PREFIX) :].strip()
        if filepath and filepath.upper() != "NA":
            state.final_file = filepath
            return DownloadUpdate(detected_file=filepath)
        return None

    if stripped.startswith(PROGRESS_PREFIX):
        parts = stripped[len(PROGRESS_PREFIX) :].split("|")
        status = parts[0].strip() if len(parts) > 0 else ""
        percent = _parse_percent(parts[1]) if len(parts) > 1 else None
        speed = _clean_metric(parts[2]) if len(parts) > 2 else ""
        eta = _clean_metric(parts[3]) if len(parts) > 3 else ""
        downloaded = _clean_metric(parts[4]) if len(parts) > 4 else ""

        if status == "finished":
            return DownloadUpdate(
                stage="downloading",
                percent=100.0,
                speed=speed,
                eta="",
                status_text=_format_download_status(
                    state.stream_index or 1, 100.0, speed, ""
                ),
            )

        return DownloadUpdate(
            stage="downloading",
            percent=percent,
            speed=speed,
            eta=eta,
            status_text=_format_download_status(
                state.stream_index or 1, percent, speed, eta, downloaded
            ),
        )

    if stripped.startswith(POSTPROCESS_PREFIX):
        parts = stripped[len(POSTPROCESS_PREFIX) :].split("|")
        pp_status = parts[0].strip() if len(parts) > 0 else ""
        pp_name = parts[1].strip() if len(parts) > 1 else ""
        if pp_status in {"started", "processing"}:
            return DownloadUpdate(
                stage="merging",
                percent=None,
                status_text=_postprocessor_status_label(pp_name),
            )
        if pp_status == "finished":
            return DownloadUpdate(
                stage="merging",
                percent=100.0,
                status_text="Финализация файла...",
            )
        return None

    if dest_match := _DEST_RE.match(stripped):
        dest_path = dest_match.group("path").strip()
        state.stream_index += 1
        state.last_destination = dest_path
        filename = Path(dest_path).name
        return DownloadUpdate(
            stage="downloading",
            percent=0.0,
            status_text=f"Загрузка файла: {filename}",
            log_line=f"Источник {state.stream_index}: {filename}",
            log_level="accent",
            stream_started=True,
        )

    if extract_match := _EXTRACT_AUDIO_RE.match(stripped):
        audio_path = extract_match.group("path").strip()
        state.final_file = audio_path
        return DownloadUpdate(
            stage="merging",
            percent=None,
            status_text="Конвертация аудио (ffmpeg)...",
            log_line=f"Конвертация: {Path(audio_path).name}",
            log_level="accent",
            detected_file=audio_path,
        )

    if merger_match := _MERGER_RE.match(stripped):
        merged_path = merger_match.group("path").strip()
        state.final_file = merged_path
        return DownloadUpdate(
            stage="merging",
            percent=None,
            status_text="Склейка видео и аудио (ffmpeg)...",
            log_line=f"Склейка MP4: {Path(merged_path).name}",
            log_level="accent",
            detected_file=merged_path,
        )

    if already_match := _ALREADY_RE.match(stripped):
        existing_path = already_match.group("path").strip()
        state.final_file = existing_path
        return DownloadUpdate(
            stage="finished",
            percent=100.0,
            status_text=f"Файл уже скачан: {Path(existing_path).name}",
            log_line=f"Файл уже существует: {Path(existing_path).name}",
            log_level="warning",
            detected_file=existing_path,
        )

    if std_match := _STD_DOWNLOAD_RE.match(stripped):
        percent = _parse_percent(std_match.group("percent") or "")
        speed = _clean_metric(std_match.group("speed") or "")
        eta = _clean_metric(std_match.group("eta") or "")
        return DownloadUpdate(
            stage="downloading",
            percent=percent,
            speed=speed,
            eta=eta,
            status_text=_format_download_status(
                state.stream_index or 1, percent, speed, eta
            ),
        )

    if stripped.startswith("ERROR:"):
        state.error_lines.append(stripped)
        return DownloadUpdate(
            stage="error",
            log_line=stripped,
            log_level="error",
        )

    if stripped.startswith("WARNING:"):
        return DownloadUpdate(
            log_line=stripped,
            log_level="warning",
        )

    return DownloadUpdate(log_line=stripped, log_level="info")


async def _iter_stream_lines(stream: asyncio.StreamReader | None) -> AsyncIterator[str]:
    """Yield lines split on either CR or LF so progress updates never stall."""
    if stream is None:
        return
    buffer = bytearray()
    while True:
        chunk = await stream.read(4096)
        if not chunk:
            break
        buffer.extend(chunk)
        while True:
            cr_idx = buffer.find(b"\r")
            lf_idx = buffer.find(b"\n")
            if cr_idx == -1 and lf_idx == -1:
                break
            if cr_idx != -1 and (lf_idx == -1 or cr_idx < lf_idx):
                split_idx = cr_idx
            else:
                split_idx = lf_idx
            raw_line = bytes(buffer[:split_idx])
            del buffer[: split_idx + 1]
            if split_idx == cr_idx and buffer.startswith(b"\n"):
                del buffer[:1]
            text = _decode_subprocess_bytes(raw_line).strip()
            if text:
                yield text

    if buffer:
        text = _decode_subprocess_bytes(bytes(buffer)).strip()
        if text:
            yield text


def _find_staged_media_file(stage_dir: Path, state: DownloadState) -> Path | None:
    if state.final_file:
        candidate = Path(state.final_file)
        if candidate.is_file():
            return candidate
    if state.last_destination:
        candidate = Path(state.last_destination)
        if candidate.is_file():
            return candidate
    if not stage_dir.is_dir():
        return None
    ignored_exts = {
        ".part",
        ".ytdl",
        ".temp",
        ".webp",
        ".jpg",
        ".jpeg",
        ".png",
        ".json",
        ".srt",
        ".vtt",
        ".ass",
    }
    files = [
        p
        for p in stage_dir.iterdir()
        if p.is_file() and p.suffix.lower() not in ignored_exts
    ]
    if not files:
        return None
    return max(files, key=lambda p: p.stat().st_size)


def _unique_output_path(
    output_dir: Path,
    src_file: Path,
    format_suffix: str | None = None,
) -> Path:
    stem = src_file.stem
    ext = src_file.suffix
    if format_suffix:
        candidate = output_dir / f"{stem} [{format_suffix}]{ext}"
    else:
        candidate = output_dir / f"{stem}{ext}"

    if not candidate.exists():
        return candidate

    base_stem = f"{stem} [{format_suffix}]" if format_suffix else stem
    counter = 1
    while True:
        numbered = output_dir / f"{base_stem} ({counter}){ext}"
        if not numbered.exists():
            return numbered
        counter += 1


class VideoDownloader:
    """Manages an asynchronous yt-dlp download subprocess with cancellation."""

    def __init__(self) -> None:
        self._process: asyncio.subprocess.Process | None = None
        self._cancel_requested = False

    @property
    def is_running(self) -> bool:
        return self._process is not None and self._process.returncode is None

    async def cancel(self) -> None:
        """Terminate an active yt-dlp process tree cleanly if running."""
        self._cancel_requested = True
        proc = self._process
        if proc is None or proc.returncode is not None:
            return
        _terminate_process_tree(proc)
        try:
            await asyncio.wait_for(proc.wait(), timeout=3.0)
        except asyncio.TimeoutError:
            try:
                proc.kill()
                await proc.wait()
            except ProcessLookupError:
                pass

    async def download(
        self,
        yt_dlp_bin: str,
        url: str,
        quality: str,
        audio: str,
        output_dir: Path,
        on_update: Callable[[DownloadUpdate], None],
        format_suffix: str | None = None,
        use_staging: bool = True,
        proxy_setting: str = "auto",
        cookies_browser: str = "none",
        cookies_file: str | None = None,
        download_subtitles: bool = False,
        sponsorblock: bool = False,
    ) -> DownloadResult:
        """Run yt-dlp asynchronously inside an isolated staging dir and stream updates."""
        self._cancel_requested = False
        output_dir.mkdir(parents=True, exist_ok=True)
        stage_dir: Path | None = None
        work_dir = output_dir
        if use_staging:
            stage_dir = output_dir / f".yt_tui_stage_{uuid.uuid4().hex[:8]}"
            stage_dir.mkdir(parents=True, exist_ok=True)
            work_dir = stage_dir

        cmd = build_ytdlp_command(
            yt_dlp_bin=yt_dlp_bin,
            url=url,
            quality=quality,
            audio=audio,
            output_dir=work_dir,
            proxy_setting=proxy_setting,
            cookies_browser=cookies_browser,
            cookies_file=cookies_file,
            download_subtitles=download_subtitles,
            sponsorblock=sponsorblock,
        )

        env = _clean_subprocess_env()

        state = DownloadState()
        on_update(
            DownloadUpdate(
                stage="preparing",
                percent=None,
                status_text="Получение метаданных...",
                log_line=f"Запуск [{quality}]: {url}",
                log_level="accent",
            )
        )

        try:
            try:
                proc = await asyncio.create_subprocess_exec(
                    *cmd,
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.PIPE,
                    env=env,
                    **_win_no_window_kwargs(),
                )
            except OSError as exc:
                return DownloadResult(
                    success=False,
                    error_message=f"Не удалось запустить yt-dlp: {exc}",
                )

            self._process = proc

            async def _consume(
                stream: asyncio.StreamReader | None, is_stderr: bool
            ) -> None:
                async for line in _iter_stream_lines(stream):
                    update = parse_ytdlp_line(line, state)
                    if update is None:
                        continue
                    if is_stderr and update.log_level == "info" and update.log_line:
                        state.error_lines.append(line)
                        update = DownloadUpdate(
                            stage=update.stage,
                            percent=update.percent,
                            speed=update.speed,
                            eta=update.eta,
                            status_text=update.status_text,
                            log_line=line,
                            log_level="error",
                            detected_file=update.detected_file,
                            stream_started=update.stream_started,
                        )
                    on_update(update)

            try:
                await asyncio.gather(
                    _consume(proc.stdout, is_stderr=False),
                    _consume(proc.stderr, is_stderr=True),
                )
                return_code = await proc.wait()
            finally:
                self._process = None

            if self._cancel_requested:
                return DownloadResult(
                    success=False,
                    cancelled=True,
                    error_message="Загрузка отменена пользователем.",
                )

            resolved_path_str = state.final_file or state.last_destination
            resolved_path = Path(resolved_path_str) if resolved_path_str else None

            if return_code != 0:
                last_err = (
                    state.error_lines[-1]
                    if state.error_lines
                    else f"yt-dlp завершился с кодом {return_code}"
                )
                return DownloadResult(
                    success=False,
                    file_path=resolved_path,
                    error_message=friendly_error_hint(last_err),
                )

            if stage_dir is not None:
                staged_file = _find_staged_media_file(stage_dir, state)
                if staged_file is not None:
                    dest_path = _unique_output_path(
                        output_dir=output_dir,
                        src_file=staged_file,
                        format_suffix=format_suffix,
                    )
                    shutil.move(str(staged_file), str(dest_path))
                    # Move downloaded subtitle sidecars alongside the main media file.
                    for sub_file in sorted(stage_dir.iterdir()):
                        if sub_file.is_file() and sub_file.suffix.lower() in {".srt", ".vtt", ".ass"}:
                            tail = sub_file.name[len(staged_file.stem):] if sub_file.name.startswith(staged_file.stem) else sub_file.suffix
                            sub_dest = output_dir / f"{dest_path.stem}{tail}"
                            if not sub_dest.exists():
                                shutil.move(str(sub_file), str(sub_dest))
                    resolved_path = dest_path

            return DownloadResult(
                success=True,
                file_path=resolved_path,
            )
        finally:
            if stage_dir is not None:
                shutil.rmtree(stage_dir, ignore_errors=True)
