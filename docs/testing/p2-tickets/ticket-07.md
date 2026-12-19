# 票据 07：多协议直播与播放源兼容（Issue #7）验证记录

- **对应用户故事**：Q16、Q28
- **对应验收场景**：A14
- **构建与兼容性**：`com.hometv.app` `minSdk = 23`（Android 6.0），`compileSdk = 35`，`targetSdk = 35`，播放内核 AndroidX Media3 `1.5.1`（`media3-exoplayer`、`media3-exoplayer-hls`、`media3-exoplayer-rtsp`、`media3-datasource-okhttp`）。
- **安全与隐私约束**：仓库、测试夹具、构建产物与本文档均不包含任何真实直播源地址、服务器凭据或真实设备隐私信息；所有模拟测试仅使用 `demo.invalid` 占位地址、本地 `MockWebServer` 与 `127.0.0.1` 回环端口。

---

## 一、播放源格式兼容矩阵

所有解析器位于 `android/app/src/main/java/com/hometv/app/source/`，通过 `CompositeLiveSourceParser` 统一调度，最终输出标准化 `Channel` 与 `PlaybackLine` 列表，**单条坏源均隔离记录至 `SourceParseIssue`（脱敏）而不阻塞其他频道**。

| 播放源格式 | 解析器实现 | 支持特性 | 坏源隔离策略 | 模拟测试状态 |
| --- | --- | --- | --- | --- |
| **M3U / M3U8** | `M3uPlaylistParser` | 解析 `#EXTM3U`、`#EXTINF`（`tvg-id`、`tvg-name`、`tvg-logo`、`group-title`）、`#EXTVLCOPT:http-user-agent`/`http-referrer`、`#KODIPROP:inputstream.adaptive.stream_headers`、`URL\|Key=Value` 管道请求头、相对台标解析、同名频道多线路合并与去重 | 缺 URL 条目、空频道名、不支持协议（如 `file://`、`javascript:`）单条跳过并记录脱敏原因码，不影响其余频道 | 通过（`M3uPlaylistParserTest`） |
| **TVBox 常见 TXT** | `TvBoxTxtParser` | 解析 `分组名称,#genre#`、`频道名,地址1#地址2`、管道请求头、忽略 `//` 与 `#` 注释行、合并单行与跨行同频道多线路并去重 | 缺逗号坏行、空名行、整行坏源隔离；同频道多线路混杂单条坏地址时仅剔除坏线路、保留同频道其余有效线路 | 通过（`TvBoxTxtParserTest`） |
| **标准 HomeTV JSON / 常见 JSON 数组** | `JsonChannelSourceParser` | 兼容 `contracts/example.json` 标准结构（含 `lines[].headers`、优先级、相对台标），兼容顶层数组或 `channels`/`lives`/`list` 包装对象及 `url`/`urls`/`headers` 字段别名，合并同名多线路 | 基于 `JsonElement` 逐项解析，单条类型错乱、缺字段或非法线路单独隔离；顶层 JSON 语法彻底损坏时返回空列表与 `INVALID_JSON` 不崩溃 | 通过（`JsonAndCompositeSourceParserTest`） |
| **自动探测路由** | `CompositeLiveSourceParser` | 支持 `LiveSourceFormat.AUTO` 自动识别 JSON / M3U / TVBox TXT 及显式指定格式 | 空内容或不可识别格式返回结构化 `SourceParseIssue`，不抛未捕获异常 | 通过（`JsonAndCompositeSourceParserTest`） |

---

## 二、多协议直播与请求头支持及受限条件矩阵

协议识别位于 `StreamProtocolDetector`，媒体源构建与请求头注入位于 `DefaultMediaSourceFactoryProvider`（与 `RtpMulticastDataSource`、`SafeUdpMulticastDataSource`、`ExoLivePlayer`）。

