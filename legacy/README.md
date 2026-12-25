# 轻投 · Android 4.x 兼容版

兼容版 1.0.0 基于 LiteCast 0.3.7。[下载 ARMv7 正式版](https://github.com/Xzst3/LiteCast/releases/tag/legacy-v1.0.0)。独立的 Gradle 工程与 `app` 共用协议和原生代码，包名为 `io.github.litecast.legacy`，可与主应用并存。局域网中若有同名接收端，请修改投屏名称。同一台电视同时启用两个接收端，可能造成端口或发现冲突。

| 范围 | 实现情况 |
| --- | --- |
| 系统 | Android 4.3 为首要目标，最低 Android 4.1（API 16）。只构建 32 位 ARMv7，不支持 Android 4.0、x86 或纯 64 位设备。 |
| 镜像 | AirPlay H.264，复用 UxPlay、原版帧门控和原生音频。默认用 Java MediaCodec 直接向 SurfaceView 输出。支持 FFmpeg H.264 软解和 OpenGL ES 2.0 显示，保留画面比例和黑边。 |
| 音视频 | DLNA、AirPlay URL 点播、HLS、DASH，按片源选择视频轨、音轨和文字字幕。DLNA 解析失败时有限探测格式，网络超时后间隔 1、2、4 秒尝试恢复。 |
| 音乐 | AAC、ALAC 走原版 FFmpeg 软解，Oboe 输出。曲名、封面、进度、当前行歌词及发送端提供的 DACP 控制。在线歌词默认关闭，打开后会向歌词服务发送歌曲信息。 |
| 电视操作 | 原生 View 重建首页和播放层。支持改名、PIN、DLNA 开关、重新连接、开机待命及停止服务。 |
| 当前边界 | 旧调试版在乐视 X3-43（Android 4.3）有用户实测记录。1.0.0 尚未实机复测，不保证持续帧率。未移植完整 Compose 设置、原版反馈流程、定时保活、原版多行歌词布局、HEVC 镜像和新版图形管线。 |

**支持直接覆盖升级。** 此 Release 构建沿用本 Fork 的 legacy.2、legacy.3、legacy.4 开发签名，包名不变，版本代码为 5。已核对证书指纹，旧版用户可保留数据直接安装，无需卸载。

## 镜像解码和声音

默认仍请求 1080p60。镜像时按确定或上键可查看解码方式、画面尺寸和实际送显计数。系统解码无输出时，应用保留当前格式的 SPS、PPS 和最近一组从关键帧开始的连续压缩帧，用于恢复解码。缓存仅在内存中，设有字节和帧数上限。切换尺寸、丢包或断开后不回放残缺的序列。

- 「接收设置 → 平滑横屏镜像」默认开启。硬解首帧出现后，按 AirPlay 时间戳差值安排入队，初始预留 36 毫秒，额外调度等待上限 64 毫秒。解码器繁忙或时间戳异常时暂停增加等待。关闭后恢复即时送入。竖屏、软件解码、DLNA 和音频不使用这个队列。
- 节奏控制参考了 [Moonlight Android v12.1](https://github.com/moonlight-stream/moonlight-android/blob/v12.1/app/src/main/java/com/limelight/binding/video/MediaCodecDecoderRenderer.java) 的送显间隔和 [scrcpy](https://github.com/Genymobile/scrcpy/blob/master/doc/video.md#buffering) 的短缓冲思路。部分旧版 [MediaCodec](https://developer.android.com/reference/android/media/MediaCodec) 持有输出缓冲区时可能停止解码。兼容版只排队压缩包，已取出的硬解输出立即归还。
- 已向系统解码器连续提交至少 18 帧、超过 700 毫秒没有新画面，或输入缓冲区持续不可用时，尝试交给 FFmpeg。若暂时没有完整的参考帧序列，会等待下一个可用的关键帧。单次恢复失败后避免反复重启解码器。
- 「设置 → 镜像优先软件解码」默认关闭。软解适合最高 1080p 档，CPU 或 GPU 性能不足时实际帧率可能降低。1440p 和 2160p 仍使用系统解码。画面恢复涉及的诊断事件包括 `codec.recover`、`codec.wait-for-idr`、`software.ready` 和 `software.replayed`。
- 旧版接收端采用 120 毫秒的音频预缓冲，向 OpenSL ES 请求 2048 帧输出队列。实际值由设备决定。相比低延迟配置，声音可能稍晚。报告中的 `audio.sample` 和 `audio.stop` 记录队列深度、裁剪、跳包、填充、缓冲耗尽、输出异常和解码错误等计数。部分系统不提供输出异常计数。

## 本地诊断

打开首页的「日志与缓存」可看到电视上的实际目录。通常是 `/sdcard/Android/data/io.github.litecast.legacy/files/logs/`，部分系统显示为 `/storage/emulated/0/Android/data/io.github.litecast.legacy/files/logs/`。Android 4.1 至 4.3 需要存储写权限，安装时可能出现这个提示。外部存储不可用时先写入应用内部 `files/logs`，挂载后可再生成报告。

- 记录自动开始，无需系统日志。投屏期间按遥控器菜单键可以标记当时的线程状态。复现后返回首页，选择「日志与缓存 → 生成报告」。只要取出 `litecast_report.txt`。每次生成会替换之前的报告。崩溃后重新打开应用也能生成报告。
- `litecast_log.txt` 为当前时间线，另外保留两份轮换记录，每份约 1 MiB。每条事件带本地时间、进程启动后的毫秒数、进程号和线程号。原生记录 `native.txt` 约 24 KiB，时间为 Unix 秒。最近一次未捕获的 Java 或 Kotlin 异常单独保存在 `crash.txt`，不记录异常消息正文。
- 启动记录区分 MultiDex 加载、服务建立和界面首绘。主线程超过约 3 秒未响应、视频持续进入却无解码输出、解码调用长时间不返回、点播进度停滞时，会限频保存相关线程的 Java 堆栈。输入停止也会标记为 `source-quiet`，静止桌面同样可能出现。Surface 输出计数无法反映电视面板的实际刷新次数。
- `rx` 为收到的镜像包数，`submitted` 为提交到解码器的数量，`surfaceFrames` 为交给显示面的帧数，`pending` 为排队数量，`inputTimeouts` 为获取解码输入缓冲区超时次数。可结合 `codec.begin`、`codec.selected`、`codec.format`、`mirror.resize` 和 `codec.released` 判断是否在切换时失去输出。解码器名称仅在 API 18 起可用。
- `rxGaps`、`ptsGaps`、`outGaps` 分别统计收包、发送时间戳和送显之间至少 65 毫秒的间隔。静止桌面、转屏同样会产生间隔。`rxBursts`、`outBursts` 统计小于 8 毫秒的间隔。`hwPictures` 为硬解输出图像数，`hwSkipped` 为其中未交给 Surface 的数量。`codec.released` 里的 `paced` 统计计划延迟送入的包数。`software.released` 里的 `totalMs / calls` 为每次软解调用的平均耗时，含绘制，排除恢复预滚。`paintLimited` 是主动限制绘制的调用次数。
- 日志保存在电视本机，不上传。报告含机型、系统版本、解码器名和事件时间。系统强杀、断电和原生崩溃可能只留下最后一段时间线，无法保证有完整堆栈。分享前可以先查看文本。
- 选择「日志与缓存 → 清理…」可单独或一起清理诊断记录及歌词缓存。保留名称、画质、配对信息及其他设置。清理后新的活动会继续记入日志。

## 画质和遥控器

- 首页的「画质」默认选中 **1920 × 1080，60 帧**。720p、1080p、1440p、2160p 都提供 30 和 60 帧两档。更改后保存在本机，并重新启动 AirPlay 广播。
- 镜像同时设置尺寸、最大帧率和刷新率。实际视频格式由发送端决定。按确定或上键可看解码尺寸及最近一秒送往 Surface 的帧数。静止画面可能降低发送帧率，该计数也不能说明面板实际刷新次数。
- 点播将所选尺寸和帧率用于自适应选轨。ExoPlayer 可根据片源、带宽和解码能力调整轨道。按下键或菜单键可选倍速和可用轨道，按上键可看尺寸和片源标注帧率。单一视频源按原始规格播放，不进行转码或插帧。
- 左右键快退、快进，确定键播放或暂停。AirPlay 音乐的左右键请求切歌。镜像或 AirPlay 音乐连续按两次返回可断开。

## 播放器与兼容策略

保留原版播放器的技术路线。[Google ExoPlayer](https://github.com/google/ExoPlayer) 的后续开发位于 [AndroidX Media](https://github.com/androidx/media)。本工程固定使用 [Media3 1.2.1](https://github.com/androidx/media/blob/1.2.1/constants.gradle) 的 API 16 版本，独立于主应用的依赖。另一候选 [ijkplayer](https://github.com/bilibili/ijkplayer) 的主线以 FFmpeg n3.4 为基础，切换会额外引入一套原生库和播放状态映射。

镜像使用 API 16 的同步 MediaCodec 输入缓冲区数组和布尔输出释放方式。解码器拒绝可选格式参数时，仅去除这些提示再配置一次。网络沿用系统证书校验，在 API 16–19 的支持设备上开启 TLS 1.2，旧根证书和密码套件仍可能限制部分 HTTPS 源。

## 从源码构建

Linux x86_64 构建入口如下，尚未在 Linux 上执行。准备 JDK 17、Gradle 8.9、Android SDK 35、Build Tools 34.0.0、NDK r23c、Python 3.12、Perl、make、宿主 C 编译器、Git、curl、tar 和 unzip。请在仓库根目录执行，使用独立工程对应的 Gradle 版本。

```bash
git submodule update --init -- app/src/main/cpp/third_party/{UxPlay,libplist,ffmpeg}
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/23.2.8568313"
bash legacy/native/build.sh
gradle -p legacy assembleDebug
```

- `native/stage.py` 从锁定的 Git 提交准备子模块源码快照，在构建目录中应用主应用的 UxPlay 补丁。
- `native/build.sh` 下载并核对 OpenSSL 3.4.4 与 Oboe 1.9.3 的 SHA-256，只取 Oboe 的 ARMv7 Prefab 库和头文件。`dependencies.sh` 编译 libcrypto 和 FFmpeg AAC/ALAC/H.264。`link.py` 生成 API 16 的原生动态库。
- 修改原生代码后重新执行原生构建。更换 NDK、子模块或补丁后先清理该工程的 `legacy/build/native` 再重新生成。仅改界面时直接执行最后一条 Gradle 命令。Gradle 的 clean 也会清掉原生库。
- 产物位于 `legacy/build/outputs/apk/debug/LiteCastLegacy-debug.apk`。调试签名仅用于开发。源码、授权和第三方版权信息沿用主项目及各依赖的许可证。
- 正式包用 `gradle -p legacy assembleRelease` 生成，再用 Android Build Tools 的 `apksigner` 签署 `legacy/build/outputs/apk/release/LiteCastLegacy-release-unsigned.apk`。保留 API 16 所需的 v1 签名。此 Fork 兼容版公钥证书 SHA-256 为 `3bd6d074828fdd71e2adb746b4795f1b8ff6e02ee8b9e97e8435e4a723735169`。此版本沿用先前开发包的签名密钥，已在本地加密备份。密钥与口令均不入库。

另见 [兼容性背景与未验证事项](../docs/android-4x.md)。
