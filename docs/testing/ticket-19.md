# #19 电视剧选集与自动连播验收记录

- 日期：2026-12-19
- 范围：用户故事 Q2、Q11；验收场景 A07 中电视剧与电影分离、分集解析、选集起播、播完自动连播下一集、末集收尾与遥控器返回恢复直播部分（跨片库归并、观看历史续播与点播自动换源分别在后续票据验收）。

## 模拟测试

- **执行环境**：macOS 本机 JVM（JDK 21.0.2）+ Android SDK 35 + Robolectric 4.x（`sdk = [23]`，模拟 Android 6.0 电视环境）+ OkHttp `MockWebServer` + 受控播放器替身（`FakeLivePlayer` / `FakeVodPlayer`）。
- **测试接缝与覆盖项**：
  1. **电视剧分集解析与片库读取（`SeriesReaderTest` + `MovieTest`）**：
     - 验证 `第01集`、`第 12 话`、`EP03`、`S02E05`、`第2季第04集`、`07`、`08-重逢` 等标签准确提取季号与集号；
     - 验证“高清”“超清蓝光”“正片”“BD1080P”与空标签均返回无集号并被丢弃，不自动编号、不跨集误合并；
     - 验证苹果 CMS 多线路（`$$$`）与乱序分集（`#`）按季号、集号升序聚合多条播放线路，同时过滤非 HTTP 协议与含用户名/密码凭据的地址并去重；
     - 验证自定义 JSON 单季 `episodes` 与多季 `seasons` 数组解析，以及同一混合片库下 `MovieReader` 与 `SeriesReader` 严格分离电影与电视剧；
     - 核对 `EpisodeLine.toString()` 不输出完整播放地址（脱敏）；既有电影单测 `MovieTest`、`MoviePlayerTest` 零破坏全部通过。
  2. **连播状态机与外部回调接缝（`SeriesPlaybackControllerTest`）**：
     - 验证从第 2 集起播，播完触发自动连播第 3 集并返回提示“即将播放 第3集”；
     - 验证末集播完停留在末集并进入 `SERIES_COMPLETED`，不跳到无关作品或回退第 1 集；
     - 验证多季跨季连播（提示“即将播放 第2季 第1集”）、上一集/下一集边界、同集切线保留进度以及 `VodPlaybackObserver` 回调触发（供 #22 / #23 挂载）。
  3. **主菜单入口、海报墙、详情选集与恢复直播（`LiveViewModelNavigationTest`、`SeriesNavigationTest`）**：
     - Robolectric API 23 模拟全屏直播按左、下、下、确定打开「电视剧」海报墙，单库返回 503 时隔离故障仍展示另一库剧集，浏览与选集期间原直播持续播放不中断（`stopCount == 0`）；
     - 进入详情核对剧名、演员、简介、季信息和可聚焦分集按钮，直接点击第 2 集拉起播放器 Intent 并核对季号/集号/地址完全一致；
     - 验证多季剧集切换第二季并选择第 2 季第 2 集起播；
     - 模拟切入全屏点播（`onStop` 暂停后台直播防重音）后退出点播返回前台（`onStart`/`onResume` 自动恢复原直播频道），逐层按返回键回到全屏直播。
  4. **播放器自动连播与遥控控制（`SeriesPlayerActivityTest`）**：
     - Robolectric API 23 直接从第 2 集起播，触发 `STATE_ENDED` 验证播放器无缝加载第 3 集地址并显示“即将播放 第3集”；
     - 触发第 3 集（最后一集）`STATE_ENDED` 验证不再加载其他作品，展示“已播完最后一集”友好卡片并可按返回退出；
     - 验证遥控器暂停/继续、上下集切集、菜单键调出播放内选集浮层切到第 3 集、选集浮层按返回先关闭浮层再按返回退出播放器。
- **执行命令与结论**：
  - `cd android && JAVA_HOME=$(mise where java@21.0.2) ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew testDebugUnitTest assembleDebug --max-workers=1`
  - **合并后回归结果**（已合入最新 `feat/p2-live-core` `bdffb18`，含 #13 与 #20）：共 54 个测试套件、215 项单元测试，**214 项通过、0 失败、0 错误、1 项跳过**（`PublishedConfigTest`，因未启动外部 `HOMETV_SMOKE_PORT` 冒烟静态站进程而按预期跳过）；其中本票新增 10 项测试（`SeriesReaderTest` 4 项、`SeriesPlaybackControllerTest` 2 项、`SeriesNavigationTest` 2 项、`SeriesPlayerActivityTest` 2 项）及既有电影/筛选测试（`MovieTest`、`MoviePlayerTest`、`CatalogFilterEngineTest`、`MovieDialogFilterTest`、`MainActivityNavigationTest`、`LiveViewModelNavigationTest`）全部通过，`assembleDebug` 成功生成 Debug APK。

## 真实网络测试

- 未执行。尚未连接真实公网/家庭内网的苹果 CMS 或自定义 JSON 测试片库拉取真实海报图片与长剧分集流。

## 电视真机测试

- 未执行。尚未在 Android 6.0 电视或电视盒子真机上安装 Debug APK 实测。

## 未验证项

- 真机三米视距下的文字清晰度、深色蓝焦对比度及普通红外/蓝牙遥控器在长剧（如 40+ 集）选集网格中的滚动焦点流畅度；
- 真实 HLS/MP4 剧集在 ExoPlayer 中连续播完自动切集时的真实首帧耗时、音画同步与内存占用；
- 多集连续播放 8 小时稳定性与异常弱网下的切集恢复表现；
- 跨多个片库同名电视剧归并（留待后续片库检索/换源票据）、观看历史自动续播（#22）与播放中自动换源（#23）。
