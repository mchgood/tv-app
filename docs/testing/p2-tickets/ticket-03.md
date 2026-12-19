# 票据 03：主菜单与双栏频道列表（Issue #3）验收记录

- **对应用户故事**：Q7、Q8、Q9、Q14、Q32
- **对应验收场景**：A03
- **构建与版本**：`com.hometv.app` `0.1.0-p2`（`minSdk = 23` Android 6.0，`compileSdk = 35`，`targetSdk = 35`）
- **分支**：`ticket/03-channel-navigation`

## 一、实现与模块边界摘要

1. **左侧主菜单浮层（`MainMenuOverlayController` + `MainMenuItem` + `overlay_main_menu.xml`）**：
   - 全屏按左键（`KEYCODE_DPAD_LEFT`）呼出左侧主菜单，悬浮于正在播放的直播画面左侧，原直播持续播放不中断。
   - 按原型固定顺序展示 7 项：**电视直播、电影、电视剧、搜索、我的收藏、观看历史、设置**，对应 Lucide 矢量图标（`ic_menu_tv` / `ic_menu_film` / `ic_menu_clapperboard` / `ic_menu_search` / `ic_menu_star` / `ic_menu_history` / `ic_menu_settings`）。
   - 点击“电视直播”关闭浮层回到直播；P2 阶段未交付项（电影、电视剧、搜索、观看历史）点击给出友好中文轻提示且不中断直播；为“我的收藏”和“设置”预留清晰回调（`onOpenFavorites`、`onOpenSettings`）供票据 04 和 09 接入。
   - 上下键移动焦点首尾钳制无焦点死角，确定键触发，右键/左键或返回键关闭菜单回到全屏直播；菜单关闭时自动消费配对的确定键 `ACTION_UP` 防止穿透。
2. **双栏频道列表浮层（`ChannelListOverlayController` + `ChannelListModel` + `overlay_channel_list.xml`）**：
   - 全屏短按确定键（`KEYCODE_DPAD_CENTER` / `KEYCODE_ENTER`）打开左分类右频道的双栏频道列表，原直播持续播放不中断。
   - 左侧分类栏固定首两项为“我的收藏”、“全部频道”，其后按远端配置 `channels` 中 `group` 首次出现的原始顺序去重排列；右侧频道栏严格按远端顺序展示两位补零频道号（如 `01`、`02`、`15`）、频道名称、当前播放无线电波标记（`ic_playing_radio`）及为票据 04 预留的收藏星标位（`★`）。
   - 打开默认定位到“全部频道”并将焦点落在当前正在播放的频道上；空收藏分类展示“暂无收藏”，按右键焦点保持在左栏避免焦点死角；收藏集合动态清空时自动回退焦点至左栏。
   - 按确定键选台时：若选中当前正在播放的频道仅关闭浮层不重复重载播放器；若选中新频道则立即切台、保存本机频道记忆并关闭浮层。
3. **返回键分层关闭与双击退出策略（`BackPressHandler`）**：
   - 优先级：数字键输入态取消数字缓冲 → 关闭当前导航浮层回到全屏直播 → 全屏状态下 `2000 ms` 内连续两次按返回键退出应用（首次弹出中文提示“再按一次返回键退出家视”，超过 `2000 ms` 或执行其他遥控操作后重置计时）。
4. **长按确定扩展点（`CenterKeyLongPressDetector` + `LiveUiState.favoriteChannelIds`）**：
   - 全屏与频道列表右栏共用 `650 ms` 长按确定检测器（忽略 `repeatCount > 0`），长按触发后置位消费并拦截抬起短按，窗口失焦/返回/停播时清理定时，彻底杜绝票据 04 接入长按收藏时误弹频道列表。

## 二、原型视觉与焦点规范核对（对照 `prototype/tv.css` / `prototype/tv.js`）

