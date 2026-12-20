# P2 阶段（直播核心 APK）验收与原型核对记录

本文档按 [家庭验收计划](acceptance.md) 与 [家视开发规范](../../AGENTS.md) 汇总记录 P2 阶段全部票据（01–09）及双轴代码审查修复后的集成验收结果，严格分开记录**模拟测试**、**真实网络测试**与**电视真机测试**，并显式列出未验证项。

---

## 一、P2 阶段全部票据（01–09）验收状态总表

| 票据 | 主题 | 对应验收场景 | 核心实现摘要 | 模拟测试状态 | 详细验证记录 |
| --- | --- | --- | --- | --- | --- |
| 票据 01 | 家视首次启动与直播播放（Issue #1） | A01、A13 | Android 6.0 (`minSdk 23`) 工程骨架、`LivePlayer`/`ExoLivePlayer` 可替换播放内核、免登录免填地址冷启动播默认频道、家视桌面标识与 TV Banner、首装与播放故障中文弹窗 | 通过（已并入全量回归） | 见本文[第六节](#六票据-01-原型核对与详细记录issue-1) |
| 票据 02 | 遥控器换台与频道记忆（Issue #2） | A02、A03 | 上下键/频道±循环换台（220ms 防抖）、数字键右上角回显与 850ms 直达换台、无效号轻提示、`DataStoreChannelMemoryStore` 本机频道记忆与被删频道回退默认台 | 通过 | [ticket-02.md](p2-tickets/ticket-02.md) |
| 票据 03 | 主菜单与双栏频道列表（Issue #3） | A03 | 左键 7 项主菜单浮层、短按确定双栏频道列表（左分类右频道，浏览不中断直播）、同台不重载、`BackPressHandler` 分层返回与 2000ms 双击退出 | 通过 | [ticket-03.md](p2-tickets/ticket-03.md) |
| 票据 04 | 频道收藏与收藏列表（Issue #4） | A03、A09 | `DataStoreChannelFavoritesStore` 本机收藏持久化（不上传远端）、全屏/列表/收藏面板 650ms 长按确定键防误触收藏、我的收藏独立浮层与空态焦点保护 | 通过 | [ticket-04.md](p2-tickets/ticket-04.md) |
| 票据 05 | 远端配置本地缓存与故障回退（Issue #5） | A01、A04 | `FileConfigCacheStore` 双版本原子落盘（`current`/`previous`）、`RemoteConfigValidator` 严格校验、`CachedConfigRepository` 先播缓存再静默刷新、首装定时自动重试、热更新不中断稳定直播 | 通过 | [ticket-05.md](p2-tickets/ticket-05.md) |
| 票据 06 | 多线路自动选择与故障恢复（Issue #6） | A05 | `DataStoreLineHistoryStore` 优先上次成功线路与失败临时降级、5s 首帧超时自动换线、8s 连续卡顿恢复/换线、全失败低频重试与防抢播、线路失效节流触发远端刷新换线 | 通过 | [ticket-06.md](p2-tickets/ticket-06.md) |
| 票据 07 | 多协议直播与播放源兼容（Issue #7） | A14 | `CompositeLiveSourceParser`（M3U/M3U8、TVBox TXT、简易 JSON，坏条目隔离）接入 `OkHttpRemoteConfigFetcher` 主链路、`MediaSourceFactoryProvider` 支持 HTTP/HTTPS/HLS/FLV/TS/RTSP/UDP/RTP 与自定义请求头 | 通过 | [ticket-07.md](p2-tickets/ticket-07.md) |
| 票据 08 | 换台信息栏与直播视觉体验（Issue #8） | A03、A06 | 底部半透明换台信息栏（统一 2 位补零频道号、实时 `HH:mm`、Coil 台标与清晰缩写降级、有/无节目单自适应）、精确 3000ms 自动隐藏与不抢焦点 | 通过 | [ticket-08.md](p2-tickets/ticket-08.md) |
| 票据 09 | 开机自启与休眠恢复（Issue #9） | A13 | 设置面板开机自启开关（默认关闭，`BootCompletedReceiver` 动态启停，厂商受限友好提示自动消失）、`PlaybackLifecycleController` 息屏/进后台停播与唤醒幂等重连、休眠期配置刷新同步暂停态频道 | 通过 | [ticket-09.md](p2-tickets/ticket-09.md) |

---

## 二、双轴代码审查（Standards + Spec）集成修复摘要

在 `feat/p2-live-core` 集成分支完成全部 9 个票据合入后，通过双轴审查定位并修复了以下跨票据集成与工程规范问题：

