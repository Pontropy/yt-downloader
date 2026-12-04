"""Custom widgets, pre-download dynamic format dialog, and Settings modal for yt-tui."""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from pathlib import Path

from textual import on, work
from textual.app import ComposeResult
from textual.binding import Binding
from textual.containers import Horizontal, Vertical
from textual.screen import ModalScreen
from textual.widgets import (
    Button,
    Checkbox,
    Input,
    Label,
    Select,
    SelectionList,
    Static,
    TabbedContent,
    TabPane,
)
from textual.widgets.selection_list import Selection

from yt_tui.clipboard import read_clipboard
from yt_tui.downloader import (
    AudioTrackOption,
    PlaylistEntry,
    VideoMetadata,
    format_probe_error_short,
)
from yt_tui.presets import (
    AUDIO_LABELS,
    AUDIO_ORIGINAL,
    AUDIO_RU,
    COOKIES_BROWSER_LABELS,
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
    VALID_COOKIES_BROWSERS,
    format_audio_label,
    is_playlist_url,
    normalize_audio_mode,
    normalize_cookies_browser,
    normalize_cookies_file,
    normalize_proxy_setting,
)
from yt_tui.themes import DEFAULT_THEME, THEME_OPTIONS, VALID_THEMES

PROMPT_AUDIO_USE_SETTINGS = "__use_settings__"

_DEFAULT_AUDIO_CHOICES: tuple[str, ...] = (
    AUDIO_ORIGINAL,
    AUDIO_RU,
    "en",
    "uk",
    "es",
    "de",
    "fr",
    "ja",
)

_VIDEO_CHECKBOX_SPECS: tuple[tuple[str, str, str], ...] = (
    ("#pm-chk-360p", QUALITY_360P, "360p"),
    ("#pm-chk-640x480", QUALITY_640X480, "640×480"),
    ("#pm-chk-720p", QUALITY_720P, "720p"),
    ("#pm-chk-1080p", QUALITY_1080P, "1080p"),
    ("#pm-chk-1440p", QUALITY_1440P, "2K (1440p)"),
    ("#pm-chk-2160p", QUALITY_2160P, "4K (2160p)"),
    ("#pm-chk-max", QUALITY_MAX, "Макс MP4"),
)

_MUSIC_CHECKBOX_SPECS: tuple[tuple[str, str, str], ...] = (
    ("#pm-chk-mp3", QUALITY_AUDIO_MP3, "MP3"),
    ("#pm-chk-flac", QUALITY_AUDIO_FLAC, "FLAC"),
    ("#pm-chk-m4a", QUALITY_AUDIO_M4A, "M4A"),
    ("#pm-chk-opus", QUALITY_AUDIO_OPUS, "OPUS"),
)


@dataclass(frozen=True)
class DownloadPromptResult:
    """Selection confirmed in the pre-download format & audio language prompt."""

    video_formats: list[str]
    music_formats: list[str]
    audio_choice: str  # PROMPT_AUDIO_USE_SETTINGS | "original" | ISO lang code
    metadata: VideoMetadata | None = None
    selected_entries: list[PlaylistEntry] | None = None
    open_settings: bool = False


@dataclass(frozen=True)
class SettingsResult:
    """Values returned when the user saves the Settings modal."""

    video_audio: str
    video_dir: str | None
    music_audio: str
    music_dir: str | None
    max_concurrent: int
    theme: str
    proxy: str
    cookies_browser: str
    cookies_file: str | None = None


def _browse_cookies_file_sync(initial_path: str) -> str | None:
    try:
        import tkinter as tk
        from tkinter import filedialog
    except Exception:
        return None

    root = None
    try:
        root = tk.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        start_dir = str(Path.home())
        if initial_path:
            p = Path(initial_path).expanduser()
            if p.is_file():
                start_dir = str(p.parent)
            elif p.parent.is_dir():
                start_dir = str(p.parent)
        selected = filedialog.askopenfilename(
            initialdir=start_dir,
            title="Выберите файл cookies.txt",
            filetypes=[("Cookies Netscape (*.txt)", "*.txt"), ("Все файлы", "*.*")],
        )
        return selected or None
    except Exception:
        return None
    finally:
        if root is not None:
            try:
                root.destroy()
            except Exception:
                pass


