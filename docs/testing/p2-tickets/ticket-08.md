# 票据 08：换台信息栏与直播视觉体验（Issue #8）验收记录

- **对应用户故事**：Q10、Q14
- **对应验收场景**：A03、A06
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`minSdk = 23` Android 6.0，`compileSdk = 35`，`targetSdk = 35`）
- **分支**：`ticket/08-channel-overlay`

## 一、实现与原型核对摘要

1. **纯逻辑展示状态与格式化（`com.hometv.app.ui.overlay.ChannelInfoBarState`）**：
   - 将当前频道、实时时钟（`HH:mm`，基于 `SimpleDateFormat` 与可注入时区/时钟，兼容 Android 6.0 API 23）及可选 `ProgramGuideInfo` 映射为不可变展示状态。
   - 频道号统一按至少 3 位补零格式化（如 `1 → 001`、`15 → 015`、`108 → 108`、`1024 → 1024`）；提供缺台标或加载失败时的清晰频道缩写生成逻辑（如 `CCTV-9 纪录 → CCTV-9`、`自然 → 自然`）。
   - 有节目单时映射当前节目、起止时间、钳制在 `0..100` 的播放进度、下一节目及开始时间；缺节目单或字段为空时不输出空白占位，确保节目区域干净隐藏。
2. **精确 3000ms 自动隐藏计时器（`com.hometv.app.ui.overlay.ChannelInfoBarTimer`）**：
   - 基于协程实现、支持测试虚拟时钟调度；每次换台/起播立即展示信息栏并重置计时器，连续换台仅在最后一次换台后精确 `3000ms` 自动隐藏。
   - 支持手动立即隐藏（如按返回键、打开主菜单/频道列表等其他浮层或宿主停止）并取消未到期定时任务。
3. **底部半透明换台信息栏视觉与控制器（`ChannelInfoBarController` + `overlay_channel_info_bar.xml`）**：
   - 挂载到 `activity_main.xml` 预留的 `infoBarContainer`，使用底部向上淡出的深色半透明渐变遮罩（`bg_info_bar_shade.xml`），仅覆盖屏幕底部区域，不遮挡直播中心画面。
   - 对齐 `prototype/tv.css` 深色高对比规范：补零频道号 `56sp`、频道名称 `31sp` 粗体纯白加微弱阴影、当前时间 `24sp`、节目文字 `19sp`、底部轻量遥控提示 `14sp`，面向客厅三米观看距离可读性优化。
   - 通过 Coil 异步加载台标并按代次（generation）防串图；台标缺失或加载失败时平滑展示深蓝圆角徽章内的电视图标与频道缩写占位，绝不显示破图或阻塞播放。
   - 根容器与所有子视图均显式禁用焦点与点击（`focusable="false"`、`clickable="false"`、`descendantFocusability="blocksDescendants"`），确保不抢焦点、不拦截遥控器按键。
4. **状态流与主界面接入（`LiveUiState` + `LiveViewModel` + `MainActivity`）**：
   - `LiveUiState` 向后兼容新增 `infoBarVisible` 与 `currentProgramGuide` 字段；`LiveViewModel` 在首次起播、上下键换台、数字直达及直接选台时触发信息栏并重置 3000ms 计时，打开非空浮层、进入故障弹窗或宿主 `onStop` 时立即隐藏。
   - `MainActivity` 在全屏直播态按返回键且信息栏可见时优先立即隐藏信息栏（不退出应用），并在 `onDestroy` 时取消未完成的 Coil 台标请求。

## 二、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + MockWebServer + Robolectric Android 6.0）

- **测试环境**：macOS（Apple Silicon），JDK 21.0.2，Gradle 8.11.1，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。
- **测试数据源**：仅使用本地 `MockWebServer`、`https://demo.invalid/...` 占位地址与测试用 `FakeImageLoader`，无任何硬编码直播源或凭据。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：合并最新 `feat/p2-live-core`（含票据 01、02、03、05、07、09）后，全部 35 个测试套件共 **138 项单元测试全部通过**（0 失败，0 跳过），`assembleDebug` 编译通过。
  - **新增票据 08 测试（5 个套件共 20 项）**：
    - `ChannelInfoBarTimerTest`（4 项）：2999ms 保持可见且满 3000ms 自动隐藏、连续换台重置计时仅末次后 3000ms 隐藏、手动 `hide()` 取消定时并支持重新展示、`cancel()` 清理定时。
    - `ChannelInfoBarStateTest`（6 项）：补零频道号、按时区格式化 `HH:mm`、缺台标缩写生成、完整节目单与进度条范围钳制、缺台标与缺节目单时无空白占位、不可见或空频道返回隐藏状态。
    - `LiveViewModelInfoBarTest`（4 项）：首次起播展示与 3000ms 隐藏、连续换台实时刷新最新频道并在末次后精确 3000ms 隐藏、数字直达同步节目单且缺节目单优雅返回 `null` 不阻塞播放、手动隐藏/打开其他浮层/故障弹窗/`onHostStop` 立即隐藏信息栏。
    - `ChannelInfoBarControllerTest`（4 项，Robolectric API 23）：完整信息渲染与 Coil 台标加载成功且全树不抢焦点不拦截点击、缺台标/缺节目单时不发请求且节目单区域完全 `GONE`、台标加载失败回退缩写占位无破图、连续换台取消旧台标请求并正确切换隐藏态。
    - `MainActivityInfoBarTest`（2 项，Robolectric API 23）：首播自动展示底部信息栏并满 3 秒隐藏及连续换台只显末台且重置 3 秒计时、信息栏可见时按返回键立即隐藏不退出应用且不与故障弹窗重叠。
  - **既有票据回归测试（30 个套件共 118 项）**：票据 01、02、03、05、07、09 全部既有测试套件无一回归（含主菜单/双栏频道列表、返回分层退出、开机自启与休眠唤醒）。

### 2. 真实网络测试

- **状态**：未执行（本次仅完成本地 MockWebServer 与 FakeImageLoader 模拟测试，不包含真实台标图片服务与真实直播流）。

### 3. 电视真机测试（未验证项）

以下项目需在 Android 6.0+ 电视或盒子真机配合家庭测试源实测，当前明确标记为**未验证**：
- 1080p / 4K 不同尺寸电视屏幕三米观看距离下的底部半透明遮罩通透度、台标尺寸、大字频道号与频道名称的实际可读性；
- 真实电视解码播放视频画面（含高亮/暗场画面）之上叠加底部渐变信息栏的视觉对比度与无卡顿表现；
- 真实网络加载外部 PNG/WebP 台标（含弱网超时或 404 链接）时的平滑降级表现及不阻塞直播验证；
- 接入 P5 真实节目单（EPG）服务后的跨分钟时间刷新与节目进度条联动验收（完整 A06）。