| 协议 / 能力 | 识别规则 | Media3 构造与请求头策略 | 模拟测试结果 | 真实网络 / 电视真机受限条件与未验证项 |
| --- | --- | --- | --- | --- |
| **HTTP** | `http://`（非特定流扩展） | `OkHttpDataSource` + `ProgressiveMediaSource` + `DefaultExtractorsFactory`；支持线路 `User-Agent`、`Referer` 及任意自定义头 | 已验证路由构造与 `MockWebServer` 请求头透传 | 需真机验证实际容器解码与持续播放稳定性（`AndroidManifest` 已启用 `usesCleartextTraffic=true` 兼容内网 HTTP） |
| **HTTPS** | `https://`（非特定流扩展） | 同 HTTP，通过 `OkHttpClient` 发起 TLS 请求并注入线路请求头 | 已验证路由构造与协议识别 | 老款 Android 6.0 设备若根证书陈旧（如旧 Let's Encrypt 证书链）可能发生 TLS 握手失败，需真机针对实际站点验证 |
| **HLS (`.m3u8`)** | `.m3u8`/`.m3u` 后缀、`application/vnd.apple.mpegurl` MIME 或 `ProtocolHint.HLS` | `OkHttpDataSource` + `HlsMediaSource`（`allowChunklessPreparation=true`）；注入 `User-Agent`、`Referer` 及自定义头 | 已验证 `HlsMediaSource` 路由及 `MockWebServer` 头透传 | 需真机验证多码率自适应、TS/fMP4 分片硬解/软解及连续 8 小时音画同步 |
| **HTTP-FLV (`.flv`)** | `.flv` 后缀、`video/x-flv` MIME 或 `ProtocolHint.HTTP_FLV` | `OkHttpDataSource` + `ProgressiveMediaSource`（内置 `FlvExtractor`）；注入请求头 | 已验证 `ProgressiveMediaSource` 路由与解析端到端 `MockWebServer` 头透传 | 需真机验证长连接 FLV 直播流首帧耗时、B 帧/H.265 编码兼容性（Media3 默认 FLV 解复用对非标 H.265/HEVC FLV 扩展受限，必要时由真机评估） |
| **MPEG-TS (`.ts`)** | `.ts`/`.m2ts`/`.mpegts` 后缀、`video/mp2t` MIME 或 `ProtocolHint.MPEG_TS` | `OkHttpDataSource` + `ProgressiveMediaSource`（内置 `TsExtractor`）；注入请求头 | 已验证 `ProgressiveMediaSource` 路由与解析端到端 `MockWebServer` 头透传 | 需真机验证高码率广播级 TS 流及 AC3/EAC3 音轨在老旧电视上的解码支持 |
| **自定义 `User-Agent` / `Referer` / 自定义头** | JSON `headers`、`#EXTVLCOPT`、`#KODIPROP`、`URL\|Key=Value` 管道头 | 键名大小写规范化、清洗控制字符防注入；线路 `User-Agent` 优先于默认 UA，其余头写入 `defaultRequestProperties`；日志与异常严格脱敏 | 已通过 `MockWebServer` 实测精确收到线路 `User-Agent`、`Referer` 与 `X-HomeTV-Line` | 需在带防盗链校验的真实源验证 302 跳转时跨主机头策略 |
| **RTSP (`rtsp://`)** | `rtsp://` / `rtsps://` | `RtspMediaSource.Factory`（设置线路 `User-Agent` 与 8 秒超时）；初始化异常映射为脱敏 `RTSP_SOURCE_INIT_FAILED` | 已验证 `RtspMediaSource` 路由构造与协议识别 | 受限于家庭路由器/光猫 NAT 与防火墙配置，且部分 IPTV RTSP 服务端强制 TCP interleaved 或特定鉴权流程；**真实内网 RTSP 音画播放待具备条件时实测** |
| **UDP 组播 (`udp://`)** | `udp://host:port` 与 `udp://@host:port`（自动规范化去 `@`） | `SafeUdpMulticastDataSource`（包装 Media3 `UdpDataSource`，8 秒超时）+ `ProgressiveMediaSource`；受限/不可用映射为脱敏 `UdpDataSourceException` | 已验证路由构造、规范化及不可达主机脱敏异常 | 依赖运营商 IPTV 专线或局域网路由器开启 IGMP Snooping / IGMP Proxy，且部分电视 Wi-Fi 网卡过滤组播包（建议有线以太网或配合局域网 `udpxy` 转为 HTTP-TS）；**真实组播音画待有条件家庭网络实测** |
| **RTP 组播 (`rtp://`)** | `rtp://host:port` 与 `rtp://@host:port`（自动规范化去 `@`） | `RtpMulticastDataSource`（复用 `UdpDataSource` 收包，通过 `RtpPacketUnpacker` 按 RFC 3550 剥离 12 字节固定头/CSRC/扩展头/填充字节，输出纯 MPEG-TS 荷载）+ `ProgressiveMediaSource` | 已验证 RFC 3550 解包、坏包跳过、本地 `127.0.0.1` UDP 回环解包实测与受限脱敏异常 | 同 UDP 组播网络受限条件；仅适用于 RTP 封装 MPEG-TS 直播流，不覆盖需 SDP 协商的非 TS 载荷；**真实 IPTV RTP 组播音画待有条件家庭网络实测** |
| **非法/坏源隔离** | 空串、无主机、控制字符、`file://`、`javascript:`、`content:`、`ftp:` 等 | `StreamProtocolDetector` 返回 `UNSUPPORTED`；`DefaultMediaSourceFactoryProvider` 抛出脱敏 `UnsupportedMediaSourceException(UNSUPPORTED_STREAM_URL)`；`ExoLivePlayer` 发出 `PlayerEvent.Error(SOURCE)` 且不破坏后续频道播放 | 已验证解析层隔离、`UnsupportedMediaSourceException` 脱敏及 `ExoLivePlayer` 切后续有效频道不受影响 | 需真机验证复杂坏源（如半截损坏媒体容器）下解码器异常恢复与切台稳定性 |

