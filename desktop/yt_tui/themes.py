"""Custom and curated built-in themes for yt-tui (lazily instantiates Textual Theme objects)."""

from __future__ import annotations

from typing import TYPE_CHECKING, Any

if TYPE_CHECKING:
    from textual.app import App
    from textual.theme import Theme

DEFAULT_THEME = "nothing-os"

THEME_OPTIONS: tuple[tuple[str, str], ...] = (
    ("nothing-os", "Nothing OS (по умолчанию)"),
    ("tokyo-night", "Tokyo Night"),
    ("crimson-black", "Красно-чёрная (Crimson Black)"),
    ("material-3", "Material Design 3 (Dark)"),
    ("material-3-light", "Material Design 3 (Light)"),
    ("catppuccin-mocha", "Catppuccin Mocha"),
    ("dracula", "Dracula"),
    ("nord", "Nord"),
    ("gruvbox", "Gruvbox"),
    ("matrix-cyber", "Matrix (чёрно-зелёная)"),
)

VALID_THEMES: tuple[str, ...] = tuple(theme_id for theme_id, _ in THEME_OPTIONS)
THEME_LABELS: dict[str, str] = dict(THEME_OPTIONS)


def _build_custom_themes() -> dict[str, Theme]:
    """Instantiate custom Textual Theme objects only when the TUI loads them."""
    from textual.theme import Theme

    themes = (
        Theme(
            name="nothing-os",
            primary="#FF2A32",
            secondary="#A1A1AA",
            warning="#F59E0B",
            error="#EF4444",
            success="#22C55E",
            accent="#F4F4F5",
            foreground="#F4F4F5",
            background="#000000",
            surface="#0E0E10",
            panel="#18181B",
            dark=True,
            variables={
                "button-color-foreground": "#FFFFFF",
                "input-cursor-background": "#FF2A32",
                "input-cursor-foreground": "#FFFFFF",
                "border": "#3F3F46",
                "border-blurred": "#27272A",
            },
        ),
        Theme(
            name="crimson-black",
            primary="#EF233C",
            secondary="#FDA4AF",
            warning="#FBBF24",
            error="#FF4D5E",
            success="#4ADE80",
            accent="#FF5A6E",
            foreground="#F8EDEB",
            background="#080506",
            surface="#14090C",
            panel="#231015",
            dark=True,
            variables={
                "button-color-foreground": "#FFFFFF",
                "input-cursor-background": "#EF233C",
                "input-cursor-foreground": "#FFFFFF",
                "border": "#7F1D1D",
                "border-blurred": "#450A0A",
            },
        ),
        Theme(
            name="material-3",
            primary="#D0BCFF",
            secondary="#CCC2DC",
            warning="#FDE293",
            error="#F2B8B5",
            success="#A8DAB5",
            accent="#EFB8C8",
            foreground="#E6E0E9",
            background="#141218",
            surface="#1D1B20",
            panel="#2B2930",
            dark=True,
            variables={
                "button-color-foreground": "#381E72",
                "input-cursor-background": "#D0BCFF",
                "input-cursor-foreground": "#141218",
                "border": "#49454F",
                "border-blurred": "#36343B",
            },
        ),
        Theme(
            name="material-3-light",
            primary="#6750A4",
            secondary="#625B71",
            warning="#9A5B00",
            error="#B3261E",
            success="#146C2E",
            accent="#7D5260",
            foreground="#1D1B20",
            background="#FEF7FF",
            surface="#F3EDF7",
            panel="#E6E0E9",
            dark=False,
            variables={
                "button-color-foreground": "#FFFFFF",
                "input-cursor-background": "#6750A4",
                "input-cursor-foreground": "#FFFFFF",
                "border": "#CAC4D0",
                "border-blurred": "#D8D0DF",
            },
        ),
        Theme(
            name="matrix-cyber",
            primary="#00E676",
            secondary="#69F0AE",
            warning="#FFD54F",
            error="#FF5252",
            success="#00E676",
            accent="#00FFA3",
            foreground="#D7F9DF",
            background="#030804",
            surface="#09130B",
            panel="#112214",
            dark=True,
            variables={
                "button-color-foreground": "#030804",
                "input-cursor-background": "#00E676",
                "input-cursor-foreground": "#030804",
                "border": "#1B5E20",
                "border-blurred": "#0D3313",
            },
        ),
    )
    return {t.name: t for t in themes}


_LEGACY_EXPORTS: dict[str, str] = {
    "NOTHING_OS_THEME": "nothing-os",
    "CRIMSON_BLACK_THEME": "crimson-black",
    "MATERIAL_3_DARK_THEME": "material-3",
    "MATERIAL_3_LIGHT_THEME": "material-3-light",
    "MATRIX_CYBER_THEME": "matrix-cyber",
}


def __getattr__(name: str) -> Any:
    if name == "CUSTOM_THEMES":
        return tuple(_build_custom_themes().values())
    if name in _LEGACY_EXPORTS:
        return _build_custom_themes()[_LEGACY_EXPORTS[name]]
    raise AttributeError(f"module {__name__!r} has no attribute {name!r}")


def register_app_themes(app: App[object]) -> None:
    """Register all custom themes on the given Textual App instance."""
    for theme in _build_custom_themes().values():
        app.register_theme(theme)


def get_theme_label(theme_id: str) -> str:
    """Return human-readable label for a theme id."""
    return THEME_LABELS.get(theme_id, theme_id)


def next_theme_id(current: str) -> str:
    """Return the next theme id in curated cycle order."""
    if current not in VALID_THEMES:
        return DEFAULT_THEME
    idx = VALID_THEMES.index(current)
    return VALID_THEMES[(idx + 1) % len(VALID_THEMES)]
