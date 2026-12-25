# LiteCast 的 Android 4.x 兼容版进度

基线为 [0.3.7 的源码](https://github.com/Jaqennn/LiteCast/tree/09946b7728a77b39d8191139c295b0598183db6d)。主应用保留 Android 5.0 下限。独立的 [legacy 工程](../legacy/README.md) 使用 API 16 下限，已在 Windows 上完成 ARMv7 调试包构建。没有安装或运行本版，以下各系统均未实测。

## 画质目标

默认请求 1920 × 1080、60 fps。首页可选 720p、1080p、1440p、2160p，各有 30 和 60 fps。镜像通过 AirPlay 的 width、height、maxFPS 和 refreshRate 协商，用户未修改设置时不会自行把请求改为 720p。实际图像由发送端编码，受接收机 H.264 硬解和显示链路限制。点播允许手选视频轨，单一片源保持原有分辨率和帧率。播放中的信息区分别标注镜像解码输出和点播片源参数。

## 目标和判断

优先验证 32 位 ARM 电视上的 Android 4.3。保留 AirPlay 镜像、视频和音乐，DLNA 投送，以及遥控器、封面与歌词、后台待命、设置、配对与故障恢复。功能对齐以相同发送端和相同媒体的对照测试为准。硬解能力、分辨率和画质另行记录。

| 系统 | 优先级 | 需要额外验证的部分 |
| --- | --- | --- |
| 4.3 / API 18 | 必须通过 | 两种协议都能发现设备，H.264 实时镜像带声音，音视频点播与控制正常 |
| 4.2 / API 17 | 第二批 | 可沿用 EGL14，逐机验证早期硬解和画面切换 |
| 4.1 / API 16 | 第二批 | 有 Java MediaCodec，缺少 EGL14。验证 EGL10 或直连 Surface，覆盖旋转、重连与画面恢复 |
| 4.0 / API 14–15 | 单独评估 | 缺少公开 MediaCodec。需额外评估软件视频解码的持续帧率、发热和音画同步，暂不承诺完整镜像 |
| 4.4 / API 19–20 和 5.0+ | 回归 | 同步覆盖旧版与现有应用，避免出现版本空档 |

两套工程共享协议、元数据、原生桥接和音频代码。旧版以独立包名安装，复用原版首页配色、渐变、文案和电视布局，改用平台 View。

## 原始迁移评估

下表保留初始的选型背景。目前的实现和仍然缺少的功能见 [兼容版说明](../legacy/README.md)。

| 范围 | 0.3.7 的具体依赖 | 旧版方案及风险 |
| --- | --- | --- |
| 启动和界面 | `app/build.gradle.kts` 设定 minSdk 21。23 个主源码 Kotlin 文件导入 Compose。主题和诊断页引用系统 Material 资源 | 用平台 View 重建电视首页、播放层和设置，提供旧版主题。诊断页继续独立于服务、Compose 和原生库 |
| 点播 | `AirPlayVideoPlayer.kt` 等使用 Media3，包含 HLS 和 DASH | 采用 Media3 ExoPlayer 1.2.1 和同版本的 HLS、DASH 模块。验证 HTTPS、重定向、拖动、倍速、音轨与错误恢复，避免降低证书校验要求 |
| AirPlay 发现 | `NsdServiceManager.kt` 调用 API 21 才支持的 `setAttribute` 设置 TXT 数据 | 将 `UsbMdnsAdvertiser.kt` 已有的 DNS 记录构造逻辑与 USB 网卡筛选分离。先检验 Wi-Fi、有线、重名、重连、退出撤销和组播端口共存。手机能看到设备后还需实际完成配对和投送 |
| 镜像视频 | `VideoRenderer.kt` 使用单缓冲区访问和带时间戳的释放方法，`DecoderSelector.kt` 依赖新式枚举和 VideoCapabilities，`VideoPipeline.kt` 使用 EGL14 | API 16–20 单独封装解码器。用静态枚举、缓存的输入缓冲区数组、布尔渲染释放和独立的帧调度。默认目标为 H.264 1080p60，另有可选 720p，覆盖竖横屏切换和重复投送 |
| 原生音频 | `CMakeLists.txt` 链接 mediandk，`audio_decoder.h` 直接调用 AMediaCodec。当前 NDK 为 r27 | 旧版试用 NDK r23c。编译时去掉 mediandk 依赖和相关引用，复用现有 FFmpeg AAC、ALAC 软解。核对 FFmpeg、OpenSSL、libplist、UxPlay 及 C++ 运行库的导入符号，在真机测 AAC-ELD、延时与断流恢复 |
| 网络、后台和诊断 | `DlnaRenderer.kt`、`AirPlayService.kt` 使用 NetworkCallback，`KeepAliveJobService.kt` 使用 JobScheduler，诊断信息读取 SUPPORTED_ABIS | 旧版使用网络变化广播、接口枚举、启动广播和可取消的定时检查。补充旧版 ABI 读取路径，检查切网、息屏、重启和崩溃恢复 |
| DLNA | HTTP、SSDP 和协议描述相对独立。仍有 Java 记录类、集合工厂、时间、函数式接口和流操作 | 复用协议和状态机。检查 D8 和核心库脱糖后的 DEX 引用，并在 API 16–18 执行请求、订阅与关闭流程 |

按 `gradle/libs.versions.toml` 解析的版本逐一检查了 Google Maven 上的 AAR。Compose UI Android 1.9.5、Media3 ExoPlayer 1.8.1、Oboe 1.9.3 的清单最低版本均为 21。Oboe 的 armeabi-v7a Prefab 元数据另标 API 16。需要独立验证该二进制及其依赖能否在旧机加载，并保留 AudioTrack 输出备选方案。

## 早期 DLNA 协议修改记录

以下记录只适用于建立独立工程之前的协议代码。

- DLNA 的字符编码改用显式 UTF-8 与 US-ASCII 查找，HTTP 和 SSDP 改为实现 Closeable。SSDP 在接收线程通过 Random 计算响应延迟。任务由 shutdownNow 统一清理，无需逐个取消任务的调度策略。
- 以 JDK 17、Kotlin 1.9.23、JUnit 4.13.2 直接运行六个不依赖 Android 的测试类。原版 51 项通过，增加 MX 响应窗口边界测试后 52 项通过。覆盖 AvTransport、HTTP 集成、协议解析、曲目信息、HTTP 和 SSDP 生命周期。
- 测试使用本机回环连接和模拟套接字。不涉及兼容版 APK、原生库加载、真实局域网发现、设备解码或后台行为。

## 尚未验证的设备行为

1. 先在 API 18 的 armeabi-v7a 设备上验证三个风险点。检查原生库能否加载，iPhone 能否发现并连接，H.264 与 AAC-ELD 能否连续同步播放。记录设备型号、芯片、ABI、解码器、首帧时间、掉帧和音画偏差。
2. 用同一部手机和同一组内容对照原版，逐项核对 DLNA 与 AirPlay 视频、音乐、播放控制和断线恢复。局域网 MP4、HTTPS、HLS、DASH 分开记录。
3. 验收遥控器焦点、改名、配对、歌词、日志和开机待命。对 API 17、16 分别复验，只有实测通过的组合才列为支持。

## 依据

- [Android 系统与 API 对照](https://developer.android.com/tools/releases/platforms) · [MediaCodec](https://developer.android.com/reference/android/media/MediaCodec) · [EGL14](https://developer.android.com/reference/android/opengl/EGL14)
- [NsdServiceInfo](https://developer.android.com/reference/android/net/nsd/NsdServiceInfo) · [NetworkCallback](https://developer.android.com/reference/android/net/ConnectivityManager.NetworkCallback) · [JobScheduler](https://developer.android.com/reference/android/app/job/JobScheduler)
- [NDK r24 移除 API 16–18 支持](https://github.com/android/ndk/wiki/Changelog-r24) · [NDK r26 调整最低版本](https://github.com/android/ndk/wiki/Changelog-r26) · [AMediaCodec 头文件](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/media/ndk/include/media/NdkMediaCodec.h)
- [Compose UI AAR](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-android/1.9.5/ui-android-1.9.5.aar) · [Media3 ExoPlayer AAR](https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer/1.8.1/media3-exoplayer-1.8.1.aar) · [Oboe AAR](https://dl.google.com/dl/android/maven2/com/google/oboe/oboe/1.9.3/oboe-1.9.3.aar)
