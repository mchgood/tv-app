# 票据 02：遥控器换台与频道记忆（Issue #2）验收记录

- **对应用户故事**：Q3、Q8、Q13
- **对应验收场景**：A02、A03
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`minSdk = 23` Android 6.0，`compileSdk = 35`，`targetSdk = 35`）
- **分支**：`ticket/02-channel-switching`

## 一、实现与原型核对摘要

1. **频道顺序导航（`com.hometv.app.channel.ChannelNavigator`）**：
   - 按远端配置 `channels` 顺序实现上一台 / 下一台循环换台（首尾循环），支持按 `channel.number` 及数字输入串（兼容前导零如 `02`）直达查找。
   - 冷启动初始频道解析：优先恢复本机记忆的上次直播频道；无记录或该频道在新配置中已被删除时，严格回退至维护者指定的**默认频道**（`defaultChannelId`），不擅自回退为列表第一台。
2. **本机频道记忆持久化（`ChannelMemoryStore` + `DataStoreChannelMemoryStore`）**：
   - 通过 Jetpack DataStore Preferences 持久化 `last_live_channel_id`（仅记录直播频道，点播不覆盖），并在 `HomeTvApplication` 默认容器装配；底层 IO 异常时降级为空记录，确保不阻塞正常直播。
3. **数字键输入缓冲与右上角回显（`DigitInputBuffer` + `activity_main.xml`）**：
   - 支持遥控器数字键 `0`–`9`（含小键盘数字键）缓冲输入并在右上角大字胶囊浮层实时回显。
   - 对齐原型 `prototype/tv.js`：850ms 无新按键自动确认切台；达到最大位数（默认 4 位）或按确定键立即切台；按返回键取消当前输入；输入不存在频道号时弹出轻提示“没有这个频道”（1800ms 自动隐藏）且不中断当前正在播放的频道。
4. **快速连续换台防抖与只播最后选中（`LiveViewModel` + `LivePlaybackCoordinator`）**：
   - 上下键 / 频道加减键快速连按时，界面目标频道立即更新，起播操作经 220ms 防抖合并并取消前序待播任务，仅对最后一个选定频道发起播放并保存记忆；结合 `LivePlaybackCoordinator` 的 `requestId` 会话隔离机制，确保前序迟到播放/错误事件不会抢回画面与声音。
   - 全线路播放失败弹窗态下，仍允许按上下键或数字键脱离故障频道切换至其他频道。

## 二、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + MockWebServer + Robolectric Android 6.0）

- **测试环境**：macOS（Apple Silicon），JDK 21.0.2，Gradle 8.11.1，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。
- **测试数据源**：仅使用本地 `MockWebServer` 与 `https://demo.invalid/...` 占位地址，无任何硬编码直播源或凭据。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：全部 10 个测试套件共 **41 项单元测试全部通过**（0 失败，0 跳过），`assembleDebug` 编译通过。
  - **新增票据 02 测试（21 项）**：
    - `ChannelNavigatorTest`（5 项）：上下循环换台、空/单频道边界、未知当前台兜底、频道号与前导零数字直达、冷启动记忆恢复与删除后回退 `defaultChannelId`。
    - `DataStoreChannelMemoryStoreTest`（2 项）：跨 DataStore 实例读写持久化模拟冷启动恢复、忽略空白 ID 与清除记忆。
    - `DigitInputBufferTest`（4 项）：850ms 超时提交与连续输入重置计时、达最大位数立即提交、确定键立即提交与清除取消、忽略非法数字。
    - `LiveViewModelChannelSwitchingTest`（6 项）：按远端顺序循环换台与记忆保存、快速连按防抖仅起播最后选中且忽略迟到事件、数字键 850ms 自动切台/确定键直达/无效号“没有这个频道”提示不中断播放、取消或上下键清空数字缓冲、冷启动恢复上次频道与删除后回退默认台（A02）、全线路失败浮层按上下键脱离故障台。
    - `MainActivityChannelSwitchingTest`（4 项，Robolectric API 23）：`HomeTvApplication` 默认装配 `DataStoreChannelMemoryStore`、`DPAD_UP/DOWN` 与 `CHANNEL_UP/DOWN` 快速连按防抖仅播末台、数字键右上角回显与确认/取消/无效提示、故障态上下键脱离与跨实例冷启动恢复/删除回退。
  - **既有票据 01 回归测试（20 项）**：`OkHttpRemoteConfigFetcherTest`（4）、`OnlineConfigRepositoryTest`（4）、`LivePlaybackCoordinatorTest`（5）、`LiveViewModelTest`（4）、`MainActivityLaunchTest`（3）全部通过。

### 2. 真实网络测试

- **状态**：未执行（本次仅完成本地 MockWebServer 模拟测试，不包含真实直播源）。

### 3. 电视真机测试（未验证项）

以下项目需在 Android 6.0+ 电视或盒子真机配合家庭测试源实测，当前明确标记为**未验证**：
- 实体红外/蓝牙遥控器方向键、频道加减键及数字键的按键映射与长按重复速率实测；
- 真实播放流连续快速换台（100 次换台稳定性与换台首帧耗时 ≤ 2 秒目标）以及声画完全切换无残音验证；
- 三米观看距离下右上角数字输入回显浮层的字号、位置与可读性；
- 完整 A02 中“看点播后退出再冷启动恢复上次直播频道并保留点播续播”需待 P4 点播功能交付后联合验收。
