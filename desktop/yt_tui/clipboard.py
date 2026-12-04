"""Cross-platform clipboard reading helper without mandatory native dependencies."""

from __future__ import annotations

import shutil
import subprocess
import sys
import time

from yt_tui.presets import win_no_window_kwargs


def _read_windows_clipboard() -> tuple[bool, str | None]:
    """Read text via Win32 clipboard API.

    Returns (handled, text) so normal non-text/empty clipboards do not fall
    back to spawning PowerShell or creating hidden Tk windows.
    """
    import ctypes
    from ctypes import wintypes

    cf_unicodetext = 13
    user32 = ctypes.WinDLL("user32", use_last_error=True)
    kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)

    user32.OpenClipboard.argtypes = [wintypes.HWND]
    user32.OpenClipboard.restype = wintypes.BOOL
    user32.CloseClipboard.argtypes = []
    user32.CloseClipboard.restype = wintypes.BOOL
    user32.IsClipboardFormatAvailable.argtypes = [wintypes.UINT]
    user32.IsClipboardFormatAvailable.restype = wintypes.BOOL
    user32.GetClipboardData.argtypes = [wintypes.UINT]
    user32.GetClipboardData.restype = wintypes.HANDLE

    kernel32.GlobalLock.argtypes = [wintypes.HGLOBAL]
    kernel32.GlobalLock.restype = ctypes.c_void_p
    kernel32.GlobalUnlock.argtypes = [wintypes.HGLOBAL]
    kernel32.GlobalUnlock.restype = wintypes.BOOL

    if not user32.IsClipboardFormatAvailable(cf_unicodetext):
        return True, None

    opened = False
    for _ in range(3):
        if user32.OpenClipboard(None):
            opened = True
            break
        time.sleep(0.015)
    if not opened:
        return False, None

    try:
        handle = user32.GetClipboardData(cf_unicodetext)
        if not handle:
            return True, None
        locked = kernel32.GlobalLock(handle)
        if not locked:
            return True, None
        try:
            text = ctypes.wstring_at(locked)
            return True, text
        finally:
            kernel32.GlobalUnlock(handle)
    finally:
        user32.CloseClipboard()


def _run_clipboard_cmd(args: list[str]) -> str | None:
    if not shutil.which(args[0]):
        return None
    try:
        proc = subprocess.run(
            args,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=2,
            check=False,
            **win_no_window_kwargs(),
        )
    except (OSError, subprocess.SubprocessError):
        return None
    if proc.returncode != 0:
        return None
    return proc.stdout


def _read_tkinter_clipboard() -> str | None:
    try:
        import tkinter as tk
    except Exception:
        return None

    root = None
    try:
        root = tk.Tk()
        root.withdraw()
        return root.clipboard_get()
    except Exception:
        return None
    finally:
        if root is not None:
            try:
                root.destroy()
            except Exception:
                pass


def read_clipboard() -> str | None:
    """Read plain text from the OS clipboard, returning None if unavailable or empty."""
    text: str | None = None

    if sys.platform == "win32":
        handled = False
        try:
            handled, text = _read_windows_clipboard()
        except Exception:
            handled, text = False, None
        if handled:
            return text
        text = _run_clipboard_cmd(
            ["powershell", "-NoProfile", "-Command", "Get-Clipboard -Raw"]
        )
        return text
    elif sys.platform == "darwin":
        text = _run_clipboard_cmd(["pbpaste"])
    else:
        for cmd in (
            ["wl-paste", "--no-newline"],
            ["xclip", "-o", "-selection", "clipboard"],
            ["xsel", "--clipboard", "--output"],
        ):
            text = _run_clipboard_cmd(cmd)
            if text is not None:
                break

    if text is None:
        text = _read_tkinter_clipboard()

    if text is None:
        return None
    return text