class UrlInput(Input):
    """Input field that reads the OS clipboard on Ctrl+V when terminal paste isn't used."""

    def action_paste(self) -> None:
        os_text = read_clipboard()
        if os_text is not None:
            cleaned = os_text.strip()
            if cleaned:
                start, end = self.selection
                self.replace(cleaned, start, end)
                return
        super().action_paste()


def _browse_directory_sync(initial_dir: str) -> str | None:
    try:
        import tkinter as tk
        from tkinter import filedialog
    except Exception:
        return None

    root = None
    try:
        root = tk.Tk()
        root.withdraw()
        root.attributes("-topmost", True)
        selected = filedialog.askdirectory(
            initialdir=initial_dir or str(Path.home()),
            title="Выберите папку для сохранения",
        )
        return selected or None
    except Exception:
        return None
    finally:
        if root is not None:
            try:
                root.destroy()
            except Exception:
                pass


class DownloadPromptScreen(ModalScreen[DownloadPromptResult | None]):
    """Interactive dialog that inspects available Video/Music formats and audio tracks."""

    BINDINGS = [
        Binding("escape", "cancel", "Отмена", show=False),
        Binding("enter", "confirm", "Начать", show=False),
        Binding("s", "open_settings", "Настройки", show=False),
    ]

    def __init__(
        self,
        target_summary: str,
        video_audio_default: str,
        music_audio_default: str,
        target_url: str | None = None,
        metadata: VideoMetadata | None = None,
        metadata_fetcher: Callable[[str], Awaitable[tuple[VideoMetadata | None, str | None]]]
        | None = None,
        playlist_fetcher: Callable[
            [str], Awaitable[tuple[str, list[PlaylistEntry], str | None]]
        ]
        | None = None,
        is_batch: bool = False,
    ) -> None:
        super().__init__()
        self._target_summary = target_summary
        self._video_audio_default = video_audio_default
        self._music_audio_default = music_audio_default
        self._target_url = target_url
        self._metadata: VideoMetadata | None = metadata
        self._metadata_fetcher = metadata_fetcher
        self._playlist_fetcher = playlist_fetcher
        self._is_batch = is_batch
        self._playlist_entries: list[PlaylistEntry] = []
        self._is_probing = (
            not is_batch
            and target_url is not None
            and metadata is None
            and metadata_fetcher is not None
        )

    def _build_audio_options(
        self, tracks: tuple[AudioTrackOption, ...]
    ) -> list[tuple[str, str]]:
        v_def_lbl = format_audio_label(self._video_audio_default)
        m_def_lbl = format_audio_label(self._music_audio_default)
        audio_options: list[tuple[str, str]] = [
            (
                f"Из настроек (Видео: {v_def_lbl} / Музыка: {m_def_lbl})",
                PROMPT_AUDIO_USE_SETTINGS,
            )
        ]
        seen_codes: set[str] = set()
        for track in tracks:
            if track.code not in seen_codes:
                seen_codes.add(track.code)
                audio_options.append((f"[Видео] {track.label}", track.code))
        for fallback in (AUDIO_ORIGINAL, AUDIO_RU, "en"):
            if fallback not in seen_codes:
                seen_codes.add(fallback)
                audio_options.append((format_audio_label(fallback), fallback))
        return audio_options

    def compose(self) -> ComposeResult:
        tracks = self._metadata.available_audio_tracks if self._metadata else ()
        audio_options = self._build_audio_options(tracks)

        with Vertical(id="prompt-dialog") as dialog:
            dialog.border_title = " Доступные форматы и аудиодорожки "
            yield Label(self._target_summary, id="prompt-summary", markup=False)
            yield Label(
                "⟳ Проверяем доступные форматы видео и музыки..."
                if self._is_probing
                else "",
                id="prompt-probe-status",
                markup=False,
            )

            with Horizontal(id="prompt-playlist-bar"):
                yield Button("Треки плейлиста", compact=True, id="prompt-playlist-btn")
                yield Button("Все", compact=True, id="prompt-pl-all-btn")
                yield Button("Снять", compact=True, id="prompt-pl-none-btn")
                yield Label("Плейлист", id="prompt-playlist-status", markup=False)
            yield SelectionList[str](id="prompt-playlist-list")

            with Vertical(id="prompt-video-box") as pv_box:
                pv_box.border_title = " Видео (YouTube) "
                with Horizontal(classes="checks-row"):
                    yield Checkbox("360p", value=False, compact=True, id="pm-chk-360p")
                    yield Checkbox("640×480", value=False, compact=True, id="pm-chk-640x480")
                    yield Checkbox("720p", value=False, compact=True, id="pm-chk-720p")
                    yield Checkbox("1080p", value=False, compact=True, id="pm-chk-1080p")
                with Horizontal(classes="checks-row"):
                    yield Checkbox("2K (1440p)", value=False, compact=True, id="pm-chk-1440p")
                    yield Checkbox("4K (2160p)", value=False, compact=True, id="pm-chk-2160p")
                    yield Checkbox("Макс MP4", value=False, compact=True, id="pm-chk-max")
                yield Label(
                    "Видеодорожки не обнаружены (только аудио)",
                    id="prompt-video-empty",
                    markup=False,
                )

            with Vertical(id="prompt-music-box") as pm_box:
                pm_box.border_title = " Музыка (YouTube Music / Аудио) "
                with Horizontal(classes="checks-row"):
                    yield Checkbox("MP3", value=False, compact=True, id="pm-chk-mp3")
                    yield Checkbox("FLAC", value=False, compact=True, id="pm-chk-flac")
                    yield Checkbox("M4A", value=False, compact=True, id="pm-chk-m4a")
                    yield Checkbox("OPUS", value=False, compact=True, id="pm-chk-opus")
                yield Label(
                    "Аудиодорожки не обнаружены",
                    id="prompt-music-empty",
                    markup=False,
                )

            with Vertical(id="prompt-audio-box") as pa_box:
                pa_box.border_title = " Аудиодорожка / язык "
                yield Select(
                    audio_options,
                    value=PROMPT_AUDIO_USE_SETTINGS,
                    allow_blank=False,
                    compact=True,
                    id="prompt-audio-select",
                )

            yield Label("", id="prompt-error", markup=False)
            with Horizontal(id="prompt-actions"):
                yield Button("Начать загрузку (Enter)", variant="success", id="prompt-start-btn")
                yield Button("Cookies / Сеть", id="prompt-settings-btn")
                yield Button("Отмена (Esc)", id="prompt-cancel-btn")

    def on_mount(self) -> None:
        show_pl = bool(
            self._target_url
            and not self._is_batch
            and self._playlist_fetcher is not None
            and is_playlist_url(self._target_url)
        )
        if show_pl:
            self.query_one("#prompt-playlist-bar", Horizontal).add_class("-visible")
        self._apply_metadata_to_ui(self._metadata, probe_error=None)
        if self._is_probing and self._target_url and self._metadata_fetcher is not None:
            self._probe_remote_formats()
        self.query_one("#prompt-start-btn", Button).focus()

    @work
    async def _load_playlist_tracks(self) -> None:
        if not self._target_url or self._playlist_fetcher is None:
            return
        pl_btn = self.query_one("#prompt-playlist-btn", Button)
        pl_status = self.query_one("#prompt-playlist-status", Label)
        pl_btn.disabled = True
        pl_status.update("⟳ Загружаем список треков...")
        pl_title, entries, err = await self._playlist_fetcher(self._target_url)
        pl_btn.disabled = False
        if err or not entries:
            pl_status.update(f"! {err or 'Список пуст'}")
            return
        self._playlist_entries = entries
        sel_list = self.query_one("#prompt-playlist-list", SelectionList)
        sel_list.clear_options()
        for entry in entries:
            dur = f" ({entry.duration_str})" if entry.duration_str else ""
            sel_list.add_option(Selection(f"{entry.title}{dur}", entry.url, True))
        sel_list.add_class("-visible")
        self.query_one("#prompt-pl-all-btn", Button).add_class("-visible")
        self.query_one("#prompt-pl-none-btn", Button).add_class("-visible")
        pl_status.update(f"✓ {pl_title}: {len(entries)} шт.")

    @on(Button.Pressed, "#prompt-playlist-btn")
    def _on_load_playlist(self) -> None:
        self._load_playlist_tracks()

    @on(Button.Pressed, "#prompt-pl-all-btn")
    def _on_playlist_all(self) -> None:
        self.query_one("#prompt-playlist-list", SelectionList).select_all()

    @on(Button.Pressed, "#prompt-pl-none-btn")
    def _on_playlist_none(self) -> None:
        self.query_one("#prompt-playlist-list", SelectionList).deselect_all()

    @work
    async def _probe_remote_formats(self) -> None:
        assert self._target_url is not None and self._metadata_fetcher is not None
        meta, err = await self._metadata_fetcher(self._target_url)
        self._is_probing = False
        self._metadata = meta
        self._apply_metadata_to_ui(meta, probe_error=err)

    def _apply_metadata_to_ui(
        self,
        meta: VideoMetadata | None,
        *,
        probe_error: str | None,
    ) -> None:
        probe_lbl = self.query_one("#prompt-probe-status", Label)
        start_btn = self.query_one("#prompt-start-btn", Button)
        summary_lbl = self.query_one("#prompt-summary", Label)

        if self._is_probing:
            probe_lbl.remove_class("-error")
            probe_lbl.update("⟳ Проверяем доступные форматы видео, музыки и дорожки...")
            start_btn.disabled = True
        else:
            start_btn.disabled = False
            if meta is not None:
                probe_lbl.remove_class("-error")
                summary_lbl.update(meta.summary_line)
                if meta.formats_probed:
                    max_info = f"видео до {meta.max_height}p" if meta.max_height else "только аудио"
                    probe_lbl.update(f"✓ Проверено: {max_info}")
                else:
                    probe_lbl.update("✓ Выберите форматы видео и/или музыки")
            elif probe_error:
                short_err = format_probe_error_short(probe_error)
                probe_lbl.add_class("-error")
                probe_lbl.update(f"! {short_err} — показаны все форматы")
            else:
                probe_lbl.remove_class("-error")
                probe_lbl.update(
                    "Пакетная загрузка — показаны все форматы"
                    if self._is_batch
                    else "Выберите форматы видео и/или музыки"
                )

        if meta is not None and meta.formats_probed:
            avail_v = set(meta.available_video_qualities)
            avail_m = set(meta.available_music_qualities)
        elif meta is not None and meta.is_music:
            avail_v = set()
            avail_m = {q for _, q, _ in _MUSIC_CHECKBOX_SPECS}
        else:
            avail_v = {q for _, q, _ in _VIDEO_CHECKBOX_SPECS}
            avail_m = {q for _, q, _ in _MUSIC_CHECKBOX_SPECS}

        any_v_checked = False
        for sel, q, base_label in _VIDEO_CHECKBOX_SPECS:
            chk = self.query_one(sel, Checkbox)
            is_avail = q in avail_v
            chk.display = is_avail
            detail = meta.video_detail(q) if meta else ""
            chk.label = f"{base_label} ({detail})" if detail and q == QUALITY_MAX else base_label
            if not is_avail:
                chk.value = False
            elif chk.value:
                any_v_checked = True

        any_m_checked = False
        for sel, q, base_label in _MUSIC_CHECKBOX_SPECS:
            chk = self.query_one(sel, Checkbox)
            is_avail = q in avail_m
            chk.display = is_avail
            detail = meta.music_detail(q) if meta else ""
            chk.label = f"{base_label} ({detail})" if detail else base_label
            if not is_avail:
                chk.value = False
            elif chk.value:
                any_m_checked = True

        v_empty = self.query_one("#prompt-video-empty", Label)
        v_empty.display = not self._is_probing and len(avail_v) == 0
        m_empty = self.query_one("#prompt-music-empty", Label)
        m_empty.display = not self._is_probing and len(avail_m) == 0

        # Auto-pick 1 sensible default from available formats once probing settles.
        if not self._is_probing and not any_v_checked and not any_m_checked:
            if (meta and meta.is_music) or not avail_v:
                for q_pref in (QUALITY_AUDIO_M4A, QUALITY_AUDIO_MP3, QUALITY_AUDIO_OPUS, QUALITY_AUDIO_FLAC):
                    if q_pref in avail_m:
                        sel = next(s for s, q, _ in _MUSIC_CHECKBOX_SPECS if q == q_pref)
                        self.query_one(sel, Checkbox).value = True
                        break
            else:
                for q_pref in (QUALITY_MAX, QUALITY_1080P, QUALITY_720P, QUALITY_640X480, QUALITY_360P):
                    if q_pref in avail_v:
                        sel = next(s for s, q, _ in _VIDEO_CHECKBOX_SPECS if q == q_pref)
                        self.query_one(sel, Checkbox).value = True
                        break

        if meta is not None:
            audio_select = self.query_one("#prompt-audio-select", Select)
            current_val = audio_select.value
            new_options = self._build_audio_options(meta.available_audio_tracks)
            audio_select.set_options(new_options)
            valid_vals = {val for _, val in new_options}
            audio_select.value = (
                current_val if current_val in valid_vals else PROMPT_AUDIO_USE_SETTINGS
            )

    def _selected_formats(self) -> tuple[list[str], list[str]]:
        v_sel = [
            q
            for sel, q, _ in _VIDEO_CHECKBOX_SPECS
            if self.query_one(sel, Checkbox).display and self.query_one(sel, Checkbox).value
        ]
        m_sel = [
            q
            for sel, q, _ in _MUSIC_CHECKBOX_SPECS
            if self.query_one(sel, Checkbox).display and self.query_one(sel, Checkbox).value
        ]
        return v_sel, m_sel

    def action_confirm(self) -> None:
        if self._is_probing:
            return
        v_sel, m_sel = self._selected_formats()
        if not v_sel and not m_sel:
            err = self.query_one("#prompt-error", Label)
            err.update("Отметьте хотя бы один доступный формат видео или музыки.")
            err.add_class("-visible")
            return
        audio_val = self.query_one("#prompt-audio-select", Select).value
        audio_choice = (
            audio_val if isinstance(audio_val, str) else PROMPT_AUDIO_USE_SETTINGS
        )
        selected_entries: list[PlaylistEntry] | None = None
        if self._playlist_entries:
            picked_urls = set(
                self.query_one("#prompt-playlist-list", SelectionList).selected
            )
            if not picked_urls:
                err = self.query_one("#prompt-error", Label)
                err.update("Отметьте хотя бы один трек из плейлиста.")
                err.add_class("-visible")
                return
            selected_entries = [
                entry for entry in self._playlist_entries if entry.url in picked_urls
            ]
        self.dismiss(
            DownloadPromptResult(
                video_formats=v_sel,
                music_formats=m_sel,
                audio_choice=audio_choice,
                metadata=self._metadata,
                selected_entries=selected_entries,
            )
        )

    def action_cancel(self) -> None:
        self.dismiss(None)

    def action_open_settings(self) -> None:
        self.dismiss(
            DownloadPromptResult(
                video_formats=[],
                music_formats=[],
                audio_choice=PROMPT_AUDIO_USE_SETTINGS,
                open_settings=True,
            )
        )

    @on(Button.Pressed, "#prompt-start-btn")
    def _on_start(self) -> None:
        self.action_confirm()

    @on(Button.Pressed, "#prompt-settings-btn")
    def _on_open_settings(self) -> None:
        self.action_open_settings()

    @on(Button.Pressed, "#prompt-cancel-btn")
    def _on_cancel(self) -> None:
        self.action_cancel()


