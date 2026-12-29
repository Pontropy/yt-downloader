"""Build-time helper fetching yt-dlp, FFmpeg+FFprobe shared, and QuickJS into runtime_bundle.tar.xz."""

from __future__ import annotations

import json
import os
from pathlib import Path
import shutil
import tarfile
import tempfile
import urllib.parse
import urllib.request
import zipfile

REPO_ROOT = Path(__file__).resolve().parent.parent
OUT_ARCHIVE = REPO_ROOT / "assets" / "runtime_bundle.tar.xz"
QJS_VERSION = "v0.18.0"
QJS_URL = f"https://github.com/quickjs-ng/quickjs/releases/download/{QJS_VERSION}/qjs-windows-x86_64.exe"
YTDLP_URL = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp.exe"


class _SafeRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Strip Authorization headers whenever a redirect crosses hosts."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        redirected = super().redirect_request(req, fp, code, msg, headers, newurl)
        if redirected is not None:
            orig_host = (urllib.parse.urlparse(req.full_url).hostname or "").lower()
            new_host = (urllib.parse.urlparse(newurl).hostname or "").lower()
            if orig_host != new_host:
                for key in list(redirected.headers.keys()):
                    if key.lower() == "authorization":
                        redirected.headers.pop(key, None)
                for key in list(redirected.unredirected_hdrs.keys()):
                    if key.lower() == "authorization":
                        redirected.unredirected_hdrs.pop(key, None)
        return redirected


def _download_bytes(url: str, *, accept: str = "*/*", timeout: float = 120.0) -> bytes:
    headers = {
        "User-Agent": "YT-Downloader-Builder/2.0",
        "Accept": accept,
    }
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    host = (urllib.parse.urlparse(url).hostname or "").lower()
    if token and host == "api.github.com":
        headers["Authorization"] = f"Bearer {token.strip()}"
    req = urllib.request.Request(url, headers=headers)
    opener = urllib.request.build_opener(_SafeRedirectHandler())
    with opener.open(req, timeout=timeout) as resp:
        return resp.read()


def _resolve_btbn_ffmpeg_url() -> str:
    raw = _download_bytes(
        "https://api.github.com/repos/BtbN/FFmpeg-Builds/releases/latest",
        accept="application/vnd.github+json",
        timeout=30.0,
    )
    data = json.loads(raw.decode("utf-8"))
    assets = data.get("assets") or []
    preferred = next(
        (
            a
            for a in assets
            if str(a.get("name") or "").endswith("win64-gpl-shared.zip")
        ),
        None,
    )
    if preferred is None:
        preferred = next(
            (
                a
                for a in assets
                if "win64-gpl-shared" in str(a.get("name") or "")
                and str(a.get("name") or "").endswith(".zip")
            ),
            None,
        )
    if preferred is None:
        raise RuntimeError("Could not locate BtbN win64-gpl-shared release asset.")
    return str(preferred["browser_download_url"])


def build_bundle(
    *,
    out_path: Path = OUT_ARCHIVE,
    ffmpeg_zip_cache: Path | None = None,
    qjs_cache: Path | None = None,
    ytdlp_cache: Path | None = None,
) -> Path:
    """Download/pack yt-dlp.exe, ffmpeg.exe+ffprobe.exe+DLLs, and qjs.exe cleanly."""
    out_path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "bin"
        stage.mkdir(parents=True, exist_ok=True)

        # 1. yt-dlp.exe
        if ytdlp_cache and ytdlp_cache.is_file():
            shutil.copy2(ytdlp_cache, stage / "yt-dlp.exe")
        else:
            print("Downloading official yt-dlp.exe...")
            (stage / "yt-dlp.exe").write_bytes(_download_bytes(YTDLP_URL))

        # 2. QuickJS (qjs.exe)
        if qjs_cache and qjs_cache.is_file():
            shutil.copy2(qjs_cache, stage / "qjs.exe")
        else:
            print("Downloading QuickJS qjs.exe...")
            (stage / "qjs.exe").write_bytes(_download_bytes(QJS_URL))

        # 3. FFmpeg + FFprobe shared DLL build
        ff_zip = Path(tmp) / "ffmpeg_shared.zip"
        if ffmpeg_zip_cache and ffmpeg_zip_cache.is_file():
            shutil.copy2(ffmpeg_zip_cache, ff_zip)
        else:
            ff_url = _resolve_btbn_ffmpeg_url()
            print(f"Downloading FFmpeg shared build: {ff_url}")
            ff_zip.write_bytes(_download_bytes(ff_url, timeout=180.0))

        with zipfile.ZipFile(ff_zip) as zf:
            for member in zf.namelist():
                p = Path(member)
                if (
                    len(p.parts) >= 3
                    and p.parts[1] == "bin"
                    and p.name
                    and p.name.lower() != "ffplay.exe"
                    and p.suffix.lower() in {".exe", ".dll"}
                ):
                    (stage / p.name).write_bytes(zf.read(member))

        required = ("yt-dlp.exe", "ffmpeg.exe", "ffprobe.exe", "qjs.exe")
        missing = [r for r in required if not (stage / r).is_file()]
        if missing:
            raise RuntimeError(f"Runtime bundle missing expected binaries: {missing}")

        tmp_archive = Path(tmp) / "runtime_bundle.tar.xz"
        print(f"Compressing {out_path}...")
        with tarfile.open(tmp_archive, "w:xz", preset=6) as tf:
            for file_path in sorted(stage.iterdir()):
                tf.add(file_path, arcname=file_path.name)

        shutil.move(str(tmp_archive), str(out_path))
    size_mb = out_path.stat().st_size / (1024 * 1024)
    print(f"Built {out_path} ({size_mb:.2f} MB)")
    return out_path


if __name__ == "__main__":
    build_bundle()
