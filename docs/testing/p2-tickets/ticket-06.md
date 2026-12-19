# 票据 06 验证记录：多线路自动选择与故障恢复（Issue #6）

- **对应用户故事**：Q5、Q19、Q20
- **对应验收场景**：A05
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`versionCode = 1`），`minSdk = 23`（Android 6.0），`compileSdk = 35`，`targetSdk = 35`
- **实现分支**：`ticket/06-live-failover`

---

## 一、实现要点与模块边界

1. **本机线路历史与临时降级存储（`playback/LineHistoryStore.kt`、`playback/DataStoreLineHistoryStore.kt`）**
   - 使用 `DataStore<Preferences>` 持久化记录每个频道上次播放成功的播放线路 ID（跨应用重启保留），仅记录频道 ID 与线路 ID，不写入播放地址或请求头凭据；
   - 在内存中维护近期失败线路的冷却时间戳（默认冷却期 `120_000ms`），冷却过期或再次播放成功时自动解除临时降级；
   - 提供 `InMemoryLineHistoryStore` 供纯内存单测复用。
2. **多线路候选排序器（`playback/LineOrderResolver.kt`）**
   - ① 若存在本机上次播放成功线路且未处于近期失败降级期，则排最前；
   - ② 其余未降级线路按远端配置 `priority` 升序排列；
   - ③ 近期失败线路临时降级到末尾（按 `priority` 升序）；全部线路均近期失败时仍保留完整列表参与重试。
3. **默认直播播放协调器（`playback/LivePlaybackCoordinator.kt` / `DefaultLivePlaybackCoordinator`）**
   - 保持 `LivePlaybackCoordinator` 外部契约兼容（含 `LivePlaybackCoordinator(...)` 工厂函数），新增 `updatePolicy(policy)` 与 `updateChannelDefinition(channel)` 供配置更新同步；
   - 首帧超时（默认 `firstFrameMs = 5000ms`）自动切换下一条线路并临时降级失败线路；
   - 播放中连续卡顿（默认 `stallMs = 8000ms`）短时恢复不切线，超阈值时多线路自动切换下一条、单线路自动尝试原地重连恢复；
   - 远端配置更新 `PlaybackPolicy`（`firstFrameMs`、`stallMs`、`retryMs`）后，对当前等待中的计时器立即按剩余时间生效；
   - 稳定播放期间，即使高优先级线路恢复或远端配置刷新，绝不主动打断当前稳定线路；
   - 全部线路失败时停留在当前频道，暴露固定文案“当前频道暂时无法播放。按确定键重试，按上下键切换频道”，允许按确定键立即重试，同时后台按 `retryMs`（默认 `30000ms`）低频自动重试并在恢复后自动播放；`onHostStop()` 时取消低频重试避免后台偷跑与出声；
   - 通过单调递增的 `sessionToken` + `activeRequestId` + 协程取消，保证用户换台后旧频道/旧线路的延迟事件、异步读盘结果与旧低频重试绝对不抢播或覆盖新频道状态。
4. **应用容器与主界面接入（`HomeTvApplication.kt`、`LiveViewModel.kt`、`LiveUiState.kt`、`MainActivity.kt`）**
   - `HomeTvApplication` 默认容器装配 `DataStoreLineHistoryStore`；
   - `LiveViewModel` 在远端配置刷新后将新 `PlaybackPolicy` 与最新频道定义同步至协调器且不打断当前稳定播放；
   - 故障提示浮层状态下支持遥控器确定键（`DPAD_CENTER` / `ENTER`）立即重试，以及上下键（`DPAD_UP`/`DPAD_DOWN`/`CHANNEL_UP`/`CHANNEL_DOWN`）循环换台脱离故障频道。

---

## 二、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + 虚拟时间 `TestScope` + `FakeLivePlayer` + `MockWebServer` + Robolectric API 23）

