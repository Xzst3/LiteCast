<div align="center">

<img src="fastlane/metadata/android/en-US/images/icon.png" width="88" alt="LiteCast icon">

# LiteCast · Android 4.x Edition

**AirPlay and DLNA for older TVs. Free, ad-free, and no account required.**

[Download 1.0.0 APK (ARMv7)](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.0.0/LiteCast-Legacy-1.0.0-armv7.apk) · [Release notes and checksum](https://github.com/Xzst3/LiteCast/releases/tag/legacy-v1.0.0) · [Android 4.x source](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy) · [中文说明](README.md)

</div>

We adapted [LiteCast 0.3.7](https://github.com/Jaqennn/LiteCast) for a **Letv X3-43 running Android 4.3**. This edition lowers the minimum Android version from 5.0 to **4.1 (API 16)** and rebuilds the TV home screen and player with native Android views.

The APK requires **32-bit ARMv7 app support** (`armeabi-v7a`). Android 4.1 and 4.2 still need device testing. Android 4.0, x86 and 64-bit-only devices are unsupported.

## What worked on the Letv X3-43

**For Bilibili videos, use the TV button in the player.** The TV then plays the stream directly over DLNA. For photos, the iPhone home screen or a live walkthrough, use Screen Mirroring in Control Center.

| Use case | Observed on Android 4.3 |
| --- | --- |
| Startup | The screen stayed black for a while on first launch, then the home screen appeared. The next launch was much faster. |
| iPhone home screen | Connected successfully. Navigation and screen updates looked normal. |
| Mirroring Bilibili video | Earlier builds froze and produced choppy audio. In `legacy.4`, playback continued and audio sounded normal. Landscape video still dropped frames at both 1080p60 and 1080p30 settings. |
| Bilibili's TV button | Both sessions used DLNA and received a 1280 × 720 stream. Playback was smoother than mirroring. Other sources may offer different resolutions. |

These observations come from device reports and logs for `legacy.4` and earlier builds. **The new frame pacing and software rendering changes in 1.0.0 still need verification on this TV.**

## Changes for Android 4.x

- **Mirroring requests 1080p60 by default.** Choose 720p, 1080p, 1440p or 2160p at 30 or 60 fps under 画质. Actual frame rates depend on the sender, network and TV.
- **Landscape smoothing** spaces out bursts of frames using video timestamps during hardware decoding. Turn off 平滑横屏镜像 under 设置 if you prefer lower latency.
- **FFmpeg software decoding** can take over if the system decoder stops producing frames. Enable 镜像优先软件解码 under 设置 to try software decoding first, up to 1080p.
- **Live playback details** show the decoder, resolution and frame rate sent to the display surface. Press OK or Up on the remote while mirroring.
- **Audio buffering** uses a 120 ms target to reduce interruptions on older devices.
- **Local diagnostics** record startup, decoding, frame timing and crashes. You can export a report or clear logs and cached lyrics separately.

## Install and cast

1. Copy the [APK](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.0.0/LiteCast-Legacy-1.0.0-armv7.apk) to a USB drive and open it in the TV's file manager. You can install over this fork's `legacy.2` through `legacy.4` builds and keep your settings.
2. Connect the TV and phone to the same local network. Open **轻投 · 兼容版** on the TV.
3. Choose **轻投** in your video app's cast menu or in iPhone Screen Mirroring. AirPlay video and music are also supported, including album art, track titles and the current lyric line.

<details>
<summary>How to capture a mirroring problem</summary>

Press Menu on the remote when the problem occurs. End mirroring and select 日志与缓存 → 生成报告. The report stays on the TV until you choose to share it.

Look for `litecast_report.txt` in the directory shown in the app, usually `/sdcard/Android/data/io.github.litecast.legacy/files/logs/`.

</details>

## Interface preview

These screenshots come from the original LiteCast app. The Android 4.x edition has different menus, playback controls and lyrics layout. Video quality shown here is illustrative.

| Home | Video | Music and lyrics |
| --- | --- | --- |
| ![Original home screen](docs/screenshots/home.png) | ![Original video controls](docs/screenshots/en-player-video.png) | ![Original music player](docs/screenshots/player-music-lyrics.png) |

---

The standalone Android 4.x project and build instructions are in [`legacy/` on the `compat/android-4x` branch](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy). The `main` branch retains the original app code.

[Changelog](https://github.com/Xzst3/LiteCast/blob/compat/android-4x/CHANGELOG.md) · [Upstream Jaqennn/LiteCast](https://github.com/Jaqennn/LiteCast) · [GPL-3.0](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
