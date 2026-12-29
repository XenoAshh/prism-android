# Prism — Video Saver · Song Finder (Android)

Native **Kotlin + Jetpack Compose** Android app with a smooth **Liquid Glass Bento** UI (Blue, Yellow & Total Black themes).

## Features
- **Instant Share-Sheet Bottom Popup** (`ShareActivity`): Share any link from YouTube, Instagram, TikTok, X, Facebook, Reddit, or Chrome → sleek translucent bottom sheet slides up with **Music** (`Fast M4A` / `Classic MP3`) & **Video** (`360p` / `720p` / `More formats` up to `4K MP4`).
- **Universal On-Device Downloader** (`yt-dlp` + `ffmpeg`): Supports 1,000+ websites with zero server cost, automatic stream-copy/remuxing, and OkHttp fallback.
- **Anti-Heating / Thermal Optimization**:
  - Prefers stream copy (`--remux-video mp4` & native M4A/Opus) instead of heavy CPU re-encoding.
  - Caps `ffmpeg` threads in **Cool-Down thermal mode**.
  - Sequential download queue + automatic scratch cleanup.
  - `arm64-v8a`-only native packaging for a lighter, cooler APK.
- **YouTube Background Music ID (Zero API Keys)**:
  - **NewPipeExtractor v0.27.1 + DoH (`1.1.1.1` / `8.8.8.8`)** audio fetcher to bypass DNS & `403` blocks.
  - Hardware-accelerated **`MediaExtractor` + `MediaCodec`** decoder (`NativeAudioDecoder`) with fixed `libffmpeg.so` HLS fallback.
  - **`L − R` Mid/Side vocal cancellation** + 180 Hz rumble filter + `tanh` RMS normalization for finding background songs under commentary & game SFX.
  - **Shazam constellation fingerprinting** (`ShazamSignature.kt`, GPL-3.0 SongRec port) with live streaming results and iTunes / Deezer HD album covers.
  - **Full `start–end` timeline pills** (`00:29–01:27`) that jump straight to the exact start second (`https://youtu.be/<id>?t=<sec>`), plus full-video song deduplication.
- **Smart Music App Launcher**: Supports **Echo Music**, **YouTube Morphe**, and auto-launches your installed Spotify alternative.
- **Storage Vault Cleaner** (Settings → **Phone clean**): Original Liquid Glass Bento cleaner for app cache, thumbnails, `.part`/`.ytdl`/`.tmp` leftovers, Music ID scratch audio, and optional large files.

## Download
Grab the latest APK and open-source archive from the [**Releases**](https://github.com/XenoAshh/prism-android/releases/latest) page:
- `Prism-v*-arm64.apk` — Installable Android APK (`arm64-v8a`, Android 8.0+)
- `Prism-v*-source.zip` — Complete open-source archive

## Build APK
Open the cloned `prism-android` folder in Android Studio or run:
```bash
gradle assembleRelease
```
Output APK: `app/build/outputs/apk/release/app-release.apk` (also built automatically via `.github/workflows/build-apk.yml`).

> Install by sideloading the APK on Android 8.0+ (arm64). Respect copyright and platform Terms of Service.
