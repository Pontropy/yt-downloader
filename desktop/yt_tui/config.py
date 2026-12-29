"""Persistent configuration, separate Video/Music directories, and OS folder helpers."""

from __future__ import annotations

from dataclasses import asdict, dataclass, field
import json
import os
from pathlib import Path
import subprocess
import sys
from typing import Any

from yt_tui.presets import (
    AUDIO_ORIGINAL,
    MUSIC_QUALITIES,
    QUALITY_640X480,
    VIDEO_QUALITIES,
    format_output_subdir,
    is_audio_quality,
    normalize_audio_mode,
    normalize_cookies_browser,
    normalize_cookies_file,
    normalize_proxy_setting,
)
from yt_tui.themes import DEFAULT_THEME, VALID_THEMES

DEFAULT_CONFIG_PATH = Path.home() / ".config" / "yt-tui" / "config.json"
DEFAULT_SUBFOLDER_NAME = "YouTube"
DEFAULT_VIDEO_SUBFOLDER = "YouTube"
DEFAULT_MUSIC_SUBFOLDER = "YouTube Music"
DEFAULT_MAX_CONCURRENT = 3


def _normalize_format_list(raw: object, allowed: tuple[str, ...]) -> list[str]:
    if not isinstance(raw, list):
        return []
    seen: list[str] = []
    for item in raw:
        val = str(item)
        if val in allowed and val not in seen:
            seen.append(val)
    return seen


DEFAULT_CUSTOM_PRESETS: tuple[str, ...] = (
    "Музыка",
    "Подкасты",
    "Lo-Fi",
    "Игры",
    "Новинки",
)


def _normalize_str_list(raw: object, limit: int = 12) -> list[str]:
    if not isinstance(raw, list):
        return []
    out: list[str] = []
    for item in raw:
        val = str(item or "").strip()
        if val and val not in out:
            out.append(val)
            if len(out) >= limit:
                break
    return out


def _normalize_subscribed_channels(raw: object) -> list[dict[str, Any]]:
    if not isinstance(raw, list):
        return []
    out: list[dict[str, Any]] = []
    seen: set[str] = set()
    for item in raw:
        if not isinstance(item, dict):
            continue
        cid = str(item.get("channel_id") or "").strip()
        title = str(item.get("title") or "").strip()
        if not cid or not title or cid in seen:
            continue
        seen.add(cid)
        out.append(
            {
                "channel_id": cid,
                "title": title,
                "handle": str(item.get("handle") or "").strip(),
                "subscriber_count_text": str(item.get("subscriber_count_text") or "").strip(),
                "avatar_url": str(item.get("avatar_url") or "").strip() or None,
                "banner_url": str(item.get("banner_url") or "").strip() or None,
                "is_verified": bool(item.get("is_verified", False)),
                "last_seen_video_id": str(item.get("last_seen_video_id") or "").strip() or None,
                "auto_download": bool(
                    item.get("auto_download", item.get("auto_download_new", False))
                ),
            }
        )
    return out


@dataclass
class AppConfig:
    """User configuration persisted in ~/.config/yt-tui/config.json."""

    video_formats: list[str] = field(default_factory=lambda: [QUALITY_640X480])
    video_audio: str = AUDIO_ORIGINAL
    video_dir: str | None = None
    music_formats: list[str] = field(default_factory=list)
    music_audio: str = AUDIO_ORIGINAL
    music_dir: str | None = None
    max_concurrent: int = DEFAULT_MAX_CONCURRENT
    ask_before_download: bool = True
    theme: str = DEFAULT_THEME
    proxy: str = "auto"
    cookies_browser: str = "none"
    cookies_file: str | None = None
    download_subtitles: bool = False
    sponsorblock_enabled: bool = False
    recent_searches: list[str] = field(default_factory=list)
    custom_search_presets: list[str] = field(default_factory=lambda: list(DEFAULT_CUSTOM_PRESETS))
    subscribed_channels: list[dict[str, Any]] = field(default_factory=list)
    auto_check_subscriptions: bool = False
    auto_check_interval_hours: int = 12
    auto_download_subscriptions: bool = False

    def normalized(self) -> AppConfig:
        v_formats = _normalize_format_list(self.video_formats, VIDEO_QUALITIES)
        m_formats = _normalize_format_list(self.music_formats, MUSIC_QUALITIES)
        if not v_formats and not m_formats:
            v_formats = [QUALITY_640X480]

        v_audio = normalize_audio_mode(self.video_audio) or AUDIO_ORIGINAL
        m_audio = normalize_audio_mode(self.music_audio) or AUDIO_ORIGINAL
        v_dir = self.video_dir.strip() if isinstance(self.video_dir, str) else ""
        m_dir = self.music_dir.strip() if isinstance(self.music_dir, str) else ""

        try:
            conc = int(self.max_concurrent)
        except (TypeError, ValueError):
            conc = DEFAULT_MAX_CONCURRENT
        conc = max(1, min(4, conc))

        try:
            interval = int(self.auto_check_interval_hours)
        except (TypeError, ValueError):
            interval = 12
        interval = 24 if interval == 24 else 12

        theme = self.theme if self.theme in VALID_THEMES else DEFAULT_THEME
        custom_presets = (
            _normalize_str_list(self.custom_search_presets, limit=12)
            if isinstance(self.custom_search_presets, list)
            else list(DEFAULT_CUSTOM_PRESETS)
        )
        return AppConfig(
            video_formats=v_formats,
            video_audio=v_audio,
            video_dir=v_dir or None,
            music_formats=m_formats,
            music_audio=m_audio,
            music_dir=m_dir or None,
            max_concurrent=conc,
            ask_before_download=True,
            theme=theme,
            proxy=normalize_proxy_setting(self.proxy),
            cookies_browser=normalize_cookies_browser(self.cookies_browser),
            cookies_file=normalize_cookies_file(self.cookies_file),
            download_subtitles=bool(self.download_subtitles),
            sponsorblock_enabled=bool(self.sponsorblock_enabled),
            recent_searches=_normalize_str_list(self.recent_searches, limit=10),
            custom_search_presets=custom_presets,
            subscribed_channels=_normalize_subscribed_channels(self.subscribed_channels),
            auto_check_subscriptions=bool(self.auto_check_subscriptions),
            auto_check_interval_hours=interval,
            auto_download_subscriptions=bool(self.auto_download_subscriptions),
        )

    @property
    def selected_formats(self) -> list[str]:
        return [*self.video_formats, *self.music_formats]

    def audio_for_quality(self, quality: str) -> str:
        return self.music_audio if is_audio_quality(quality) else self.video_audio


