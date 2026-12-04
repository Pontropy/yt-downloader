"""Native Windows GUI backend reusing yt-tui core logic via pywebview."""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
from dataclasses import asdict
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import inspect
import os
from pathlib import Path
import shutil
import sys
import threading
import time
from typing import Any
import urllib.error
import urllib.request
import uuid
import webbrowser

from yt_tui import __version__

from yt_tui.clipboard import read_clipboard
from yt_tui.config import (
    DEFAULT_CONFIG_PATH,
    AppConfig,
    load_config,
    open_folder_in_os,
    resolve_item_output_dir,
    resolve_music_dir,
    resolve_video_dir,
    save_config,
)
from yt_tui.downloader import (
    DownloadResult,
    DownloadUpdate,
    PlaylistEntry,
    QueueItem,
    VideoDownloader,
    VideoMetadata,
    fetch_playlist_entries,
    fetch_video_metadata,
    format_probe_error_short,
)
from yt_tui.presets import (
    AUDIO_LABELS,
    AUDIO_ORIGINAL,
    AUDIO_RU,
    COOKIES_BROWSER_LABELS,
    MUSIC_QUALITIES,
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
    QUALITY_LABELS,
    QUALITY_MAX,
    QUALITY_SHORT_LABELS,
    VALID_COOKIES_BROWSERS,
    VIDEO_FORMAT_SUBDIRS,
    VIDEO_QUALITIES,
    DependencyStatus,
    check_dependencies,
    format_audio_label,
    is_audio_quality,
    is_playlist_url,
    is_youtube_url,
    normalize_audio_mode,
    normalize_cookies_browser,
    normalize_cookies_file,
    normalize_proxy_setting,
    parse_multiple_urls,
    resolve_effective_proxy,
)
from yt_tui.themes import DEFAULT_THEME, THEME_OPTIONS, VALID_THEMES
from yt_tui.youtube_api import (
    DEFAULT_DESKTOP_REPO_SLUG,
    YOUTUBE_WEB_USER_AGENT,
    ChannelProfile,
    ChannelSearchEntry,
    ReleaseUpdateInfo,
    ResolvedStreamBundle,
    SearchResultEntry,
    YoutubeSearchPage,
    check_latest_github_release,
    fetch_channel_popular,
    fetch_channel_profile,
    find_new_videos_since,
    resolve_online_streams,
    search_youtube,
)

MetadataFetcher = Callable[..., Awaitable[tuple[VideoMetadata | None, str | None]]]
PlaylistFetcher = Callable[..., Awaitable[tuple[str, list[PlaylistEntry], str | None]]]
DownloaderFactory = Callable[[], VideoDownloader]


class _StreamProxyServer:
    """Local HTTP Range proxy forwarding upstream User-Agent headers for smooth WebView2 playback."""

    def __init__(self, proxy_getter: Callable[[], str]) -> None:
        self._proxy_getter = proxy_getter
        self._lock = threading.Lock()
        self._tokens: dict[str, tuple[str, str | None]] = {}
        self._order: list[str] = []
        self._server: ThreadingHTTPServer | None = None
        self._thread: threading.Thread | None = None
        self._port: int = 0

    def ensure_started(self) -> int:
        with self._lock:
            if self._server is not None:
                return self._port
            owner = self

            class _ProxyHandler(BaseHTTPRequestHandler):
                protocol_version = "HTTP/1.1"

                def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
                    return

                def handle(self) -> None:
                    try:
                        super().handle()
                    except (ConnectionResetError, ConnectionAbortedError, BrokenPipeError, OSError):
                        return

                def do_HEAD(self) -> None:
                    self._forward(send_body=False)

                def do_GET(self) -> None:
                    self._forward(send_body=True)

                def _forward(self, *, send_body: bool) -> None:
                    self.close_connection = True
                    token = self.path.split("?", 1)[0].strip("/").split("/")[-1]
                    entry = owner.resolve_token(token)
                    if entry is None:
                        self.send_error(404, "Stream token expired")
                        return
                    target_url, extra_headers = entry
                    req_headers: dict[str, str] = {
                        "User-Agent": YOUTUBE_WEB_USER_AGENT,
                        **extra_headers,
                    }
                    rng = self.headers.get("Range")
                    if rng:
                        req_headers["Range"] = rng

                    eff_proxy = resolve_effective_proxy(owner._proxy_getter())
                    handlers: list[urllib.request.BaseHandler] = []
                    if eff_proxy == "":
                        handlers.append(urllib.request.ProxyHandler({}))
                    elif eff_proxy:
                        handlers.append(
                            urllib.request.ProxyHandler({"http": eff_proxy, "https": eff_proxy})
                        )
                    opener = urllib.request.build_opener(*handlers)
                    req = urllib.request.Request(
                        target_url,
                        headers=req_headers,
                        method="GET" if send_body else "HEAD",
                    )
                    try:
                        with opener.open(req, timeout=20.0) as resp:
                            status = getattr(resp, "status", 200) or 200
                            self.send_response(status)
                            for hdr in ("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"):
                                val = resp.headers.get(hdr)
                                if val:
                                    self.send_header(hdr, val)
                            if not resp.headers.get("Accept-Ranges"):
                                self.send_header("Accept-Ranges", "bytes")
                            self.send_header("Access-Control-Allow-Origin", "*")
                            self.send_header("Cache-Control", "no-store")
                            self.send_header("Connection", "close")
                            self.end_headers()
                            if send_body:
                                while True:
                                    chunk = resp.read(65536)
                                    if not chunk:
                                        break
                                    self.wfile.write(chunk)
                    except (BrokenPipeError, ConnectionResetError, ConnectionAbortedError):
                        return
                    except urllib.error.HTTPError as exc:
                        try:
                            self.send_error(exc.code, str(exc.reason))
                        except OSError:
                            pass
                    except Exception:
                        try:
                            self.send_error(502, "Upstream stream error")
                        except OSError:
                            pass

            self._server = ThreadingHTTPServer(("127.0.0.1", 0), _ProxyHandler)
            self._server.daemon_threads = True
            self._port = int(self._server.server_address[1])
            self._thread = threading.Thread(
                target=self._server.serve_forever,
                name="yt-stream-proxy",
                daemon=True,
            )
            self._thread.start()
            return self._port

    def register(
        self,
        upstream_url: str,
        user_agent: str | None = None,
        headers: dict[str, str] | None = None,
    ) -> str:
        port = self.ensure_started()
        token = uuid.uuid4().hex
        merged: dict[str, str] = dict(headers or {})
        if user_agent and "User-Agent" not in merged and "user-agent" not in {k.lower() for k in merged}:
            merged["User-Agent"] = user_agent
        with self._lock:
            self._tokens[token] = (upstream_url, merged)
            self._order.append(token)
            while len(self._order) > 10:
                old = self._order.pop(0)
                self._tokens.pop(old, None)
        return f"http://127.0.0.1:{port}/stream/{token}"

    def resolve_token(self, token: str) -> tuple[str, dict[str, str]] | None:
        with self._lock:
            return self._tokens.get(token)

    def close(self) -> None:
        with self._lock:
            srv = self._server
            self._server = None
            self._port = 0
            self._tokens.clear()
            self._order.clear()
        if srv is not None:
            try:
                srv.shutdown()
                srv.server_close()
            except Exception:
                pass

GUI_THEME_PALETTES: dict[str, dict[str, str]] = {
    "nothing-os": {
        "bg": "#000000",
        "surface": "#0E0E10",
        "panel": "#18181B",
        "text": "#F4F4F5",
        "muted": "#A1A1AA",
        "primary": "#FF2A32",
        "primary_glow": "rgba(255, 42, 50, 0.35)",
        "accent": "#F4F4F5",
        "border": "#2F2F36",
        "success": "#22C55E",
        "warning": "#F59E0B",
        "error": "#EF4444",
        "btn_fg": "#FFFFFF",
        "is_light": "0",
    },
    "tokyo-night": {
        "bg": "#1A1B26",
        "surface": "#1F2335",
        "panel": "#292E42",
        "text": "#C0CAF5",
        "muted": "#7AA2F7",
        "primary": "#7AA2F7",
        "primary_glow": "rgba(122, 162, 247, 0.35)",
        "accent": "#BB9AF7",
        "border": "#3B4261",
        "success": "#9ECE6A",
        "warning": "#E0AF68",
        "error": "#F7768E",
        "btn_fg": "#15161E",
        "is_light": "0",
    },
    "crimson-black": {
        "bg": "#080506",
        "surface": "#14090C",
        "panel": "#231015",
        "text": "#F8EDEB",
        "muted": "#FDA4AF",
        "primary": "#EF233C",
        "primary_glow": "rgba(239, 35, 60, 0.35)",
        "accent": "#FF5A6E",
        "border": "#5C141A",
        "success": "#4ADE80",
        "warning": "#FBBF24",
        "error": "#FF4D5E",
        "btn_fg": "#FFFFFF",
        "is_light": "0",
    },
    "material-3": {
        "bg": "#141218",
        "surface": "#1D1B20",
        "panel": "#2B2930",
        "text": "#E6E0E9",
        "muted": "#CCC2DC",
        "primary": "#D0BCFF",
        "primary_glow": "rgba(208, 188, 255, 0.32)",
        "accent": "#EFB8C8",
        "border": "#49454F",
        "success": "#A8DAB5",
        "warning": "#FDE293",
        "error": "#F2B8B5",
        "btn_fg": "#381E72",
        "is_light": "0",
    },
    "material-3-light": {
        "bg": "#FEF7FF",
        "surface": "#F3EDF7",
        "panel": "#E6E0E9",
        "text": "#1D1B20",
        "muted": "#625B71",
        "primary": "#6750A4",
        "primary_glow": "rgba(103, 80, 164, 0.25)",
        "accent": "#7D5260",
        "border": "#CAC4D0",
        "success": "#146C2E",
        "warning": "#9A5B00",
        "error": "#B3261E",
        "btn_fg": "#FFFFFF",
        "is_light": "1",
    },
    "catppuccin-mocha": {
        "bg": "#1E1E2E",
        "surface": "#181825",
        "panel": "#313244",
        "text": "#CDD6F4",
        "muted": "#A6ADC8",
        "primary": "#CBA6F7",
        "primary_glow": "rgba(203, 166, 247, 0.32)",
        "accent": "#89B4FA",
        "border": "#45475A",
        "success": "#A6E3A1",
        "warning": "#F9E2AF",
        "error": "#F38BA8",
        "btn_fg": "#11111B",
        "is_light": "0",
    },
    "dracula": {
        "bg": "#282A36",
        "surface": "#21222C",
        "panel": "#343746",
        "text": "#F8F8F2",
        "muted": "#B6B8D6",
        "primary": "#BD93F9",
        "primary_glow": "rgba(189, 147, 249, 0.32)",
        "accent": "#FF79C6",
        "border": "#44475A",
        "success": "#50FA7B",
        "warning": "#F1FA8C",
        "error": "#FF5555",
        "btn_fg": "#1E1F29",
        "is_light": "0",
    },
    "nord": {
        "bg": "#2E3440",
        "surface": "#3B4252",
        "panel": "#434C5E",
        "text": "#ECEFF4",
        "muted": "#D8DEE9",
        "primary": "#88C0D0",
        "primary_glow": "rgba(136, 192, 208, 0.32)",
        "accent": "#81A1C1",
        "border": "#4C566A",
        "success": "#A3BE8C",
        "warning": "#EBCB8B",
        "error": "#BF616A",
        "btn_fg": "#2E3440",
        "is_light": "0",
    },
    "gruvbox": {
        "bg": "#1D2021",
        "surface": "#282828",
        "panel": "#3C3836",
        "text": "#EBDBB2",
        "muted": "#BDAE93",
        "primary": "#FE8019",
        "primary_glow": "rgba(254, 128, 25, 0.32)",
        "accent": "#FABD2F",
        "border": "#504945",
        "success": "#B8BB26",
        "warning": "#FABD2F",
        "error": "#FB4934",
        "btn_fg": "#1D2021",
        "is_light": "0",
    },
    "matrix-cyber": {
        "bg": "#030804",
        "surface": "#09130B",
        "panel": "#112214",
        "text": "#D7F9DF",
        "muted": "#69F0AE",
        "primary": "#00E676",
        "primary_glow": "rgba(0, 230, 118, 0.32)",
        "accent": "#00FFA3",
        "border": "#1B5E20",
        "success": "#00E676",
        "warning": "#FFD54F",
        "error": "#FF5252",
        "btn_fg": "#030804",
        "is_light": "0",
    },
}

