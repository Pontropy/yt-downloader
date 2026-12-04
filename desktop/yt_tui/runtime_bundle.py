"""Embedded runtime tool extraction and PATH wiring for zero-install standalone EXE."""

from __future__ import annotations

import os
from pathlib import Path
import shutil
import sys
import tarfile
import uuid

from yt_tui import __version__

_SENTINEL_FILENAME = ".bundle_version"
_REQUIRED_EXECUTABLES: tuple[str, ...] = (
    "yt-dlp.exe",
    "ffmpeg.exe",
    "ffprobe.exe",
)


def bundled_runtime_dir() -> Path:
    """Return persistent per-user bin directory for extracted bundled tools."""
    if sys.platform.startswith("win"):
        local_app = os.environ.get("LOCALAPPDATA") or str(Path.home() / "AppData" / "Local")
        return Path(local_app) / "YT Downloader" / "bin"
    xdg_data = os.environ.get("XDG_DATA_HOME") or str(Path.home() / ".local" / "share")
    return Path(xdg_data) / "yt-downloader" / "bin"


def resolve_runtime_archive() -> Path | None:
    """Locate compressed runtime_bundle.tar.xz in PyInstaller _MEIPASS or source assets."""
    candidates: list[Path] = []
    meipass = getattr(sys, "_MEIPASS", None)
    if meipass:
        candidates.append(Path(meipass) / "assets" / "runtime_bundle.tar.xz")
    repo_root = Path(__file__).resolve().parent.parent
    candidates.append(repo_root / "assets" / "runtime_bundle.tar.xz")
    for path in candidates:
        if path.is_file():
            return path
    return None


def prepend_dir_to_path(bin_dir: Path) -> None:
    """Ensure bin_dir appears at the front of os.environ['PATH'] without duplicating entries."""
    target = str(bin_dir)
    if not target:
        return
    current = os.environ.get("PATH", "")
    parts = [p for p in current.split(os.pathsep) if p]
    norm_target = os.path.normcase(os.path.normpath(target))
    filtered = [
        p for p in parts if os.path.normcase(os.path.normpath(p)) != norm_target
    ]
    os.environ["PATH"] = os.pathsep.join([target, *filtered])


def _is_extracted_complete(bin_dir: Path, expected_version: str) -> bool:
    sentinel = bin_dir / _SENTINEL_FILENAME
    if not sentinel.is_file():
        return False
    try:
        if sentinel.read_text(encoding="utf-8").strip() != expected_version:
            return False
    except OSError:
        return False
    return all((bin_dir / exe).is_file() for exe in _REQUIRED_EXECUTABLES)


def ensure_bundled_runtime_tools(
    *,
    archive_path: Path | None = None,
    target_dir: Path | None = None,
    version: str | None = None,
) -> Path | None:
    """Extract bundled yt-dlp/ffmpeg/ffprobe/QuickJS once and prepend to PATH."""
    target = target_dir or bundled_runtime_dir()
    expected_ver = (version or __version__).strip()

    if _is_extracted_complete(target, expected_ver):
        prepend_dir_to_path(target)
        return target

    archive = archive_path if archive_path is not None else resolve_runtime_archive()
    if archive is None or not archive.is_file():
        if target.is_dir() and all((target / exe).is_file() for exe in _REQUIRED_EXECUTABLES):
            prepend_dir_to_path(target)
            return target
        return None

    parent = target.parent
    parent.mkdir(parents=True, exist_ok=True)
    stage_dir = parent / f".bin_stage_{uuid.uuid4().hex[:8]}"
    stage_dir.mkdir(parents=True, exist_ok=True)
    try:
        with tarfile.open(archive, "r:xz") as tf:
            for member in tf.getmembers():
                if not member.isfile():
                    continue
                safe_name = Path(member.name).name
                if not safe_name or safe_name in {".", ".."}:
                    continue
                extracted = tf.extractfile(member)
                if extracted is None:
                    continue
                with extracted:
                    (stage_dir / safe_name).write_bytes(extracted.read())

        (stage_dir / _SENTINEL_FILENAME).write_text(expected_ver, encoding="utf-8")

        if target.exists():
            shutil.rmtree(target, ignore_errors=True)
        if not target.exists():
            stage_dir.rename(target)
        else:
            target.mkdir(parents=True, exist_ok=True)
            for item in stage_dir.iterdir():
                shutil.move(str(item), str(target / item.name))
    finally:
        if stage_dir.exists():
            shutil.rmtree(stage_dir, ignore_errors=True)

    prepend_dir_to_path(target)
    return target
