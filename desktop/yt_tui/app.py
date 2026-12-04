"""Main Textual TUI application and primary screen for yt-tui."""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
import inspect
from pathlib import Path

from rich.text import Text
from textual import events, on, work
from textual.app import App, ComposeResult
from textual.binding import Binding
from textual.containers import Horizontal, Vertical
from textual.content import Content
from textual.screen import Screen
from textual.widgets import (
    Button,
    Input,
    Label,
    ListItem,
    ListView,
    ProgressBar,
    RichLog,
    Static,
)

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
    QUALITY_SHORT_LABELS,
    DependencyStatus,
    check_dependencies,
    is_audio_quality,
    is_youtube_url,
    parse_multiple_urls,
    resolve_effective_proxy,
)
from yt_tui.screens import (
    PROMPT_AUDIO_USE_SETTINGS,
    DownloadPromptResult,
    DownloadPromptScreen,
    SettingsResult,
    SettingsScreen,
    UrlInput,
)
from yt_tui.themes import register_app_themes

_LOG_STYLES: dict[str, str] = {
    "info": "",
    "accent": "cyan",
    "success": "bold green",
    "warning": "bold yellow",
    "error": "bold red",
}

_QUEUE_ICONS: dict[str, str] = {
    "pending": "◷",
    "downloading": "▸",
    "done": "✓",
    "error": "✕",
    "cancelled": "!",
}

_PREVIEW_IDLE_TEXT = "Вставьте ссылку (Ctrl+V) — доступные форматы проверятся автоматически"

MetadataFetcher = Callable[..., Awaitable[tuple[VideoMetadata | None, str | None]]]
DownloaderFactory = Callable[[], VideoDownloader]


def _build_hotkey_bar_content() -> Content:
    """Build footer shortcut hints without Rich markup so [Enter]/[s]/[o] stay literal."""
    pairs = (
        ("[Enter]", "Скачать"),
        ("[s]", "Настройки"),
        ("[o]", "Видео"),
        ("[m]", "Музыка"),
        ("[q]", "Выход"),
    )
    parts: list[str | tuple[str, str]] = []
    for idx, (key, label) in enumerate(pairs):
        if idx > 0:
            parts.append("  ")
        parts.append((key, "bold"))
        parts.append(f" {label}")
    return Content.assemble(*parts)


def _compute_monotonic_item_percent(
    item: QueueItem,
    update: DownloadUpdate,
) -> float | None:
    """Map multi-stream yt-dlp progress cleanly onto a monotonic 0..99% per-task range."""
    if update.stage == "finished":
        return 100.0
    if update.stage == "merging":
        return max(item.percent or 0.0, 99.0)
    if update.percent is None:
        return item.percent

    raw = max(0.0, min(100.0, update.percent))
    if is_audio_quality(item.quality):
        mapped = raw * 0.96
    elif item.stream_index <= 1:
        mapped = raw * 0.85
    else:
        mapped = 85.0 + raw * 0.13
    prev = item.percent if item.percent is not None else 0.0
    return max(prev, min(99.0, mapped))


