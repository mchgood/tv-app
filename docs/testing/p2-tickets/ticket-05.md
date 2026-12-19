# 票据 05：远端配置缓存与故障回退（Issue #5）验收记录

- **对应用户故事**：Q15、Q18、Q24、Q40
- **对应验收场景**：A01、A04
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`versionCode = 1`），`minSdk = 23`（Android 6.0），`compileSdk = 35`，`targetSdk = 35`
- **实现模块**：
  - `com.hometv.app.config.RemoteConfigValidator`：严格校验 `schemaVersion`（当前仅支持 `1`）、非空 `channels`、频道/线路编号非空且无重复、频道名称与分组非空、每个频道至少一条有效播放线路、`defaultChannelId` 存在于 `channels`、播放超时与重试参数合法（`firstFrameMs > 0`、`stallMs > 0`、`retryMs > 0` 且在安全范围内），失败返回脱敏错误码与结构化中文错误原因，拒绝覆盖当前有效配置。
  - `com.hometv.app.config.ConfigCacheStore` / `FileConfigCacheStore`：基于 `filesDir/config_cache` 的双版本持久化（`current` 当前有效版本 + `previous` 上一有效版本，含 `etag` 与 `updatedAtMs`）；写入使用“临时文件 + `fd.sync()` + 原子重命名替换”（兼容 Android 6.0 API 23），防止断电损坏；支持回退到 `previous` 及损坏文件安全隔离。
  - `com.hometv.app.config.CachedConfigRepository`：实现冻结接口 `ConfigRepository`，支持首装无缓存中文提示与定时自动重试、有缓存冷启动立即发出本机缓存先播并后台携带 `If-None-Match` 静默刷新、超时/错误响应/非法配置拒覆盖、校验通过后原子切换并保留上一有效版本。
  - `HomeTvApplication`、`MainActivity` 与 `LiveViewModel` 接入：应用默认装配 `CachedConfigRepository` + `FileConfigCacheStore`；首装重试成功后无需按键自动播放默认频道；后台刷新生效且当前正在稳定播放的频道仍存在、当前播放线路仍有效时不打断稳定直播，全线路失败时自动用新线路恢复，当前频道被移除或线路下线时平滑切换。

---

## 一、验收标准核对

| 验收标准 | 模拟测试结论 | 关键验证用例 |
| --- | --- | --- |
| 首装断网显示中文提示并定时重试，恢复后无需按键即播放 | 通过（模拟） | `CachedConfigRepositoryTest`、`LiveViewModelConfigCacheTest`、`MainActivityLaunchTest` |
| 有缓存时先播再刷新，服务超时但播放源可达时仍有画面和声音 | 通过（模拟） | `CachedConfigRepositoryTest`、`LiveViewModelConfigCacheTest`、`MainActivityLaunchTest` |
| 错误版本、空频道表和无效默认台不能覆盖有效配置 | 通过（模拟） | `RemoteConfigValidatorTest`、`CachedConfigRepositoryTest` |
| 新配置校验成功后整体切换，保留上一有效版本，稳定直播不中断 | 通过（模拟） | `FileConfigCacheStoreTest`、`CachedConfigRepositoryTest`、`LiveViewModelConfigCacheTest` |

---

## 二、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + MockWebServer + 临时目录 + Robolectric Android 6.0）

- **环境**：macOS（Apple Silicon），JDK 21.0.2，Gradle 8.11.1，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。测试仅使用本地 `MockWebServer`、`https://demo.invalid` 占位地址与 JUnit `TemporaryFolder`，未包含任何真实直播源或服务器凭据。
- **测试命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：9 个测试套件共 44 项单元测试全部通过（0 失败、0 跳过），`assembleDebug` 编译通过。
  - `RemoteConfigValidatorTest`（8 项通过）：覆盖合法配置、未知 `schemaVersion`、空频道表、频道编号为空/重复、频道名/分组为空、空线路/线路编号空/同频道线路编号重复/线路地址空/负优先级、无效 `defaultChannelId`、非法超时与重试参数，以及中文错误原因不泄露播放地址。
  - `FileConfigCacheStoreTest`（5 项通过）：覆盖空目录读取、双版本原子写入与跨实例持久化、无残留 `.tmp` 临时文件、相同配置重复保存不冲掉 `previous`、`rollbackToPrevious()` 原子回退与无上一版保护、`current` 文件断电损坏时安全忽略并保留有效 `previous`。
  - `CachedConfigRepositoryTest`（5 项通过）：覆盖首装无缓存失败进入 `FirstInstallFailed` 并按间隔自动重试至恢复、有缓存冷启动立即发出 `ConfigSource.CACHE` 同时后台携带 `If-None-Match` 静默刷新且超时不阻塞、服务端超时/错误版本/空频道表/无效默认台/重复 ID 拒绝覆盖有效配置、校验通过后原子切换 `current`/`previous` 并支持回退、`current` 损坏自动恢复 `previous`。
  - `LiveViewModelConfigCacheTest`（5 项通过）：覆盖首装断网定时自动重试恢复后无需按键自动播放默认台、有缓存冷启动先播且后台刷新超时不中断、后台刷新成功且当前频道与线路有效时不打断稳定直播（播放器 0 次 `stop()`、无重播）同时更新频道元数据、全线路失败后后台新配置自动恢复起播、当前频道被删除或线路被替换下线时平滑切换。
  - `MainActivityLaunchTest`（4 项通过，Robolectric API 23）：新增验证 `HomeTvApplication` 默认装配 `CachedConfigRepository` 与 `FileConfigCacheStore`，且有本机缓存时配置服务返回 503 仍可正常先播无故障弹窗。
  - 既有回归测试全部通过：`OkHttpRemoteConfigFetcherTest`（4 项）、`OnlineConfigRepositoryTest`（4 项）、`LivePlaybackCoordinatorTest`（5 项）、`LiveViewModelTest`（4 项）。

### 2. 真实网络测试

- **状态**：未执行（本次仅使用本地 `MockWebServer` 与 `demo.invalid` 占位源验证，未接入真实配置服务器与真实直播流）。

### 3. 电视真机测试（未验证项）

以下项目需在 Android 6.0+ 电视或盒子真机配合家庭真实测试环境验证，当前明确标记为**未验证**：
- 有缓存冷启动从点击图标到真实直播画面首帧的端到端耗时（目标 ≤ 3 秒）；
- 真机断电/强杀进程场景下底层文件系统原子替换落盘与重启恢复表现；
- 真实家庭网络阻断配置服务器（保持直播源可达）时，长时间连续播放与画面声音稳定性；
- 真实网络断网后恢复连接时，首装自动重试并进入真机视频硬解/软解的完整体验。
