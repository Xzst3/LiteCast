<div align="center">

<img src="fastlane/metadata/android/en-US/images/icon.png" width="88" alt="LiteCast icon">

# LiteCast · Android 4.x Edition

**AirPlay and DLNA for older TVs. Free, ad-free, and no account required.**

[Download 1.1 APK (ARMv7)](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.1/LiteCast-Legacy-1.1-armv7.apk) · [Release notes and checksum](https://github.com/Xzst3/LiteCast/releases/tag/legacy-v1.1) · [Android 4.x source](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy) · [中文说明](README.md)

</div>

This edition adapts [LiteCast](https://github.com/Jaqennn/LiteCast) for older TVs and set-top boxes. It requires **Android 4.1 (API 16) or later** and **32-bit ARMv7 app support**. Android 4.0, x86 and 64-bit-only devices are unsupported.

## Letv X3-43 running Android 4.3

**For Bilibili videos, use the TV button in the player.** The TV plays the stream directly over DLNA. To show your iPhone home screen or walk someone through an app, use Screen Mirroring in Control Center.

| Use case | What we observed |
| --- | --- |
| Startup | The screen stayed black for a while on first launch. The home screen appeared much faster the next time. |
| iPhone home screen | The TV connected and followed navigation normally. |
| Mirroring Bilibili video | Hardware playback stuttered at both 1080p30 and 1080p60. With software decoding, video lagged behind audio. |
| Bilibili's TV button | Both sessions received a 720p stream and played more smoothly than mirroring. Other sources may offer different resolutions. |

These observations are from earlier versions. The changes to frame pacing in 1.1 have yet to be verified on this TV. We have no device reports for Android 4.1 or 4.2 yet.

## Changes for older TVs

- **Mirroring requests 1080p60 by default.** Choose 720p, 1080p, 1440p or 2160p at 30 or 60 fps under 画质. Actual frame rates depend on the sender, network and TV.
- **Landscape smoothing** adjusts buffering to space out frames that arrive in bursts before hardware decoding. Turn off 平滑横屏镜像 under 设置 if you prefer lower latency.
- **Wi-Fi mirroring** requests high-performance mode only while screen mirroring is active.
- **FFmpeg software decoding** can take over if the hardware decoder stops producing frames. Enable 镜像优先软件解码 under 设置 to try software decoding first, up to 1080p.
- **Audio buffering** uses a 120 ms target to reduce interruptions.
- **Playback details** show the decoder, resolution and frame rate sent to the display. Press OK or Up while mirroring to view them.
- **Local diagnostics** record startup, decoding, frame timing and crashes. You can export a report or clear logs and cached lyrics separately.

## Install and cast

1. Copy the [APK](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.1/LiteCast-Legacy-1.1-armv7.apk) to a USB drive, plug it into the TV and open the file in the TV's file manager.
2. Connect the phone and TV to the same local network and open **轻投 · 兼容版** on the TV.
3. Choose **轻投** in your video app's cast menu or in iPhone Screen Mirroring. LiteCast also receives AirPlay video and music. During music playback, it can show album art, track titles and the current lyric line.

<details>
<summary>How do I capture a mirroring problem?</summary>

Press Menu on the remote when the problem occurs. End mirroring, choose 日志与缓存 → 生成报告 and follow the on-screen path to `litecast_report.txt`. The app never uploads the report automatically.

</details>

## Interface preview

These screenshots come from the original LiteCast app. This edition uses different menus, playback controls and lyrics layout.

| Home | Video | Music and lyrics |
| --- | --- | --- |
| ![Original home screen](docs/screenshots/home.png) | ![Original video controls](docs/screenshots/en-player-video.png) | ![Original music player](docs/screenshots/player-music-lyrics.png) |

---

[Android 4.x source and build guide](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy) · [Changelog](CHANGELOG.md) · [Upstream project](https://github.com/Jaqennn/LiteCast) · [GPL-3.0](LICENSE) · [Third-party notices](THIRD_PARTY_NOTICES.md)
