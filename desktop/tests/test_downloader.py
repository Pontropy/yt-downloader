"""Tests for yt-dlp command building, output parsing, and async subprocess execution."""

from __future__ import annotations

import asyncio
from pathlib import Path
import sys

import pytest

from yt_tui.downloader import (
    DownloadState,
    DownloadUpdate,
    VideoDownloader,
    _decode_subprocess_bytes,
    build_ytdlp_command,
    format_probe_error_short,
    friendly_error_hint,
    parse_metadata_json,
    parse_playlist_json,
    parse_ytdlp_line,
)
from yt_tui.presets import AUDIO_ORIGINAL, AUDIO_RU, QUALITY_640X480, QUALITY_MAX


def test_build_ytdlp_command_contains_exact_flags(tmp_path: Path) -> None:
    cmd = build_ytdlp_command(
        yt_dlp_bin="yt-dlp",
        url="https://youtu.be/abc",
        quality=QUALITY_640X480,
        audio=AUDIO_RU,
        output_dir=tmp_path,
    )
    assert cmd[0] == "yt-dlp"
    assert "-f" in cmd
    f_idx = cmd.index("-f")
    assert (
        cmd[f_idx + 1]
        == "bv[width<=640][height<=480]+(ba[language^=ru]/ba)/b[width<=640][height<=480]"
    )
    s_idx = cmd.index("-S")
    assert cmd[s_idx + 1] == "vcodec:h264,acodec:aac"
    m_idx = cmd.index("--merge-output-format")
    assert cmd[m_idx + 1] == "mp4"
    p_idx = cmd.index("-P")
    assert cmd[p_idx + 1] == str(tmp_path)
    assert cmd[-1] == "https://youtu.be/abc"


def test_parse_progress_template_and_postprocess() -> None:
    state = DownloadState()

    dest = parse_ytdlp_line("[download] Destination: /tmp/Video [abc].f137.mp4", state)
    assert dest is not None
    assert dest.stream_started is True
    assert state.stream_index == 1

    prog = parse_ytdlp_line(
        "@@YT_DL@@|downloading| 42.5%| 3.20MiB/s|00:08|10.0MiB", state
    )
    assert prog is not None
    assert prog.stage == "downloading"
    assert prog.percent == pytest.approx(42.5)
    assert "42.5%" in (prog.status_text or "")
    assert "3.20MiB/s" in (prog.status_text or "")

    na_prog = parse_ytdlp_line("@@YT_DL@@|downloading|N/A|Unknown|N/A|2.1MiB", state)
    assert na_prog is not None
    assert na_prog.percent is None
    assert "2.1MiB" in (na_prog.status_text or "")

    pp = parse_ytdlp_line("@@YT_PP@@|started|Merger", state)
    assert pp is not None
    assert pp.stage == "merging"
    assert pp.percent is None

    final = parse_ytdlp_line("@@YT_FILE@@|/tmp/Video [abc].mp4", state)
    assert final is not None
    assert final.detected_file == "/tmp/Video [abc].mp4"
    assert state.final_file == "/tmp/Video [abc].mp4"


def test_parse_standard_ytdlp_lines_and_errors() -> None:
    state = DownloadState()

    std = parse_ytdlp_line(
        "[download]  75.0% of ~ 20.00MiB at  2.50MiB/s ETA 00:02", state
    )
    assert std is not None
    assert std.percent == pytest.approx(75.0)

    merger = parse_ytdlp_line(
        '[Merger] Merging formats into "C:\\Users\\Test\\Desktop\\YouTube\\My Video.mp4"',
        state,
    )
    assert merger is not None
    assert merger.stage == "merging"
    assert state.final_file == r"C:\Users\Test\Desktop\YouTube\My Video.mp4"

    err = parse_ytdlp_line("ERROR: [youtube] Video unavailable", state)
    assert err is not None
    assert err.log_level == "error"
    assert state.error_lines == ["ERROR: [youtube] Video unavailable"]

    ext = parse_ytdlp_line(
        "[ExtractAudio] Destination: C:\\Users\\Test\\Desktop\\YouTube\\Song.flac",
        state,
    )
    assert ext is not None
    assert ext.stage == "merging"
    assert state.final_file == r"C:\Users\Test\Desktop\YouTube\Song.flac"

    pp_ext = parse_ytdlp_line("@@YT_PP@@|started|ExtractAudio", state)
    assert pp_ext is not None
    assert "Конвертация аудио" in (pp_ext.status_text or "")