- **测试环境**：macOS（Apple Silicon），JDK 21.0.2，`ANDROID_HOME=$HOME/Library/Android/sdk`（`android-35` / `build-tools 35.0.0`），Robolectric 4.14.1（SDK 23 模拟 Android 6.0），所有测试流均使用占位地址 `https://demo.invalid/...` 与本地 `MockWebServer`。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：合并最新 `feat/p2-live-core` 后全量回归 19 个测试类、共 **81 项**单元测试全部通过（0 失败、0 跳过），`assembleDebug` 编译通过：
  - `LineHistoryStoreTest`（2/2 通过）：验证 `InMemoryLineHistoryStore` 失败冷却与过期解除、成功清除失败；验证 `DataStoreLineHistoryStore` 跨实例重启持久保留各频道上次成功线路，且失败冷却仅驻留内存。
  - `LineOrderResolverTest`（5/5 通过）：验证无历史按 `priority` 升序、本机上次成功线路优先、近期失败线路临时降级（含上次成功线路降级与冷却过期恢复）、全部线路均近期失败时仍保留完整列表参与重试、已删除历史线路 ID 安全忽略。
  - `DefaultLivePlaybackCoordinatorTest`（10/10 通过）：
    - 首次按 `priority` 尝试，备线成功后本机持久化并下次优先尝试，近期失败线路降级；
    - 首帧超时超过默认 `5000ms` 自动切换下一条线路并临时降级，未超时出首帧不误切；
    - 远端配置动态更新 `firstFrameMs` 阈值立即生效；
    - 播放中短时卡顿恢复不切线，连续卡顿超过默认 `8000ms` 自动切换下一条线路；
    - 单线路连续卡顿超过阈值自动尝试原地恢复重连、远端调整 `stallMs` 立即生效、恢复失败进入 `AllLinesFailed`；
    - 稳定播放期间高优先级线路冷却结束或配置刷新新增更高优先级线路均不打断当前稳定线路；
    - 全部线路失败停留原频道并暴露准确文案“当前频道暂时无法播放。按确定键重试，按上下键切换频道”，后台按 `30000ms` 低频重试并在恢复后自动播放；
    - 全失败等待低频重试期间支持确定键立即重试、远端更新 `retryMs` 立即生效、`onHostStop()` 取消后台低频重试；
    - 换台至新频道后，旧频道的低频重试定时与旧线路延迟事件（`FirstFrameRendered`/`Playing`/`Buffering`/`Error`）绝不抢播或覆盖新频道状态；
    - 异步读取线路历史尚未返回期间快速换台，旧频道历史返回后被 `sessionToken` 拦截绝不抢播。
  - `LiveViewModelTest`（6/6 通过）：含新增验证远端配置刷新同步 `PlaybackPolicy` 立即生效且不打断稳定播放、全线路失败准确文案与上下换台脱离故障台且旧台低频重试不抢播。
  - `MainActivityLaunchTest`（4/4 通过，Robolectric SDK 23）：含新增验证默认 `AppContainer` 注入 `DataStoreLineHistoryStore`、全线路失败浮层支持遥控器下键换台脱离故障台并恢复播放。
  - 其余回归套件全部通过：`LivePlaybackCoordinatorTest`（5/5）、`OkHttpRemoteConfigFetcherTest`（4/4）、`OnlineConfigRepositoryTest`（4/4）、票据 02 换台记忆测试套件（21/21）、票据 07 多协议多格式测试套件（20/20）。

### 2. 真实网络测试

- **状态**：未执行（本次仅使用本地 `MockWebServer` 与 `FakeLivePlayer` 占位流，仓库未包含任何真实直播源）。

### 3. 电视真机测试（未验证项）

以下项目需在 Android 6.0+ 电视或盒子真机配合家庭测试源进一步验证，当前明确标记为**未验证**：
- 真实弱网/限速/断流条件下，Media3 `ExoPlayer` 触发首帧超时（`5s`）与播放中持续缓冲（`8s`）的实际切换耗时、黑屏观感与声画同步；
- 真机上全线路失败后长时间停留原台时，后台低频重试（`30s`）的内存/网络开销及网络恢复后的自动出画表现；
- 真机实体遥控器在故障浮层下连续按确定键重试与上下键换台的按键响应速度与焦点稳定性。
