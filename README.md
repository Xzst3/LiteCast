<div align="center">

<img src="fastlane/metadata/android/en-US/images/icon.png" width="88" alt="轻投图标">

# 轻投 LiteCast · Android 4.x 兼容版

**给老电视装上 AirPlay 和 DLNA。免费、无广告，无需登录。**

[下载 1.0.0 APK（ARMv7）](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.0.0/LiteCast-Legacy-1.0.0-armv7.apk) · [发布说明与校验文件](https://github.com/Xzst3/LiteCast/releases/tag/legacy-v1.0.0) · [兼容版源码](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy) · [English](README.en.md)

</div>

我们为 **乐视 Letv X3-43（Android 4.3）** 做了这个兼容版。它基于 [LiteCast 0.3.7](https://github.com/Jaqennn/LiteCast)，用原生控件重做了电视首页和播放界面，把最低系统要求从 Android 5.0 降到了 **Android 4.1（API 16）**。

安装前请确认电视或盒子能运行 **32 位 ARMv7 应用**（`armeabi-v7a`）。Android 4.1、4.2 尚未实机验证。当前 APK 不支持 Android 4.0、x86 或仅支持 64 位应用的设备。

## 乐视 X3-43 实测

**看 B 站视频，优先点播放器里的「TV / 投屏」。** 这样电视会通过 DLNA 直接播放视频。需要展示手机桌面、相册或操作过程时，再用 iPhone 控制中心的「屏幕镜像」。

| 使用场景 | Android 4.3 上的表现 |
| --- | --- |
| 启动 | 首次打开时有一段黑屏，随后正常显示。再次打开时明显更快。 |
| iPhone 桌面镜像 | 可以连接，桌面和日常操作显示正常。 |
| iPhone 镜像播放 B 站视频 | 早期版本会卡死、声音断续。到 `legacy.4`，画面能继续播放，声音恢复正常，横屏 1080p 在 60 帧和 30 帧两档仍有明显掉帧。 |
| B 站内置投屏 | 两次都通过 DLNA 播放 1280 × 720 的视频，比屏幕镜像流畅。清晰度随片源而变。 |

以上来自 `legacy.4` 及更早版本的实机反馈和日志。**1.0.0 的横屏平滑和软解优化尚待实机复测。**

## Android 4.x 版新增与改进

- **镜像默认请求 1080p60**，可在首页「画质」中选择 720p、1080p、1440p 或 2160p，每档可选 30 或 60 帧。实际帧率取决于发送端、网络和电视性能。
- **「平滑横屏镜像」默认开启**。硬解时按视频时间戳错开成批到达的帧。若更看重操作响应，可在「设置」中关闭。
- **硬解持续没有画面时会尝试切换到 FFmpeg 软解**。也可在「设置」中打开「镜像优先软件解码」，最高支持 1080p。
- 镜像时按遥控器 **「确定」或「上」**，可查看解码方式、分辨率和送往屏幕的帧率。
- **音频预缓冲设为 120 毫秒**，用于缓解老电视声音断续的问题。
- **应用会在本机记录启动、解码、掉帧和崩溃信息**。可导出报告，也可单独清理日志或歌词缓存。

## 安装与使用

1. 把 [APK](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.0.0/LiteCast-Legacy-1.0.0-armv7.apk) 复制到 U 盘，用电视文件管理器打开安装。本仓库的 `legacy.2` 至 `legacy.4` 可直接覆盖升级，保留设置。
2. 让手机和电视连到同一局域网，打开电视上的「轻投 · 兼容版」。
3. 在视频 App 的投屏列表或 iPhone 的「屏幕镜像」中选择「轻投」。也支持 AirPlay 视频和音乐，可显示封面、歌名和当前歌词。

<details>
<summary>镜像卡顿时，怎样保存日志？</summary>

卡顿时按遥控器「菜单」键标记现场。结束镜像后，打开「日志与缓存 → 生成报告」，取出 `litecast_report.txt` 即可。报告保存在电视上，不会自动上传。

常用目录为 `/sdcard/Android/data/io.github.litecast.legacy/files/logs/`，实际路径以应用内显示为准。

</details>

## 界面参考

下图沿用原版 LiteCast 截图。兼容版的菜单、播放器和歌词布局有所调整，截图中的画质仅作示例。

| 待机主页 | 视频投屏 | 音乐与歌词 |
| --- | --- | --- |
| ![原版待机主页](docs/screenshots/home.png) | ![原版视频播放控件](docs/screenshots/player-video.png) | ![原版音乐与歌词](docs/screenshots/player-music-lyrics.png) |

---

Android 4.x 的独立工程位于 [`compat/android-4x` 分支的 `legacy/`](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy)，构建方法和诊断说明见该目录的 README。`main` 保留原版应用代码。

[更新日志](https://github.com/Xzst3/LiteCast/blob/compat/android-4x/CHANGELOG.md) · [原项目 Jaqennn/LiteCast](https://github.com/Jaqennn/LiteCast) · [GPL-3.0](LICENSE) · [第三方许可](THIRD_PARTY_NOTICES.md)
