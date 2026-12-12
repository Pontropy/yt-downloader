<div align="center">

<img src="assets/icon.png" alt="YT Downloader Logo" width="100" style="margin-bottom: 12px;" />

# YT Downloader

### Fast, privacy-first YouTube & Multi-Source Music downloader, artist explorer, and offline media player for Windows and Android.

[![Latest Release](https://img.shields.io/github/v/release/Pontropy/yt-downloader?style=for-the-badge&logo=github&color=10B981&labelColor=18181b)](https://github.com/Pontropy/yt-downloader/releases/latest)
[![Android](https://img.shields.io/badge/Android-v0.7.0-0ea5e9?style=for-the-badge&logo=android&logoColor=white&labelColor=18181b)](https://github.com/Pontropy/yt-downloader/releases/latest)
[![Windows](https://img.shields.io/badge/Windows-v1.3.0%20Rust-f97316?style=for-the-badge&logo=rust&logoColor=white&labelColor=18181b)](https://github.com/Pontropy/yt-downloader/releases/latest)
[![License](https://img.shields.io/badge/License-MIT-22c55e?style=for-the-badge&color=22c55e&labelColor=18181b)](LICENSE)

<br/>

[📥 **Download Latest Release (APK & EXE)**](https://github.com/Pontropy/yt-downloader/releases/latest) • [📄 **Releases**](https://github.com/Pontropy/yt-downloader/releases)

<br/>

</div>

---

## ✨ Overview

**YT Downloader** is an open-source, zero-server video & music downloader, artist discovery client, and offline/online media studio built around the signature **Nothing OS** AMOLED black & crimson palette.

Designed with a **Local-First / Privacy-First** architecture, all probing, search, artist browsing, source verification, audio tagging, SponsorBlock processing, and downloading run directly on your device using clean native toolchains — **Kotlin + Jetpack Compose + Media3** (`android/`) and **Rust + Tauri v2 + WebView2** (`desktop/`). No external backend servers, no ads, and no telemetry.

---

## 🚀 Key Features

- 🔀 **Dedicated Video & Music Workspaces**:
  - Instant one-tap switch between **Video (YouTube)** and **Music (YouTube Music, SoundCloud, Spotify)**.
  - Separate download destinations, smart format defaults (**`Max MP4`** for video with hardware `VP9`/`H.264` priority & `mp4` remuxing; **`MP3`**, `FLAC`, `M4A`, `OPUS` with embedded cover art & tags for music), and single-stream safe queue orchestration (`max_concurrent = 1` by default).
- 🎤 **Rich Artist Cards, Discography Stats & Album Profiles**:
  - Clean unified music search filters (`All` · `Tracks` · `Artists` · `Albums`) with top **Artist Header Cards** showing monthly listeners, subscribers, and **Deezer** fan stats.
  - Full **Artist Profile** pages featuring **Popular**, **Latest Releases**, and **Albums** tabs, plus clickable album/EP tracklists with batch **Play All** and **Download Album** actions.
- 🛡️ **Pre-Download Cross-Platform Source Verifier & SoundCloud DRM Filter**:
  - Before downloading any track, inspect real verified matches side-by-side across **YouTube Music** and **SoundCloud**, audition streams inline with `▶`, and optionally apply clean catalog artwork/ID3 metadata (strictly matched by title, artist, and duration).
  - Automatic filtering of `BLOCK`, snipped, and `cbc-encrypted-hls` / `ctr-encrypted-hls` **SoundCloud DRM** tracks so unplayable broken links never clutter your results.
- ▶️ **Instant Online 1080p60 Preview Player & Video Gestures**:
  - Stream videos online up to **1080p 60fps** directly via synchronized DASH streams (`MergingMediaSource` on Android, local HTTP Range proxy on Windows) before deciding to download.
  - Double-tap seek (`±10s`), brightness/volume swipe HUDs, playback speed control, live `.srt` subtitles, Picture-in-Picture, and Sleep Timer.
- ✂️ **SponsorBlock & Subtitle Automation**:
  - Built-in `--sponsorblock-remove sponsor` enabled by default **only for Video downloads** (never mutating music audio), alongside automatic `.srt` (`RU`/`EN`) subtitle support.
- 🔔 **Channel Subscriptions & Background Feed**:
  - Subscribe to YouTube creators from channel profiles, view chronological subscription feeds, and schedule background upload checks (`WorkManager` on Android, background Tokio scheduler on Windows).
- 🎚️ **Offline Library, Playlists & 10-Band Equalizer**:
  - Built-in offline audio/video library with favorites, custom playlists, ID3 metadata editor, and a **Multi-Band Equalizer** (Media3 EQ on Android; 10-band Web Audio API Biquad filter chain on Windows).
- 🎤 **Synced Karaoke Lyrics (`.lrc` via LRCLIB)**:
  - Automatic `.lrc` sidecar fetching alongside music downloads, plus real-time line highlighting, auto-scroll, and click-to-seek in both Desktop and Android players.
- 🕘 **Download History & Anti-Duplicate Protection**:
  - Cross-platform canonical URL normalization (`YouTube`, `YT Music`, `Spotify`, `SoundCloud`), persistent searchable download history, automatic duplicate skipping (with one-tap *Retry* override), and History management.
- 📱 **Bidirectional PC ↔ Android Wi-Fi Sync (QR / PIN) & Portable Profile Sync**:
  - Share or pull downloaded tracks, embedded/sidecar cover art, synced `.lrc` lyrics, timestamps/bookmarks, playlists, favorites, subscriptions, and history directly over local Wi-Fi using an authenticated QR/PIN HTTP transfer server (selective sync, saved peers, and automatic metadata backfill).
- 🌊 **Поток *(Beta)* — Personalized Endless Radio Stream**:
  - One-tap mood & flavor wave (**Поток**) powered by curated YouTube Music seed discovery, smart studio-version scoring (filtering karaoke/cover noise), queue append, and live equalizer presets (including custom user presets on Desktop & Android).
- 🖥️ **Desktop Tray, Smart Folders, Android Auto, Widget & OTA Self-Updater**:
  - Smart Artist/Album music reorganization, Home Screen playback widget, Android Auto `MediaLibraryService`, full Windows SMTC hardware media key & lock-screen metadata integration, minimize-to-tray, and in-app GitHub Releases OTA updater.

---

## 📸 Screenshots (Mobile Preview)

<div align="center">

<img src="assets/screenshots/home.png" width="210" alt="Download Workspace" />
&nbsp;&nbsp;
<img src="assets/screenshots/search.png" width="210" alt="Search & Artist Card" />
&nbsp;&nbsp;
<img src="assets/screenshots/profile.png" width="210" alt="Artist / Channel Profile" />
&nbsp;&nbsp;
<img src="assets/screenshots/settings.png" width="210" alt="Settings" />

</div>

---

## 📦 Download & Installation

Pre-built standalone binaries are available on the unified **[Releases](https://github.com/Pontropy/yt-downloader/releases/latest)** page:

| Platform | Version | Package | Notes | Download |
| :--- | :--- | :--- | :--- | :--- |
| **Android (8.0+)** | `v0.7.0` | `YT-Downloader.apk` | Universal APK (`arm64-v8a` / `armeabi-v7a` / `x86_64`) with embedded `yt-dlp`, `ffmpeg`, Android Auto & Поток (Beta) | [**Download APK**](https://github.com/Pontropy/yt-downloader/releases/latest) |
| **Windows (10/11 x64)** | `v1.3.0` | `YT.Downloader.exe` | Single portable Rust/Tauri executable with bundled `yt-dlp`, `ffmpeg`, `ffprobe`, `QuickJS` & Поток (Beta) | [**Download EXE**](https://github.com/Pontropy/yt-downloader/releases/latest) |

> [!NOTE]
> - **Android**: Allow *"Install unknown apps"* when installing the APK manually.
> - **Windows**: Double-click `YT.Downloader.exe` — zero installation wizard or Python setup required. Optional Netscape `cookies.txt` or Firefox cookie import can be configured in **Settings → General** if YouTube requests bot verification.

---

## 📄 License

This project is licensed under the **MIT License** — see [LICENSE](LICENSE) for details.

<div align="center">
<sub>Crafted with ❤️ by <a href="https://github.com/Pontropy">Pontropy</a>.</sub>
</div>
