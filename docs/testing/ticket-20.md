# #20 影视分类、筛选与排序验收记录

- 日期：2026-12-19
- 基线：`feat/p2-live-core` (`15d623d`)
- 对应用户故事与场景：Q11 / A07（电影与电视剧海报墙的类型、地区、年份筛选与最近更新/热度排序）
- 兼容目标：Android 6.0（minSdk 23），普通五向遥控器可完成全部操作，浏览筛选期间不中断直播。

## 模拟测试

执行命令：

```sh
cd android && JAVA_HOME=$(mise where java@21.0.2) ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew testDebugUnitTest assembleDebug --max-workers=1
```

实测结果：构建与打包成功（Debug APK 产物生成），共 205 项测试执行完成：204 项通过、0 项失败、1 项条件跳过（`PublishedConfigTest`，未设置 `HOMETV_SMOKE_PORT` 时的服务端静态烟测）。

### 本票新增与扩展测试覆盖

1. **`CatalogFilterEngineTest`（JVM 单元测试，8 项全部通过）**
   - 动态汇总电影及电视剧片库可用类型、地区、年份并去重排序（年份新到旧，类型与地区确定性排序）。
   - 电影与电视剧样例分别验证单条件与多条件组合筛选、无匹配返回空列表及一键重置恢复全部。
   - 按“最近更新”与“热度”两种方式稳定排序，缺失更新时间/热度时安全降级且顺序确定。
   - 片库选项变化后自动清理失效筛选条件。
   - 苹果 CMS（`vod_class`/`type_name`、`vod_area`、`vod_year`、`vod_time`/`vod_time_add`、`vod_hits`/`vod_score`）与自定义 JSON（`categories`/`genres`/`category`/`genre`/`type`、`area`/`region`、`year`、`updatedAt`/`updated_at`/`updateTime`/`time`、`popularity`/`hits`/`hot`/`score`/`rating`）元数据解析与异常字段容错。
2. **`MovieTest`（MockWebServer 协议测试，2 项全部通过）**
   - 校验原有电影解析不执行插件与相对路径解析不受影响。
   - 校验苹果 CMS 与自定义 JSON 的电影及电视剧样本元数据提取与首集播放地址解析。
3. **`MovieDialogFilterTest`（Robolectric API 23 交互测试，4 项全部通过）**
   - 电影海报墙：默认按最近更新排序且焦点落在海报墙；按上键平滑进入筛选栏，左右键在“类型 / 地区 / 年份 / 排序 / 重置筛选”间无死角移动；切换为“热度”排序后即时重排，按下键确认进入排序后对应作品详情，返回后保留筛选排序状态。
   - 空态焦保与一键重置：组合筛选无匹配时隐藏海报网格、展示中文空态提示（电影“没有符合条件的影片” / 电视剧“没有符合条件的剧集”），焦点保留在筛选栏绝不丢失；按下键直达“重置筛选”按钮并一键恢复全部列表与可浏览焦点。
   - 电视剧海报墙（`CatalogMediaType.SERIES`）：复用同一 `CatalogFilterBar` 与 `CatalogFilterEngine`，验证年份/类型筛选、进入对应详情、越界方向键焦点边界与空态重置。
   - 全部作品缺失筛选元数据时操作筛选与排序安全降级不崩溃。
4. **`MainActivityNavigationTest` 回归（Robolectric API 23，6 项全部通过）**
   - 从全屏直播进入电影海报墙、单库 503 时展示可用片库、浏览期间直播不中断、默认聚焦海报直达详情播放与逐层返回全部保持通过。

## 真实网络测试

未执行。需在家庭真实网络接入授权苹果 CMS / 自定义 JSON 电影与电视剧片库，核对多片库并发加载时动态筛选项合并、中文分词/异构字段展示以及高条目数（上限 100 条/源）下的切换流畅度。

## 电视真机测试

未执行。需在 Android 6.0 电视真机上使用普通红外/蓝牙遥控器实测：
- 距电视三米辨识深色大字蓝焦筛选条、当前选中筛选项与空态提示；
- 多行海报墙中从第二行按上键先回第一行、再按上键平滑进入筛选栏，以及横向滚动筛选项的视觉反馈；
- 筛选排序后实际点击播放，确认音画正常且按返回键恢复筛选状态及原直播。