def test_parse_metadata_json_video_and_music() -> None:
    raw_video = (
        '{"title": "Demo [4K]", "channel": "TechChannel", "duration": 125,'
        '"webpage_url": "https://www.youtube.com/watch?v=123",'
        '"formats": ['
        '  {"vcodec": "avc1", "acodec": "none", "height": 1080},'
        '  {"vcodec": "none", "acodec": "mp4a", "language": "ru", "format_note": "Russian"},'
        '  {"vcodec": "none", "acodec": "mp4a", "language": "en", "format_note": "English original"}'
        "]}"
    )
    meta = parse_metadata_json(raw_video, url="https://youtu.be/123")
    assert meta is not None
    assert meta.title == "Demo [4K]"
    assert meta.duration_str == "02:05"
    assert meta.has_ru_audio is True
    assert meta.has_original_audio is True
    assert meta.max_height == 1080
    assert meta.is_music is False
    assert "RU озвучка: есть" in meta.summary_line
    assert [t.code for t in meta.available_audio_tracks] == ["original", "en", "ru"]
    assert meta.available_audio_tracks[1].is_original is True
    assert meta.formats_probed is True
    assert meta.available_video_qualities == ("360p", "640x480", "720p", "1080p", "max")
    assert meta.available_music_qualities == ("audio_mp3", "audio_flac", "audio_m4a", "audio_opus")

    # Audio-only track without video formats hides video presets and keeps music bitrates
    raw_audio_only = (
        '{"track": "Ambient", "artist": "Artist", "duration": 180,'
        '"webpage_url": "https://music.youtube.com/watch?v=amb",'
        '"formats": ['
        '  {"vcodec": "none", "acodec": "mp4a.40.2", "ext": "m4a", "abr": 128},'
        '  {"vcodec": "none", "acodec": "opus", "ext": "webm", "abr": 160}'
        "]}"
    )
    audio_meta = parse_metadata_json(raw_audio_only)
    assert audio_meta is not None
    assert audio_meta.formats_probed is True
    assert audio_meta.available_video_qualities == ()
    assert audio_meta.music_detail("audio_m4a") == "AAC 128k"
    assert audio_meta.music_detail("audio_opus") == "160k"

    raw_music = (
        '{"track": "Midnight City", "artist": "M83", "duration": 244,'
        '"webpage_url": "https://music.youtube.com/watch?v=m83", "formats": []}'
    )
    music_meta = parse_metadata_json(raw_music)
    assert music_meta is not None
    assert music_meta.is_music is True
    assert music_meta.title == "Midnight City"
    assert music_meta.channel == "M83"
    assert "♪ Midnight City (04:04)" in music_meta.summary_line

    assert parse_metadata_json("{bad json") is None