def load_config(config_path: Path | None = None) -> tuple[AppConfig, str | None]:
    """Load config from disk, returning (config, optional_warning_message)."""
    path = config_path or DEFAULT_CONFIG_PATH
    if not path.exists():
        return AppConfig(), None

    try:
        raw_text = path.read_text(encoding="utf-8")
        data = json.loads(raw_text)
        if not isinstance(data, dict):
            return AppConfig(), (
                f"Файл конфигурации {path} имеет неверный формат; применены настройки по умолчанию."
            )
    except (OSError, json.JSONDecodeError) as exc:
        return AppConfig(), (
            f"Не удалось прочитать конфиг {path} ({exc}); применены настройки по умолчанию."
        )

    # Support migrating legacy single-preset fields seamlessly.
    if "video_formats" not in data and "music_formats" not in data:
        legacy_q = str(data.get("default_quality", QUALITY_640X480))
        legacy_a = str(data.get("last_audio", AUDIO_ORIGINAL))
        legacy_dir = data.get("download_dir")
        legacy_dir_str = (
            str(legacy_dir).strip()
            if isinstance(legacy_dir, str) and legacy_dir.strip()
            else None
        )
        if legacy_q in MUSIC_QUALITIES:
            video_formats: list[str] = []
            music_formats: list[str] = [legacy_q]
            video_dir = None
            music_dir = legacy_dir_str
        else:
            video_formats = [legacy_q] if legacy_q in VIDEO_QUALITIES else [QUALITY_640X480]
            music_formats = []
            video_dir = legacy_dir_str
            music_dir = None
        video_audio = legacy_a
        music_audio = legacy_a
    else:
        video_formats = (
            list(data["video_formats"])
            if isinstance(data.get("video_formats"), list)
            else []
        )
        music_formats = (
            list(data["music_formats"])
            if isinstance(data.get("music_formats"), list)
            else []
        )
        video_audio = str(data.get("video_audio", AUDIO_ORIGINAL))
        music_audio = str(data.get("music_audio", AUDIO_ORIGINAL))
        raw_vdir = data.get("video_dir")
        raw_mdir = data.get("music_dir")
        video_dir = (
            str(raw_vdir).strip()
            if isinstance(raw_vdir, str) and raw_vdir.strip()
            else None
        )
        music_dir = (
            str(raw_mdir).strip()
            if isinstance(raw_mdir, str) and raw_mdir.strip()
            else None
        )

    raw_custom_presets = data.get("custom_search_presets")
    custom_presets = (
        raw_custom_presets
        if isinstance(raw_custom_presets, list)
        else list(DEFAULT_CUSTOM_PRESETS)
    )
    config = AppConfig(
        video_formats=video_formats,
        video_audio=video_audio,
        video_dir=video_dir,
        music_formats=music_formats,
        music_audio=music_audio,
        music_dir=music_dir,
        max_concurrent=data.get("max_concurrent", DEFAULT_MAX_CONCURRENT),
        ask_before_download=True,
        theme=str(data.get("theme", DEFAULT_THEME)),
        proxy=normalize_proxy_setting(data.get("proxy", "auto")),
        cookies_browser=normalize_cookies_browser(data.get("cookies_browser", "none")),
        cookies_file=normalize_cookies_file(data.get("cookies_file")),
        download_subtitles=bool(data.get("download_subtitles", False)),
        sponsorblock_enabled=bool(data.get("sponsorblock_enabled", False)),
        recent_searches=_normalize_str_list(data.get("recent_searches"), limit=10),
        custom_search_presets=custom_presets,
        subscribed_channels=_normalize_subscribed_channels(data.get("subscribed_channels")),
        auto_check_subscriptions=bool(data.get("auto_check_subscriptions", False)),
        auto_check_interval_hours=data.get("auto_check_interval_hours", 12),
        auto_download_subscriptions=bool(data.get("auto_download_subscriptions", False)),
    ).normalized()
    return config, None


