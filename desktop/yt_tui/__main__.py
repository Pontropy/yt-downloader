"""Module entry point for `python -m yt_tui` and `yt-tui` CLI script."""

from __future__ import annotations

from yt_tui.app import YouTubeDownloaderApp


def main() -> None:
    """Launch the interactive YT Downloader TUI."""
    app = YouTubeDownloaderApp()
    app.run()


if __name__ == "__main__":
    main()
