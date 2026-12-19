# 票据 09 验证记录：开机自启与休眠恢复（Issue #9）

- **用户故事**：Q34
- **对应验收场景**：A13
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`versionCode = 1`），`minSdk = 23`（Android 6.0），`compileSdk = 35`，`targetSdk = 35`
- **涉及模块**：
  - `com.hometv.app.power.AutoStartPreferences` / `DataStoreAutoStartPreferences`
  - `com.hometv.app.power.AutoStartManager`
  - `com.hometv.app.power.BootCompletedReceiver`（`AndroidManifest.xml` 声明 `RECEIVE_BOOT_COMPLETED` 且默认 `android:enabled="false"`）
  - `com.hometv.app.power.ScreenStateReceiver` / `PlaybackLifecycleController`
  - `com.hometv.app.ui.overlay.SettingsOverlayController` 与 `res/layout/overlay_settings.xml`
  - `com.hometv.app.ui.MainActivity`（接入电源生命周期控制器与设置面板挂载点）

---

## 一、实现与验收标准对照

| 验收标准 | 实现方式 | 模拟验证结论 |
| --- | --- | --- |
| 自启默认关闭，在支持设备上开启后重启进入直播，关闭后不再自动启动 | `DataStoreAutoStartPreferences` 默认 `false`；`BootCompletedReceiver` 在 `AndroidManifest.xml` 默认 `android:enabled="false"`；通过 `AutoStartManager` 持久化开关并同步调用 `PackageManager.setComponentEnabledSetting` 启停组件；`BootCompletedReceiver` 收到 `ACTION_BOOT_COMPLETED` / `ACTION_LOCKED_BOOT_COMPLETED` 时二次核对开关，开启才以 `FLAG_ACTIVITY_NEW_TASK` 拉起 `MainActivity` | 已通过模拟测试验证 |
| 休眠停止播放，唤醒和后台返回时自动重连且无双重声音 | `PlaybackLifecycleController` 统一协调 Activity `onStart`/`onStop` 与系统 `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON` 广播；休眠或退后台立即停播释放音频输出，且通过 `isHostStarted`、`isScreenOn`、`isPlaybackSuspended` 幂等保护确保多事件连续到达时仅停播一次、仅重连一次，后台亮屏不误恢复 | 已通过模拟测试验证 |
| 记录实测设备、系统及厂商限制，不支持自启时手动启动仍可用 | `AutoStartManager` 与 `BootCompletedReceiver` 对 `PackageManager` 限制或后台拉起异常均做安全兜底，不崩溃且不中断直播；设置面板明确提示“开机自启受部分电视厂商系统限制，关闭或受限时可从桌面手动打开”；下节单列 Android 6.0 与厂商真机未验证项 | 模拟异常兜底已验证；真机实测列为未验证项 |

---

## 二、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + MockWebServer + Robolectric Android 6.0 / API 23）