def save_config(config: AppConfig, config_path: Path | None = None) -> Path:
    """Persist configuration as formatted JSON while preserving unknown keys from desktop Tauri config."""
    path = config_path or DEFAULT_CONFIG_PATH
    normalized = config.normalized()
    merged: dict[str, Any] = {}
    if path.is_file():
        try:
            existing = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(existing, dict):
                merged.update(existing)
        except (OSError, json.JSONDecodeError):
            pass
    merged.update(asdict(normalized))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(merged, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return path


def get_desktop_dir() -> Path:
    """Resolve the user's Desktop directory for the current OS."""
    if sys.platform.startswith("linux"):
        try:
            proc = subprocess.run(
                ["xdg-user-dir", "DESKTOP"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
                timeout=2,
                check=False,
            )
            if proc.returncode == 0:
                candidate_raw = proc.stdout.strip()
                if candidate_raw:
                    candidate = Path(os.path.expandvars(candidate_raw)).expanduser()
                    return candidate
        except (OSError, subprocess.SubprocessError):
            pass
        return Path.home() / "Desktop"

    return Path.home() / "Desktop"


def ensure_download_dir(
    desktop_dir: Path | None = None,
    subfolder: str = DEFAULT_SUBFOLDER_NAME,
) -> Path:
    """Return a subfolder on Desktop, creating it if absent."""
    base = desktop_dir if desktop_dir is not None else get_desktop_dir()
    target = base / subfolder
    target.mkdir(parents=True, exist_ok=True)
    return target


def _resolve_custom_or_default(
    custom_dir: str | None,
    default_subfolder: str,
    explicit_override: Path | None = None,
) -> tuple[Path, str | None]:
    if explicit_override is not None:
        try:
            explicit_override.mkdir(parents=True, exist_ok=True)
            return explicit_override, None
        except OSError as exc:
            fallback = Path.cwd()
            return fallback, (
                f"Не удалось создать папку {explicit_override} ({exc}); используется {fallback}"
            )

    if custom_dir:
        custom_path = Path(os.path.expandvars(custom_dir)).expanduser()
        try:
            custom_path.mkdir(parents=True, exist_ok=True)
            return custom_path, None
        except OSError as exc:
            warning = (
                f"Не удалось открыть папку {custom_path} ({exc}); "
                "используется папка по умолчанию."
            )
            try:
                return ensure_download_dir(subfolder=default_subfolder), warning
            except OSError:
                return Path.cwd(), warning

    try:
        return ensure_download_dir(subfolder=default_subfolder), None
    except OSError as exc:
        fallback = Path.cwd()
        return fallback, (
            f"Не удалось создать папку на Рабочем столе ({exc}); используется {fallback}"
        )


def resolve_video_dir(
    config: AppConfig,
    explicit_override: Path | None = None,
) -> tuple[Path, str | None]:
    """Resolve and create the target directory for video downloads."""
    return _resolve_custom_or_default(
        custom_dir=config.video_dir,
        default_subfolder=DEFAULT_VIDEO_SUBFOLDER,
        explicit_override=explicit_override,
    )


def resolve_music_dir(
    config: AppConfig,
    explicit_override: Path | None = None,
) -> tuple[Path, str | None]:
    """Resolve and create the target directory for YouTube Music downloads."""
    return _resolve_custom_or_default(
        custom_dir=config.music_dir,
        default_subfolder=DEFAULT_MUSIC_SUBFOLDER,
        explicit_override=explicit_override,
    )


def resolve_item_output_dir(base_dir: Path, quality: str) -> Path:
    """Resolve and create the target directory for a download item (per-format subfolder for video)."""
    subdir = format_output_subdir(quality)
    target = base_dir / subdir if subdir else base_dir
    target.mkdir(parents=True, exist_ok=True)
    return target


def open_folder_in_os(path: Path) -> tuple[bool, str | None]:
    """Open the given directory in the native OS file manager."""
    try:
        path.mkdir(parents=True, exist_ok=True)
        if sys.platform == "win32":
            os.startfile(str(path))  # type: ignore[attr-defined]
        elif sys.platform == "darwin":
            subprocess.Popen(["open", str(path)])
        else:
            subprocess.Popen(["xdg-open", str(path)])
        return True, None
    except OSError as exc:
        return False, f"Не удалось открыть папку {path}: {exc}"