class SettingsScreen(ModalScreen[SettingsResult | None]):
    """Tabbed modal dialog for Video folders/audio, Music folders/audio, and General/Proxy."""

    BINDINGS = [
        Binding("escape", "cancel", "Отмена", show=False),
        Binding("ctrl+s", "save", "Сохранить", show=False),
    ]

    def __init__(
        self,
        video_audio: str,
        custom_video_dir: str | None,
        effective_video_dir: Path,
        music_audio: str,
        custom_music_dir: str | None,
        effective_music_dir: Path,
        max_concurrent: int,
        current_theme: str,
        proxy: str,
        cookies_browser: str,
        config_path: Path,
        cookies_file: str | None = None,
        initial_tab: str = "tab-video",
    ) -> None:
        super().__init__()
        self._video_audio = normalize_audio_mode(video_audio) or AUDIO_ORIGINAL
        self._custom_video_dir = custom_video_dir or ""
        self._effective_video_dir = effective_video_dir
        self._music_audio = normalize_audio_mode(music_audio) or AUDIO_ORIGINAL
        self._custom_music_dir = custom_music_dir or ""
        self._effective_music_dir = effective_music_dir
        self._max_concurrent = max(1, min(4, max_concurrent))
        self._initial_theme = (
            current_theme if current_theme in VALID_THEMES else DEFAULT_THEME
        )
        self._proxy = normalize_proxy_setting(proxy)
        self._cookies_browser = normalize_cookies_browser(cookies_browser)
        self._cookies_file = normalize_cookies_file(cookies_file) or ""
        self._config_path = config_path
        self._initial_tab = (
            initial_tab if initial_tab in {"tab-video", "tab-music", "tab-general"} else "tab-video"
        )

    def _build_audio_options(self, current: str) -> list[tuple[str, str]]:
        codes: list[str] = list(_DEFAULT_AUDIO_CHOICES)
        if current not in codes:
            codes.append(current)
        return [(AUDIO_LABELS.get(c) or format_audio_label(c), c) for c in codes]

    def compose(self) -> ComposeResult:
        theme_options = [(label, theme_id) for theme_id, label in THEME_OPTIONS]
        conc_options = [
            ("1 поток (по очереди)", 1),
            ("2 одновременно", 2),
            ("3 одновременно", 3),
            ("4 одновременно", 4),
        ]
        cookies_options = [
            (COOKIES_BROWSER_LABELS[b], b) for b in VALID_COOKIES_BROWSERS
        ]
        v_audio_options = self._build_audio_options(self._video_audio)
        m_audio_options = self._build_audio_options(self._music_audio)

        with Vertical(id="settings-dialog") as dialog:
            dialog.border_title = " Настройки "

            with TabbedContent(id="settings-tabs"):
                with TabPane("Видео", id="tab-video"):
                    yield Static(
                        "Форматы видео проверяются автоматически для каждого ролика перед загрузкой.",
                        id="set-video-hint",
                    )
                    with Vertical(id="set-video-audio-box") as v_aud:
                        v_aud.border_title = " Язык аудиодорожки по умолчанию "
                        yield Select(
                            v_audio_options,
                            value=self._video_audio,
                            allow_blank=False,
                            compact=True,
                            id="set-video-audio",
                        )

                    with Vertical(id="set-video-dir-box") as v_dir:
                        v_dir.border_title = " Папка для видео (пусто = Desktop/YouTube) "
                        with Horizontal(classes="dir-row"):
                            yield Input(
                                value=self._custom_video_dir,
                                placeholder=f"По умолчанию: {self._effective_video_dir}",
                                compact=True,
                                id="set-video-dir-input",
                            )
                            yield Button("Обзор", compact=True, id="set-video-browse-btn")
                            yield Button("Сброс", compact=True, id="set-video-reset-btn")

                with TabPane("YouTube Music", id="tab-music"):
                    yield Static(
                        "Доступные аудиоформаты (MP3/FLAC/M4A/OPUS) проверяются для каждого трека перед загрузкой.",
                        id="set-music-hint",
                    )
                    with Vertical(id="set-music-audio-box") as m_aud:
                        m_aud.border_title = " Дорожка для музыки по умолчанию "
                        yield Select(
                            m_audio_options,
                            value=self._music_audio,
                            allow_blank=False,
                            compact=True,
                            id="set-music-audio",
                        )

                    with Vertical(id="set-music-dir-box") as m_dir:
                        m_dir.border_title = " Папка для песен (пусто = Desktop/YouTube Music) "
                        with Horizontal(classes="dir-row"):
                            yield Input(
                                value=self._custom_music_dir,
                                placeholder=f"По умолчанию: {self._effective_music_dir}",
                                compact=True,
                                id="set-music-dir-input",
                            )
                            yield Button("Обзор", compact=True, id="set-music-browse-btn")
                            yield Button("Сброс", compact=True, id="set-music-reset-btn")

                with TabPane("Общие", id="tab-general"):
                    with Vertical(id="settings-theme-box") as theme_box:
                        theme_box.border_title = " Тема оформления "
                        yield Select(
                            theme_options,
                            value=self._initial_theme,
                            allow_blank=False,
                            compact=True,
                            id="settings-theme-select",
                        )

                    with Vertical(id="settings-conc-box") as conc_box:
                        conc_box.border_title = " Потоки и сеть (VPN / Cookies) "
                        yield Select(
                            conc_options,
                            value=self._max_concurrent,
                            allow_blank=False,
                            compact=True,
                            id="settings-conc-select",
                        )
                        with Horizontal(id="settings-net-row"):
                            yield Input(
                                value=self._proxy,
                                placeholder="Прокси: auto | direct | http://127.0.0.1:8080",
                                compact=True,
                                id="settings-proxy-input",
                            )
                            yield Select(
                                cookies_options,
                                value=self._cookies_browser,
                                allow_blank=False,
                                compact=True,
                                id="settings-cookies-select",
                            )
                        with Horizontal(id="settings-cookies-file-row"):
                            yield Input(
                                value=self._cookies_file,
                                placeholder="Файл cookies.txt (если Chrome/Edge заблокирован)",
                                compact=True,
                                id="settings-cookies-file-input",
                            )
                            yield Button("Обзор", compact=True, id="settings-cookies-browse-btn")
                            yield Button("Сброс", compact=True, id="settings-cookies-reset-btn")

                    yield Static(f"Файл конфига: {self._config_path}", id="settings-paths")

            yield Label("", id="settings-error")
            with Horizontal(id="settings-actions"):
                yield Button("Сохранить", variant="success", id="settings-save-btn")
                yield Button("Отмена (Esc)", id="settings-cancel-btn")

    def on_mount(self) -> None:
        if self._initial_tab != "tab-video":
            self.query_one("#settings-tabs", TabbedContent).active = self._initial_tab
        if self._initial_tab == "tab-general":
            self.query_one("#settings-cookies-select", Select).focus()
        elif self._initial_tab == "tab-music":
            self.query_one("#set-music-audio", Select).focus()
        else:
            self.query_one("#set-video-audio", Select).focus()

    def _show_error(self, message: str) -> None:
        err = self.query_one("#settings-error", Label)
        if message:
            err.update(message)
            err.add_class("-visible")
        else:
            err.update("")
            err.remove_class("-visible")

    @on(Select.Changed, "#settings-theme-select")
    def _on_theme_preview(self, event: Select.Changed) -> None:
        if isinstance(event.value, str) and event.value in VALID_THEMES:
            self.app.theme = event.value

    @on(Button.Pressed, "#set-video-reset-btn")
    def _on_video_reset(self) -> None:
        self.query_one("#set-video-dir-input", Input).value = ""
        self._show_error("")

    @on(Button.Pressed, "#set-music-reset-btn")
    def _on_music_reset(self) -> None:
        self.query_one("#set-music-dir-input", Input).value = ""
        self._show_error("")

    @on(Button.Pressed, "#set-video-browse-btn")
    def _on_video_browse(self) -> None:
        self._browse_into("#set-video-dir-input", self._effective_video_dir)

    @on(Button.Pressed, "#set-music-browse-btn")
    def _on_music_browse(self) -> None:
        self._browse_into("#set-music-dir-input", self._effective_music_dir)

    @on(Button.Pressed, "#settings-cookies-reset-btn")
    def _on_cookies_reset(self) -> None:
        self.query_one("#settings-cookies-file-input", Input).value = ""
        self._show_error("")

    @on(Button.Pressed, "#settings-cookies-browse-btn")
    def _on_cookies_browse(self) -> None:
        self._browse_cookies_file()

    @work
    async def _browse_cookies_file(self) -> None:
        c_input = self.query_one("#settings-cookies-file-input", Input)
        selected = await asyncio.to_thread(
            _browse_cookies_file_sync, c_input.value.strip()
        )
        if selected:
            c_input.value = selected
            self._show_error("")
        elif selected is None:
            self.app.notify(
                "Диалог выбора недоступен или закрыт — вставьте путь к cookies.txt вручную.",
                severity="information",
            )

    @work
    async def _browse_into(self, input_selector: str, fallback_dir: Path) -> None:
        dir_input = self.query_one(input_selector, Input)
        initial = dir_input.value.strip() or str(fallback_dir)
        selected = await asyncio.to_thread(_browse_directory_sync, initial)
        if selected:
            dir_input.value = selected
            self._show_error("")
        elif selected is None:
            self.app.notify(
                "Диалог выбора недоступен или закрыт — введите путь вручную.",
                severity="information",
            )

    def _validate_dir(self, raw_dir: str, label: str) -> tuple[bool, str | None]:
        cleaned = raw_dir.strip()
        if not cleaned:
            return True, None
        candidate = Path(cleaned).expanduser()
        try:
            candidate.mkdir(parents=True, exist_ok=True)
        except OSError as exc:
            self._show_error(f"Недоступный путь для {label}: {exc}")
            return False, None
        return True, cleaned

    def action_save(self) -> None:
        v_ok, v_dir = self._validate_dir(
            self.query_one("#set-video-dir-input", Input).value, "видео"
        )
        if not v_ok:
            return
        m_ok, m_dir = self._validate_dir(
            self.query_one("#set-music-dir-input", Input).value, "музыки"
        )
        if not m_ok:
            return

        v_audio_val = self.query_one("#set-video-audio", Select).value
        v_audio = normalize_audio_mode(str(v_audio_val)) or AUDIO_ORIGINAL
        m_audio_val = self.query_one("#set-music-audio", Select).value
        m_audio = normalize_audio_mode(str(m_audio_val)) or AUDIO_ORIGINAL

        theme_val = self.query_one("#settings-theme-select", Select).value
        theme = (
            theme_val
            if isinstance(theme_val, str) and theme_val in VALID_THEMES
            else self._initial_theme
        )

        conc_val = self.query_one("#settings-conc-select", Select).value
        conc = conc_val if isinstance(conc_val, int) and 1 <= conc_val <= 4 else 3

        proxy_val = normalize_proxy_setting(
            self.query_one("#settings-proxy-input", Input).value
        )
        cookies_val = normalize_cookies_browser(
            self.query_one("#settings-cookies-select", Select).value
        )
        cookies_file_val = normalize_cookies_file(
            self.query_one("#settings-cookies-file-input", Input).value
        )
        if cookies_file_val is not None:
            expanded = Path(cookies_file_val).expanduser()
            if not expanded.is_file():
                self._show_error(f"Файл cookies не найден: {expanded}")
                return
            cookies_file_val = str(expanded)

        self.dismiss(
            SettingsResult(
                video_audio=v_audio,
                video_dir=v_dir,
                music_audio=m_audio,
                music_dir=m_dir,
                max_concurrent=conc,
                theme=theme,
                proxy=proxy_val,
                cookies_browser=cookies_val,
                cookies_file=cookies_file_val,
            )
        )

    def action_cancel(self) -> None:
        self.app.theme = self._initial_theme
        self.dismiss(None)

    @on(Button.Pressed, "#settings-save-btn")
    def _on_save_pressed(self) -> None:
        self.action_save()

    @on(Button.Pressed, "#settings-cancel-btn")
    def _on_cancel_pressed(self) -> None:
        self.action_cancel()
