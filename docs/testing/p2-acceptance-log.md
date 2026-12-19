# P2 阶段（直播核心 APK）验收与原型核对记录

本文档按 [家庭验收计划](acceptance.md) 与 [家视开发规范](../../AGENTS.md) 持续记录 P2 阶段各票据的原型核对差异、模拟测试、真实网络测试和电视真机测试结果，并显式列出未验证项。

---

## 票据 01：家视首次启动与直播播放（Issue #1）

- **对应验收场景**：A01、A13
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`versionCode = 1`），`minSdk = 23`（Android 6.0），`compileSdk = 35`，`targetSdk = 35`
- **主播放内核**：可替换接口 `LivePlayer` + AndroidX Media3 `ExoPlayer` (`ExoLivePlayer`)
- **默认配置入口**：构建注入无害占位地址 `BuildConfig.DEFAULT_CONFIG_URL = "https://demo.invalid/config.json"`，支持 `-PhometvConfigUrl` 构建覆盖、`ConfigEndpointProvider` 注入及调试 Intent 参数覆盖，包内无硬编码直播源或服务器凭据。

### 一、电视原型（`prototype/`）核对与差异记录

对照 `prototype/index.html`、`prototype/tv.css`、`prototype/tv.js` 与 `prototype/icons.js` 逐项核对全屏入口、加载态与故障提示：

| 核对项 | 电视原型（浏览器） | 原生电视端实现（票据 01） | 差异原因与后续处理 |
| --- | --- | --- | --- |
| **全屏入口与底色** | `1920×1080` 缩放画布，深灰黑底 `#0A1019`，右上角包含浏览器专用全屏按钮 `maximize` 与 `直播演示` 红色/蓝色标签 | 全屏沉浸式 `MainActivity`（`FLAG_KEEP_SCREEN_ON` + `IMMERSIVE_STICKY`），底层全屏 `PlayerView`（无自带控制条），底色 `#0A1019`；**移除**浏览器专用全屏按钮与“直播演示”标签 | 电视端启动即全屏播放，无需浏览器全屏切换按钮和演示角标；底部换台信息栏由票据 08 按原型 `.shade` 补齐 |
| **桌面名称与图标** | 仅在主菜单顶部显示 `.brand`（Lucide `tv` 图标 + `家视 HomeTV`） | Android 桌面名称为 `家视`，提供与 `prototype/icons.js` 同源的简洁电视机轮廓图标（含 Android 8.0+ 自适应矢量图标与 Android 6.0–7.1 全密度 PNG 兜底）及 `320×180` TV Leanback Banner；清单同时声明 `LAUNCHER` 与 `LEANBACK_LAUNCHER`，`touchscreen` 设为非必需 | 原型运行于浏览器无桌面图标概念；原生端需同时兼容老款 Android 6.0 电视桌面、Android TV Leanback 桌面与盒子/手机 |
| **冷启动与加载态** | 原型打开即展示本地静态风景照片，无网络拉取和缓冲加载态 | 原生端冷启动免登录、免填地址直接拉取远端公开静态 JSON 并起播 `defaultChannelId`，拉取配置及等待首帧期间展示居中品牌图标 + 加载指示 + 中文提示（`正在加载频道配置…` / `正在连接 <频道名>…`），收到首帧渲染后自动隐藏恢复无遮挡画面 | 真实电视需经过配置拉取与起播首帧缓冲，增加克制的深底加载态以防黑屏误以为卡死，且无广告/品牌启动页等待 |
| **首装无缓存配置失败提示** | 原型未模拟首装无缓存断网场景 | 按 `SPEC.md` 规范展示深灰蓝卡片弹窗（`#121F32`，遮罩 `#BB040912`）：标题 `暂时无法获取频道配置`，正文 `请检查网络连接，应用将自动重试（无需手动填写地址）`，主按钮 `立即重试` 默认获焦，支持遥控器确定键触发 | 补齐原型缺失的首装断网场景；定时自动重试与双版本缓存回退将在票据 05 完善 |
| **全线路播放失败提示** | `.center > .dialog`（`#121F32`）：标题 `当前频道暂时无法播放`，正文 `按确定键重试，按上下键切换频道`，按钮 `重新连接`（蓝底 `#1166DC` + 浅蓝描边 `#A5D8FF`） | 视觉色值、圆角、三米可读大字与固定中文文案完全对齐原型；弹窗出现时焦点自动落到 `重新连接` 按钮，遥控器 `DPAD_CENTER` / `ENTER` 直接触发重试 | 保持与原型一致；上下键切台脱离故障台、首帧/卡顿阈值与低频后台重试将分别由票据 02、06 接入 |

### 二、测试条件与实测结果

#### 1. 模拟测试（JVM 单测 + MockWebServer + Robolectric Android 6.0）

- **环境**：macOS（Apple Silicon），JDK 21.0.2，Gradle 8.11.1，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。
- **测试命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug
  ```
- **覆盖用例与结果**：
  - `OkHttpRemoteConfigFetcherTest`（4 项通过）：验证对齐 `contracts/example.json` 的公开静态 JSON 解析、相对台标路径解析、`If-None-Match`/`304`、非法 `schemaVersion`/缺失 `defaultChannelId` 拒绝、HTTP 500 脱敏错误码（管理 API 未启动场景）。
  - `OnlineConfigRepositoryTest`（4 项通过）：验证默认配置入口为 `https://demo.invalid/config.json`、更换 `defaultChannelId` 后全新启动切换默认频道生效、首装配置不可达与恢复重试、`304`/失败不破坏已就绪配置。
  - `LivePlaybackCoordinatorTest`（5 项通过）：验证可替换 `LivePlayer` 接口按 `priority` 选线、首帧/播放状态迁移、主线失败自动切备线、全线失败与重试、并发切台旧 `requestId` 不抢播、宿主停止/恢复停播重连、以及 `PlaybackRequest.toString()` 脱敏。
  - `LiveViewModelTest`（4 项通过）：验证首次启动免输入拉取配置并播放默认台、更换默认台全新启动播放新台、首装断网提示与恢复、全线路失败提示与重试。
  - `MainActivityLaunchTest`（3 项通过，Robolectric API 23）：验证应用桌面名称“家视”、图标与 TV Banner 非零有效、`touchscreen` 非必需、`LEANBACK_LAUNCHER` + `LAUNCHER`、全屏启动自动播放默认频道、首装失败与播放失败文案及遥控器 `DPAD_CENTER` 重试。
- **构建产物**：`android/app/build/outputs/apk/debug/app-debug.apk` 编译生成成功。

#### 2. 真实网络测试

- **状态**：未执行（本次仅完成本地 MockWebServer 模拟测试，仓库及构建内未包含任何真实直播源）。

#### 3. 电视真机测试（未验证项）

以下项目需要后续在 Android 6.0+ 电视或盒子真机配合家庭测试源实测，当前明确标记为**未验证**：
- 老款 Android 6.0 电视真机安装 `app-debug.apk` 后，桌面实际图标清晰度、TV Banner 展示效果与三米外文字可读性；
- Media3 `ExoPlayer` 在真实家庭网络下的视频硬解/软解画面、音频输出与声画同步；
- A01/A13 涉及的真机冷启动首帧耗时（目标 ≤ 3 秒）、实体遥控器红外/蓝牙按键兼容性与厂商桌面兼容差异。
