# LiteCast 的 Android 4.x 适配评估

基线为 [0.3.7 的源码](https://github.com/Jaqennn/LiteCast/tree/09946b7728a77b39d8191139c295b0598183db6d)。当前应用仍要求 Android 5.0，尚无通过 Android 4.x 实机验收的 APK。

## 目标和判断

优先验证 32 位 ARM 电视上的 Android 4.3。保留 AirPlay 镜像、视频和音乐，DLNA 投送，以及遥控器、封面与歌词、后台待命、设置、配对与故障恢复。功能对齐以相同发送端和相同媒体的对照测试为准。硬解能力、分辨率和画质另行记录。

| 系统 | 优先级 | 需要额外验证的部分 |
| --- | --- | --- |
| 4.3 / API 18 | 必须通过 | 两种协议都能发现设备，H.264 实时镜像带声音，音视频点播与控制正常 |
| 4.2 / API 17 | 第二批 | 可沿用 EGL14，逐机验证早期硬解和画面切换 |
| 4.1 / API 16 | 第二批 | 有 Java MediaCodec，缺少 EGL14。验证 EGL10 或直连 Surface，覆盖旋转、重连与画面恢复 |
| 4.0 / API 14–15 | 单独评估 | 缺少公开 MediaCodec。需额外评估软件视频解码的持续帧率、发热和音画同步，暂不承诺完整镜像 |
| 4.4 / API 19–20 和 5.0+ | 回归 | 同步覆盖旧版与现有应用，避免出现版本空档 |

建议同一仓库维护公用协议与会话逻辑，另设旧版应用模块。现代应用保留现有 UI、播放器和构建链。旧版模块从依赖图中隔离新 API，避免旧系统加载不支持的类。先用独立调试包名并行测试，再决定发布方式。以上为方案，模块尚未创建。

## 已核对的阻碍与替代路径

| 范围 | 0.3.7 的具体依赖 | 旧版方案及风险 |
| --- | --- | --- |
| 启动和界面 | `app/build.gradle.kts` 设定 minSdk 21。23 个主源码 Kotlin 文件导入 Compose。主题和诊断页引用系统 Material 资源 | 用平台 View 重建电视首页、播放层和设置，提供旧版主题。诊断页继续独立于服务、Compose 和原生库 |
| 点播 | `AirPlayVideoPlayer.kt` 等使用 Media3，包含 HLS 和 DASH | 抽出播放接口。先用系统播放器验证 MP4，再选可支持旧系统的 HLS、DASH 播放后端。验证 HTTPS、重定向、拖动、倍速、音轨与错误恢复，避免降低证书校验要求 |
| AirPlay 发现 | `NsdServiceManager.kt` 调用 API 21 才支持的 `setAttribute` 设置 TXT 数据 | 将 `UsbMdnsAdvertiser.kt` 已有的 DNS 记录构造逻辑与 USB 网卡筛选分离。先检验 Wi-Fi、有线、重名、重连、退出撤销和组播端口共存。手机能看到设备后还需实际完成配对和投送 |
| 镜像视频 | `VideoRenderer.kt` 使用单缓冲区访问和带时间戳的释放方法，`DecoderSelector.kt` 依赖新式枚举和 VideoCapabilities，`VideoPipeline.kt` 使用 EGL14 | API 16–20 单独封装解码器。用静态枚举、缓存的输入缓冲区数组、布尔渲染释放和独立的帧调度。先测 H.264 720p，再测 1080p，覆盖竖横屏切换和重复投送 |
| 原生音频 | `CMakeLists.txt` 链接 mediandk，`audio_decoder.h` 直接调用 AMediaCodec。当前 NDK 为 r27 | 旧版试用 NDK r23c。编译时去掉 mediandk 依赖和相关引用，复用现有 FFmpeg AAC、ALAC 软解。核对 FFmpeg、OpenSSL、libplist、UxPlay 及 C++ 运行库的导入符号，在真机测 AAC-ELD、延时与断流恢复 |
| 网络、后台和诊断 | `DlnaRenderer.kt`、`AirPlayService.kt` 使用 NetworkCallback，`KeepAliveJobService.kt` 使用 JobScheduler，诊断信息读取 SUPPORTED_ABIS | 旧版使用网络变化广播、接口枚举、启动广播和可取消的定时检查。补充旧版 ABI 读取路径，检查切网、息屏、重启和崩溃恢复 |
| DLNA | HTTP、SSDP 和协议描述相对独立。仍有 Java 记录类、集合工厂、时间、函数式接口和流操作 | 复用协议和状态机。检查 D8 和核心库脱糖后的 DEX 引用，并在 API 16–18 执行请求、订阅与关闭流程 |

按 `gradle/libs.versions.toml` 解析的版本逐一检查了 Google Maven 上的 AAR。Compose UI Android 1.9.5、Media3 ExoPlayer 1.8.1、Oboe 1.9.3 的清单最低版本均为 21。Oboe 的 armeabi-v7a Prefab 元数据另标 API 16。需要独立验证该二进制及其依赖能否在旧机加载，并保留 AudioTrack 输出备选方案。

## 本分支已有验证

- DLNA 的字符编码改用显式 UTF-8 与 US-ASCII 查找，HTTP 和 SSDP 改为实现 Closeable。SSDP 在接收线程通过 Random 计算响应延迟。任务由 shutdownNow 统一清理，无需逐个取消任务的调度策略。
- 以 JDK 17、Kotlin 1.9.23、JUnit 4.13.2 直接运行六个不依赖 Android 的测试类。原版 51 项通过，增加 MX 响应窗口边界测试后 52 项通过。覆盖 AvTransport、HTTP 集成、协议解析、曲目信息、HTTP 和 SSDP 生命周期。
- 测试使用本机回环连接和模拟套接字。尚未验证 Android 编译、原生库加载、真实局域网发现、设备解码或后台行为。

## 下一轮验收顺序

1. 先在 API 18 的 armeabi-v7a 设备上验证三个风险点。检查原生库能否加载，iPhone 能否发现并连接，H.264 与 AAC-ELD 能否连续同步播放。记录设备型号、芯片、ABI、解码器、首帧时间、掉帧和音画偏差。
2. 用同一部手机和同一组内容对照原版，逐项核对 DLNA 与 AirPlay 视频、音乐、播放控制和断线恢复。局域网 MP4、HTTPS、HLS、DASH 分开记录。
3. 验收遥控器焦点、改名、配对、歌词、日志和开机待命。每次改动复跑现有 API 21、22、23、31 测试。对 API 17、16 分别复验，只有实测通过的组合才列为支持。

## 依据

- [Android 系统与 API 对照](https://developer.android.com/tools/releases/platforms) · [MediaCodec](https://developer.android.com/reference/android/media/MediaCodec) · [EGL14](https://developer.android.com/reference/android/opengl/EGL14)
- [NsdServiceInfo](https://developer.android.com/reference/android/net/nsd/NsdServiceInfo) · [NetworkCallback](https://developer.android.com/reference/android/net/ConnectivityManager.NetworkCallback) · [JobScheduler](https://developer.android.com/reference/android/app/job/JobScheduler)
- [NDK r24 移除 API 16–18 支持](https://github.com/android/ndk/wiki/Changelog-r24) · [NDK r26 调整最低版本](https://github.com/android/ndk/wiki/Changelog-r26) · [AMediaCodec 头文件](https://android.googlesource.com/platform/frameworks/av/+/refs/heads/main/media/ndk/include/media/NdkMediaCodec.h)
- [Compose UI AAR](https://dl.google.com/dl/android/maven2/androidx/compose/ui/ui-android/1.9.5/ui-android-1.9.5.aar) · [Media3 ExoPlayer AAR](https://dl.google.com/dl/android/maven2/androidx/media3/media3-exoplayer/1.8.1/media3-exoplayer-1.8.1.aar) · [Oboe AAR](https://dl.google.com/dl/android/maven2/com/google/oboe/oboe/1.9.3/oboe-1.9.3.aar)
