# 票据 04：频道收藏与收藏列表（Issue #4）验收记录

- **对应用户故事**：Q8、Q9、Q44
- **对应验收场景**：A03、A09
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`minSdk = 23` Android 6.0，`compileSdk = 35`，`targetSdk = 35`）
- **分支**：`ticket/04-channel-favorites`

## 一、实现与模块边界摘要

1. **本机频道收藏持久化（`favorites/ChannelFavoritesStore.kt`）**：
   - 定义 `ChannelFavoritesStore` 接口及 `DataStoreChannelFavoritesStore`（基于 Jetpack DataStore Preferences，有序 JSON 数组持久化频道 ID 列表）、`InMemoryChannelFavoritesStore`（内存实现，供轻量单测与默认测试容器使用）。
   - 收藏数据仅保存在设备本机，绝不向远端上传；应用冷启动重启后完整保留收藏与顺序；不同设备/不同本机目录互相隔离；底层读取 IO 或损坏数据自动降级为空集合，绝不阻塞正常直播。
2. **确定键长按收藏与防误触（复用 `CenterKeyLongPressDetector` + `LiveViewModel` + `MainActivity`）**：
   - 全屏直播画面按住确定键达到 `650 ms`（忽略 `repeatCount > 0`）：切换当前正在播放频道的收藏状态，弹出清晰中文轻提示“已收藏 <频道名>” / “已取消收藏 <频道名>”（`1800 ms` 自动消失），严格拦截抬起事件不触发短按双栏频道列表，且不中断当前直播。
   - 双栏频道列表右栏按住确定键达到 `650 ms`：切换当前聚焦频道的收藏状态并即时同步星标 `★` 与左侧“我的收藏”分类，同样拦截抬起事件不误触短按选台；当“我的收藏”分类最后一个频道被取消收藏时，焦点自动安全回退到左栏分类，抬起事件正常清理按压态。
3. **主菜单“我的收藏”面板与双栏频道列表联动（`FavoritesPanelModel` + `FavoritesOverlayController` + `overlay_favorites.xml`）**：
   - 在 `HomeTvApplication` 默认容器注入 `DataStoreChannelFavoritesStore`，`LiveViewModel` 实时订阅本机收藏流同步至 `LiveUiState.favoriteChannelIds`。
   - 主菜单选择“我的收藏”直接打开悬浮于直播画面左侧的 `FavoritesOverlayController`（挂载在 `secondaryPanelContainer`，浏览与取消收藏均不中断原直播），按远端配置顺序展示收藏频道、补零频道号、当前播放标记及星标 `★`，与双栏频道列表“我的收藏”分类保持完全一致。
   - 支持短按确定选台播放（若选中当前正在播放的频道仅关闭浮层不重载播放器）、长按确定 `650 ms` 取消收藏、按返回键关闭浮层回到直播。
   - 清空所有收藏后展示清晰中文空态提示“暂无收藏频道，长按确定键可收藏”，并将焦点自动落在“查看全部频道”蓝框按钮上（按确定直接切入双栏频道列表“全部频道”），全屏仍可正常上下键循环换台，绝不丢焦点或困死。

## 二、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + MockWebServer + Robolectric Android 6.0）

- **测试环境**：macOS（Apple Silicon），JDK 21.0.2，Gradle 8.11.1，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。
- **测试数据源**：仅使用本地 `MockWebServer` 与 `https://demo.invalid/...` 占位地址，不含任何真实直播源或凭据。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：合并最新 `feat/p2-live-core`（含票据 01、02、03、05、06、07、08、09）后，全部 **42 个测试套件共 171 项单元测试全部通过**（0 失败，0 错误，0 跳过），`assembleDebug` 编译打包通过。
  - **新增票据 04 测试（4 个套件共 13 项）**：
    - `DataStoreChannelFavoritesStoreTest`（4 项）：本机持久化跨实例冷启动恢复与顺序保留、不同本机目录（模拟两台独立设备）收藏与清空互不影响、空白编号忽略与去重幂等、损坏 JSON 异常降级为空集合且后续可正常收藏。
    - `FavoritesPanelModelTest`（3 项）：按远端频道顺序展示收藏并忽略已删除频道、默认聚焦当前播放台与上下首尾钳制及确定键区分同台/新台、取消收藏焦点安全迁移且清空后自动聚焦“查看全部频道”按钮不丢失焦点。
    - `LiveViewModelFavoritesTest`（2 项）：切换当前频道收藏弹出“已收藏/已取消收藏 <频道名>”且不中断直播/不向远端上传（核对 `MockWebServer` 仅 1 次配置请求）、冷启动加载本机收藏与主菜单打开“我的收藏”及清空后仍可切回全部频道并全屏换台。
    - `MainActivityFavoritesTest`（4 项，Robolectric API 23）：
      1. 全屏长按确定 `650 ms` 切换当前台收藏与中文提示，拦截抬起不弹双栏列表，并与频道列表星标 `★` 实时同步；
      2. 双栏频道列表右栏长按确定切换收藏、星标与“我的收藏”分类实时同步，清空最后一个收藏后焦点安全回退左栏且可顺畅切回“全部频道”选台；
      3. 主菜单进入“我的收藏”面板校验列表/星标一致、返回键关闭回直播、短按选台播放、长按取消全部收藏后进入空态提示并聚焦“查看全部频道”一键切入全部频道、全屏上下键正常换台；
      4. 使用真实 `DataStoreChannelFavoritesStore` 重建 Activity 验证冷启动重启保留本机收藏，另一独立本机目录模拟另一台设备完全不受影响。
  - **既有回归测试（38 个套件共 158 项）**：票据 01、02、03、05、06、07、08、09 全部既有测试套件无回归，全部通过。

### 2. 真实网络测试

- **状态**：未执行（本次仅使用本地 `MockWebServer` 验证收藏状态同步与本地隐私隔离，不含真实直播源）。

### 3. 电视真机测试（未验证项）

以下项目需在 Android 6.0+ 电视或盒子真机实测，当前明确标记为**未验证**：
- 实体普通遥控器在电视上按住确定键 `650 ms` 的手感、不同遥控器硬件按键重复频率下长按收藏与短按列表的防误触实测；
- 三米观看距离下“我的收藏”侧栏浮层、收藏星标 `★`、底部中文反馈胶囊及空态“查看全部频道”焦点框的可读性与硬件视频叠层合成表现；
- 真机强杀进程重启、整机断电重启后 DataStore 持久化文件的实际留存情况；
- 两台物理电视接入同一远端配置后，各自本机收藏及清空互不影响的真实家庭联调。