def test_downloader_runs_subprocess_and_parses_updates(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    final_line = f"@@YT_FILE@@|{tmp_path / 'Demo [id1].mp4'}"
    script = tmp_path / "fake_ytdlp.py"
    script.write_text(
        "print('[youtube] Extracting URL', flush=True)\n"
        "print('[download] Destination: Demo [id1].f137.mp4', flush=True)\n"
        "print('@@YT_DL@@|downloading| 50.0%| 5.0MiB/s|00:01|5.0MiB', flush=True)\n"
        "print('@@YT_PP@@|started|Merger', flush=True)\n"
        f"print({final_line!r}, flush=True)\n",
        encoding="utf-8",
    )

    monkeypatch.setattr(
        "yt_tui.downloader.build_ytdlp_command",
        lambda **kwargs: [sys.executable, str(script)],
    )

    async def _run() -> None:
        updates: list[DownloadUpdate] = []
        downloader = VideoDownloader()
        result = await downloader.download(
            yt_dlp_bin="yt-dlp",
            url="https://youtu.be/id1",
            quality=QUALITY_MAX,
            audio=AUDIO_ORIGINAL,
            output_dir=tmp_path,
            on_update=updates.append,
        )

        assert result.success is True
        assert result.display_filename == "Demo [id1].mp4"
        assert any(u.percent == pytest.approx(50.0) for u in updates)
        assert any(u.stage == "merging" for u in updates)

    asyncio.run(_run())


def test_downloader_staging_moves_parallel_formats_without_collision(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    script = tmp_path / "fake_stage.py"
    script.write_text(
        "import sys\n"
        "from pathlib import Path\n"
        "stage_dir = Path(sys.argv[1])\n"
        "out = stage_dir / 'Track [id].mp4'\n"
        "out.write_bytes(b'video-bytes')\n"
        "print(f'@@YT_FILE@@|{out}', flush=True)\n",
        encoding="utf-8",
    )

    monkeypatch.setattr(
        "yt_tui.downloader.build_ytdlp_command",
        lambda **kwargs: [sys.executable, str(script), str(kwargs["output_dir"])],
    )

    async def _run() -> None:
        d1 = VideoDownloader()
        d2 = VideoDownloader()
        r1, r2 = await asyncio.gather(
            d1.download(
                yt_dlp_bin="yt-dlp",
                url="https://youtu.be/id",
                quality=QUALITY_640X480,
                audio=AUDIO_ORIGINAL,
                output_dir=tmp_path,
                on_update=lambda _: None,
                format_suffix="640x480",
            ),
            d2.download(
                yt_dlp_bin="yt-dlp",
                url="https://youtu.be/id",
                quality=QUALITY_MAX,
                audio=AUDIO_ORIGINAL,
                output_dir=tmp_path,
                on_update=lambda _: None,
                format_suffix="max",
            ),
        )
        assert r1.success and r2.success
        assert r1.file_path == tmp_path / "Track [id] [640x480].mp4"
        assert r2.file_path == tmp_path / "Track [id] [max].mp4"
        assert r1.file_path.is_file() and r2.file_path.is_file()
        assert not [p for p in tmp_path.iterdir() if p.name.startswith(".yt_tui_stage_")]

    asyncio.run(_run())


def test_downloader_handles_nonzero_exit_and_cancel(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    fail_script = tmp_path / "fail_ytdlp.py"
    fail_script.write_text(
        "import sys\n"
        "print('ERROR: Network unreachable', file=sys.stderr, flush=True)\n"
        "sys.exit(1)\n",
        encoding="utf-8",
    )

    slow_script = tmp_path / "slow_ytdlp.py"
    slow_script.write_text(
        "import time\n"
        "print('[download] Destination: Slow.mp4', flush=True)\n"
        "time.sleep(10)\n",
        encoding="utf-8",
    )

    async def _run() -> None:
        monkeypatch.setattr(
            "yt_tui.downloader.build_ytdlp_command",
            lambda **kwargs: [sys.executable, str(fail_script)],
        )

        downloader = VideoDownloader()
        fail_res = await downloader.download(
            yt_dlp_bin="yt-dlp",
            url="https://youtu.be/bad",
            quality=QUALITY_MAX,
            audio=AUDIO_ORIGINAL,
            output_dir=tmp_path,
            on_update=lambda _: None,
        )
        assert fail_res.success is False
        assert "Network unreachable" in (fail_res.error_message or "")

        monkeypatch.setattr(
            "yt_tui.downloader.build_ytdlp_command",
            lambda **kwargs: [sys.executable, str(slow_script)],
        )

        task = asyncio.create_task(
            downloader.download(
                yt_dlp_bin="yt-dlp",
                url="https://youtu.be/slow",
                quality=QUALITY_MAX,
                audio=AUDIO_ORIGINAL,
                output_dir=tmp_path,
                on_update=lambda _: None,
            )
        )
        await asyncio.sleep(0.3)
        await downloader.cancel()
        cancel_res = await task
        assert cancel_res.success is False
        assert cancel_res.cancelled is True

    asyncio.run(_run())


def test_command_cookies_runtime_and_playlist_parsing(
    monkeypatch: pytest.MonkeyPatch, tmp_path: Path
) -> None:
    monkeypatch.setattr("yt_tui.downloader.find_js_runtime", lambda: ("deno", "C:/deno.exe"))
    cookies_txt = tmp_path / "cookies.txt"
    cookies_txt.write_text("# Netscape HTTP Cookie File\n", encoding="utf-8")

    cmd = build_ytdlp_command(
        yt_dlp_bin="yt-dlp",
        url="https://youtu.be/abc",
        quality=QUALITY_MAX,
        audio=AUDIO_ORIGINAL,
        output_dir=tmp_path,
        proxy_setting="http://127.0.0.1:8080",
        cookies_browser="chrome",
        cookies_file=str(cookies_txt),
    )
    assert cmd[cmd.index("--proxy") + 1] == "http://127.0.0.1:8080"
    assert cmd[cmd.index("--cookies") + 1] == str(cookies_txt)
    assert "--cookies-from-browser" not in cmd
    assert cmd[cmd.index("--js-runtimes") + 1] == "deno:C:/deno.exe"

    assert "cookies.txt" in friendly_error_hint("ERROR: Could not copy Chrome cookie database")
    assert "cookies.txt" in friendly_error_hint("Sign in to confirm you're not a bot")

    pl_json = (
        '{"title":"My Mix","entries":['
        '{"id":"v1","title":"First","duration":65,"channel":"Ch1"},'
        '{"id":"v2","title":"[Private video]"},'
        '{"id":"v3","title":"Second","url":"https://www.youtube.com/watch?v=v3","duration_string":"02:10"}'
        ']}'
    )
    parsed = parse_playlist_json(pl_json)
    assert parsed is not None
    pl_title, entries = parsed
    assert pl_title == "My Mix"
    assert len(entries) == 2
    assert entries[0].url == "https://www.youtube.com/watch?v=v1"
    assert entries[0].duration_str == "01:05"
    assert entries[1].duration_str == "02:10"


def test_windows_stderr_decoding_and_short_probe_errors() -> None:
    raw_win = b"ERROR: [youtube] dgKRqagdjOU: Sign in to confirm you\x92re not a bot."
    decoded = _decode_subprocess_bytes(raw_win)
    assert "\ufffd" not in decoded
    assert "you\u2019re not a bot" in decoded
    assert _decode_subprocess_bytes("Тест UTF-8".encode("utf-8")) == "Тест UTF-8"

    short_bot = format_probe_error_short(
        f"{decoded} See https://github.com/yt-dlp/yt-dlp/wiki/FAQ#cookies | Подсказка: укажите cookies.txt"
    )
    assert "cookies.txt" in short_bot
    assert "https://" not in short_bot

    short_dpapi = format_probe_error_short("ERROR: Could not copy Chrome cookie database")
    assert "Firefox" in short_dpapi and "cookies.txt" in short_dpapi

    short_tls = format_probe_error_short("SSLError [SSL: INVALID_SESSION_ID]")
    assert "VPN" in short_tls