---

## 三、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + MockWebServer + Robolectric Android 6.0）

- **环境**：macOS（Apple Silicon），JDK 21.0.2，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：全部通过（含原有票据 01 测试与本票新增 5 个测试套件）：
  - `StreamProtocolDetectorTest`（4 项）：覆盖全协议识别、`ProtocolHint` 覆盖、非法/危险 URL 安全拒绝、管道请求头解析与规范化。
  - `M3uPlaylistParserTest`（2 项）：覆盖 M3U/M3U8 属性、`#EXTVLCOPT` 与管道头合并、相对台标、同名多线路合并与去重、坏条目隔离与脱敏。
  - `TvBoxTxtParserTest`（2 项）：覆盖 `#genre#` 分组、单行 `#` 多线路、跨行同名合并、管道头与坏行/单条坏源隔离。
  - `JsonAndCompositeSourceParserTest`（4 项）：覆盖标准 HomeTV JSON、常见 JSON 频道数组、坏条目隔离、损坏 JSON 不崩溃及 `CompositeLiveSourceParser` 自动识别。
  - `MediaSourceFactoryProviderTest`（4 项，Robolectric API 23 + `MockWebServer`）：覆盖多协议 `MediaSource` 路由构造、`MockWebServer` 实测 `User-Agent`/`Referer`/自定义头透传、多格式解析直连播放源端到端验证、以及单条坏源脱敏与 `ExoLivePlayer` 错误隔离。
  - `RtpPacketUnpackerTest`（4 项，Robolectric API 23 + 本地 UDP 回环）：覆盖 RFC 3550 RTP 剥头（含 CSRC 与扩展头）、坏包忽略、本地回环 UDP Socket 实测解包纯 TS 字节流、以及不可达/受限组播主机脱敏异常。

### 2. 真实网络测试

- **状态**：未执行（无外部测试源凭据，遵守禁止硬编码和无外部依赖约束）。

### 3. 电视真机测试（未验证项）

以下项目明确列为**未验证**，待真机与具备条件的家庭网络环境中逐项实测并补录音画结果：
1. Android 6.0+ 电视/盒子真机上 HTTP、HTTPS、HLS、HTTP-FLV、MPEG-TS 真实直播流的实际视频硬解/软解、音频解码与长时播放稳定性；
2. 带真实防盗链检验的 `User-Agent` / `Referer` 直播源在 302 重定向场景下的表现；
3. 家庭运营商 IPTV 内网环境下 RTSP、UDP 组播、RTP 组播的真实音画输出与路由器 IGMP / 有线 vs Wi-Fi 受限表现。
