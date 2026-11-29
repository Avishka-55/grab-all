<div align="center">

<img src="icon/play_store_icon_512.png" alt="ZapTune app icon" width="128" />

<img src="./screenshots/hero-banner.svg" alt="ZapTune — Fast Android Media Downloader, Ad-Free YouTube and Music Player" width="100%" />

<br/><br/>

[![Latest Release](https://img.shields.io/github/v/release/Avishka-55/zaptune?style=for-the-badge&color=FF6B00&labelColor=141625&logo=android&logoColor=white)](https://github.com/Avishka-55/zaptune/releases/latest)
[![Supported Sites](https://img.shields.io/badge/Supported_Sites-1750%2B-A855F7?style=for-the-badge&labelColor=141625)](#supported-platforms)
<a href="https://github.com/Avishka-55/zaptune/actions/workflows/android.yml"><img src="https://github.com/Avishka-55/zaptune/actions/workflows/android.yml/badge.svg" height="28" alt="Android CI" /></a>
[![Android 5.0–16](https://img.shields.io/badge/Android-5.0%20%E2%80%93%2016%20(API%2021%2B)-22C55E?style=for-the-badge&labelColor=141625&logo=android&logoColor=white)](#download--install)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-FF2E93?style=for-the-badge&labelColor=141625)](LICENSE)

<br/>

**Download videos, reels, audio, and playlists from 1,750+ websites on Android — paired with an ad-free YouTube client, offline Music Player with live synced lyrics, and WhatsApp Status saver.**  
*100% on-device · Zero ads · Zero servers · Zero tracking · Works on 32-bit ARMv7 & 64-bit ARM64*

<br/>

<a href="https://github.com/Avishka-55/zaptune/releases/latest">
  <img src="https://img.shields.io/badge/%E2%AC%87%EF%B8%8F%20Download%20Latest%20APK-FF6B00?style=for-the-badge&logo=android&logoColor=white" height="40" alt="Download Latest APK"/>
</a>

</div>

---

## ✨ App Preview

<div align="center">
<table>
  <tr>
    <td align="center" width="20%">
      <img src="screenshots/01-home-grab.jpg" width="190" alt="Home & Quick Grab Sites" /><br/>
      <sub><b>Quick Grab & Sites</b></sub>
    </td>
    <td align="center" width="20%">
      <img src="screenshots/02-youtube-feed.jpg" width="190" alt="Ad-Free YouTube For You Feed" /><br/>
      <sub><b>Ad-Free YouTube Feed</b></sub>
    </td>
    <td align="center" width="20%">
      <img src="screenshots/03-downloads.jpg" width="190" alt="Parallel Downloads Manager" /><br/>
      <sub><b>Parallel Downloads</b></sub>
    </td>
    <td align="center" width="20%">
      <img src="screenshots/04-music-player.jpg" width="190" alt="Dynamic-Color Music Player" /><br/>
      <sub><b>Dynamic Music Player</b></sub>
    </td>
    <td align="center" width="20%">
      <img src="screenshots/05-live-lyrics.jpg" width="190" alt="Live Synced Lyrics" /><br/>
      <sub><b>Live Synced Lyrics</b></sub>
    </td>
  </tr>
</table>
</div>

---

<a id="supported-platforms"></a>

## 🌐 Supported Platforms (1,750+ Sites)

Paste any link, share directly from another app (**Share → ZapTune**), or browse inside ZapTune's built-in Quick Sites browser — downloads are automatically organized into per-platform folders under `Downloads/ZapTune/` (created only when you download from that platform).

<div align="center">

| Platform | What You Can Grab | Saved Folder |
| :--- | :--- | :--- |
| **YouTube & YT Music** | Videos (up to 4K/H.264 MP4), Shorts, Audio (Fast M4A / MP3), Full or Selected Playlists | `YouTube/Video/`, `YouTube/Audio/`, `YouTube/<Playlist>/` |
| **TikTok** | Short videos & audio | `TikTok/` |
| **Instagram** | Reels, videos, posts & audio | `Instagram/` |
| **Facebook** | Public videos, Reels & Watch clips | `Facebook/` |
| **X (Twitter)** | Videos, GIFs & Spaces audio | `X/` |
| **Reddit** | Videos with merged audio (`v.redd.it`) | `Reddit/` |
| **SoundCloud** | Tracks, sets & playlists | `SoundCloud/` |
| **Twitch · Vimeo · Dailymotion** | VODs, clips & HD videos | `Twitch/`, `Vimeo/`, `Dailymotion/` |
| **Pinterest · Threads · Snapchat** | Pins, reels & clips | `Pinterest/`, `Threads/`, `Snapchat/` |
| **WhatsApp Status** | Built-in 60fps viewer & 1-tap photo/video saver | `WhatsApp Status/` |
| **+ 1,740 More Sites** | Any site supported by the bundled self-updating **`yt-dlp`** engine (1,755 extractors) | `Other/` |

</div>

---

## 🚀 Key Features

<table>
<tr>
<td width="50%" valign="top">

### ⚡ Multi-Site & High-Speed Download Engine
- **1,750+ Websites Built In:** Bundled **CPython 3.13 + `yt-dlp` + QuickJS + FFmpeg** runs 100% locally on your phone for TikTok, Instagram, Facebook, X, Reddit, SoundCloud, Vimeo, Twitch, YouTube, and 1,740+ other sites.
- **Unthrottled Multi-Connection Chunking:** Native Kotlin accelerator uses `&range=start-end` (`1–2 MB` chunks) across parallel connections plus `-N 6` fragmented downloads for full Wi-Fi speed.
- **Parallel Playlist Pipeline:** Downloads multiple tracks simultaneously (`Auto / 1–6` configurable in Settings) while encoding/muxing in a separate pool so Wi-Fi never stalls.
- **Fast M4A (Default) & Universal MP3:** Zero-transcode `ffmpeg -c:a copy` M4A saves audio ~10× faster with original AAC quality + embedded cover art & tags; switch to **MP3** anytime in Settings.
- **Interactive Playlist Item Picker:** Filter, search, and hand-pick exact songs or videos from any playlist before downloading.
- **Pause, Resume & Screen-Off Persistence:** Partial `.part` resume, `WakeLock` + `WifiLock`, Android Share Sheet integration, and resilient network-blip recovery.

</td>
<td width="50%" valign="top">

### 📺 Ad-Free YouTube & Background Audio
- **Native InnerTube Client:** Zero WebView overhead, 100% ad-free feeds, search autocomplete, Trending, Music, and Playlists.
- **Private On-Device "For You" Feed:** Builds recommendations locally from your watch history, bookmarks, and searches — never uploaded to any server.
- **Background Audio & PiP:** True screen-off audio-only mode (stops downloading video frames when locked), Picture-in-Picture, playback speed, quality selector, and closed captions.
- **SponsorBlock Integration:** Automatically skips in-video sponsors and intros.
- **Watch or Listen from Any Pasted Link:** Paste any YouTube video or playlist URL on the home screen to **▶ Watch Playlist**, **☑ Select Items**, **▶ Watch Video**, or **🎧 Listen Audio** in one tap.

</td>
</tr>
<tr>
<td width="50%" valign="top">

### 🎵 Offline Music Player & Synced Lyrics
- **20+ Audio Formats:** Powered by **Media3 ExoPlayer** (with automatic `MediaPlayer` fallback for MIDI/OEM codecs): `MP3`, `M4A`, `M4B`, `AAC`, `FLAC`, `WAV`, `AIFF`, `ALAC`, `OGG`, `OPUS`, `WEBA`, `MKA`, `WMA`, `AMR`, `3GA`, `AC3`, `EAC3`, `MIDI`.
- **Dynamic Album-Art Theming:** Extracts dominant colors from embedded cover art with an animated audio waveform.
- **Live Synced Lyrics:** Real-time scrolling lyrics via LRCLIB with `-½s` / `+½s` sync adjustment and tap-to-seek.
- **Folders, Custom Playlists, Sort & Fast Scroller:** Internal + SD card scanning, smart recording-folder filtering, system equalizer link, Bluetooth/headset `MediaSession` controls, and **System Default Audio Player** support.
- **Local ↔ YouTube Bridge:** Tap **`📺 Watch on YouTube ↗`** on any local song (long-press for instant playback).

</td>
<td width="50%" valign="top">

### 📁 Clean Storage, WhatsApp Status & Self-Updater
- **Smart On-Demand Platform Folders:** Saves cleanly into `Downloads/ZapTune/` — creating subfolders only when you download from that platform:
  - `YouTube/Audio/`, `YouTube/Video/`, `YouTube/<Playlist Title>/`
  - `TikTok/`, `Instagram/`, `Facebook/`, `X/`, `Reddit/`, `SoundCloud/`, `WhatsApp Status/`, `Other/`
- **WhatsApp Status Viewer & Saver:** Smooth 60fps Images & Videos tabs with full-screen in-app preview before saving.
- **Your existing files stay put:** new downloads land in `Downloads/ZapTune/`; files you downloaded before stay in `Downloads/GrabAll/` and the Music tab still finds them there.
- **In-App `yt-dlp` Self-Updater:** Update `yt-dlp` directly from GitHub (Stable or Nightly) inside Settings whenever YouTube changes — no APK reinstall required.
- **Optional On-Device Cookies:** Import `cookies.txt` locally for private or age-restricted videos; cookies never leave your phone.

</td>
</tr>
</table>

---

## 📥 Download & Install

ZapTune is distributed directly via GitHub Releases (not on Google Play).

1. Open the **[Latest Release](https://github.com/Avishka-55/zaptune/releases/latest)** page.
2. Download `ZapTune-vX.Y.Z.apk` (universal signed APK for both **ARM64** & **ARMv7 32-bit**).
3. Install the APK on your Android device *(allow "Install unknown apps" for your browser or file manager if prompted)*.

| Requirement | Details |
| :--- | :--- |
| **Android Version** | Android 5.0 (API 21) through Android 16 |
| **Architectures** | `arm64-v8a` (64-bit) & `armeabi-v7a` (32-bit) universal APK |
| **Account / Server** | None — 100% local on-device execution |

---

## 🏗️ Architecture

```mermaid
flowchart LR
    UI["ZapTune UI<br/>Grab · YouTube · Music · Status"] --> T1["Tier 1: Fast Native Kotlin Engine<br/>InnerTube API + Multi-Range OkHttp"]
    UI --> T2["Tier 2: Bundled yt-dlp Engine<br/>CPython 3.13 + yt-dlp + QuickJS"]
    T1 -->|"Restricted / Other Sites"| T2
    T1 --> PIPE["Decoupled Convert Pool<br/>Bundled FFmpeg (M4A copy / LAME MP3 / MP4 mux)"]
    T2 --> PIPE
    PIPE --> MS["MediaStore Publisher<br/>Downloads/ZapTune/&lt;Platform&gt;/"]
    MS --> PLAY["Media3 ExoPlayer + Lyrics + MediaSession"]
```

---

## 🛠️ Building from Source

### Prerequisites
- **JDK 17**
- **Gradle 8.9**
- **Android SDK** (`compileSdk 34`, `build-tools 34.0.0`, `minSdk 21`)

### Local Debug Build
```bash
git clone https://github.com/Avishka-55/zaptune.git
cd zaptune
gradle :app:assembleDebug
# Output: app/build/outputs/apk/debug/app-debug.apk
```

### CI / Release Signing
GitHub Actions ([`.github/workflows/android.yml`](.github/workflows/android.yml)) builds automatically:
- **Push / PR to `main`** → compiles debug APK to verify the build.
- **Tag `v*` (e.g., `v1.1.8`)** → builds signed release APK and publishes a GitHub Release.

Release APKs are signed only when these repository secrets are configured in **Settings → Secrets and variables → Actions**:
- `KEYSTORE_BASE64` — base64-encoded release `.jks` keystore
- `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`

Without those secrets, `assembleRelease` still succeeds and outputs an unsigned APK. Never commit keystores or passwords — `.gitignore` excludes `*.jks`, `*.keystore`, `keystore.properties`, and `local.properties`.

---

## 🙏 Open-Source Credits

ZapTune stands on the shoulders of great open-source projects:

- **[yt-dlp](https://github.com/yt-dlp/yt-dlp)** (Unlicense) — multi-site extraction engine & self-update target
- **[FFmpeg](https://ffmpeg.org/)** (LGPLv2.1+ / GPLv3) & **[LAME](https://lame.sourceforge.io/)** (LGPL) — audio/video muxing, cover-art embedding, and MP3/M4A processing
- **[CPython](https://www.python.org/)** (PSF License) — embedded Python 3.13 runtime for ARMv7 & ARM64
- **[QuickJS](https://bellard.org/quickjs/)** (MIT) — lightweight JS challenge solver for `yt-dlp`
- **[AndroidX Media3](https://github.com/androidx/media)** & **[OkHttp](https://square.github.io/okhttp/)** (Apache-2.0) — high-performance playback & HTTP networking
- **[SponsorBlock](https://sponsor.ajay.app/)** & **[LRCLIB](https://lrclib.net/)** — community sponsor segments & synced lyrics

---

## 📄 License

This project is licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see the [LICENSE](LICENSE) file for details.

> **Disclaimer:** ZapTune is intended for personal, non-commercial use with content you have the right to download or access. Users are solely responsible for complying with applicable laws and platform terms of service.
