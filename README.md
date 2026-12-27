<div align="center">

<img src="fastlane/metadata/android/en-US/images/icon.png" width="88" alt="轻投图标">

# 轻投 LiteCast · Android 4.x 兼容版

**给老电视装上 AirPlay 和 DLNA。免费、无广告，无需登录。**

[下载 1.2 APK（ARMv7）](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.2/LiteCast-Legacy-1.2-armv7.apk) · [发布说明与校验文件](https://github.com/Xzst3/LiteCast/releases/tag/legacy-v1.2) · [兼容版源码](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy) · [English](README.en.md)

</div>

我们把 [LiteCast](https://github.com/Jaqennn/LiteCast) 的最低系统要求从 Android 5.0 降到了 **Android 4.1（API 16）**。安装前请确认电视或盒子能运行 **32 位 ARMv7 应用**。Android 4.0、x86 和只支持 64 位应用的设备无法安装。

## 乐视 Letv X3-43 · Android 4.3 实测

**看 B 站视频，建议直接点播放器里的「TV / 投屏」。** 电视会通过 DLNA 自己播放视频。要展示手机桌面或操作过程，可以用 iPhone 控制中心的「屏幕镜像」。

| 使用场景 | 实际表现 |
| --- | --- |
| 打开应用 | 首次启动时黑屏了一段时间，随后进入首页。再次启动明显更快。 |
| iPhone 桌面镜像 | 连接正常，电视能跟随手机操作更新画面。 |
| 镜像播放 B 站视频 | 横屏硬解在 1080p30 和 1080p60 下都出现过停顿。软解时画面明显落后于声音。 |
| B 站内置投屏 | 两次都收到 720p 片源，播放比屏幕镜像流畅。其他视频的清晰度取决于片源。 |

以上是旧版在这台电视上的表现。v1.2 主要更新了音乐播放页，尚未在电视上实测。Android 4.1 和 4.2 暂无实机反馈。

## 音乐播放页

![轻投 v1.2 四行歌词播放页设计预览](docs/screenshots/litecast-music-v1.2.png)

*设计预览使用示例封面和歌词。实际显示取决于发送端提供的曲目信息和歌词匹配结果。*

- **四行同步歌词**　进入「设置」，开启「在线歌词」并保存。匹配成功后，当前句高亮，歌词随播放进度滚动。该功能默认关闭，启用后会把曲目信息发送给歌词服务。
- **封面与波形**　背景随封面变色。未收到封面时，显示内置落日插画。星光和波形是装饰动画，不采集麦克风或系统音频。
- **遥控器**　确定键播放或暂停。AirPlay 音乐用左右键切歌，需发送端支持。使用 DLNA 播放可跳转的音频时，左右键快退或快进。
- **设置 → 详情**　查看应用版本、设备型号、系统版本和更新说明。

## 兼容版有哪些改进

- **镜像默认请求 1080p60**。首页「画质」提供 720p、1080p、1440p 和 2160p，每档可选 30 或 60 帧。实际帧率受手机、网络和电视性能影响。
- **横屏镜像默认开启平滑处理**。应用根据到帧间隔调整缓冲，把集中到达的视频帧分开送入硬解。需要更快的操作响应时，可在「设置」中关闭「平滑横屏镜像」。
- **无线镜像期间**，应用尝试开启 Wi-Fi 高性能模式，结束镜像后释放。
- 硬解长时间没有画面时，应用会尝试切换到 **FFmpeg 软解**。也可以在「设置」中开启「镜像优先软件解码」，最高支持 1080p。
- **音频预留 120 毫秒缓冲**，缓解声音断续的问题。
- 镜像时按遥控器的 **确定键或上方向键**，可查看解码方式、分辨率和送显帧率。
- **日志保存在电视上**，可导出启动、解码、掉帧和崩溃记录，也可单独清理日志或歌词缓存。

## 安装与使用

1. 把 [APK 安装包](https://github.com/Xzst3/LiteCast/releases/download/legacy-v1.2/LiteCast-Legacy-1.2-armv7.apk) 复制到 U 盘，插入电视，用文件管理器打开安装。
2. 将手机和电视连到同一局域网，在电视上打开「轻投 · 兼容版」。
3. 从视频 App 的投屏列表或 iPhone 的「屏幕镜像」中选择「轻投」。播放音乐时可直接选择轻投作为 AirPlay 音频输出。

<details>
<summary>镜像卡顿时，怎样保存日志？</summary>

卡顿时按遥控器「菜单」键标记时间。结束镜像后，打开「日志与缓存 → 生成报告」，按页面提示找到 `litecast_report.txt`。报告不会自动上传。

</details>

## 界面参考

以下待机与视频界面截图来自原版 LiteCast，兼容版的菜单和播放控件有所调整。

| 待机主页 | 视频投屏 |
| --- | --- |
| ![原版待机主页](docs/screenshots/home.png) | ![原版视频播放控件](docs/screenshots/player-video.png) |

---

[兼容版源码与构建指南](https://github.com/Xzst3/LiteCast/tree/compat/android-4x/legacy) · [更新日志](CHANGELOG.md) · [原项目](https://github.com/Jaqennn/LiteCast) · [GPL-3.0](LICENSE) · [第三方许可](THIRD_PARTY_NOTICES.md)