1. **多格式播放源接入远端拉取主链路（票据 05 × 07）**：`OkHttpRemoteConfigFetcher` 优先识别含 `schemaVersion` 的标准 HomeTV JSON 并严格按协议校验；非标准格式自动经 `CompositeLiveSourceParser` 解析 M3U/M3U8、TVBox TXT 或简易电视 JSON，装配为合法 `RemoteConfig` 后统一走校验、相对路径解析与双版本缓存。
2. **全线路失效触发远端配置刷新换线（票据 05 × 06）**：`LiveViewModel` 在进入 `LivePlaybackState.AllLinesFailed` 时，按同频道每 `retryMs` 最多一次的节流保护调用 `configRepository.refreshNow(RefreshTrigger.PLAYBACK_ERROR)`；远端返回新线路时立即自动重试恢复播放。
3. **相对资源路径完整解析（`contracts/README.md`）**：`RemoteConfig.resolveRelativeAssets(baseUrl)` 除 `channel.logo` 外，同步相对 `baseUrl` 解析 `line.url`、`epg`、`catalog.endpoint` 与 `update?.apk`，并保持 `http://`/`https://`/`rtsp://`/`udp://`/`rtp://` 等绝对协议地址原样不动。
4. **首帧超时保护与无损事件流修复（票据 06）**：`DefaultLivePlaybackCoordinator` 仅在真正收到 `PlayerEvent.FirstFrameRendered` 后取消首帧超时计时器、进入稳定 `Playing` 并记录成功线路；首次未出画前仅收到 `PlayerEvent.Playing` 仍保持首帧超时保护，防止仅出声/解码卡死黑屏时 5 秒超时失效。同时在 `LivePlayer` 增加无损 `eventStream`，消除同帧连续发送 `FirstFrameRendered` + `Playing` 被 `StateFlow` 合并覆盖的风险。
5. **休眠期配置刷新同步暂停态目标频道（票据 05 × 09）**：在 `PausedForLifecycle` 期间后台刷新配置不提前出声，但同步更新暂停频道线路定义；若暂停前频道被删除，则同步切换为新配置默认频道，唤醒后直接播放最新有效目标。
6. **视觉防叠压与频道号格式统一（票据 03 × 04 × 08）**：抽取共用 `ChannelNumberFormatter` 对齐 `prototype/tv.js` 统一至少 2 位补零（`01`、`15`、`108`），确保双栏频道列表、我的收藏、底部换台信息栏三处完全一致；`activity_main.xml` 中 `toastView` 调整至顶部居中（`top|center_horizontal`，`marginTop="36dp"`），避免与底部换台信息栏及右上角 `digitInputView` 叠压。
7. **安全、规范与代码精简**：
   - `LiveViewModel.showToast` 默认 3000ms 自动隐藏，厂商自启受限提示不再常驻；
   - `MainActivity` 限制 `EXTRA_CONFIG_URL` 仅在 `BuildConfig.DEBUG` 生效，防止 Release 包被外部 Intent 劫持配置地址；
   - `proguard-rules.pro` 补全 `CachedConfigRecord` 及全部 `@Serializable` 模型保留规则；
   - 清理 `LiveViewModel` 未使用常量与冗余回调，抽取共用 `ChannelRowAdapter` 消除双栏列表与收藏面板重复 Adapter 代码，移除 `app/build.gradle.kts` 当前 P2 未使用的 `retrofit`/`room`/`ksp` 依赖（保留在 `libs.versions.toml` 供 P3/P4 阶段按需启用）。

---

## 三、最新全量模拟测试结果（JVM + MockWebServer + Robolectric Android 6.0）