DEFAULT_AUDIO_CODES: tuple[str, ...] = (
    AUDIO_ORIGINAL,
    AUDIO_RU,
    "en",
    "uk",
    "es",
    "de",
    "fr",
    "ja",
)


def compute_monotonic_item_percent(
    item: QueueItem, update: DownloadUpdate
) -> float | None:
    """Keep per-item percentage monotonically non-decreasing across stream merges."""
    if update.stage == "merging":
        return max(item.percent or 0.0, 96.0)
    if update.percent is None:
        return item.percent
    if item.stream_index <= 1:
        raw_overall = update.percent * (
            0.55 if not is_audio_quality(item.quality) else 0.92
        )
    else:
        raw_overall = 55.0 + update.percent * 0.40
    clamped = max(0.0, min(99.0, raw_overall))
    prev = item.percent or 0.0
    return max(prev, clamped)


def resolve_gui_assets_dir() -> Path:
    """Locate gui_assets directory in both source tree and PyInstaller onefile bundle."""
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        bundled = Path(meipass) / "yt_tui" / "gui_assets"
        if bundled.is_dir():
            return bundled
    return Path(__file__).resolve().parent / "gui_assets"


def resolve_icon_path() -> Path | None:
    """Locate assets/icon.ico (or icon.png) in source checkout or PyInstaller bundle."""
    candidates: list[Path] = []
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        candidates.append(Path(meipass) / "assets" / "icon.ico")
        candidates.append(Path(meipass) / "assets" / "icon.png")
    repo_root = Path(__file__).resolve().parent.parent
    candidates.append(repo_root / "assets" / "icon.ico")
    candidates.append(repo_root / "assets" / "icon.png")
    for path in candidates:
        if path.is_file():
            return path
    return None


def _meta_to_dict(meta: VideoMetadata | None) -> dict[str, Any] | None:
    if meta is None:
        return None
    v_notes = dict(meta.video_format_notes)
    m_notes = dict(meta.music_format_notes)
    return {
        "url": meta.url,
        "title": meta.title,
        "channel": meta.channel,
        "duration_str": meta.duration_str,
        "summary_line": meta.summary_line,
        "max_height": meta.max_height,
        "is_music": meta.is_music,
        "formats_probed": meta.formats_probed,
        "available_video_qualities": list(meta.available_video_qualities),
        "available_music_qualities": list(meta.available_music_qualities),
        "video_notes": v_notes,
        "music_notes": m_notes,
        "audio_tracks": [
            {
                "code": tr.code,
                "label": tr.label,
                "is_original": tr.is_original,
            }
            for tr in meta.available_audio_tracks
        ],
    }