- **环境**：macOS（Apple Silicon），JDK 21.0.2，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。
- **播放源与网络条件**：本地 `MockWebServer` 返回无害占位配置（`https://demo.invalid/...`），配合 `FakeLivePlayer` 验证停播与起播会话次数，无任何硬编码直播源或真实凭据。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：合并最新 `feat/p2-live-core` 后全量 25 个测试类共 **98 项测试全部通过（0 失败，0 跳过）**，`app-debug.apk` 构建成功。其中票据 09 新增 5 个测试类共 **13 项测试**：
  - `DataStoreAutoStartPreferencesTest`（1 项通过）：验证本机自启偏好默认 `false`，开启与关闭后持久化并可重读。
  - `AutoStartManagerTest`（2 项通过，Robolectric API 23）：验证开启/关闭同步持久化并切换 `BootCompletedReceiver` 为 `COMPONENT_ENABLED_STATE_ENABLED` / `COMPONENT_ENABLED_STATE_DISABLED`；验证厂商 ROM 抛出 `SecurityException` 时安全兜底返回 `restrictedBySystem = true`，不崩溃且不影响手动启动。
  - `BootCompletedReceiverTest`（4 项通过，Robolectric API 23）：验证 Manifest 声明 `RECEIVE_BOOT_COMPLETED` 且 `BootCompletedReceiver` 默认禁用；开关关闭时不启动 `MainActivity`；开关开启时收到 `ACTION_BOOT_COMPLETED` / `ACTION_LOCKED_BOOT_COMPLETED` 均以 `FLAG_ACTIVITY_NEW_TASK` 启动 `MainActivity`；忽略无关广播。
  - `PlaybackLifecycleControllerTest`（3 项通过，Robolectric API 23）：验证首次启动不重复起播、前后台切换停播并精确重连一次；验证 `SCREEN_OFF`/`onStop` 与 `SCREEN_ON`/`onStart` 两种先后到达顺序均幂等停播与精确重连一次（无双重声音），且后台熄屏再亮屏不恢复播放；验证老款电视仅发 `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON` 而不回调 `onStop` 时仍立即停播与精确重连，以及 API 23 动态注册/注销安全性。
  - `SettingsAndPowerLifecycleIntegrationTest`（3 项通过，Robolectric API 23）：验证遥控器打开设置面板（深灰黑底、大字、蓝色焦点）、默认聚焦“开机自动启动”且显示“已关闭”与厂商限制提示、确定键切换开关同步组件状态、返回键关闭设置；验证 `MainActivity` 收到息屏/退后台与亮屏/回前台事件时的停播与单会话重连；验证厂商系统限制修改自启时弹出中文提示且不中断当前直播。
- **开发期发现并修复的 Android 6.0 兼容性问题**：
  - 模拟 API 23 测试中发现 `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` 在 Android < 13 设备上会要求自定义 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` 权限并抛出 `RuntimeException`；已改为 `Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU` 时传入 `Context.RECEIVER_NOT_EXPORTED`，Android 6.0–12 使用标准 `registerReceiver(receiver, filter)`，保障系统 `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON` 广播正常接收。

### 2. 真实网络测试

- **状态**：未执行（本次仅覆盖本地占位配置与模拟播放会话；待后续接入家庭测试流后联合验证休眠唤醒后的真实流重连耗时与首帧表现）。

### 3. 电视真机测试与 Android 6.0 厂商自启限制（未验证项）

以下项目当前受限于无实体电视与老款盒子真机环境，明确标记为**未验证项**，须在家庭验收（A13）阶段逐台设备实测并补充实测表：

1. **Android 6.0 及主流电视厂商开机自启策略差异（未验证）**：
   - 老款小米电视（MIUI TV / PatchWall，Android 6.0+）、海信 VIDAA、创维酷开、TCL、当贝/斐讯/运营商定制机顶盒等设备，常在系统底层拦截第三方应用的 `BOOT_COMPLETED` 广播、限制后台启动 Activity（Android 10+ 后台启动限制），或要求在系统“自启动管理/安全中心”手动加白名单；
   - 部分设备在冷启动前会先进入品牌广告或厂商桌面，可能延迟或丢弃 `BOOT_COMPLETED` 广播；
   - **已做兜底**：应用默认关闭自启；即使厂商系统拦截自启或禁止修改组件状态，也不会触发崩溃或阻塞，家人始终可从电视桌面点击“家视”图标手动启动并直接进入直播。
2. **不同电视待机模式的电源事件差异（未验证）**：
   - 部分电视遥控器按电源键进入“浅待机/息屏不断电”（仅发 `ACTION_SCREEN_OFF`，未必触发 `onStop`，且音频输出若未主动释放会继续通过扬声器或 HDMI 输出声音）；部分盒子则进入深度休眠或重启；
   - 需在真机验证息屏待机后 HDMI/内置扬声器确实完全静音、唤醒后单路清晰出声无叠音与爆音、以及长时间待机唤醒后网络重连恢复表现。
3. **三米外视觉与实体遥控器兼容（未验证）**：
   - 需在老款 Android 6.0 电视真机确认设置面板三米外字号对比度、蓝色焦点框清晰度，以及不同品牌实体遥控器 `MENU` / `SETTINGS` / `BACK` / 方向键键值映射。