- **测试条件**：macOS（Apple Silicon），JDK 21.0.2（`mise where java@21.0.2`），Gradle 8.11.1，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0），全量测试仅使用本地 `MockWebServer`、`127.0.0.1` 回环与 `demo.invalid` 占位地址，零真实源与凭据。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=2
  ```
- **实测结果**：**43 个测试套件，181 项模拟单元测试全部通过（0 失败、0 错误、0 跳过）**。
  - 频道导航、记忆与数字输入：`ChannelNavigatorTest`（5）、`DataStoreChannelMemoryStoreTest`（2）、`DigitInputBufferTest`（4）
  - 远端配置拉取、校验、相对路径与双版本缓存：`OkHttpRemoteConfigFetcherTest`（7）、`RemoteConfigValidatorTest`（8）、`RemoteConfigResolveTest`（2）、`FileConfigCacheStoreTest`（5）、`CachedConfigRepositoryTest`（5）、`OnlineConfigRepositoryTest`（4）
  - 多格式源解析与多协议流媒体路由：`M3uPlaylistParserTest`（2）、`TvBoxTxtParserTest`（2）、`JsonAndCompositeSourceParserTest`（4）、`StreamProtocolDetectorTest`（4）、`MediaSourceFactoryProviderTest`（4）、`RtpPacketUnpackerTest`（4）
  - 播放协调、多线路选线与故障恢复：`DefaultLivePlaybackCoordinatorTest`（11）、`LivePlaybackCoordinatorTest`（5）、`LineOrderResolverTest`（5）、`LineHistoryStoreTest`（2）
  - 本机频道收藏与开关生命周期：`DataStoreChannelFavoritesStoreTest`（4）、`AutoStartManagerTest`（2）、`BootCompletedReceiverTest`（4）、`DataStoreAutoStartPreferencesTest`（1）、`PlaybackLifecycleControllerTest`（3）
  - 界面状态、浮层控制器与按键输入：`ChannelInfoBarStateTest`（6）、`ChannelInfoBarControllerTest`（4）、`ChannelInfoBarTimerTest`（4）、`ChannelListModelTest`（5）、`FavoritesPanelModelTest`（3）、`BackPressHandlerTest`（4）、`CenterKeyLongPressDetectorTest`（3）
  - ViewModel 与 MainActivity（Robolectric API 23）端到端集成：`LiveViewModelTest`（6）、`LiveViewModelChannelSwitchingTest`（6）、`LiveViewModelNavigationTest`（3）、`LiveViewModelFavoritesTest`（2）、`LiveViewModelConfigCacheTest`（8）、`LiveViewModelInfoBarTest`（4）、`MainActivityLaunchTest`（6）、`MainActivityChannelSwitchingTest`（4）、`MainActivityNavigationTest`（4）、`MainActivityFavoritesTest`（4）、`MainActivityInfoBarTest`（2）、`SettingsAndPowerLifecycleIntegrationTest`（4）

---

## 四、APK 构建与 `aapt2` 清单核验结果

- **产物路径**：`android/app/build/outputs/apk/debug/app-debug.apk`
- **APK 体积**：**9,533,375 字节（约 9.1 MiB）**（清理未使用的 Retrofit/Room 依赖后进一步精简）
- **`aapt2 dump badging` 实测清单核验**：
  - `package`：`com.hometv.app`，`versionCode='1'`，`versionName='0.1.0-p2'`
  - SDK 兼容：`minSdkVersion='23'`（Android 6.0），`targetSdkVersion='35'`，`compileSdkVersion='35'`
  - 应用标识：`application-label='家视'`，`icon='res/mipmap-anydpi-v26/ic_launcher.xml'`，`banner='res/drawable-xhdpi-v4/banner_tv.png'`
  - 桌面入口：同时声明 `launchable-activity` 与 `leanback-launchable-activity`（均为 `com.hometv.app.ui.MainActivity`）
  - 硬件特性：`android.hardware.touchscreen` (`not-required`)、`android.software.leanback` (`not-required`)
  - 权限：`INTERNET`、`ACCESS_NETWORK_STATE`、`RECEIVE_BOOT_COMPLETED`（`BootCompletedReceiver` 默认 `enabled="false"`）
  - 原生 ABI：`arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`

---

## 五、真实网络测试与电视真机未验证项总清单

> 以下项目受限于本地无真实家庭直播源与电视真机，当前全部明确标记为**未验证**，待 P2 真机联调与家庭验收阶段逐项实测补录：

### 1. 真实网络测试（未执行）
- 真实 HTTPS 远端静态配置（JSON / M3U / TVBox TXT）拉取、`ETag`/`304` 协商、弱网超时回退与多线路真实可用性切换；
- 真实 HTTP-FLV、HLS（含多码率与 302 重定向）、MPEG-TS、RTSP（TCP/UDP）及局域网 IPTV UDP/RTP 组播流解码与自定义 `User-Agent`/`Referer` 鉴权通过率；
- 真实 HTTPS 台标图片经 Coil 异步加载、缓存与弱网失败降级表现。

### 2. Android 6.0+ 电视 / 盒子真机测试（未执行）
- **安装与启动（A01、A13）**：老款 Android 6.0 电视桌面与 Android TV Leanback 桌面上的“家视”图标/Banner 清晰度、冷启动至首帧耗时（目标 ≤ 3 秒）；
- **实体遥控器兼容性（A02、A03、A09）**：红外/蓝牙遥控器的方向键、确定键、返回键、频道±键、数字键、菜单/设置键的实际 `KeyCode` 映射与长按 650ms 手感防误触；
- **解码与播放稳定性（A05、A14）**：Media3 `ExoPlayer` 在老旧芯片电视上的 H.264/H.265 硬解/软解兼容、声画同步、长时间连续播放（≥ 1 小时）内存与热稳定、首帧超时 5 秒 / 连续卡顿 8 秒实网阈值微调；
- **三米外视觉与防叠压（A06）**：1080p/4K 电视屏上三米外文字可读性、底部换台信息栏、顶部轻提示、右上角数字回显与双栏频道列表/收藏浮层在真实显示比例与过扫描（Overscan）下的边缘留白；
- **厂商开机自启与休眠恢复（A13）**：不同电视厂商 ROM（海信、小米、TCL、索尼、当贝/天猫魔盒等）对 `BOOT_COMPLETED` 自启限制的实际表现，以及电视遥控器电源键待机息屏/重新点亮屏幕时的停播无声与恢复重连稳定性。

---

## 六、票据 01 原型核对与详细记录（Issue #1）

- **对应验收场景**：A01、A13
- **主播放内核**：可替换接口 `LivePlayer` + AndroidX Media3 `ExoPlayer` (`ExoLivePlayer`)
- **默认配置入口**：构建注入无害占位地址 `BuildConfig.DEFAULT_CONFIG_URL = "https://demo.invalid/config.json"`，支持 `-PhometvConfigUrl` 构建覆盖、`ConfigEndpointProvider` 注入及 Debug 构建 Intent 调试覆盖，包内无硬编码直播源或服务器凭据。

对照 `prototype/index.html`、`prototype/tv.css`、`prototype/tv.js` 与 `prototype/icons.js` 逐项核对全屏入口、加载态与故障提示：

| 核对项 | 电视原型（浏览器） | 原生电视端实现（P2 集成） | 差异原因与后续处理 |
| --- | --- | --- | --- |
| **全屏入口与底色** | `1920×1080` 缩放画布，深灰黑底 `#0A1019`，右上角包含浏览器专用全屏按钮 `maximize` 与 `直播演示` 标签 | 全屏沉浸式 `MainActivity`（`FLAG_KEEP_SCREEN_ON` + `IMMERSIVE_STICKY`），底层全屏 `PlayerView`（无自带控制条），底色 `#0A1019`；移除浏览器专用全屏按钮与演示标签 | 电视端启动即全屏播放；底部换台信息栏已按原型 `.shade` 在票据 08 补齐并与双栏列表/收藏统一 2 位补零频道号 |
| **桌面名称与图标** | 仅在主菜单顶部显示 `.brand`（Lucide `tv` 图标 + `家视 HomeTV`） | Android 桌面名称为 `家视`，提供与 `prototype/icons.js` 同源的简洁电视机轮廓图标（含 Android 8.0+ 自适应矢量图标与 Android 6.0–7.1 全密度 PNG 兜底）及 `320×180` TV Leanback Banner；同时声明 `LAUNCHER` 与 `LEANBACK_LAUNCHER`，`touchscreen` 设为非必需 | 原型运行于浏览器无桌面图标概念；原生端需同时兼容老款 Android 6.0 电视桌面、Android TV Leanback 桌面与盒子 |
| **冷启动与加载态** | 原型打开即展示本地静态风景照片，无网络拉取和缓冲加载态 | 原生端冷启动免登录、免填地址（有缓存先播缓存，首装直拉公开配置）并起播上次观看频道或 `defaultChannelId`，加载与首帧缓冲期展示居中品牌图标 + 加载指示 + 中文提示，首帧渲染后自动隐藏恢复无遮挡画面 | 真实电视需经过配置拉取与首帧解码缓冲，克制深底加载态避免黑屏误判卡死，无广告/品牌启动页 |
| **首装无缓存配置失败提示** | 原型未模拟首装无缓存断网场景 | 按 `SPEC.md` 规范展示深灰蓝卡片弹窗（`#121F32`，遮罩 `#BB040912`）：标题 `暂时无法获取频道配置`，正文 `请检查网络连接，应用将自动重试（无需手动填写地址）`，主按钮 `立即重试` 默认获焦，并由 `CachedConfigRepository` 后台定时自动重试恢复 | 补齐原型缺失的首装断网场景，确保长辈无需任何输入配置即可在网络恢复后自动开播 |
| **全线路播放失败提示** | `.center > .dialog`（`#121F32`）：标题 `当前频道暂时无法播放`，正文 `按确定键重试，按上下键切换频道`，按钮 `重新连接`（蓝底 `#1166DC` + 浅蓝描边 `#A5D8FF`） | 视觉色值、圆角、三米可读大字与固定中文文案完全对齐原型；焦点自动落到 `重新连接`，支持确定键重试、上下键切台脱离故障台、后台低频重试及节流触发远端刷新换线 | 完整实现原型视觉与 `docs/playback.md` 全线路失败恢复契约 |