class MainScreen(Screen[None]):
    """Primary workspace screen with separate Video and YouTube Music panels."""

    BINDINGS = [
        Binding("enter", "enqueue_download", "Скачать", show=True),
        Binding("s", "open_settings", "Настройки", show=True),
        Binding("ctrl+s", "open_settings", "Настройки", show=False),
        Binding("o", "open_video_folder", "Видео", show=True),
        Binding("m", "open_music_folder", "Музыка", show=True),
        Binding("q", "quit_app", "Выход", show=True),
        Binding("ctrl+q", "quit_app", "Выход", show=False),
        Binding("escape", "blur_input", "Снять фокус", show=False),
    ]

    def __init__(self, app_ref: YouTubeDownloaderApp) -> None:
        super().__init__()
        self._app_ref = app_ref

    def compose(self) -> ComposeResult:
        with Vertical(id="main-container"):
            with Horizontal(id="brand-bar"):
                yield Label("◆ YT Downloader", id="brand-title")
                yield Button("Видео (o)", id="open-video-dir-btn", classes="bar-btn")
                yield Button("Музыка (m)", id="open-music-dir-btn", classes="bar-btn")
                yield Button("Настройки (s)", id="settings-btn", classes="bar-btn")

            with Horizontal(id="format-split"):
                with Vertical(id="video-panel") as v_panel:
                    v_panel.border_title = " Видео (YouTube) "
                    yield Label(
                        "Форматы: проверка при скачивании",
                        id="video-mode-label",
                        classes="panel-info",
                    )
                    yield Label("", id="video-info-label", classes="panel-info")

                with Vertical(id="music-panel") as m_panel:
                    m_panel.border_title = " Музыка (YT Music) "
                    yield Label(
                        "Форматы: проверка при скачивании",
                        id="music-mode-label",
                        classes="panel-info",
                    )
                    yield Label("", id="music-info-label", classes="panel-info")

            yield Static("", id="dep-warning")

            with Vertical(id="url-card") as url_card:
                url_card.border_title = " Ссылка на видео или YouTube Music "
                with Horizontal(id="url-row"):
                    yield UrlInput(
                        placeholder="https://www.youtube.com/watch?v=... или music.youtube.com/...",
                        id="url-input",
                    )
                    yield Button("Вставить", id="paste-btn")
                    yield Button("Скачать", variant="success", id="download-btn")
                    yield Button("Отмена", variant="error", id="cancel-btn")
                yield Label(_PREVIEW_IDLE_TEXT, id="preview-label", markup=False)

            with Vertical(id="progress-card") as progress_card:
                progress_card.border_title = " Прогресс загрузки "
                yield Label("● Готов к загрузке", id="status-label", markup=False)
                yield ProgressBar(
                    total=100.0,
                    show_eta=False,
                    show_percentage=True,
                    id="progress-bar",
                )

            with Horizontal(id="bottom-split"):
                with Vertical(id="queue-card") as queue_card:
                    queue_card.border_title = " Очередь (0/0) "
                    with Horizontal(id="queue-actions"):
                        yield Button("Удалить", id="queue-remove-btn", classes="mini-btn")
                        yield Button("Очистить", id="queue-clear-btn", classes="mini-btn")
                    yield ListView(id="queue-list")

                with Vertical(id="log-card") as log_card:
                    log_card.border_title = " Журнал событий "
                    yield RichLog(
                        id="log-view",
                        wrap=True,
                        highlight=False,
                        markup=False,
                        auto_scroll=True,
                    )

        yield Static(
            _build_hotkey_bar_content(),
            id="hotkey-bar",
            markup=False,
        )

    def on_mount(self) -> None:
        self._app_ref.initialize_workspace(self)
        self.query_one("#url-input", UrlInput).focus()

    def refresh_header_indicators(
        self,
        config: AppConfig,
        video_dir: Path,
        music_dir: Path,
    ) -> None:
        v_audio = "Ориг" if config.video_audio == "original" else config.video_audio.upper()
        m_audio = "Ориг" if config.music_audio == "original" else config.music_audio.upper()
        self.query_one("#video-info-label", Label).update(
            Text(f"{v_audio} • {video_dir}")
        )
        self.query_one("#music-info-label", Label).update(
            Text(f"{m_audio} • {music_dir}")
        )

    def refresh_dependency_banner(self, deps: DependencyStatus) -> None:
        banner = self.query_one("#dep-warning", Static)
        missing = deps.missing_tools
        if not missing:
            banner.remove_class("-visible")
            banner.update("")
            return

        details: list[str] = []
        if "yt-dlp" in missing:
            details.append("не найден `yt-dlp` (необходим для скачивания)")
        if "ffmpeg" in missing:
            details.append("не найден `ffmpeg` (необходим для склейки и аудио)")
        banner.update("! Предупреждение: в PATH " + "; ".join(details) + ".")
        banner.add_class("-visible")

    def set_preview(self, text: str, state: str = "idle") -> None:
        label = self.query_one("#preview-label", Label)
        label.remove_class("-loaded", "-error")
        if state == "loaded":
            label.add_class("-loaded")
        elif state == "error":
            label.add_class("-error")
        label.update(Text(text))

    def append_log(self, message: str, level: str = "info") -> None:
        log_view = self.query_one("#log-view", RichLog)
        style = _LOG_STYLES.get(level, "")
        log_view.write(Text(message, style=style))

    def set_status(self, message: str) -> None:
        self.query_one("#status-label", Label).update(Text(message))

    def set_downloading_ui(self, active: bool) -> None:
        cancel_btn = self.query_one("#cancel-btn", Button)
        dl_btn = self.query_one("#download-btn", Button)
        if active:
            cancel_btn.add_class("-visible")
            dl_btn.label = "+ В очередь"
        else:
            cancel_btn.remove_class("-visible")
            dl_btn.label = "Скачать"

    def refresh_queue_view(self, items: list[QueueItem]) -> None:
        queue_card = self.query_one("#queue-card", Vertical)
        active_count = sum(
            1 for item in items if item.status in {"pending", "downloading"}
        )
        queue_card.border_title = f" Очередь ({active_count}/{len(items)}) "

        list_view = self.query_one("#queue-list", ListView)
        prev_index = list_view.index
        list_view.clear()
        for item in items:
            icon = _QUEUE_ICONS.get(item.status, "•")
            fmt = QUALITY_SHORT_LABELS.get(item.quality, item.quality)
            progress_suffix = ""
            if item.status == "downloading":
                if item.percent is not None:
                    progress_suffix = f" ({item.percent:.0f}%)"
                elif item.stage_label:
                    progress_suffix = f" ({item.stage_label})"
            elif item.duration_str:
                progress_suffix = f" ({item.duration_str})"
            text = f"{icon} [{fmt}] {item.display_title}{progress_suffix}"
            list_view.append(ListItem(Label(text, markup=False)))
        if prev_index is not None and 0 <= prev_index < len(items):
            list_view.index = prev_index

    @on(Input.Changed, "#url-input")
    def _on_url_changed(self, event: Input.Changed) -> None:
        self._app_ref.schedule_preview(self, event.value)

    @on(Button.Pressed, "#paste-btn")
    def _on_paste_pressed(self) -> None:
        text = read_clipboard()
        url_input = self.query_one("#url-input", UrlInput)
        if text is None or not text.strip():
            self._app_ref.notify("Буфер обмена пуст или недоступен.", severity="warning")
            url_input.focus()
            return

        cleaned = text.strip()
        url_input.value = cleaned
        url_input.cursor_position = len(cleaned)
        url_input.focus()
        self._app_ref.schedule_preview(self, cleaned, immediate=True)

    @on(Button.Pressed, "#download-btn")
    def _on_download_pressed(self) -> None:
        self.action_enqueue_download()

    @on(Button.Pressed, "#cancel-btn")
    def _on_cancel_pressed(self) -> None:
        self._app_ref.cancel_active_downloads()

    @on(Button.Pressed, "#settings-btn")
    def _on_settings_pressed(self) -> None:
        self.action_open_settings()

    @on(Button.Pressed, "#open-video-dir-btn")
    def _on_open_video_dir_pressed(self) -> None:
        self.action_open_video_folder()
        self.query_one("#url-input", UrlInput).focus()

    @on(Button.Pressed, "#open-music-dir-btn")
    def _on_open_music_dir_pressed(self) -> None:
        self.action_open_music_folder()
        self.query_one("#url-input", UrlInput).focus()

    @on(Button.Pressed, "#queue-remove-btn")
    def _on_queue_remove_pressed(self) -> None:
        list_view = self.query_one("#queue-list", ListView)
        self._app_ref.remove_queue_index(self, list_view.index)
        self.query_one("#url-input", UrlInput).focus()

    @on(Button.Pressed, "#queue-clear-btn")
    def _on_queue_clear_pressed(self) -> None:
        self._app_ref.clear_queue(self)
        self.query_one("#url-input", UrlInput).focus()

    @on(Input.Submitted, "#url-input")
    def _on_url_submitted(self) -> None:
        self.action_enqueue_download()

    def action_blur_input(self) -> None:
        if isinstance(self.focused, UrlInput):
            self.set_focus(None)

    def action_open_settings(self) -> None:
        self._app_ref.open_settings(self)

    def action_open_video_folder(self) -> None:
        self._app_ref.open_video_folder(self)

    def action_open_music_folder(self) -> None:
        self._app_ref.open_music_folder(self)

    def action_enqueue_download(self) -> None:
        self._app_ref.enqueue_from_input(self)

    async def action_quit_app(self) -> None:
        await self._app_ref.quit_app()