| 核对维度 | 原型规范 | Android 实现值 | 核对结果 |
| --- | --- | --- | --- |
| 侧边浮层底色 | `#081322f5`（约 96% 深灰黑底） | `@color/bg_side_panel` (`#F5081322`) | 一致 |
| 根画布 / 全屏页底色 | `#0A1019` / `#0B111C` | `@color/bg_root` / `@color/bg_screen` | 一致 |
| 主菜单宽度 / 频道列表宽度 | `500px` / `980px`（1920×1080 基准） | `250dp` / `490dp`（左分类栏 `142dp`） | 一致 |
| 主文字 / 次要文字 / 激活色 | `#FFFFFF` / `#CAD5E6` / `#75BCFF` | `@color/text_primary` / `@color/text_secondary` / `@color/accent_active` | 一致 |
| 焦点态（蓝底 + 浅蓝描边） | `#1166DC` + `4px #A5D8FF` | `bg_side_item.xml`：`@color/focus_fill` (`#1166DC`) + `2dp @color/focus_stroke` (`#A5D8FF`) | 一致 |
| 滚动列表聚焦缩放 | `.stack button.sel { transform: none }` | 主菜单与双栏频道列表项均固定 `scaleX = 1f, scaleY = 1f`，关闭 `RecyclerView.itemAnimator` 防闪烁抖动 | 一致 |
| 字体大小（三米可读） | 正文 `32px`、标题 `42px`、次要 `25px` | 正文 `18sp`、面板标题 `22sp`、频道号 `15sp`、提示 `14sp` | 一致 |
| 导航无焦点死角 | 首尾钳制、左右切栏不逃逸 | 由 `MainMenuOverlayController` 与 `ChannelListModel` 显式钳制并处理空分类 | 一致 |

## 三、测试条件与实测结果

### 1. 模拟测试（JVM 单测 + MockWebServer + Robolectric Android 6.0）

- **测试环境**：macOS（Apple Silicon），JDK 21.0.2，Gradle 8.11.1，Android SDK `android-35` / `build-tools 35.0.0`，Robolectric SDK 23（模拟 Android 6.0）。
- **测试数据源**：仅使用本地 `MockWebServer` 与 `https://demo.invalid/...` 占位地址，无任何硬编码直播源或凭据。
- **执行命令**：
  ```bash
  export JAVA_HOME=$(mise where java@21.0.2)
  export ANDROID_HOME="$HOME/Library/Android/sdk"
  cd android && ./gradlew testDebugUnitTest assembleDebug --max-workers=1
  ```
- **实测结果**：全部 **21 个测试套件共 80 项单元测试全部通过**（0 失败，0 跳过），`assembleDebug` 编译打包通过。
  - **新增票据 03 测试（5 个套件共 19 项）**：
    - `BackPressHandlerTest`（4 项）：数字输入优先取消、逐层关闭各导航浮层、全屏 `2000 ms` 内连按两次退出与超时重置、`reset()` 防误退出。
    - `CenterKeyLongPressDetectorTest`（3 项）：`650 ms` 内短按触发、按住达 `650 ms` 触发长按并忽略 `repeatCount` 与抬起短按、`cancel()` 清理定时器。
    - `ChannelListModelTest`（5 项）：分类顺序（我的收藏、全部频道 + 远端原始顺序）与默认聚焦正在播放台、左右切栏与上下首尾钳制、空收藏右栏空态与按右键不丢焦点、选中正在播放台返回 `AlreadyPlaying` 与选中新台返回 `SwitchToChannel`、收藏清空时焦点安全回退左栏。
    - `LiveViewModelNavigationTest`（3 项）：主菜单与频道列表开关期间直播不中断、列表选同台不重载与选新台立即切台并持久化、主菜单 7 项顺序与交互提示。
    - `MainActivityNavigationTest`（4 项，Robolectric API 23）：左键呼出主菜单 7 项与深色背景/不缩放/上下移动/右键关闭、短按确定呼出双栏列表与远端顺序/补零频道号/同台不重载/空收藏/按分类选台、长按确定 `650 ms` 不误弹频道列表、返回分层关闭与 `2000 ms` 双击退出应用。
  - **既有回归测试（16 个套件共 61 项）**：票据 01、02、07 全部既有测试套件无回归，全部通过。

### 2. 真实网络测试

- **状态**：未执行（本次仅使用本地 `MockWebServer` 验证配置加载与导航交互，不含真实直播源）。

### 3. 电视真机测试（未验证项）

以下项目需在 Android 6.0+ 电视或盒子真机实测，当前明确标记为**未验证**：
- 三米观看距离下主菜单与双栏频道列表的实际可读性、对比度、半透明叠层对底层视频硬件解码合成层的渲染效果；
- 实体遥控器焦点响应耗时（≤ 100 ms）与双栏列表打开耗时（≤ 300 ms）性能指标；
- 长频道列表（如 100+ 频道）在低内存 Android 6.0 电视上连续快速滚动时的帧率与流畅度；
- 真机上全屏连续两次按返回键退出至电视桌面的完整体验。
