# Mister Download Manager for Android (`MDM Mobile`)

Native Kotlin + Jetpack Compose Android download manager powered directly by Mister Download Manager's Rust core (`mdm-engine` + `mdm-tools::pieces`) with embedded `yt-dlp` and `FFmpeg`.

## Features

1. **Built-in Video Sniffer Browser (PC Floating-Button Behavior)**
   - Automatically detects playing videos (`.m3u8` HLS playlists, `.mpd` DASH manifests, `.mp4`/`.webm` direct streams, and YouTube/TikTok/Vimeo/Dailymotion/Instagram/X watch pages) via WebView network interception and JavaScript `<video>`/`fetch`/`XHR` hooks.
   - Displays a floating **Download Video** pill when media is detected (with optional auto-popup on play).
   - Built-in ad-domain blocker and Mobile/Desktop mode toggle.

2. **One-Tap System Share Sheet (`Share -> Download with MDM`)**
   - Share any video link from the official YouTube, TikTok, Instagram, Reddit, X, or Chrome app.
   - Opens a transparent quality picker right over your current app so you pick a resolution (`2160p`, `1080p`, `720p`, `480p`, or `Audio MP3/M4A`), start downloading in the background, and keep watching.

3. **Real Rust Multi-Connection Engine (`libmdm_android.so`)**
   - Direct files and streams run on [`crates/engine`](../crates/engine) with 1–32 parallel HTTP connections, dynamic segment splitting, real-time multi-segment progress bars, global speed limiting, and `.mdmstate` pause/resume.
   - HLS streams are parsed in pure Rust ([`crates/android-bridge/src/hls.rs`](../crates/android-bridge/src/hls.rs)), downloaded concurrently with AES-128 decryption via `mdm-tools::pieces`, and losslessly remuxed to fast-start `.mp4` using bundled FFmpeg.
   - Finished files are published directly to Android's public `Downloads/MDM/` folder via `MediaStore`.

## Build From Source

### 1. Build the Rust Native Libraries (`arm64-v8a` & `x86_64`)

```bash
rustup target add aarch64-linux-android x86_64-linux-android
./android/build-rust.sh
```

This compiles [`crates/android-bridge`](../crates/android-bridge) into stripped `libmdm_android.so` binaries inside `android/app/src/main/jniLibs/<abi>/`.

### 2. Build the Android APK

```bash
cd android
./gradlew :app:assembleDebug
```

The installable APK is written to:
`android/app/build/outputs/apk/debug/app-debug.apk`