class GuiBackend:
    """Thread-safe controller bridging pywebview JS calls to yt-tui async engine."""

    def __init__(
        self,
        *,
        config_path: Path | None = None,
        video_dir: Path | None = None,
        music_dir: Path | None = None,
        downloader: VideoDownloader | None = None,
        downloader_factory: DownloaderFactory | None = None,
        metadata_fetcher: MetadataFetcher | None = None,
        playlist_fetcher: PlaylistFetcher | None = None,
        dependency_checker: Callable[[], DependencyStatus] | None = None,
        clipboard_reader: Callable[[], str | None] | None = None,
        auto_clipboard: bool = True,
        start_loop: bool = True,
        search_fetcher: Callable[..., YoutubeSearchPage] | None = None,
        channel_fetcher: Callable[..., ChannelProfile] | None = None,
        channel_popular_fetcher: Callable[..., list[SearchResultEntry]] | None = None,
        stream_resolver: Callable[..., ResolvedStreamBundle] | None = None,
        release_checker: Callable[..., ReleaseUpdateInfo] | None = None,
        enable_stream_proxy: bool = True,
    ) -> None:
        self._lock = threading.RLock()
        self._config_path = config_path or DEFAULT_CONFIG_PATH
        self._explicit_video_dir = video_dir
        self._explicit_music_dir = music_dir
        self._single_downloader = downloader
        self._downloader_factory: DownloaderFactory = downloader_factory or VideoDownloader
        self._metadata_fetcher: MetadataFetcher = metadata_fetcher or fetch_video_metadata
        self._playlist_fetcher: PlaylistFetcher = playlist_fetcher or fetch_playlist_entries
        self._dependency_checker = dependency_checker or check_dependencies
        self._clipboard_reader = clipboard_reader or read_clipboard
        self._auto_clipboard = auto_clipboard
        self._search_fetcher = search_fetcher or search_youtube
        self._channel_fetcher = channel_fetcher or fetch_channel_profile
        self._channel_popular_fetcher = channel_popular_fetcher or fetch_channel_popular
        self._stream_resolver = stream_resolver or resolve_online_streams
        self._release_checker = release_checker or check_latest_github_release
        self._enable_stream_proxy = enable_stream_proxy

        self._config, self._cfg_warn = load_config(self._config_path)
        self._video_dir, v_warn = resolve_video_dir(
            self._config, explicit_override=self._explicit_video_dir
        )
        self._music_dir, m_warn = resolve_music_dir(
            self._config, explicit_override=self._explicit_music_dir
        )
        self._deps = self._dependency_checker()

        self._window: Any = None
        self._state_version = 1
        self._queue: list[QueueItem] = []
        self._next_item_id = 1
        self._active_tasks: dict[int, asyncio.Task[None]] = {}
        self._active_downloaders: dict[int, VideoDownloader] = {}
        self._batch_item_ids: set[int] = set()
        self._batch_high_water = 0.0

        self._preview_state = "idle"  # idle | loading | loaded | error
        self._preview_url = ""
        self._preview_text = "Вставьте ссылку — проверим доступные форматы и дорожки"
        self._last_preview: VideoMetadata | None = None
        self._preview_task: asyncio.Task[None] | None = None

        self._last_auto_clip_url = ""
        self._logs: list[dict[str, Any]] = []
        self._next_log_id = 1

        self._status_text = "● Готов к загрузке"
        self._progress_percent: float | None = 0.0
        self._is_downloading = False
        self._toast: dict[str, Any] | None = None
        self._toast_seq = 0

        self._prompt_seq = 0
        self._prompt: dict[str, Any] | None = None
        self._prompt_task: asyncio.Task[None] | None = None
        self._playlist_task: asyncio.Task[None] | None = None

        self._search_seq = 0
        self._search_state: dict[str, Any] = {
            "loading": False,
            "query": "",
            "mode": "youtube",
            "error": "",
            "videos": [],
            "channels": [],
        }

        self._channel_seq = 0
        self._channel_popular_token: str | None = None
        self._channel_popular_title: str = ""
        self._channel_state: dict[str, Any] = {
            "open": False,
            "loading": False,
            "error": "",
            "profile": None,
            "popular_loading": False,
            "popular_videos": [],
            "popular_error": "",
        }

        self._subs_checking = False
        self._subs_state: dict[str, Any] = {
            "checking": False,
            "feed": [],
            "last_check_summary": "",
            "last_check_at": "",
        }
        self._last_subs_check_epoch = 0.0

        self._player_seq = 0
        self._player_state: dict[str, Any] = {
            "open": False,
            "loading": False,
            "error": "",
            "title": "",
            "artist": "",
            "video_url": "",
            "stream_url": "",
            "audio_stream_url": None,
            "is_audio": False,
            "height": None,
            "fps": None,
            "duration_seconds": 0,
            "thumbnail_url": None,
        }

        self._app_update_state: dict[str, Any] = {
            "checking": False,
            "up_to_date": False,
            "available": False,
            "error": "",
            "latest": None,
        }

        self._stream_proxy = _StreamProxyServer(lambda: self._config.proxy)
        self._sub_timer_stop = threading.Event()
        self._sub_timer_thread: threading.Thread | None = None

        self._loop: asyncio.AbstractEventLoop | None = None
        self._loop_thread: threading.Thread | None = None
        if start_loop:
            self._start_event_loop()
            self._start_subs_timer()

        self._log_startup_banners(v_warn, m_warn)

    def _start_event_loop(self) -> None:
        ready = threading.Event()

        def _runner() -> None:
            loop = asyncio.new_event_loop()
            asyncio.set_event_loop(loop)
            self._loop = loop
            ready.set()
            try:
                loop.run_forever()
            finally:
                pending = asyncio.all_tasks(loop)
                for task in pending:
                    task.cancel()
                if pending:
                    loop.run_until_complete(asyncio.gather(*pending, return_exceptions=True))
                loop.close()

        self._loop_thread = threading.Thread(target=_runner, name="yt-gui-async", daemon=True)
        self._loop_thread.start()
        ready.wait(timeout=5.0)

    def attach_window(self, window: Any) -> None:
        self._window = window

    def _bump(self) -> None:
        self._state_version += 1

    def _append_log(self, text: str, level: str = "info") -> None:
        with self._lock:
            now = datetime.now().strftime("%H:%M:%S")
            self._logs.append(
                {
                    "id": self._next_log_id,
                    "time": now,
                    "level": level,
                    "text": text,
                }
            )
            self._next_log_id += 1
            if len(self._logs) > 250:
                self._logs = self._logs[-250:]
            self._bump()

    def _notify(self, message: str, severity: str = "info") -> None:
        with self._lock:
            self._toast_seq += 1
            self._toast = {
                "id": self._toast_seq,
                "message": message,
                "severity": severity,
            }
            self._bump()

    def _log_startup_banners(self, v_warn: str | None, m_warn: str | None) -> None:
        if self._cfg_warn:
            self._append_log(self._cfg_warn, level="warning")
        if v_warn:
            self._append_log(v_warn, level="warning")
        if m_warn:
            self._append_log(m_warn, level="warning")
        if self._deps.all_available:
            eff_proxy = resolve_effective_proxy(self._config.proxy)
            parts: list[str] = []
            if self._deps.js_runtime:
                parts.append(f"JS: {self._deps.js_runtime}")
            if eff_proxy:
                parts.append(f"Прокси: {eff_proxy}")
            if self._config.cookies_file:
                parts.append("Cookies: файл")
            elif self._config.cookies_browser != "none":
                parts.append(f"Cookies: {self._config.cookies_browser}")
            else:
                parts.append("Cookies: нет")
            suffix = f" | {' | '.join(parts)}" if parts else ""
            self._append_log(
                f"Видео: {self._video_dir} | Музыка: {self._music_dir}{suffix}",
                level="accent",
            )
            if not self._deps.js_runtime:
                self._append_log(
                    "Примечание: JS-движок (Deno) не найден — часть YouTube-форматов может быть недоступна.",
                    level="warning",
                )
        else:
            missing = ", ".join(self._deps.missing_tools)
            self._append_log(
                f"Внимание: не найдены в системе: {missing}. Установите их перед загрузкой.",
                level="warning",
            )

    def _run_coro(self, coro: Any) -> Any:
        if self._loop is None or self._loop.is_closed():
            return None
        return asyncio.run_coroutine_threadsafe(coro, self._loop)

    def _submit_task(self, coro_fn: Callable[[], Awaitable[None]]) -> None:
        if self._loop is None or self._loop.is_closed():
            return
        self._loop.call_soon_threadsafe(lambda: asyncio.create_task(coro_fn()))

    # ── JS API ───────────────────────────────────────────────────────────────

    def get_initial_theme_bg(self) -> str:
        palette = GUI_THEME_PALETTES.get(
            self._config.theme, GUI_THEME_PALETTES[DEFAULT_THEME]
        )
        return palette["bg"]

    def get_state(self, last_version: int = 0) -> dict[str, Any]:
        with self._lock:
            if last_version and last_version == self._state_version:
                return {"unchanged": True, "version": self._state_version}

            eff_proxy = resolve_effective_proxy(self._config.proxy)
            active_cnt = sum(1 for it in self._queue if it.status == "downloading")
            pending_cnt = sum(1 for it in self._queue if it.status == "pending")
            done_cnt = sum(1 for it in self._queue if it.status == "done")

            cookies_badge = "Cookies: нет"
            if self._config.cookies_file:
                cookies_badge = f"Cookies: {Path(self._config.cookies_file).name}"
            elif self._config.cookies_browser != "none":
                cookies_badge = f"Cookies: {self._config.cookies_browser}"

            queue_data: list[dict[str, Any]] = []
            for it in self._queue:
                queue_data.append(
                    {
                        "item_id": it.item_id,
                        "url": it.url,
                        "title": it.display_title,
                        "duration_str": it.duration_str,
                        "quality": it.quality,
                        "quality_label": QUALITY_SHORT_LABELS.get(it.quality, it.quality),
                        "is_audio": is_audio_quality(it.quality),
                        "audio": format_audio_label(it.audio),
                        "status": it.status,
                        "percent": it.percent,
                        "stage_label": it.stage_label,
                        "filename": it.filename,
                        "error": it.error,
                        "subdir": VIDEO_FORMAT_SUBDIRS.get(it.quality),
                    }
                )

            return {
                "unchanged": False,
                "version": self._state_version,
                "theme_id": self._config.theme,
                "palettes": GUI_THEME_PALETTES,
                "theme_options": [{"id": k, "label": lbl} for k, lbl in THEME_OPTIONS],
                "cookies_browsers": [
                    {"id": b, "label": COOKIES_BROWSER_LABELS[b]}
                    for b in VALID_COOKIES_BROWSERS
                ],
                "audio_options": [
                    {
                        "code": c,
                        "label": AUDIO_LABELS.get(c) or format_audio_label(c),
                    }
                    for c in DEFAULT_AUDIO_CODES
                ],
                "video_presets": [
                    {
                        "id": q,
                        "label": QUALITY_SHORT_LABELS[q],
                        "full_label": QUALITY_LABELS[q],
                        "subdir": VIDEO_FORMAT_SUBDIRS[q],
                    }
                    for q in VIDEO_QUALITIES
                ],
                "music_presets": [
                    {
                        "id": q,
                        "label": QUALITY_SHORT_LABELS[q],
                        "full_label": QUALITY_LABELS[q],
                    }
                    for q in MUSIC_QUALITIES
                ],
                "config": {
                    "video_audio": self._config.video_audio,
                    "video_audio_label": format_audio_label(self._config.video_audio),
                    "video_dir": self._config.video_dir or "",
                    "effective_video_dir": str(self._video_dir),
                    "music_audio": self._config.music_audio,
                    "music_audio_label": format_audio_label(self._config.music_audio),
                    "music_dir": self._config.music_dir or "",
                    "effective_music_dir": str(self._music_dir),
                    "max_concurrent": self._config.max_concurrent,
                    "theme": self._config.theme,
                    "proxy": self._config.proxy,
                    "effective_proxy": eff_proxy or "",
                    "cookies_browser": self._config.cookies_browser,
                    "cookies_file": self._config.cookies_file or "",
                    "config_path": str(self._config_path),
                    "download_subtitles": self._config.download_subtitles,
                    "sponsorblock_enabled": self._config.sponsorblock_enabled,
                    "recent_searches": list(self._config.recent_searches),
                    "custom_search_presets": list(self._config.custom_search_presets),
                    "subscribed_channels": [dict(c) for c in self._config.subscribed_channels],
                    "auto_check_subscriptions": self._config.auto_check_subscriptions,
                    "auto_check_interval_hours": self._config.auto_check_interval_hours,
                    "auto_download_subscriptions": self._config.auto_download_subscriptions,
                    "app_version": __version__,
                },
                "deps": {
                    "yt_dlp": bool(self._deps.yt_dlp_path),
                    "ffmpeg": bool(self._deps.ffmpeg_path),
                    "js_runtime": self._deps.js_runtime,
                    "missing": self._deps.missing_tools,
                    "proxy_badge": f"Прокси: {eff_proxy}" if eff_proxy else "Прокси: нет",
                    "cookies_badge": cookies_badge,
                },
                "preview": {
                    "state": self._preview_state,
                    "url": self._preview_url,
                    "text": self._preview_text,
                    "meta": _meta_to_dict(self._last_preview),
                },
                "progress": {
                    "is_downloading": self._is_downloading,
                    "percent": self._progress_percent,
                    "status_text": self._status_text,
                    "active_count": active_cnt,
                    "pending_count": pending_cnt,
                    "done_count": done_cnt,
                    "total_count": len(self._queue),
                },
                "queue": queue_data,
                "logs": list(self._logs),
                "toast": self._toast,
                "prompt": self._prompt,
                "search": dict(self._search_state),
                "channel": dict(self._channel_state),
                "subscriptions": dict(self._subs_state),
                "player": dict(self._player_state),
                "app_update": dict(self._app_update_state),
            }

    def check_auto_clipboard(self) -> dict[str, Any]:
        if not self._auto_clipboard:
            return {"url": None}
        raw = self._clipboard_reader()
        if not raw:
            return {"url": None}
        cleaned = raw.strip()
        with self._lock:
            if cleaned == self._last_auto_clip_url or not is_youtube_url(cleaned):
                return {"url": None}
            self._last_auto_clip_url = cleaned
        self._append_log(f"Подхвачена ссылка из буфера обмена: {cleaned}", level="accent")
        self.schedule_preview(cleaned, immediate=True)
        return {"url": cleaned}

    def paste_clipboard(self) -> dict[str, Any]:
        raw = self._clipboard_reader()
        if not raw or not raw.strip():
            self._notify("Буфер обмена пуст.", severity="warning")
            return {"ok": False, "url": ""}
        cleaned = raw.strip()
        self.schedule_preview(cleaned, immediate=True)
        return {"ok": True, "url": cleaned}

    def schedule_preview(self, raw_text: str, immediate: bool = False) -> dict[str, Any]:
        stripped = (raw_text or "").strip()
        with self._lock:
            if (
                stripped
                and stripped == self._preview_url
                and self._preview_task is not None
                and not self._preview_task.done()
            ):
                return {"scheduled": False}
            if self._preview_task is not None and not self._preview_task.done():
                if self._loop is not None:
                    self._loop.call_soon_threadsafe(self._preview_task.cancel)
            self._preview_task = None

            if not stripped:
                self._preview_url = ""
                self._last_preview = None
                self._preview_state = "idle"
                self._preview_text = "Вставьте ссылку — проверим доступные форматы и дорожки"
                self._bump()
                return {"scheduled": False}

            urls, err = parse_multiple_urls(stripped)
            if err:
                self._preview_url = stripped
                self._last_preview = None
                self._preview_state = "idle"
                self._preview_text = f"! {err}"
                self._bump()
                return {"scheduled": False}

            if len(urls) > 1:
                self._preview_url = stripped
                self._last_preview = None
                self._preview_state = "loaded"
                self._preview_text = (
                    f"▸ Распознано ссылок: {len(urls)} — нажмите Скачать для выбора форматов"
                )
                self._bump()
                return {"scheduled": False}

            target_url = urls[0]
            if self._last_preview is not None and self._last_preview.url == target_url:
                self._preview_url = target_url
                self._preview_state = "loaded"
                self._preview_text = self._last_preview.summary_line
                self._bump()
                return {"scheduled": False}

            self._deps = self._dependency_checker()
            if not self._deps.yt_dlp_path:
                return {"scheduled": False}

            yt_dlp_bin = self._deps.yt_dlp_path
            delay = 0.05 if immediate else 0.45
            self._preview_url = target_url
            self._preview_state = "loading"
            self._preview_text = "⟳ Проверяем доступные форматы..."
            self._bump()

        async def _probe() -> None:
            try:
                await asyncio.sleep(delay)
                meta, meta_err = await self._call_metadata_fetcher(yt_dlp_bin, target_url)
                with self._lock:
                    if self._preview_url != target_url:
                        return
                    if meta is not None:
                        self._last_preview = meta
                        self._preview_state = "loaded"
                        self._preview_text = meta.summary_line
                        for item in self._queue:
                            if item.url == target_url and not item.title:
                                item.title = meta.title
                                item.duration_str = meta.duration_str
                    else:
                        self._last_preview = None
                        self._preview_state = "error"
                        short_err = format_probe_error_short(meta_err) if meta_err else ""
                        self._preview_text = (
                            f"! Превью недоступно: {short_err}"
                            if short_err
                            else "! Превью недоступно"
                        )
                    self._bump()
            except asyncio.CancelledError:
                return

        if self._loop is not None and not self._loop.is_closed():
            def _launch() -> None:
                self._preview_task = asyncio.create_task(_probe())
            self._loop.call_soon_threadsafe(_launch)
        return {"scheduled": True}

    def open_download_prompt(self, raw_text: str) -> dict[str, Any]:
        self._deps = self._dependency_checker()
        if not self._deps.yt_dlp_path:
            msg = "Не найден yt-dlp. Установите yt-dlp (winget install yt-dlp.yt-dlp)."
            self._append_log(msg, level="error")
            self._notify(msg, severity="error")
            self._status_text = "✕ Ошибка: yt-dlp не найден"
            self._bump()
            return {"ok": False, "error": msg}

        if not self._deps.ffmpeg_path:
            self._append_log(
                "Предупреждение: ffmpeg не найден — склейка и аудио могут завершиться ошибкой.",
                level="warning",
            )

        urls, err_msg = parse_multiple_urls((raw_text or "").strip())
        if err_msg or not urls:
            msg = err_msg or "Введите корректную ссылку на YouTube."
            self._notify(msg, severity="warning")
            return {"ok": False, "error": msg}

        yt_dlp_bin = self._deps.yt_dlp_path
        is_batch = len(urls) > 1
        single_url = urls[0] if len(urls) == 1 else ""
        cached_meta = (
            self._last_preview
            if (self._last_preview and len(urls) == 1 and self._last_preview.url == single_url)
            else None
        )
        summary = (
            cached_meta.summary_line
            if cached_meta is not None
            else (f"Пакетная загрузка: {len(urls)} ссылок" if is_batch else single_url)
        )
        needs_probe = (not is_batch) and (cached_meta is None)

        with self._lock:
            if self._prompt_task is not None and not self._prompt_task.done() and self._loop:
                self._loop.call_soon_threadsafe(self._prompt_task.cancel)
            if self._playlist_task is not None and not self._playlist_task.done() and self._loop:
                self._loop.call_soon_threadsafe(self._playlist_task.cancel)
            self._prompt_seq += 1
            pid = self._prompt_seq
            self._prompt = {
                "id": pid,
                "urls": urls,
                "target_url": single_url,
                "is_batch": is_batch,
                "is_playlist": bool(single_url and is_playlist_url(single_url)),
                "summary": summary,
                "probing": needs_probe,
                "probe_status": (
                    "⟳ Проверяем доступные форматы видео, музыки и дорожки..."
                    if needs_probe
                    else (
                        f"✓ Проверено: до {cached_meta.max_height}p"
                        if cached_meta and cached_meta.max_height
                        else ("✓ Проверено" if cached_meta else "Выберите форматы для всех ссылок")
                    )
                ),
                "probe_error": False,
                "meta": _meta_to_dict(cached_meta),
                "download_subtitles": self._config.download_subtitles,
                "sponsorblock_enabled": self._config.sponsorblock_enabled,
                "playlist": {
                    "state": "idle",  # idle | loading | loaded | error
                    "title": "",
                    "error": "",
                    "entries": [],
                },
            }
            self._bump()

        if needs_probe and self._loop is not None:
            async def _probe_prompt() -> None:
                try:
                    meta, err = await self._call_metadata_fetcher(yt_dlp_bin, single_url)
                    with self._lock:
                        if not self._prompt or self._prompt["id"] != pid:
                            return
                        self._prompt["probing"] = False
                        if meta is not None:
                            self._last_preview = meta
                            self._preview_url = single_url
                            self._preview_state = "loaded"
                            self._preview_text = meta.summary_line
                            self._prompt["summary"] = meta.summary_line
                            self._prompt["meta"] = _meta_to_dict(meta)
                            self._prompt["probe_error"] = False
                            max_info = (
                                f"видео до {meta.max_height}p"
                                if meta.max_height
                                else "только аудио"
                            )
                            self._prompt["probe_status"] = f"✓ Проверено: {max_info}"
                        elif err:
                            short = format_probe_error_short(err)
                            self._prompt["probe_error"] = True
                            self._prompt["probe_status"] = (
                                f"! {short} — показаны все форматы"
                            )
                        else:
                            self._prompt["probe_error"] = False
                            self._prompt["probe_status"] = "Выберите форматы видео и/или музыки"
                        self._bump()
                except asyncio.CancelledError:
                    return

            def _launch_probe() -> None:
                self._prompt_task = asyncio.create_task(_probe_prompt())
            self._loop.call_soon_threadsafe(_launch_probe)

        return {"ok": True, "prompt_id": pid}

    def close_prompt(self) -> None:
        with self._lock:
            if self._prompt_task is not None and not self._prompt_task.done() and self._loop:
                self._loop.call_soon_threadsafe(self._prompt_task.cancel)
            if self._playlist_task is not None and not self._playlist_task.done() and self._loop:
                self._loop.call_soon_threadsafe(self._playlist_task.cancel)
            self._prompt = None
            self._bump()

    def load_prompt_playlist(self) -> dict[str, Any]:
        with self._lock:
            if not self._prompt or not self._prompt.get("target_url"):
                return {"ok": False}
            pid = self._prompt["id"]
            target_url = str(self._prompt["target_url"])
            yt_dlp_bin = self._deps.yt_dlp_path or "yt-dlp"
            self._prompt["playlist"] = {
                "state": "loading",
                "title": "",
                "error": "",
                "entries": [],
            }
            self._bump()

        async def _load() -> None:
            try:
                title, entries, err = await self._call_playlist_fetcher(yt_dlp_bin, target_url)
                with self._lock:
                    if not self._prompt or self._prompt["id"] != pid:
                        return
                    if err or not entries:
                        self._prompt["playlist"] = {
                            "state": "error",
                            "title": "",
                            "error": err or "Треки в плейлисте не найдены.",
                            "entries": [],
                        }
                    else:
                        self._prompt["playlist"] = {
                            "state": "loaded",
                            "title": title,
                            "error": "",
                            "entries": [
                                {
                                    "entry_id": e.entry_id,
                                    "title": e.title,
                                    "url": e.url,
                                    "duration_str": e.duration_str,
                                    "channel": e.channel,
                                    "label": (
                                        f"{e.title}"
                                        + (f" ({e.duration_str})" if e.duration_str else "")
                                        + (f" • {e.channel}" if e.channel else "")
                                    ),
                                }
                                for e in entries
                            ],
                        }
                    self._bump()
            except asyncio.CancelledError:
                return

        if self._loop is not None and not self._loop.is_closed():
            def _launch() -> None:
                self._playlist_task = asyncio.create_task(_load())
            self._loop.call_soon_threadsafe(_launch)
        return {"ok": True}

    def confirm_download(
        self,
        video_formats: list[str],
        music_formats: list[str],
        audio_choice: str = "__use_settings__",
        selected_urls: list[str] | None = None,
        download_subtitles: bool | None = None,
        sponsorblock: bool | None = None,
    ) -> dict[str, Any]:
        v_clean = [q for q in video_formats if q in VIDEO_QUALITIES]
        m_clean = [q for q in music_formats if q in MUSIC_QUALITIES]
        if not v_clean and not m_clean:
            return {"ok": False, "error": "Выберите хотя бы один формат видео или музыки."}

        with self._lock:
            if not self._prompt:
                return {"ok": False, "error": "Диалог загрузки уже закрыт."}
            urls: list[str] = list(self._prompt["urls"])
            pl_state = self._prompt.get("playlist", {})
            pl_entries = pl_state.get("entries", []) if pl_state.get("state") == "loaded" else []

            if pl_entries:
                picked = set(selected_urls or [])
                if not picked:
                    return {"ok": False, "error": "Отметьте хотя бы один трек из плейлиста."}
                targets = [
                    (e["url"], e["title"], e.get("duration_str", ""))
                    for e in pl_entries
                    if e["url"] in picked
                ]
            else:
                targets = []
                for u in urls:
                    if self._last_preview is not None and self._last_preview.url == u:
                        targets.append(
                            (u, self._last_preview.title, self._last_preview.duration_str)
                        )
                    else:
                        targets.append((u, None, ""))

            assert self._video_dir is not None and self._music_dir is not None
            audio_override = None if audio_choice == "__use_settings__" else audio_choice
            use_subs = (
                self._config.download_subtitles
                if download_subtitles is None
                else bool(download_subtitles)
            )
            use_sb = (
                self._config.sponsorblock_enabled
                if sponsorblock is None
                else bool(sponsorblock)
            )
            was_downloading = self._is_downloading
            added: list[QueueItem] = []

            for url, title, dur in targets:
                for q in v_clean:
                    video_target = resolve_item_output_dir(self._video_dir, q)
                    item = QueueItem(
                        item_id=self._next_item_id,
                        url=url,
                        quality=q,
                        audio=audio_override or self._config.video_audio,
                        output_dir=video_target,
                        format_suffix=None,
                        title=title,
                        duration_str=dur,
                        status="pending",
                        download_subtitles=use_subs,
                        sponsorblock=use_sb,
                    )
                    self._next_item_id += 1
                    self._queue.append(item)
                    added.append(item)

                for q in m_clean:
                    item = QueueItem(
                        item_id=self._next_item_id,
                        url=url,
                        quality=q,
                        audio=audio_override or self._config.music_audio,
                        output_dir=self._music_dir,
                        format_suffix=None,
                        title=title,
                        duration_str=dur,
                        status="pending",
                        download_subtitles=False,
                        sponsorblock=use_sb,
                    )
                    self._next_item_id += 1
                    self._queue.append(item)
                    added.append(item)

            added_ids = {it.item_id for it in added}
            if was_downloading:
                self._batch_item_ids |= added_ids
            else:
                self._batch_item_ids = added_ids
                self._batch_high_water = 0.0

            if self._preview_task is not None and not self._preview_task.done() and self._loop:
                self._loop.call_soon_threadsafe(self._preview_task.cancel)
            self._last_preview = None
            self._preview_url = ""
            self._preview_state = "idle"
            self._preview_text = "Вставьте ссылку — проверим доступные форматы и дорожки"
            self._prompt = None

            if len(added) > 1:
                fmts = ", ".join(QUALITY_SHORT_LABELS.get(it.quality, it.quality) for it in added[:4])
                self._append_log(
                    f"Добавлено задач в очередь: {len(added)} ({fmts})",
                    level="accent",
                )
                self._notify(f"В очередь добавлено задач: {len(added)}")

            self._bump()

        yt_dlp_bin = self._deps.yt_dlp_path or "yt-dlp"
        if self._loop is not None and not self._loop.is_closed():
            self._loop.call_soon_threadsafe(lambda: self._dispatch_workers(yt_dlp_bin))
        return {"ok": True, "added": len(added)}

    def _effective_concurrency(self) -> int:
        if self._single_downloader is not None:
            return 1
        return max(1, min(4, self._config.max_concurrent))

    def _update_aggregate_progress_locked(self) -> None:
        active = [it for it in self._queue if it.status == "downloading"]
        if not active:
            self._is_downloading = False
            return
        self._is_downloading = True
        batch = [it for it in self._queue if it.item_id in self._batch_item_ids] or active
        done_count = sum(1 for it in batch if it.status == "done")
        abandoned = sum(1 for it in batch if it.status in {"error", "cancelled"})
        effective_total = max(len(active), len(batch) - abandoned)
        known_active = [it.percent for it in active if it.percent is not None]

        smooth_pct: float | None = None
        if effective_total > 0 and (done_count > 0 or known_active):
            active_sum = sum(it.percent or 0.0 for it in active)
            raw_batch = min(99.9, (done_count * 100.0 + active_sum) / effective_total)
            self._batch_high_water = max(self._batch_high_water, raw_batch)
            smooth_pct = self._batch_high_water

        if len(active) == 1:
            only = active[0]
            fmt = QUALITY_SHORT_LABELS.get(only.quality, only.quality)
            detail = only.stage_label or "Скачивание..."
            self._status_text = f"▸ [{fmt}] {only.display_title[:28]}: {detail}"
        else:
            pending_count = sum(1 for it in self._queue if it.status == "pending")
            if smooth_pct is not None:
                self._status_text = (
                    f"▸ Одновременно: {len(active)} (в очереди: {pending_count}) • {smooth_pct:.1f}%"
                )
            else:
                self._status_text = (
                    f"▸ Одновременно: {len(active)} (в очереди: {pending_count})..."
                )
        self._progress_percent = smooth_pct

    def _dispatch_workers(self, yt_dlp_bin: str) -> None:
        with self._lock:
            limit = self._effective_concurrency()
            while len(self._active_tasks) < limit:
                next_item = next(
                    (it for it in self._queue if it.status == "pending"),
                    None,
                )
                if next_item is None:
                    break
                next_item.status = "downloading"
                next_item.stage_label = "подготовка"
                task = asyncio.create_task(self._run_single_item(yt_dlp_bin, next_item))
                self._active_tasks[next_item.item_id] = task
            self._update_aggregate_progress_locked()
            self._bump()

    async def _run_single_item(self, yt_dlp_bin: str, item: QueueItem) -> None:
        downloader = self._single_downloader or self._downloader_factory()
        with self._lock:
            self._active_downloaders[item.item_id] = downloader
            if item.output_dir is not None:
                target_dir = item.output_dir
            else:
                assert self._video_dir is not None
                target_dir = resolve_item_output_dir(self._video_dir, item.quality)

        def _on_update(update: DownloadUpdate) -> None:
            with self._lock:
                if update.stream_started:
                    item.stream_index += 1
                item.percent = compute_monotonic_item_percent(item, update)
                if update.status_text:
                    item.stage_label = update.status_text
                if update.log_line:
                    fmt = QUALITY_SHORT_LABELS.get(item.quality, item.quality)
                    self._append_log(f"[{fmt}] {update.log_line}", level=update.log_level)
                self._update_aggregate_progress_locked()
                self._bump()

        dl_kwargs: dict[str, Any] = {
            "yt_dlp_bin": yt_dlp_bin,
            "url": item.url,
            "quality": item.quality,
            "audio": item.audio,
            "output_dir": target_dir,
            "on_update": _on_update,
            "format_suffix": item.format_suffix,
        }
        self._inject_network_kwargs(downloader.download, dl_kwargs, item=item)

        try:
            result = await downloader.download(**dl_kwargs)
        except Exception as exc:  # pragma: no cover
            with self._lock:
                item.status = "error"
                item.error = str(exc)
                self._append_log(f"Непредвиденная ошибка: {exc}", level="error")
                self._notify(f"Ошибка: {exc}", severity="error")
        else:
            fmt = QUALITY_SHORT_LABELS.get(item.quality, item.quality)
            with self._lock:
                if result.success:
                    item.status = "done"
                    item.percent = 100.0
                    item.stage_label = "готово"
                    if result.file_path is not None:
                        base_root = (
                            self._music_dir
                            if is_audio_quality(item.quality)
                            else self._video_dir
                        )
                        if base_root is not None:
                            try:
                                display_name = str(result.file_path.relative_to(base_root))
                            except ValueError:
                                display_name = result.display_filename
                        else:
                            display_name = result.display_filename
                    else:
                        display_name = result.display_filename
                    item.filename = display_name
                    if not item.title and result.file_path is not None:
                        item.title = result.file_path.stem
                    self._append_log(f"[{fmt}] Успешно скачано: {display_name}", level="success")
                    self._notify(f"[{fmt}] Скачано: {display_name}", severity="success")
                elif result.cancelled:
                    item.status = "cancelled"
                    item.stage_label = "отменено"
                    self._append_log(f"[{fmt}] Отменено.", level="warning")
                else:
                    item.status = "error"
                    item.error = result.error_message or "Ошибка скачивания"
                    item.stage_label = "ошибка"
                    self._append_log(f"[{fmt}] Сбой: {item.error}", level="error")
                    self._notify(f"[{fmt}] {item.error}", severity="error")
        finally:
            with self._lock:
                self._active_downloaders.pop(item.item_id, None)
                self._active_tasks.pop(item.item_id, None)
                self._bump()
            self._dispatch_workers(yt_dlp_bin)
            with self._lock:
                if not self._active_tasks:
                    self._is_downloading = False
                    self._batch_high_water = 0.0
                    if item.status == "done":
                        self._progress_percent = 100.0
                        self._status_text = f"✓ Готово: {item.filename or item.display_title}"
                    elif item.status == "cancelled":
                        self._progress_percent = 0.0
                        self._status_text = "! Загрузка отменена"
                    else:
                        self._progress_percent = 0.0
                        self._status_text = "✕ Ошибка загрузки (см. журнал)"
                    self._bump()

    def _inject_network_kwargs(
        self,
        fn: Callable[..., Any],
        target: dict[str, Any],
        *,
        item: QueueItem | None = None,
    ) -> None:
        """Pass proxy, cookie, subtitle, and SponsorBlock args only when accepted."""
        try:
            params = inspect.signature(fn).parameters
            if "proxy_setting" in params:
                target["proxy_setting"] = self._config.proxy
            if "cookies_browser" in params:
                target["cookies_browser"] = self._config.cookies_browser
            if "cookies_file" in params:
                target["cookies_file"] = self._config.cookies_file
            if item is not None:
                if "download_subtitles" in params:
                    target["download_subtitles"] = item.download_subtitles
                if "sponsorblock" in params:
                    target["sponsorblock"] = item.sponsorblock
        except (TypeError, ValueError):
            pass

    async def _call_metadata_fetcher(
        self, yt_dlp_bin: str, url: str
    ) -> tuple[VideoMetadata | None, str | None]:
        kwargs: dict[str, Any] = {}
        self._inject_network_kwargs(self._metadata_fetcher, kwargs)
        return await self._metadata_fetcher(yt_dlp_bin, url, **kwargs)

    async def _call_playlist_fetcher(
        self, yt_dlp_bin: str, url: str
    ) -> tuple[str, list[PlaylistEntry], str | None]:
        kwargs: dict[str, Any] = {}
        self._inject_network_kwargs(self._playlist_fetcher, kwargs)
        return await self._playlist_fetcher(yt_dlp_bin, url, **kwargs)

    def cancel_downloads(self) -> dict[str, Any]:
        with self._lock:
            if not self._active_downloaders:
                return {"cancelled": False}
            self._status_text = "! Отмена активных загрузок..."
            for it in self._queue:
                if it.status == "pending":
                    it.status = "cancelled"
            downloaders = list(self._active_downloaders.values())
            self._bump()

        async def _cancel_all() -> None:
            await asyncio.gather(*(dl.cancel() for dl in downloaders), return_exceptions=True)

        self._run_coro(_cancel_all())
        return {"cancelled": True}

    def remove_queue_item(self, item_id: int) -> dict[str, Any]:
        with self._lock:
            target = next((it for it in self._queue if it.item_id == item_id), None)
            if target is None:
                return {"ok": False}
            if target.status == "downloading":
                self._notify("Нельзя удалить активную загрузку — нажмите Отмена.", severity="warning")
                return {"ok": False}
            self._queue = [it for it in self._queue if it.item_id != item_id]
            self._bump()
            return {"ok": True}

    def clear_finished_or_queue(self) -> dict[str, Any]:
        with self._lock:
            if self._active_downloaders:
                self._queue = [it for it in self._queue if it.status == "downloading"]
                self._notify("Неактивные задачи очищены.")
            else:
                self._queue.clear()
                self._progress_percent = 0.0
                self._status_text = "● Готов к загрузке"
            self._bump()
            return {"ok": True}

    def open_video_folder(self) -> dict[str, Any]:
        assert self._video_dir is not None
        ok, err = open_folder_in_os(self._video_dir)
        if not ok and err:
            self._notify(err, severity="error")
        return {"ok": ok, "error": err}

    def open_music_folder(self) -> dict[str, Any]:
        assert self._music_dir is not None
        ok, err = open_folder_in_os(self._music_dir)
        if not ok and err:
            self._notify(err, severity="error")
        return {"ok": ok, "error": err}

    def open_item_folder(self, item_id: int) -> dict[str, Any]:
        with self._lock:
            item = next((it for it in self._queue if it.item_id == item_id), None)
            target = (item.output_dir if item and item.output_dir else self._video_dir)
        assert target is not None
        ok, err = open_folder_in_os(target)
        if not ok and err:
            self._notify(err, severity="error")
        return {"ok": ok}

    def save_settings(self, payload: dict[str, Any]) -> dict[str, Any]:
        with self._lock:
            if self._is_downloading:
                return {"ok": False, "error": "Дождитесь завершения или отмены загрузок."}

            raw_v_dir = str(payload.get("video_dir") or "").strip() or None
            raw_m_dir = str(payload.get("music_dir") or "").strip() or None

            for raw_dir, label in ((raw_v_dir, "видео"), (raw_m_dir, "музыки")):
                if raw_dir:
                    try:
                        Path(raw_dir).expanduser().mkdir(parents=True, exist_ok=True)
                    except OSError as exc:
                        return {"ok": False, "error": f"Недоступный путь для {label}: {exc}"}

            raw_c_file = normalize_cookies_file(payload.get("cookies_file"))
            if raw_c_file is not None:
                expanded = Path(raw_c_file).expanduser()
                if not expanded.is_file():
                    return {"ok": False, "error": f"Файл cookies не найден: {expanded}"}
                raw_c_file = str(expanded)

            theme = str(payload.get("theme") or DEFAULT_THEME).strip()
            if theme not in VALID_THEMES:
                theme = DEFAULT_THEME

            try:
                conc = int(payload.get("max_concurrent") or 3)
            except (TypeError, ValueError):
                conc = 3

            try:
                interval_h = int(payload.get("auto_check_interval_hours") or self._config.auto_check_interval_hours)
            except (TypeError, ValueError):
                interval_h = self._config.auto_check_interval_hours

            new_cfg = AppConfig(
                video_formats=self._config.video_formats,
                video_audio=normalize_audio_mode(str(payload.get("video_audio") or "")) or AUDIO_ORIGINAL,
                video_dir=raw_v_dir,
                music_formats=self._config.music_formats,
                music_audio=normalize_audio_mode(str(payload.get("music_audio") or "")) or AUDIO_ORIGINAL,
                music_dir=raw_m_dir,
                max_concurrent=max(1, min(4, conc)),
                ask_before_download=True,
                theme=theme,
                proxy=normalize_proxy_setting(payload.get("proxy")),
                cookies_browser=normalize_cookies_browser(payload.get("cookies_browser")),
                cookies_file=raw_c_file,
                download_subtitles=bool(
                    payload.get("download_subtitles", self._config.download_subtitles)
                ),
                sponsorblock_enabled=bool(
                    payload.get("sponsorblock_enabled", self._config.sponsorblock_enabled)
                ),
                recent_searches=list(self._config.recent_searches),
                custom_search_presets=list(self._config.custom_search_presets),
                subscribed_channels=[dict(c) for c in self._config.subscribed_channels],
                auto_check_subscriptions=bool(
                    payload.get("auto_check_subscriptions", self._config.auto_check_subscriptions)
                ),
                auto_check_interval_hours=12 if interval_h <= 12 else 24,
                auto_download_subscriptions=bool(
                    payload.get(
                        "auto_download_subscriptions",
                        self._config.auto_download_subscriptions,
                    )
                ),
            ).normalized()

            try:
                save_config(new_cfg, self._config_path)
            except OSError as exc:
                return {"ok": False, "error": f"Ошибка сохранения конфига: {exc}"}

            self._config = new_cfg
            self._video_dir, v_warn = resolve_video_dir(
                self._config, explicit_override=self._explicit_video_dir
            )
            self._music_dir, m_warn = resolve_music_dir(
                self._config, explicit_override=self._explicit_music_dir
            )
            if v_warn:
                self._append_log(v_warn, level="warning")
            if m_warn:
                self._append_log(m_warn, level="warning")

            self._append_log(
                f"Сохранены настройки (потоков: {self._config.max_concurrent}, прокси: {self._config.proxy})",
                level="accent",
            )
            self._notify("Настройки сохранены", severity="success")
            self._last_preview = None
            cur_url = self._preview_url
            self._bump()

        if cur_url:
            self.schedule_preview(cur_url, immediate=True)
        return {"ok": True}

    def browse_directory(self, current_path: str = "") -> dict[str, Any]:
        if self._window is None:
            return {"ok": False, "path": ""}
        try:
            import webview

            start_dir = current_path.strip() or str(self._video_dir or Path.home())
            if not Path(start_dir).is_dir():
                start_dir = str(Path.home())
            res = self._window.create_file_dialog(
                webview.FileDialog.FOLDER, directory=start_dir
            )
            if res and len(res) > 0:
                return {"ok": True, "path": str(res[0])}
        except Exception:
            pass
        return {"ok": False, "path": ""}

    def browse_cookies_file(self, current_path: str = "") -> dict[str, Any]:
        if self._window is None:
            return {"ok": False, "path": ""}
        try:
            import webview

            start_dir = str(Path.home())
            if current_path.strip():
                p = Path(current_path.strip()).expanduser()
                start_dir = str(p.parent if p.is_file() else p)
            if not Path(start_dir).is_dir():
                start_dir = str(Path.home())
            res = self._window.create_file_dialog(
                webview.FileDialog.OPEN,
                directory=start_dir,
                allow_multiple=False,
                file_types=("Cookies files (*.txt)", "All files (*.*)"),
            )
            if res and len(res) > 0:
                return {"ok": True, "path": str(res[0])}
        except Exception:
            pass
        return {"ok": False, "path": ""}

    def _persist_config_locked(self) -> None:
        self._config = self._config.normalized()
        try:
            save_config(self._config, self._config_path)
        except OSError as exc:
            self._append_log(f"Не удалось сохранить конфиг: {exc}", level="warning")

    def _call_with_accepted_kwargs(
        self, fn: Callable[..., Any], *args: Any, extra_kwargs: dict[str, Any]
    ) -> Any:
        try:
            params = inspect.signature(fn).parameters
            filtered = {k: v for k, v in extra_kwargs.items() if k in params}
        except (TypeError, ValueError):
            filtered = {}
        return fn(*args, **filtered)

    def _start_subs_timer(self) -> None:
        if self._sub_timer_thread is not None:
            return

        def _timer_worker() -> None:
            if self._sub_timer_stop.wait(timeout=18.0):
                return
            while not self._sub_timer_stop.is_set():
                with self._lock:
                    enabled = self._config.auto_check_subscriptions and bool(
                        self._config.subscribed_channels
                    )
                    interval_sec = max(12, self._config.auto_check_interval_hours) * 3600.0
                    due = (time.monotonic() - self._last_subs_check_epoch) >= interval_sec
                if enabled and due:
                    self.check_subscriptions_now(silent=True)
                if self._sub_timer_stop.wait(timeout=60.0):
                    return

        self._sub_timer_thread = threading.Thread(
            target=_timer_worker, name="yt-subs-timer", daemon=True
        )
        self._sub_timer_thread.start()

    # ── Discovery, Search History & Custom Tags ─────────────────────────────

    def search_media(self, query: str, mode: str = "youtube") -> dict[str, Any]:
        cleaned = str(query or "").strip()
        norm_mode = str(mode or "youtube").strip().lower()
        if norm_mode not in {"youtube", "music", "authors"}:
            norm_mode = "youtube"
        if not cleaned:
            self._notify("Введите поисковый запрос.", severity="warning")
            return {"ok": False, "error": "Введите поисковый запрос."}

        with self._lock:
            self._search_seq += 1
            seq = self._search_seq
            history = [cleaned] + [q for q in self._config.recent_searches if q.lower() != cleaned.lower()]
            self._config.recent_searches = history[:15]
            self._persist_config_locked()
            self._search_state = {
                "loading": True,
                "query": cleaned,
                "mode": norm_mode,
                "error": "",
                "videos": [],
                "channels": [],
            }
            yt_dlp_bin = self._deps.yt_dlp_path or "yt-dlp"
            net_kwargs = {
                "mode": norm_mode,
                "yt_dlp_bin": yt_dlp_bin,
                "proxy_setting": self._config.proxy,
                "cookies_browser": self._config.cookies_browser,
                "cookies_file": self._config.cookies_file,
            }
            self._bump()

        def _worker() -> None:
            try:
                page = self._call_with_accepted_kwargs(
                    self._search_fetcher, cleaned, extra_kwargs=net_kwargs
                )
            except Exception as exc:
                with self._lock:
                    if self._search_seq != seq:
                        return
                    self._search_state = {
                        "loading": False,
                        "query": cleaned,
                        "mode": norm_mode,
                        "error": str(exc) or "Ошибка поиска.",
                        "videos": [],
                        "channels": [],
                    }
                    self._bump()
                return

            with self._lock:
                if self._search_seq != seq:
                    return
                self._search_state = {
                    "loading": False,
                    "query": cleaned,
                    "mode": norm_mode,
                    "error": "",
                    "videos": [v.to_dict() for v in page.videos],
                    "channels": [c.to_dict() for c in page.channels],
                }
                self._bump()

        threading.Thread(target=_worker, name=f"yt-search-{seq}", daemon=True).start()
        return {"ok": True}

    def remove_search_history(self, query: str) -> dict[str, Any]:
        target = str(query or "").strip()
        with self._lock:
            self._config.recent_searches = [q for q in self._config.recent_searches if q != target]
            self._persist_config_locked()
            self._bump()
        return {"ok": True}

    def clear_search_history(self) -> dict[str, Any]:
        with self._lock:
            self._config.recent_searches = []
            self._persist_config_locked()
            self._bump()
        return {"ok": True}

    def save_custom_search_presets(self, presets: list[str]) -> dict[str, Any]:
        cleaned: list[str] = []
        seen: set[str] = set()
        for raw in presets or []:
            val = str(raw or "").strip()
            low = val.lower()
            if val and low not in seen:
                seen.add(low)
                cleaned.append(val)
        with self._lock:
            self._config.custom_search_presets = cleaned[:20]
            self._persist_config_locked()
            self._bump()
        return {"ok": True, "presets": cleaned[:20]}

    # ── Channel Profile & Subscriptions ─────────────────────────────────────

    def open_channel_profile(self, channel_data: dict[str, Any]) -> dict[str, Any]:
        cid = str(channel_data.get("channel_id") or "").strip()
        if not cid:
            return {"ok": False, "error": "Не указан ID канала."}
        preview = ChannelSearchEntry(
            channel_id=cid,
            title=str(channel_data.get("title") or cid).strip(),
            handle=str(channel_data.get("handle") or "").strip(),
            subscriber_count_text=str(channel_data.get("subscriber_count_text") or "").strip(),
            description=str(channel_data.get("description") or "").strip(),
            avatar_url=channel_data.get("avatar_url"),
            banner_url=channel_data.get("banner_url"),
            is_verified=bool(channel_data.get("is_verified")),
        )
        with self._lock:
            self._channel_seq += 1
            seq = self._channel_seq
            self._channel_popular_token = None
            self._channel_popular_title = preview.title
            self._channel_state = {
                "open": True,
                "loading": True,
                "error": "",
                "profile": {
                    **preview.to_dict(),
                    "video_count_text": "",
                    "latest_videos": [],
                    "popular_token": None,
                },
                "popular_loading": False,
                "popular_videos": [],
                "popular_error": "",
            }
            proxy_setting = self._config.proxy
            self._bump()

        def _worker() -> None:
            try:
                profile = self._call_with_accepted_kwargs(
                    self._channel_fetcher,
                    preview,
                    extra_kwargs={"proxy_setting": proxy_setting},
                )
            except Exception as exc:
                with self._lock:
                    if self._channel_seq != seq:
                        return
                    self._channel_state["loading"] = False
                    self._channel_state["error"] = str(exc) or "Не удалось загрузить канал."
                    self._bump()
                return

            with self._lock:
                if self._channel_seq != seq:
                    return
                self._channel_popular_token = profile.popular_token
                self._channel_popular_title = profile.title
                self._channel_state = {
                    "open": True,
                    "loading": False,
                    "error": "",
                    "profile": profile.to_dict(),
                    "popular_loading": False,
                    "popular_videos": [],
                    "popular_error": "",
                }
                self._bump()

        threading.Thread(target=_worker, name=f"yt-channel-{seq}", daemon=True).start()
        return {"ok": True}

    def load_channel_popular(self) -> dict[str, Any]:
        with self._lock:
            seq = self._channel_seq
            token = self._channel_popular_token
            title = self._channel_popular_title
            if self._channel_state.get("popular_videos"):
                return {"ok": True, "cached": True}
            if not token:
                self._channel_state["popular_error"] = "Вкладка «Популярное» недоступна для этого канала."
                self._bump()
                return {"ok": False}
            self._channel_state["popular_loading"] = True
            self._channel_state["popular_error"] = ""
            proxy_setting = self._config.proxy
            self._bump()

        def _worker() -> None:
            try:
                videos = self._call_with_accepted_kwargs(
                    self._channel_popular_fetcher,
                    token,
                    title,
                    extra_kwargs={"proxy_setting": proxy_setting},
                )
            except Exception as exc:
                with self._lock:
                    if self._channel_seq != seq:
                        return
                    self._channel_state["popular_loading"] = False
                    self._channel_state["popular_error"] = str(exc) or "Не удалось загрузить популярное."
                    self._bump()
                return

            with self._lock:
                if self._channel_seq != seq:
                    return
                self._channel_state["popular_loading"] = False
                self._channel_state["popular_videos"] = [v.to_dict() for v in videos]
                self._bump()

        threading.Thread(target=_worker, name=f"yt-popular-{seq}", daemon=True).start()
        return {"ok": True}

    def close_channel_profile(self) -> dict[str, Any]:
        with self._lock:
            self._channel_seq += 1
            self._channel_state["open"] = False
            self._bump()
        return {"ok": True}

    def toggle_subscribe(self, channel_data: dict[str, Any]) -> dict[str, Any]:
        cid = str(channel_data.get("channel_id") or "").strip()
        title = str(channel_data.get("title") or "").strip()
        if not cid or not title:
            return {"ok": False, "error": "Неверные данные канала."}

        with self._lock:
            existing = next(
                (c for c in self._config.subscribed_channels if c.get("channel_id") == cid),
                None,
            )
            if existing is not None:
                self._config.subscribed_channels = [
                    c for c in self._config.subscribed_channels if c.get("channel_id") != cid
                ]
                self._persist_config_locked()
                self._notify(f"Отписка от {title}")
                self._bump()
                return {"ok": True, "subscribed": False}

            latest_videos = channel_data.get("latest_videos") or []
            first_vid = ""
            if isinstance(latest_videos, list) and latest_videos:
                first_vid = str((latest_videos[0] or {}).get("id") or "").strip()
            entry = {
                "channel_id": cid,
                "title": title,
                "handle": str(channel_data.get("handle") or "").strip(),
                "avatar_url": channel_data.get("avatar_url") or "",
                "subscriber_count_text": str(channel_data.get("subscriber_count_text") or "").strip(),
                "is_verified": bool(channel_data.get("is_verified")),
                "auto_download": False,
                "last_seen_video_id": first_vid,
            }
            self._config.subscribed_channels = [entry, *self._config.subscribed_channels]
            self._persist_config_locked()
            self._notify(f"Подписка на {title} оформлена", severity="success")
            self._bump()
            return {"ok": True, "subscribed": True}

    def toggle_channel_auto_download(self, channel_id: str) -> dict[str, Any]:
        cid = str(channel_id or "").strip()
        with self._lock:
            updated = False
            new_val = False
            for ch in self._config.subscribed_channels:
                if ch.get("channel_id") == cid:
                    new_val = not bool(ch.get("auto_download"))
                    ch["auto_download"] = new_val
                    updated = True
                    break
            if not updated:
                return {"ok": False}
            self._persist_config_locked()
            self._bump()
            return {"ok": True, "auto_download": new_val}

    def _enqueue_auto_downloads(self, videos: list[SearchResultEntry]) -> int:
        if not videos:
            return 0
        with self._lock:
            assert self._video_dir is not None
            target_dir = resolve_item_output_dir(self._video_dir, QUALITY_1080P)
            existing_urls = {it.url for it in self._queue if it.status in {"pending", "downloading"}}
            added = 0
            for v in videos:
                if v.url in existing_urls:
                    continue
                item = QueueItem(
                    item_id=self._next_item_id,
                    url=v.url,
                    quality=QUALITY_1080P,
                    audio=self._config.video_audio,
                    output_dir=target_dir,
                    format_suffix=None,
                    title=v.title,
                    duration_str="",
                    status="pending",
                    download_subtitles=self._config.download_subtitles,
                    sponsorblock=self._config.sponsorblock_enabled,
                )
                self._next_item_id += 1
                self._queue.append(item)
                added += 1
            if added:
                self._bump()
        yt_dlp_bin = self._deps.yt_dlp_path or "yt-dlp"
        if added and self._loop is not None and not self._loop.is_closed():
            self._loop.call_soon_threadsafe(lambda: self._dispatch_workers(yt_dlp_bin))
        return added

    def check_subscriptions_now(self, silent: bool = False) -> dict[str, Any]:
        with self._lock:
            if self._subs_checking:
                return {"ok": True, "already_checking": True}
            channels = [dict(c) for c in self._config.subscribed_channels]
            if not channels:
                self._subs_state["last_check_summary"] = "Нет активных подписок"
                self._bump()
                if not silent:
                    self._notify("Сначала подпишитесь хотя бы на один канал.", severity="warning")
                return {"ok": False, "error": "Нет подписок"}
            self._subs_checking = True
            self._subs_state["checking"] = True
            proxy_setting = self._config.proxy
            global_auto_dl = self._config.auto_download_subscriptions
            self._bump()

        def _worker() -> None:
            feed_items: list[dict[str, Any]] = []
            seen_ids: set[str] = set()
            newly_found_titles: list[str] = []
            auto_dl_videos: list[SearchResultEntry] = []
            latest_map: dict[str, str] = {}
            failed = 0

            for ch in channels:
                cid = str(ch.get("channel_id") or "")
                preview = ChannelSearchEntry(
                    channel_id=cid,
                    title=str(ch.get("title") or cid),
                    handle=str(ch.get("handle") or ""),
                    subscriber_count_text=str(ch.get("subscriber_count_text") or ""),
                    avatar_url=ch.get("avatar_url") or None,
                    is_verified=bool(ch.get("is_verified")),
                )
                try:
                    profile = self._call_with_accepted_kwargs(
                        self._channel_fetcher,
                        preview,
                        extra_kwargs={"proxy_setting": proxy_setting},
                    )
                except Exception:
                    failed += 1
                    continue

                latest = profile.latest_videos
                if latest:
                    latest_map[cid] = latest[0].id
                    last_seen = str(ch.get("last_seen_video_id") or "").strip()
                    new_vids = find_new_videos_since(latest, last_seen, max_items=3)
                    if new_vids:
                        newly_found_titles.append(f"{profile.title}: +{len(new_vids)}")
                        if bool(ch.get("auto_download")) or global_auto_dl:
                            auto_dl_videos.extend(new_vids)
                    for vid in latest[:10]:
                        if vid.id not in seen_ids:
                            seen_ids.add(vid.id)
                            d = vid.to_dict()
                            d["channel_id"] = cid
                            d["channel_title"] = profile.title
                            d["channel_avatar"] = profile.avatar_url
                            feed_items.append(d)

            queued = self._enqueue_auto_downloads(auto_dl_videos)
            now_str = datetime.now().strftime("%H:%M")

            with self._lock:
                self._subs_checking = False
                self._last_subs_check_epoch = time.monotonic()
                for ch in self._config.subscribed_channels:
                    new_top = latest_map.get(str(ch.get("channel_id") or ""))
                    if new_top:
                        ch["last_seen_video_id"] = new_top
                if latest_map:
                    self._persist_config_locked()

                if newly_found_titles:
                    summary = f"Новые видео: {', '.join(newly_found_titles[:3])}"
                    if queued:
                        summary += f" • автозагрузка: {queued}"
                    self._notify(summary, severity="success")
                    self._append_log(summary, level="accent")
                else:
                    summary = (
                        f"Новых роликов нет ({len(feed_items)} в ленте)"
                        if not failed
                        else f"Проверено с ошибками ({failed}), роликов в ленте: {len(feed_items)}"
                    )
                    if not silent:
                        self._notify(summary)

                self._subs_state = {
                    "checking": False,
                    "feed": feed_items,
                    "last_check_summary": summary,
                    "last_check_at": now_str,
                }
                self._bump()

        threading.Thread(target=_worker, name="yt-subs-check", daemon=True).start()
        return {"ok": True}

    # ── Online Smooth Stream Player (Localhost Range Proxy) ─────────────────

    def play_online(
        self,
        target: dict[str, Any] | str,
        title: str = "",
        artist: str = "",
        thumbnail_url: str | None = None,
        duration_seconds: int = 0,
        is_audio: bool = False,
    ) -> dict[str, Any]:
        if isinstance(target, dict):
            url = str(target.get("url") or "").strip()
            item_title = str(target.get("title") or title or url).strip()
            item_artist = str(target.get("artist") or artist or "").strip()
            thumb = target.get("thumbnail_url") or thumbnail_url
            dur = int(target.get("duration_seconds") or duration_seconds or 0)
            audio_only = bool(target.get("is_music") or target.get("is_audio") or is_audio)
        else:
            url = str(target or "").strip()
            item_title = str(title or url).strip()
            item_artist = str(artist or "").strip()
            thumb = thumbnail_url
            dur = int(duration_seconds or 0)
            audio_only = bool(is_audio)

        if not url:
            return {"ok": False, "error": "Не указана ссылка на ролик."}

        with self._lock:
            self._player_seq += 1
            seq = self._player_seq
            yt_dlp_bin = self._deps.yt_dlp_path or "yt-dlp"
            net_kwargs = {
                "is_audio_only": audio_only,
                "proxy_setting": self._config.proxy,
                "cookies_browser": self._config.cookies_browser,
                "cookies_file": self._config.cookies_file,
            }
            self._player_state = {
                "open": True,
                "loading": True,
                "error": "",
                "title": item_title,
                "artist": item_artist,
                "video_url": url,
                "stream_url": "",
                "audio_stream_url": None,
                "is_audio": audio_only,
                "height": None,
                "fps": None,
                "duration_seconds": dur,
                "thumbnail_url": thumb,
            }
            self._bump()

        def _worker() -> None:
            try:
                bundle = self._call_with_accepted_kwargs(
                    self._stream_resolver, yt_dlp_bin, url, extra_kwargs=net_kwargs
                )
            except Exception as exc:
                with self._lock:
                    if self._player_seq != seq:
                        return
                    self._player_state["loading"] = False
                    self._player_state["error"] = str(exc) or "Не удалось открыть поток."
                    self._bump()
                return

            if self._enable_stream_proxy:
                v_url = self._stream_proxy.register(
                    bundle.stream_url, bundle.user_agent, getattr(bundle, "headers", None)
                )
                a_url = (
                    self._stream_proxy.register(
                        bundle.audio_stream_url,
                        bundle.user_agent,
                        getattr(bundle, "audio_headers", None) or getattr(bundle, "headers", None),
                    )
                    if bundle.audio_stream_url
                    else None
                )
            else:
                v_url = bundle.stream_url
                a_url = bundle.audio_stream_url

            with self._lock:
                if self._player_seq != seq:
                    return
                self._player_state.update(
                    {
                        "loading": False,
                        "error": "",
                        "stream_url": v_url,
                        "audio_stream_url": a_url,
                        "height": bundle.height,
                        "fps": bundle.fps,
                    }
                )
                self._bump()

        threading.Thread(target=_worker, name=f"yt-stream-{seq}", daemon=True).start()
        return {"ok": True}

    def close_player(self) -> dict[str, Any]:
        with self._lock:
            self._player_seq += 1
            self._player_state["open"] = False
            self._player_state["stream_url"] = ""
            self._player_state["audio_stream_url"] = None
            self._bump()
        return {"ok": True}

    # ── GitHub Release OTA Check ────────────────────────────────────────────

    def check_app_updates(self) -> dict[str, Any]:
        with self._lock:
            if self._app_update_state.get("checking"):
                return {"ok": True}
            self._app_update_state = {
                "checking": True,
                "up_to_date": False,
                "available": False,
                "error": "",
                "latest": None,
            }
            proxy_setting = self._config.proxy
            self._bump()

        def _worker() -> None:
            try:
                info = self._call_with_accepted_kwargs(
                    self._release_checker,
                    __version__,
                    DEFAULT_DESKTOP_REPO_SLUG,
                    extra_kwargs={"proxy_setting": proxy_setting},
                )
            except Exception as exc:
                with self._lock:
                    self._app_update_state = {
                        "checking": False,
                        "up_to_date": False,
                        "available": False,
                        "error": str(exc) or "Не удалось проверить обновления на GitHub.",
                        "latest": None,
                    }
                    self._bump()
                return

            with self._lock:
                self._app_update_state = {
                    "checking": False,
                    "up_to_date": not info.is_newer_than_current,
                    "available": bool(info.is_newer_than_current),
                    "error": "",
                    "latest": info.to_dict(),
                }
                if info.is_newer_than_current:
                    self._notify(f"Доступно обновление {info.tag_name}!", severity="success")
                else:
                    self._notify(f"Установлена актуальная версия v{__version__}")
                self._bump()

        threading.Thread(target=_worker, name="yt-ota-check", daemon=True).start()
        return {"ok": True}

    def open_external_url(self, url: str) -> dict[str, Any]:
        cleaned = str(url or "").strip()
        if not cleaned.lower().startswith(("http://", "https://")):
            return {"ok": False}
        try:
            webbrowser.open(cleaned)
            return {"ok": True}
        except Exception as exc:
            return {"ok": False, "error": str(exc)}

    def shutdown(self) -> None:
        self._sub_timer_stop.set()
        self.cancel_downloads()
        self._stream_proxy.close()
        if self._sub_timer_thread is not None:
            self._sub_timer_thread.join(timeout=1.0)
        if self._loop is not None and not self._loop.is_closed():
            self._loop.call_soon_threadsafe(self._loop.stop)
        if self._loop_thread is not None:
            self._loop_thread.join(timeout=1.5)
