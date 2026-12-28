# SoundID — Lightweight Video Downloader & Music ID (Android)

Native **Kotlin + Jetpack Compose** Android app featuring:
- **Instant Share-Sheet Bottom Popup** (`ShareActivity`): Share any link from YouTube, Instagram, TikTok, X, Facebook, Reddit, or Chrome → sleek dark bottom sheet slides up over the app with **Music** (`Fast M4A` / `Classic MP3`) & **Video** (`360p` / `720p` / `More formats` up to `4K MP4`).
- **On-device `yt-dlp` + `ffmpeg`** (`youtubedl-android`): Supports 1,000+ websites with zero server cost and far fewer IP blocks.
- **Anti-Heating / Thermal Optimization**:
  - Uses stream copy (`--remux-video mp4` & native M4A/Opus) instead of heavy CPU re-encoding whenever possible.
  - Caps `ffmpeg` CPU threads (`-threads 2`) in **Cool-Down thermal mode**.
  - Sequential download queue (`1` active download by default) + automatic temp scratch deletion.
  - `arm64-v8a`-only native library packaging for a lighter APK.
- **Common Seal / YTDLnis Features**: Embed cover art & tags, embed subtitles, playlist toggle, incognito mode, background foreground-service downloads with cancel notification, MediaStore indexing, and one-tap **Update `yt-dlp`**.
- **Music ID Tab (YouTube & Instagram ONLY)**: Validates links strictly to YouTube & Instagram, parses YouTube description tracklists for free, and supports **ACRCloud** / **AudD** API keys (in Settings) to fingerprint background songs with timestamps and streaming links.
- **Real Junk Cleaner** (Settings → **Phone clean**): Yellow pill badge displaying real scannable size + coral-red expandable screen to delete app cache, thumbnails, `.part`/`.ytdl`/`.tmp` leftovers, music-ID scratch audio, and optional large files (`>50 MB` in `Download/SoundID`).

## Build APK
Open `/home/antigravity/soundid-android` in Android Studio or run:
```bash
gradle assembleRelease
```
Output APK: `app/build/outputs/apk/release/app-release.apk` (also automated via `.github/workflows/build-apk.yml`).

> Install by sideloading the APK on Android 8.0+ (arm64). Remember to respect copyright and platform Terms of Service.