class YouTubeDownloaderApp(App[None]):
    """Interactive Textual TUI wrapper around yt-dlp and ffmpeg."""

    TITLE = "YT Downloader"
    SUB_TITLE = "YouTube & YT Music • yt-dlp + ffmpeg"
    CSS_PATH = "styles.tcss"
    ENABLE_COMMAND_PALETTE = False

    def __init__(
        self,
        config_path: Path | None = None,
        download_dir: Path | None = None,
        video_dir: Path | None = None,
        music_dir: Path | None = None,
        downloader: VideoDownloader | None = None,
        downloader_factory: DownloaderFactory | None = None,
        metadata_fetcher: MetadataFetcher | None = None,
        auto_clipboard: bool = True,
    ) -> None:
        super().__init__()
        register_app_themes(self)
        self._config_path = config_path or DEFAULT_CONFIG_PATH
        self._explicit_video_dir = video_dir or download_dir
        self._explicit_music_dir = music_dir or (
            download_dir / "Music" if download_dir is not None else None
        )
        self._video_dir: Path | None = self._explicit_video_dir
        self._music_dir: Path | None = self._explicit_music_dir
        self._single_downloader = downloader
        self._downloader_factory: DownloaderFactory = (
            downloader_factory or (lambda: VideoDownloader())
        )
        self._metadata_fetcher: MetadataFetcher = (
            metadata_fetcher or fetch_video_metadata
        )
        self._auto_clipboard = auto_clipboard
        self._config, self._config_warning = load_config(self._config_path)
        self._deps: DependencyStatus = DependencyStatus(None, None)
        self._main_screen: MainScreen | None = None
        self._queue: list[QueueItem] = []
        self._next_item_id = 1
        self._active_tasks: dict[int, asyncio.Task[None]] = {}
        self._active_downloaders: dict[int, VideoDownloader] = {}
        self._batch_item_ids: set[int] = set()
        self._batch_high_water: float = 0.0
        self._preview_task: asyncio.Task[None] | None = None
        self._preview_target: str | None = None
        self._last_preview: VideoMetadata | None = None
        self._last_auto_clip_url: str | None = None

    @property
    def current_config(self) -> AppConfig:
        return self._config

    @property
    def queue_items(self) -> list[QueueItem]:
        return list(self._queue)

    @property
    def is_downloading(self) -> bool:
        return bool(self._active_tasks)

    def on_mount(self) -> None:
        self.theme = self._config.theme
        self._main_screen = MainScreen(self)
        self.push_screen(self._main_screen)

    def initialize_workspace(self, main_screen: MainScreen) -> None:
        self._deps = check_dependencies()
        self._video_dir, v_warn = resolve_video_dir(
            self._config, explicit_override=self._explicit_video_dir
        )
        self._music_dir, m_warn = resolve_music_dir(
            self._config, explicit_override=self._explicit_music_dir
        )

        main_screen.refresh_header_indicators(
            self._config, self._video_dir, self._music_dir
        )
        main_screen.refresh_dependency_banner(self._deps)
        main_screen.refresh_queue_view(self._queue)

        if self._config_warning:
            main_screen.append_log(self._config_warning, level="warning")
        if v_warn:
            main_screen.append_log(v_warn, level="warning")
        if m_warn:
            main_screen.append_log(m_warn, level="warning")

        if self._deps.all_available:
            eff_proxy = resolve_effective_proxy(self._config.proxy)
            net_parts: list[str] = []
            if self._deps.js_runtime:
                net_parts.append(f"JS: {self._deps.js_runtime}")
            if eff_proxy:
                net_parts.append(f"Прокси: {eff_proxy}")
            if self._config.cookies_file:
                net_parts.append("Cookies: файл")
            elif self._config.cookies_browser != "none":
                net_parts.append(f"Cookies: {self._config.cookies_browser}")
            else:
                net_parts.append("Cookies: нет")
            net_note = f" | {' | '.join(net_parts)}" if net_parts else ""
            main_screen.append_log(
                f"Видео: {self._video_dir} | Музыка: {self._music_dir}{net_note}",
                level="accent",
            )
            if not self._deps.js_runtime:
                main_screen.append_log(
                    "Примечание: JS-движок (Deno) не найден — часть YouTube-форматов может быть недоступна.",
                    level="warning",
                )
        else:
            missing_str = ", ".join(self._deps.missing_tools)
            main_screen.append_log(
                f"Внимание: не найдено в PATH: {missing_str}. Установите недостающие утилиты.",
                level="warning",
            )

        if self._auto_clipboard:
            self._try_auto_clipboard(main_screen, notify_user=False)

    def on_app_focus(self, _event: events.AppFocus) -> None:
        if self._auto_clipboard and self._main_screen is not None:
            self._try_auto_clipboard(self._main_screen, notify_user=True)

    def _try_auto_clipboard(
        self, main_screen: MainScreen, *, notify_user: bool
    ) -> None:
        url_input = main_screen.query_one("#url-input", UrlInput)
        if url_input.value.strip():
            return
        clip = read_clipboard()
        if not clip:
            return
        cleaned = clip.strip()
        if cleaned == self._last_auto_clip_url or not is_youtube_url(cleaned):
            return

        self._last_auto_clip_url = cleaned
        url_input.value = cleaned
        url_input.cursor_position = len(cleaned)
        main_screen.append_log(
            f"Подхвачена ссылка из буфера обмена: {cleaned}", level="accent"
        )
        if notify_user:
            self.notify("Подхвачена ссылка из буфера обмена")
        self.schedule_preview(main_screen, cleaned, immediate=True)

    async def _call_metadata_fetcher(
        self, yt_dlp_bin: str, url: str
    ) -> tuple[VideoMetadata | None, str | None]:
        try:
            sig = inspect.signature(self._metadata_fetcher)
            params = sig.parameters
        except (TypeError, ValueError):
            params = {}
        kwargs: dict[str, object] = {}
        if "proxy_setting" in params:
            kwargs["proxy_setting"] = self._config.proxy
        if "cookies_browser" in params:
            kwargs["cookies_browser"] = self._config.cookies_browser
        if "cookies_file" in params:
            kwargs["cookies_file"] = self._config.cookies_file
        return await self._metadata_fetcher(yt_dlp_bin, url, **kwargs)

    def schedule_preview(
        self,
        main_screen: MainScreen,
        raw_text: str,
        *,
        immediate: bool = False,
    ) -> None:
        stripped = raw_text.strip()
        if (
            stripped
            and stripped == self._preview_target
            and self._preview_task is not None
            and not self._preview_task.done()
        ):
            return
        if self._preview_task is not None and not self._preview_task.done():
            self._preview_task.cancel()
        self._preview_task = None
        self._preview_target = None

        if not stripped:
            self._last_preview = None
            main_screen.set_preview(_PREVIEW_IDLE_TEXT, state="idle")
            return

        urls, err = parse_multiple_urls(stripped)
        if err:
            self._last_preview = None
            main_screen.set_preview(_PREVIEW_IDLE_TEXT, state="idle")
            return

        if len(urls) > 1:
            self._last_preview = None
            main_screen.set_preview(
                f"▸ Распознано ссылок: {len(urls)} — нажмите Enter для выбора форматов",
                state="loaded",
            )
            return

        target_url = urls[0]
        if self._last_preview is not None and self._last_preview.url == target_url:
            main_screen.set_preview(self._last_preview.summary_line, state="loaded")
            return

        if not self._deps.yt_dlp_path:
            self._deps = check_dependencies()
        if not self._deps.yt_dlp_path:
            return

        yt_dlp_bin = self._deps.yt_dlp_path
        delay = 0.05 if immediate else 0.55
        self._preview_target = target_url

        async def _load_preview() -> None:
            try:
                await asyncio.sleep(delay)
                main_screen.set_preview("⟳ Проверяем доступные форматы...", state="idle")
                meta, meta_err = await self._call_metadata_fetcher(yt_dlp_bin, target_url)
                current_val = main_screen.query_one("#url-input", UrlInput).value.strip()
                if current_val != target_url:
                    return
                if meta is not None:
                    self._last_preview = meta
                    main_screen.set_preview(meta.summary_line, state="loaded")
                    updated = False
                    for item in self._queue:
                        if item.url == target_url and not item.title:
                            item.title = meta.title
                            item.duration_str = meta.duration_str
                            updated = True
                    if updated:
                        main_screen.refresh_queue_view(self._queue)
                else:
                    self._last_preview = None
                    short_err = format_probe_error_short(meta_err) if meta_err else ""
                    hint = f"! Превью недоступно: {short_err}" if short_err else "! Превью недоступно"
                    main_screen.set_preview(hint, state="error")
            except asyncio.CancelledError:
                return

        self._preview_task = asyncio.create_task(_load_preview())

    def open_video_folder(self, main_screen: MainScreen) -> None:
        if self._video_dir is None:
            return
        ok, err = open_folder_in_os(self._video_dir)
        if ok:
            main_screen.append_log(f"Открыта папка видео: {self._video_dir}", level="info")
        elif err:
            main_screen.append_log(err, level="error")
            self.notify(err, severity="error")

    def open_music_folder(self, main_screen: MainScreen) -> None:
        if self._music_dir is None:
            return
        ok, err = open_folder_in_os(self._music_dir)
        if ok:
            main_screen.append_log(f"Открыта папка музыки: {self._music_dir}", level="info")
        elif err:
            main_screen.append_log(err, level="error")
            self.notify(err, severity="error")

    def open_settings(
        self, main_screen: MainScreen, *, initial_tab: str = "tab-video"
    ) -> None:
        if self.is_downloading:
            self.notify("Дождитесь завершения или отмены загрузок.", severity="warning")
            return

        def _handle_result(result: SettingsResult | None) -> None:
            if result is not None:
                self._config = AppConfig(
                    video_formats=self._config.video_formats,
                    video_audio=result.video_audio,
                    video_dir=result.video_dir,
                    music_formats=self._config.music_formats,
                    music_audio=result.music_audio,
                    music_dir=result.music_dir,
                    max_concurrent=result.max_concurrent,
                    ask_before_download=True,
                    theme=result.theme,
                    proxy=result.proxy,
                    cookies_browser=result.cookies_browser,
                    cookies_file=result.cookies_file,
                ).normalized()
                self.theme = self._config.theme
                try:
                    save_config(self._config, self._config_path)
                    self._video_dir, v_warn = resolve_video_dir(
                        self._config, explicit_override=self._explicit_video_dir
                    )
                    self._music_dir, m_warn = resolve_music_dir(
                        self._config, explicit_override=self._explicit_music_dir
                    )
                    main_screen.refresh_header_indicators(
                        self._config, self._video_dir, self._music_dir
                    )
                    if v_warn:
                        main_screen.append_log(v_warn, level="warning")
                    if m_warn:
                        main_screen.append_log(m_warn, level="warning")
                    main_screen.append_log(
                        f"Сохранены настройки (потоков: {self._config.max_concurrent}, прокси: {self._config.proxy})",
                        level="accent",
                    )
                    self.notify("Настройки сохранены")
                    self._last_preview = None
                    current_url_val = main_screen.query_one("#url-input", UrlInput).value.strip()
                    if current_url_val:
                        self.schedule_preview(main_screen, current_url_val, immediate=True)
                except OSError as exc:
                    main_screen.append_log(
                        f"Ошибка сохранения конфига: {exc}", level="error"
                    )
                    self.notify("Не удалось сохранить настройки.", severity="error")
            main_screen.query_one("#url-input", UrlInput).focus()

        assert self._video_dir is not None and self._music_dir is not None
        self.push_screen(
            SettingsScreen(
                video_audio=self._config.video_audio,
                custom_video_dir=self._config.video_dir,
                effective_video_dir=self._video_dir,
                music_audio=self._config.music_audio,
                custom_music_dir=self._config.music_dir,
                effective_music_dir=self._music_dir,
                max_concurrent=self._config.max_concurrent,
                current_theme=self._config.theme,
                proxy=self._config.proxy,
                cookies_browser=self._config.cookies_browser,
                cookies_file=self._config.cookies_file,
                config_path=self._config_path,
                initial_tab=initial_tab,
            ),
            callback=_handle_result,
        )

    def remove_queue_index(self, main_screen: MainScreen, index: int | None) -> None:
        if index is None or not (0 <= index < len(self._queue)):
            return
        item = self._queue[index]
        if item.status == "downloading":
            self.notify("Нельзя удалить активную загрузку — нажмите Отмена.", severity="warning")
            return
        self._batch_item_ids.discard(item.item_id)
        self._queue.pop(index)
        main_screen.refresh_queue_view(self._queue)

    def clear_queue(self, main_screen: MainScreen) -> None:
        finished_statuses = {"done", "error", "cancelled"}
        has_finished = any(item.status in finished_statuses for item in self._queue)
        if has_finished:
            self._queue = [
                item for item in self._queue if item.status not in finished_statuses
            ]
        else:
            self._queue = [
                item for item in self._queue if item.status == "downloading"
            ]
        self._batch_item_ids = {it.item_id for it in self._queue}
        if not self._batch_item_ids:
            self._batch_high_water = 0.0
        main_screen.refresh_queue_view(self._queue)

    def enqueue_from_input(self, main_screen: MainScreen) -> None:
        self._deps = check_dependencies()
        main_screen.refresh_dependency_banner(self._deps)
        if not self._deps.yt_dlp_path:
            msg = "Не найден yt-dlp в PATH. Установите yt-dlp перед скачиванием."
            main_screen.append_log(msg, level="error")
            main_screen.set_status("✕ Ошибка: yt-dlp не найден")
            self.notify(msg, severity="error")
            return

        if not self._deps.ffmpeg_path:
            main_screen.append_log(
                "Предупреждение: ffmpeg не найден в PATH — склейка и аудио могут завершиться ошибкой.",
                level="warning",
            )

        url_input = main_screen.query_one("#url-input", UrlInput)
        urls, err_msg = parse_multiple_urls(url_input.value)
        if err_msg or not urls:
            msg = err_msg or "Введите корректную ссылку."
            main_screen.set_status(f"! {msg}")
            main_screen.append_log(msg, level="warning")
            self.notify(msg, severity="warning")
            url_input.focus()
            return

        yt_dlp_bin = self._deps.yt_dlp_path
        cached_meta = (
            self._last_preview
            if (self._last_preview and len(urls) == 1 and self._last_preview.url == urls[0])
            else None
        )
        is_batch = len(urls) > 1
        summary = (
            cached_meta.summary_line
            if cached_meta is not None
            else (f"Пакетная загрузка: {len(urls)} ссылок" if is_batch else urls[0])
        )

        async def _probe_url(target: str) -> tuple[VideoMetadata | None, str | None]:
            return await self._call_metadata_fetcher(yt_dlp_bin, target)

        async def _probe_playlist(
            target: str,
        ) -> tuple[str, list[PlaylistEntry], str | None]:
            return await fetch_playlist_entries(
                yt_dlp_bin,
                target,
                proxy_setting=self._config.proxy,
                cookies_browser=self._config.cookies_browser,
                cookies_file=self._config.cookies_file,
            )

        def _on_prompt_done(res: DownloadPromptResult | None) -> None:
            if res is None:
                url_input.focus()
                return
            if res.open_settings:
                self.open_settings(main_screen, initial_tab="tab-general")
                return
            if res.metadata is not None and len(urls) == 1:
                self._last_preview = res.metadata
            audio_override = (
                None if res.audio_choice == PROMPT_AUDIO_USE_SETTINGS else res.audio_choice
            )
            self._commit_enqueue(
                main_screen,
                urls,
                res.video_formats,
                res.music_formats,
                audio_override=audio_override,
                selected_entries=res.selected_entries,
            )

        self.push_screen(
            DownloadPromptScreen(
                target_summary=summary,
                video_audio_default=self._config.video_audio,
                music_audio_default=self._config.music_audio,
                target_url=urls[0] if len(urls) == 1 else None,
                metadata=cached_meta,
                metadata_fetcher=_probe_url if len(urls) == 1 else None,
                playlist_fetcher=_probe_playlist if len(urls) == 1 else None,
                is_batch=is_batch,
            ),
            callback=_on_prompt_done,
        )

    def _commit_enqueue(
        self,
        main_screen: MainScreen,
        urls: list[str],
        v_formats: list[str],
        m_formats: list[str],
        *,
        audio_override: str | None,
        selected_entries: list[PlaylistEntry] | None = None,
    ) -> None:
        url_input = main_screen.query_one("#url-input", UrlInput)
        assert self._video_dir is not None and self._music_dir is not None
        assert self._deps.yt_dlp_path is not None
        was_downloading = self.is_downloading
        added: list[QueueItem] = []

        if selected_entries:
            targets = [
                (entry.url, entry.title, entry.duration_str)
                for entry in selected_entries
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

        for url, title, duration_str in targets:
            for q in v_formats:
                video_target_dir = resolve_item_output_dir(self._video_dir, q)
                item = QueueItem(
                    item_id=self._next_item_id,
                    url=url,
                    quality=q,
                    audio=audio_override or self._config.video_audio,
                    output_dir=video_target_dir,
                    format_suffix=None,
                    title=title,
                    duration_str=duration_str,
                    status="pending",
                )
                self._next_item_id += 1
                self._queue.append(item)
                added.append(item)

            for q in m_formats:
                item = QueueItem(
                    item_id=self._next_item_id,
                    url=url,
                    quality=q,
                    audio=audio_override or self._config.music_audio,
                    output_dir=self._music_dir,
                    format_suffix=None,
                    title=title,
                    duration_str=duration_str,
                    status="pending",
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

        if self._preview_task is not None and not self._preview_task.done():
            self._preview_task.cancel()
        self._last_preview = None
        url_input.value = ""
        main_screen.set_preview(_PREVIEW_IDLE_TEXT, state="idle")
        main_screen.refresh_queue_view(self._queue)

        if len(added) > 1:
            fmts = ", ".join(QUALITY_SHORT_LABELS[it.quality] for it in added[:4])
            main_screen.append_log(
                f"Добавлено задач в очередь: {len(added)} ({fmts})",
                level="accent",
            )
            self.notify(f"В очередь добавлено задач: {len(added)}")

        self._dispatch_queue_workers(main_screen, self._deps.yt_dlp_path)
        url_input.focus()

    def _effective_concurrency(self) -> int:
        if self._single_downloader is not None:
            return 1
        return max(1, min(4, self._config.max_concurrent))

    def _update_aggregate_progress(self, main_screen: MainScreen) -> None:
        progress_bar = main_screen.query_one("#progress-bar", ProgressBar)
        active = [item for item in self._queue if item.status == "downloading"]
        if not active:
            main_screen.set_downloading_ui(False)
            return

        main_screen.set_downloading_ui(True)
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
            main_screen.set_status(f"▸ [{fmt}] {only.display_title[:24]}: {detail}")
        else:
            pending_count = sum(1 for item in self._queue if item.status == "pending")
            if smooth_pct is not None:
                main_screen.set_status(
                    f"▸ Одновременно: {len(active)} (в очереди: {pending_count}) • {smooth_pct:.1f}%"
                )
            else:
                main_screen.set_status(
                    f"▸ Одновременно: {len(active)} (в очереди: {pending_count})..."
                )

        if smooth_pct is None:
            progress_bar.update(total=None)
        else:
            progress_bar.update(total=100.0, progress=smooth_pct)

    def _dispatch_queue_workers(
        self, main_screen: MainScreen, yt_dlp_bin: str
    ) -> None:
        limit = self._effective_concurrency()
        while len(self._active_tasks) < limit:
            next_item = next(
                (item for item in self._queue if item.status == "pending"),
                None,
            )
            if next_item is None:
                break
            next_item.status = "downloading"
            next_item.stage_label = "подготовка"
            task = asyncio.create_task(
                self._run_single_item(main_screen, yt_dlp_bin, next_item)
            )
            self._active_tasks[next_item.item_id] = task

        main_screen.refresh_queue_view(self._queue)
        self._update_aggregate_progress(main_screen)

    async def _run_single_item(
        self,
        main_screen: MainScreen,
        yt_dlp_bin: str,
        item: QueueItem,
    ) -> None:
        downloader = self._single_downloader or self._downloader_factory()
        self._active_downloaders[item.item_id] = downloader
        if item.output_dir is not None:
            target_dir = item.output_dir
        else:
            assert self._video_dir is not None
            target_dir = resolve_item_output_dir(self._video_dir, item.quality)

        def _handle_update(update: DownloadUpdate) -> None:
            if update.stream_started:
                item.stream_index += 1
            item.percent = _compute_monotonic_item_percent(item, update)
            if update.status_text:
                item.stage_label = update.status_text
            if update.log_line:
                fmt = QUALITY_SHORT_LABELS.get(item.quality, item.quality)
                main_screen.append_log(f"[{fmt}] {update.log_line}", level=update.log_level)
            main_screen.refresh_queue_view(self._queue)
            self._update_aggregate_progress(main_screen)

        dl_kwargs: dict[str, object] = {
            "yt_dlp_bin": yt_dlp_bin,
            "url": item.url,
            "quality": item.quality,
            "audio": item.audio,
            "output_dir": target_dir,
            "on_update": _handle_update,
            "format_suffix": item.format_suffix,
        }
        try:
            sig = inspect.signature(downloader.download)
            if "proxy_setting" in sig.parameters:
                dl_kwargs["proxy_setting"] = self._config.proxy
            if "cookies_browser" in sig.parameters:
                dl_kwargs["cookies_browser"] = self._config.cookies_browser
            if "cookies_file" in sig.parameters:
                dl_kwargs["cookies_file"] = self._config.cookies_file
        except (TypeError, ValueError):
            pass

        try:
            result = await downloader.download(**dl_kwargs)  # type: ignore[arg-type]
        except Exception as exc:  # pragma: no cover - defensive guard
            item.status = "error"
            item.error = str(exc)
            main_screen.append_log(f"Непредвиденная ошибка: {exc}", level="error")
            self.notify(f"Ошибка: {exc}", severity="error")
        else:
            fmt = QUALITY_SHORT_LABELS.get(item.quality, item.quality)
            if result.success:
                item.status = "done"
                item.percent = 100.0
                if result.file_path is not None:
                    base_root = self._music_dir if is_audio_quality(item.quality) else self._video_dir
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
                main_screen.append_log(
                    f"[{fmt}] Успешно скачано: {display_name}",
                    level="success",
                )
                self.notify(f"[{fmt}] Скачано: {display_name}")
            elif result.cancelled:
                item.status = "cancelled"
                main_screen.append_log(f"[{fmt}] Отменено.", level="warning")
            else:
                item.status = "error"
                item.error = result.error_message or "Ошибка скачивания"
                main_screen.append_log(f"[{fmt}] Сбой: {item.error}", level="error")
                self.notify(f"[{fmt}] {item.error}", severity="error")
        finally:
            self._active_downloaders.pop(item.item_id, None)
            self._active_tasks.pop(item.item_id, None)
            self._dispatch_queue_workers(main_screen, yt_dlp_bin)
            if not self._active_tasks:
                self._batch_high_water = 0.0
                progress_bar = main_screen.query_one("#progress-bar", ProgressBar)
                if item.status == "done":
                    progress_bar.update(total=100.0, progress=100.0)
                    main_screen.set_status(f"✓ Готово: {item.filename or item.display_title}")
                elif item.status == "cancelled":
                    progress_bar.update(total=100.0, progress=0)
                    main_screen.set_status("! Загрузка отменена")
                else:
                    progress_bar.update(total=100.0, progress=0)
                    main_screen.set_status("✕ Ошибка загрузки (см. журнал)")

    @work
    async def cancel_active_downloads(self) -> None:
        if self._active_downloaders and self._main_screen is not None:
            self._main_screen.set_status("! Отмена активных загрузок...")
            for item in self._queue:
                if item.status == "pending":
                    item.status = "cancelled"
            await asyncio.gather(
                *(dl.cancel() for dl in list(self._active_downloaders.values())),
                return_exceptions=True,
            )

    async def quit_app(self) -> None:
        if self._preview_task is not None and not self._preview_task.done():
            self._preview_task.cancel()
        if self._active_downloaders:
            await asyncio.gather(
                *(dl.cancel() for dl in list(self._active_downloaders.values())),
                return_exceptions=True,
            )
