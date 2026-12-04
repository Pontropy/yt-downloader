"""Windows GUI launcher entrypoint packaged by PyInstaller into YT Downloader.exe."""

from __future__ import annotations

import ctypes
import os
from pathlib import Path
import sys

from yt_tui.gui import GuiBackend, resolve_gui_assets_dir, resolve_icon_path
from yt_tui.runtime_bundle import ensure_bundled_runtime_tools


def _extend_runtime_path() -> None:
    """Add bundled dir and common WinGet tool directories to PATH for GUI launches."""
    extra_dirs: list[Path] = []
    if getattr(sys, "frozen", False):
        extra_dirs.append(Path(sys.executable).resolve().parent)
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        extra_dirs.append(Path(meipass))

    if sys.platform.startswith("win"):
        local_app = Path(os.environ.get("LOCALAPPDATA") or (Path.home() / "AppData" / "Local"))
        extra_dirs.append(local_app / "Microsoft" / "WinGet" / "Links")
        winget_pkgs = local_app / "Microsoft" / "WinGet" / "Packages"
        if winget_pkgs.is_dir():
            for exe_pat in (
                "yt-dlp.yt-dlp*/yt-dlp.exe",
                "Gyan.FFmpeg*/**/bin/ffmpeg.exe",
                "DenoLand.Deno*/deno.exe",
            ):
                for hit in winget_pkgs.glob(exe_pat):
                    extra_dirs.append(hit.parent)
        extra_dirs.append(Path(r"C:\ffmpeg\bin"))

    current = os.environ.get("PATH", "")
    parts = [p for p in current.split(os.pathsep) if p]
    seen = {os.path.normcase(p) for p in parts}
    for d in extra_dirs:
        s = str(d)
        if d.is_dir() and os.path.normcase(s) not in seen:
            parts.insert(0, s)
            seen.add(os.path.normcase(s))
    os.environ["PATH"] = os.pathsep.join(parts)


def main() -> None:
    """Launch the animated YT Downloader desktop GUI window."""
    _extend_runtime_path()
    ensure_bundled_runtime_tools()

    if sys.platform == "win32":
        os.environ.setdefault(
            "WEBVIEW2_ADDITIONAL_BROWSER_ARGUMENTS",
            "--autoplay-policy=no-user-gesture-required",
        )
        try:
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(
                "YTDownloader.Desktop"
            )
        except Exception:
            pass

    import webview

    backend = GuiBackend(auto_clipboard=True)
    assets_dir = resolve_gui_assets_dir()
    index_html = assets_dir / "index.html"
    icon_path = resolve_icon_path()

    window = webview.create_window(
        title="YT Downloader",
        url=str(index_html),
        js_api=backend,
        width=1080,
        height=760,
        min_size=(860, 600),
        background_color=backend.get_initial_theme_bg(),
        text_select=True,
    )
    backend.attach_window(window)

    def _on_closed() -> None:
        backend.shutdown()

    if window is not None and hasattr(window, "events"):
        window.events.closed += _on_closed

    webview.start(
        http_server=True,
        icon=str(icon_path) if icon_path is not None else None,
        debug=False,
    )


if __name__ == "__main__":
    main()
