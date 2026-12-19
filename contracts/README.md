# 接口草案 v1

[配置示例](example.json)只描述拟议格式，域名和摘要均不可用于实际播放或升级。服务器地址、鉴权、字段映射和重试间隔需接入时核实。下列路径均为设计建议。

| 请求 | 输入 | 成功结果 |
| --- | --- | --- |
| GET /config.json | 可选 If-None-Match | 200 公开配置或 304 沿用缓存，不含凭据 |
| POST /v1/devices | 安装编号 installationId 和独立 Bearer 凭据 | deviceId、graceDays、expiresAt，同安装同凭据幂等 |
| GET /v1/config | 设备凭据 | 登记响应字段及 config，当前为已发布全局配置，未发布时为空对象，分组覆盖见后续 #16 |
| POST /v1/diagnostics | 设备凭据、已授权的诊断字段 | 202 已接收，字段限制见[诊断要求](../docs/playback.md) |
| POST /v1/admin/releases | 管理员凭据、配置、预期 revision | 新 revision，回滚旧内容也发布新版本，版本冲突返回 409 |
| POST /search/{session} | 同一局域网手机提交关键词 | 电视本地临时服务接收当前会话输入，成功 204，过期 410，退出页面即注销 |

远端接口使用 HTTPS，设备凭据放在 Authorization 请求头。安装编号不能替代凭据。错误体使用 code、message 和 retryable。401 需重新验证，403 DEVICE_DISABLED 立即停用受限服务，403 DEVICE_LIMIT 提示联系维护者。超时或 5xx 可退回尚在授权期内的有效缓存，失败请求不得延长授权。超期后仅保留公开能力和已生效的家庭限制。

schemaVersion 为协议主版本，revision 为发布序号。频道、线路和点播接口使用稳定唯一编号。频道编号、名称、分组和非空线路必填，默认频道须存在。priority 小值优先。相对资源路径相对配置地址解析。未知主版本、空频道表、重复编号、无效引用或非法超时值均拒绝替换当前配置。先校验再整体切换，保留上一版。先应用家庭限制再选择可用频道。PIN 不随公开配置下发。

实际更新入口见 [APK 更新协议](updates.md)。原草案 update.mode 取 silent、recommended 或 required。应用校验版本、包名、摘要与可信签名，异常时阻止安装。演示摘要为占位符。点播接口适配器输出作品标识、名称、年份、类型、季、集及对应线路，缺失身份信息时禁止自动跨源合并。

## #10 已实现的管理接口

部署入口见[部署说明](../deploy/README.md)。以本节为准，其他票据仍按上表草案。OpenAPI 位于 `/v1/openapi.json`。以下管理路径均以 `/v1/admin` 为前缀，除登录外须携带 `Authorization: Bearer <会话令牌>`。

| 方法和路径 | JSON 输入 | 成功响应 |
| --- | --- | --- |
| POST /login | password | token，单进程内存保存，8 小时到期，最多 32 个会话，重启失效 |
| POST /logout | 无 | 204，撤销当前会话 |
| GET /channels | 无 | 草稿状态 |
| PUT /channels | version、channels、defaultChannelId，整体替换草稿 | 新草稿状态，version 加一 |
| POST /releases | version、revision | 当前草稿状态，revision 加一 |

草稿状态由 version、revision、channels、defaultChannelId 组成。前两项分别是草稿和已发布配置的版本，均从 0 开始。频道字段为 id（客户端生成的 32 位小写十六进制随机值，编辑时保留）、name（1–64 字符）、url 和 public（必须为 true）。空草稿默认频道为 null，不能发布。非空时必须引用现有频道。保存和发布均须传入读到的版本，冲突返回 409，应重新读取后再操作。无效输入返回 422，登录失效返回 401。

公开直播读取 `GET /config.json`。首次发布前返回 404。发布后返回 schemaVersion 1、revision、defaultChannelId、channels。按数组顺序从 1 编号，分组为“直播”，每台一条线路，线路 id 为频道 id 加 `-1`，priority 为 1。其余字段沿用 Android 默认值。Nginx 禁用条件缓存，避免同秒同长度的更新被误判为 304。发布不改变上次观看优先的规则。


## 设备授权（#15）

电视从构建时配置地址取 HTTPS 同源根路径，拒绝重定向。首次请求前在应用私有存储保存随机 UUID 和独立的 32 字节随机数，后者采用无填充 Base64URL 编码。POST /v1/devices 的 JSON 仅含 installationId。登记和读取均用 Authorization Bearer 传递同一凭据。服务端仅存摘要，不回传凭据。同一安装更换凭据返回 401。

expiresAt 是服务端 Unix 毫秒时间，按每次成功请求时刻加 graceDays × 86400000 计算。电视仅在成功校验 GET /v1/config 的配置后保存期限，当前时间严格小于期限方可读取。401、403 清除受限缓存，401 下次以原凭据重新登记。公开配置不参与续期。

管理会话通过 GET /v1/admin/devices 读取 limit、graceDays、devices（deviceId、enabled）。PUT 同路径提交 limit（null 不限，0 至 1000000）和 graceDays（1 至 3650，默认 30）。PUT /v1/admin/devices/{deviceId} 提交布尔 enabled。策略和设备均在数据卷的 devices.db 中，禁止对外静态托管该文件。

### 电影片库（#18）

沿用维护者鉴权、公开地址限制与频道草稿版本。GET `/v1/admin/catalogs` 读取 `{version,catalogs}`，PUT 同结构整体保存，返回更新后的频道草稿。每项含 32 位小写十六进制 id、name、kind（cms 或 json）、url、public（须为 true）、enabled。最多 16 项，禁止带查询参数、凭据或令牌。POST `/v1/admin/catalogs/check` 接收单项，对获准来源发起无重定向 GET，返回 count，仅表示列表格式与记录数。

发布仅下发启用项 `catalogs:[{id,name,type,endpoint}]`，type 对应 kind。无片库可省略。苹果 CMS 向 endpoint 追加 ac=detail，读取 list 中的 vod_name、vod_pic、vod_actor、vod_content、vod_play_url（单片的「标签$地址」，多线路以 $$$ 分隔，跳过含 # 的多集线路）。自定义 JSON 返回 `{"movies":[{"title":"片名","poster":"/cover.jpg","actors":"演员","summary":"简介","url":"/film.mp4"}]}`。地址以接口为基准解析，仅 HTTP(S)，应使用公开 MP4 或 HLS。点播选片时按需查询，每接口限 2 MiB、8 秒、最多解析 100 部，不执行远程插件。

## 频道编排与版本恢复（#11、#14）

草稿频道保留 url 作为首选线路。可选 group、number、logo、backups 分别指定分类、频道号、台标和按优先级排列的备用地址。省略频道号时按列表顺序分配未占用的正整数。所有资源都受公开来源名单约束。草稿顶层可选 playback，首帧及卡顿阈值范围 1000–60000 毫秒，重试间隔 3000–300000 毫秒。

管理员 GET /v1/admin/releases 按新到旧列出版本和频道数。POST /v1/admin/releases/{revision}/rollback 携带当前 version 与 revision，将选中版本的频道草稿与播放策略恢复并重新发布。并发变化返回 409，已撤销的来源不能借回滚重新公开。历史记录自启用此功能起建立。

本机通过服务端编排、重复编号、来源限制、并发回滚和静态配置内容测试。桌面和手机视口、重启持久化、停止 API 后 Android JVM 读取回归通过。电视真机切换备用源待测。

恢复历史版本时，片库草稿（含停用项）也恢复到当次发布的快照。早于片库功能的版本视为空片库。

## #24 节目单与电视回看

管理端沿用频道草稿和发布接口。草稿与静态配置可选顶层 `guide` 数组，最多 5000 项，按频道稳定编号关联。每项含 `channelId`、`title`（1–96 字符）、`start` 和 `end`（Unix 秒，含开始不含结束）。同频道时段不重叠。可选 `replayUrl` 是该节目独立的绝对公开播放地址，遵守频道来源白名单和无凭据限制。保存及发布均校验来源。删台同步删除关联节目，清空用空数组。编辑时保留其余草稿字段。旧编辑器省略 guide 或 playback 时沿用草稿已有值，显式传空数组或 null 分别重置节目单或播放策略。

管理端按浏览器本地时间录入，电视按设备本地日历展示与今日相交的时段。仅已结束且有地址的节目提供回看。节目单随有效配置原子缓存，未配置时照常直播。原 `epg` 地址字段仍保留，本票不抓取外部 XML。

## 订阅管理（#12）

以下接口位于 `/v1/admin/subscriptions`，均要求维护者登录。

- GET 根路径列出部署批准的来源，返回 source、active、runs（刷新尝试次数）和 error（最近错误，成功为空）。
- POST `/preview` 传草稿 version 和二选一的 text 或 source。返回拟合并的 channels、重复记录数 duplicates 和内容摘要 digest，不保存。外部来源只接受已配置的名称。
- POST `/apply` 重传上述输入，加 digest 和 public=true。服务端重新读取并校验，内容或版本变化返回 409。成功返回草稿，外部来源同时加入每小时刷新。无变化不增加草稿版本。
- POST `/refresh` 立即刷新所有已启用来源，返回最新状态。每个来源独立提交，失败保留旧草稿。格式错误或未批准返回 422，下载异常和超时分别为 502、504，批量刷新时在各自 error 中展示原因。

支持 UTF-8 扩展 M3U（EXTINF、group-title、tvg-logo）、TXT（分类名,#genre# 和频道名,地址，多线路用 # 分隔）、JSON 数组或 channels 数组（每项含 name、url 或 urls 数组，可选 group 和 logo）。全半角、大小写、空白、下划线和短横线差异按同名合并，采用首个名称和首个非空台标，线路按出现顺序去重。已有编排优先，新频道追加。定时刷新以来源和标准化名称关联原频道编号，人工改过的整组线路保留，已删除频道不自动重建。上游缺少的频道保留供人工处理。所有线路和台标仍需通过 PUBLIC_ORIGINS 检查。电视端协议不变。

## 影视分类、筛选与排序元数据（#20）

电影和电视剧海报墙直接读取豆瓣移动端的 subject_collection，电影使用 movie_hot_gaia，电视剧使用 tv_hot，各取首批 40 条。推荐记录只提供展示元数据，禁止将推荐条目页作为播放链接。选片后才向片库发送 wd 片名查询，苹果 CMS 同时指定 ac=detail。匹配作品必须同年、同类型、规范化片名一致，并再次应用家庭过滤。推荐请求失败不回退片库首页。公开配置格式不变。

在 #18 片库协议基础上，电视端可选解析以下片库元数据字段（缺失或格式异常时安全降级，不影响片单展示与播放）：

- **苹果 CMS（`type: "cms"`）**：类型优先读取 `vod_class`（按常见分隔符拆分为多标签），缺失时回退 `type_name`；地区读取 `vod_area`；年份读取 `vod_year`（提取 1900–2100 有效四位年份）；更新时间优先读取 `vod_time`，缺失时回退 `vod_time_add`（兼容标准日期时间与秒/毫秒 Unix 时间戳）；热度优先读取 `vod_hits`（及周/月/日点击），缺失时回退 `vod_score`/`vod_douban_score`。
- **自定义 JSON（`type: "json"`）**：电影读取 `movies`，电视剧读取 `series`（或 `items`）。类型兼容 `categories`/`genres`/`category`/`genre`/`type`（数组或分隔字符串）；地区兼容 `area`/`region`；年份读取 `year`；更新时间兼容 `updatedAt`/`updated_at`/`updateTime`/`time`；热度兼容 `popularity`/`hits`/`hot`/`score`/`rating`。
- 筛选选项由当前豆瓣推荐动态汇总去重后排序（年份新到旧，类型与地区确定性排序）；排序支持**豆瓣推荐**与**评分**两种稳定模式，筛选无匹配时保留筛选栏焦点并可一键重置。

## 播放源健康检测（#13）

以下接口位于 `/v1/admin/health`，均要求维护者登录。所有检测结果明确标注 `probeSource: "server"`，仅代表服务端所在网络的探测结果，最终以电视端实际播放为准。

- `GET /v1/admin/health`：返回全局探测说明、降级阈值、定时开关与间隔、汇总统计 `summary`（含 `totalChannels`、`totalLines`、`okLines`、`failedLines`、`unknownLines`、`degradedLines`、`familyOnlyLines`、`lastCheckedAt`）、各频道线路健康状态 `channels` 与最近历史记录 `history`。
- `POST /v1/admin/health/check`：手动触发一次探测。可选传入 `{"channelId":"..."}` 定向检测单频道，留空则检测全部草稿线路。若已有检测正在运行返回 409。单条线路超时或异常互相隔离，错误摘要经过脱敏处理（不保留 URL、主机 IP 与凭据参数）。探测期间不持有数据库写锁，不阻塞草稿编辑与配置发布。
- `PUT /v1/admin/health/lines/{lineId}`：传入 `{"familyOnly": true|false}` 切换单条线路的家庭专属保护标记，返回最新健康快照；找不到线路返回 404。

频道草稿另支持可选字段 `familyOnly`（布尔，默认 false）、`skipGlobalDisable`（布尔，默认 false）与 `familyOnlyUrls`（属于该频道的线路地址数组），并可通过环境变量 `HEALTH_FAMILY_ONLY_ORIGINS`（逗号分隔）按来源声明家庭专属线路。定时后台检测通过 `HEALTH_CHECK_ENABLED`（默认关闭）与 `HEALTH_CHECK_INTERVAL`（默认 3600 秒）配置，降级阈值通过 `HEALTH_DEGRADE_THRESHOLD`（默认 2）配置。

普通公网线路连续失败达到阈值后自动标记为 `degraded=true`，发布公开配置时将其 `priority` 排在健康线路之后（保留稳定线路编号，不从配置删除）；重新探测成功后自动清除降级标记，再次发布即恢复原有优先级。家庭专属线路即使服务器连续探测不可达，也不会被降级、停用或移出配置，后台标示“服务端不可达（以电视端为准）”。电视端 `GET /config.json` 协议结构不变。

## 家庭分组与差异化配置（#16）

管理接口在 `/v1/admin` 下新增设备分组管理，并扩展设备归属字段（均存储于私有 `devices.db`，禁止对外静态托管）：

| 方法和路径 | JSON 输入 | 成功响应 |
| --- | --- | --- |
| GET /v1/admin/groups | 无 | `groups` 列表（`groupId`、`name`、`overrides`、`deviceCount`） |
| POST /v1/admin/groups | `name`、可选 `overrides` | 201，返回新建分组；重名返回 409 |
| PUT /v1/admin/groups/{groupId} | `name`、可选 `overrides` | 200，更新名称或覆盖配置；不存在 404，重名 409 |
| DELETE /v1/admin/groups/{groupId} | 无 | 204，删除分组并将组内设备 `groupId` 重置为 `null`（自动回退全局默认组） |
| GET /v1/admin/devices | 无 | 每台设备新增 `groupId`（字符串或 `null`） |
| PUT /v1/admin/devices/{deviceId} | `enabled` 与/或 `groupId`（`null` 表示移回全局默认组） | 200，返回更新后的 `deviceId`、`enabled`、`groupId` |

分组覆盖配置 `overrides` 采用按项覆盖语义，未覆盖字段为 `null` 或省略，继承全局已发布配置，列表采用整项替换：

- `defaultChannelId`：覆盖默认频道，写入时校验必须存在于该分组最终有效频道列表中；若后续全局重新发布删除了该频道，实时合并时自动安全回退到最终有效频道列表内的有效默认台。
- `channels`：可选整表替换频道与播放源，支持公开或家庭受限线路（HTTP/HTTPS/RTSP/UDP/RTP、备用线路与可选请求头），绝不写入公开 `/config.json`。
- `features`：部分字段覆盖 `elder`、`favoritesOnly`、`movies`、`series`、`search`，未指定项继承全局。
- `family`：`blockedChannels` 按频道 ID，`blockedCategories` 和 `blockedKeywords` 按影视元数据不区分大小写包含匹配。省略保留，空数组清除。管理端写入 `newPin`（4 至 8 位数字）开启或更换 PIN，`pinRequired:false` 取消保护。读仅返回规则、保护状态及可选 `hasPin`。不接受外部摘要；旧版占位摘要不可验证，升级前需由维护者在旧版清除并重新设置。
- 已保护组 PUT、DELETE 和移出设备 PUT 均在请求体顶层传 `currentPin`。电视以同源 HTTPS 设备凭据 POST `/v1/devices/settings`，正文仅传 `currentPin`，成功返回 `{"allowed":true}`。错误或禁用 403，组内五分钟失败五次后 429。服务端随机盐 PBKDF2-SHA256 60 万次，禁止记录请求体、认证头或缓存响应。反向代理需放行该 POST。电视不保存 PIN 或摘要，离线无法解锁；独立保留最近成功获取的规则，直到下一次设备配置更新。


`GET /v1/config` 根据已鉴权设备当前所属分组实时合并全局已发布配置与分组覆盖配置返回。未分组或新登记设备自动继承全局配置。电视端在 `DeviceAccess` 校验通过后优先应用设备合并配置，设备服务故障、未配置、超期或被禁用时独立回退公开配置，不阻塞正常直播，且不影响本机按设备保存的开机自启偏好。Nginx `/v1/` 反向代理放行 `GET`、`POST`、`PUT`、`DELETE`（其中 `/v1/admin/` 仅对可信维护网络开放）。

## 电视剧片库与分集格式（#19）

沿用 #18 已发布的片库列表 `catalogs:[{id,name,type,endpoint}]` 与限流安全策略（6 秒超时、禁止重定向、2 MiB 上限、仅 HTTP(S)、禁止凭据与远程插件，每库最多读取 100 部）。电影与电视剧按类型及分集结构严格分离，禁止将缺失集号的线路误合并到任何剧集或自动顺延编号：

- **苹果 CMS（`type="cms"`）**：向 `endpoint` 追加 `ac=detail`，读取 `list` 中剧集条目（含 `vod_name`、`vod_year`、`vod_pic`、`vod_actor`、`vod_content`、`vod_play_from`、`vod_play_url`，可选 `vod_season`）。`vod_play_url` 按 `$$$` 拆分多条线路组，组内按 `#` 拆分分集项，每项格式为 `标签$地址`；仅识别带明确正整数集号的标签（如 `第01集`、`第2季第04集`、`EP03`、`S02E05`、`01`、`08-重逢`），丢弃“高清”“正片”等无集号片段。各季按季号升序、每季分集按集号升序，同季同集保留多条播放线路。
- **自定义 JSON（`type="json"`）**：读取顶层 `series` 数组，每项含 `title`（必填）、可选 `id`、`year`、`poster`、`actors`、`summary`，支持单季平铺 `episodes` 或多季 `seasons:[{season,title,episodes}]`。每个分集须包含正整数 `episode`（兼容 `episodeNumber`/`number`）及至少一条有效 `url` 或 `lines:[{id,label,url}]`。
- **点播播放状态扩展点**：电视端 `SeriesPlaybackController` 与 `VodPlaybackObserver` / `VodPlaybackObserverRegistry` 暴露当前作品标识、季号、集号、线路列表、播放阶段（`VodPlaybackPhase`）与进度回调，供后续 #22（观看历史续播）与 #23（点播换源）直接挂载。

## 多源影视搜索与结果合并（#21）

沿用已发布的点播片库列表 `catalogs:[{id,name,type,endpoint}]` 与安全限流边界（单源超时 6 秒、禁止重定向、2 MiB 响应上限、仅允许无凭据 HTTP(S) 播放地址、不执行任何远程插件）。

- **多源并发检索与首字母兜底**：苹果 CMS 优先请求 `?ac=detail&wd=<关键词>`，自定义 JSON 优先请求 `?wd=<关键词>`；若远端返回空列表（例如接口不支持 `ZHZ` 等拼音首字母查询），电视端自动回退拉取列表并在本机通过轻量汉字拼音首字母与中英数字匹配器过滤。各片库通过 `supervisorScope` 与单源超时互相隔离，单个接口超时或返回错误时保留其余片库有效结果并在界面标注降级片库名称。
- **严格跨源身份合并边界**：仅当两条候选记录的规范化名称、有效年份、明确作品类型（电影或电视剧）、季数（如有）以及电视剧集数/集号集合均明确存在且完全一致时，才合并为一条结果并保留全部来源的可选播放线路；同名不同年份、不同类型、不同季数、集数冲突、缺年份、缺类型或存在缺集号线路时严禁自动合并，必须独立展示。
- **本机搜索历史与扫码接入点**：搜索历史通过 Jetpack DataStore 仅保存于当前电视本机，支持去重置顶、限制条数与一键清空，绝不向服务端上传且不同设备互不影响；同时在搜索会话与主界面暴露 `onExternalKeywordSubmitted(keyword)` 公开接入点，供后续 #26 局域网手机扫码搜索直接推送关键词。

## #30 远程故障诊断

电视端默认关闭诊断上报（DataStore 持久化，默认 `false`），仅在设置面板中由家人明确开启“允许远程故障诊断”后，才在首帧超时、持续卡顿换线、解码异常或全线路失败时异步提交 `POST /v1/diagnostics`。未授权时绝不发起诊断请求；诊断接口超时、不可达或返回 5xx 时静默吞掉异常，不得阻塞或中断直播播放。

| 方法和路径 | 鉴权与输入 | 成功响应 |
| --- | --- | --- |
| `POST /v1/diagnostics` | `Authorization: Bearer <设备凭据>`；严格白名单 JSON（禁止多余字段） | `202 Accepted`，返回 `accepted` 与匿名 `deviceId` |
| `GET /v1/admin/diagnostics` | `Authorization: Bearer <管理员会话令牌>`；可选查询参数 `deviceId`（精确匹配匿名编号）、`limit`（1–200，默认 50） | `200 OK`，返回按 `occurredAtMs DESC, id DESC` 倒序排列的 `events`、`limit`、`maxStored` |

允许上报的白名单字段仅限以下 12 项：`deviceId`（可选；若传入必须与当前凭据绑定的匿名设备编号一致，不匹配返回 403）、`deviceModel`、`androidVersion`、`appVersion`、`configRevision`、`configRefreshedAtMs`、`failureReason`（枚举/脱敏短码，如 `FIRST_FRAME_TIMEOUT`、`STALL_SWITCH`、`DECODER_ERROR`、`ALL_LINES_FAILED`、`NETWORK_ERROR`、`SOURCE_ERROR`、`PLAYBACK_ERROR`）、`lineId`、`decoderError`（脱敏短码）、`firstFrameMs`、`stallCount`、`occurredAtMs`。严禁上报或存储观看历史、搜索记录、频道名称、完整播放地址、查询参数、Token/凭据、Authorization 头或 PIN。

服务端使用 `extra="forbid"` 拒绝任何白名单之外的字段（返回 422 且错误体不回显敏感输入），并对所有文本字段二次脱敏清洗（剥离 `http(s)://`、`rtsp://`、`rtmp://`、`udp://`、`rtp://`、`mms://`、`file://`、查询串、认证头及 `token/password/secret/pin` 等片段）。无效或未登记设备凭据返回 401，已禁用设备返回 403 `DEVICE_DISABLED`。事件持久化于数据卷 `diagnostics.db`（禁止对外静态托管），并强制保留上限（默认最近 2000 条）防止占满存储。Nginx 显式放行 `POST /v1/diagnostics` 并限制请求体大小（16 KB）与禁用缓存。

## 管理后台家庭概览（#17）

`GET /v1/admin/overview` 要求维护者登录鉴权（未登录返回 401），实时聚合后台维护所需的全局状态，不含任何观看记录、设备凭据、管理员密码或播放地址敏感参数：

- `generatedAt`（Unix 秒）与 `degradedModules`（单模块读取异常时安全降级为 0/空，并记录降级模块名，不阻断概览返回）。
- `devices`：`total`（已登记总数）、`enabled`（已启用数）、`disabled`（已禁用数）、`limit`（接入上限，`null` 为不限）、`graceDays`（离线宽限期天数）、`nearLimit`、`atLimit` 与 `capacityStatus`（`unlimited`、`normal`、`near_limit`、`at_limit`）。
- `sources`：复用服务端播放源健康汇总，含 `probeSource: "server"`、`probeNotice`、`totalChannels`、`totalLines`、`okLines`、`failedLines`、`unknownLines`（未检测线路不计入 `okLines`）、`degradedLines`、`familyOnlyLines`、`lastCheckedAt` 及脱敏后的 `recentFailures`（不含播放 URL 与敏感参数）。
- `subscriptions`：`configured`（已配置订阅数）、`active`（已启用定期刷新数）、`failed`（最近失败数）及脱敏后的 `failedItems`（`source`、`runs`、`error`）。
- `catalogs`：`configured`（已配置点播片库数）、`enabled`（已启用数）、`disabled`（已停用数）。
- `release`：`revision`（当前已发布公开配置版本）、`draftVersion`（当前草稿版本）、`draftChannelCount`、`publishedChannelCount`、`hasUnpublishedChanges`（是否还有未发布修改，含草稿版本变更或降级顺位未重新发布）与 `appUpdate`（已发布 APK 的 `versionCode`、`versionName`、`mode`、`size`，未发布为 `null`）。

电视端公开配置与设备接口协议不变。

### LibreTV 点播源列表预览

维护者使用 `POST /v1/admin/catalogs/preview`，提交当前草稿 `version`，以及 `text`（最多 900000 字符的 JSON 文本）或 `source`（部署者核准的订阅名）二选一。版本过期返回 409。预览不写草稿，不探测候选接口。返回 `items:[{name,url}]` 和 `skipped`，后者按 duplicate、unsupported、blocked、unapproved、live 分别统计重复、格式不支持、内容过滤、来源未批准和未导入直播条目。

按 [LibreTV 源列表说明](https://github.com/LibreSpark/LibreTV#订阅格式libretv-sourcelist-json) 读取 sources 或裸数组，也读取 TVBox sites 中可搜索的 type 1 接口，以及 type 0 或缺省类型且路径含 /api.php/provide/vod 的接口。仅接入已批准的公开 CMS 地址，不执行插件或抓取详情页。忽略地址末尾斜杠去重，包括已停用的草稿片库。选中项经维护者确认后通过原有 PUT 接口追加到草稿，最多共 16 项。发布和回滚协议不变。

### 片源订阅与候选接口

以下接口均需维护者登录。订阅记录独立于频道、片库草稿和发布版本。订阅刷新不会写入电视配置。

- GET `/v1/admin/source-feeds` 返回 refreshing 和 feeds。每条包含 name、url、checked（上次检查的 Unix 秒，0 表示待刷新）、error。成功后还包含 children、resolved 和 items。候选项含 kind（cms/live）、name、url、approved（来源是否获准）、ms（从服务器请求到读取完成的毫秒数，-1 表示失败，null 表示未测）。刷新失败保留上次快照，旧快照不参与一键预览。
- POST 同路径接收 `[{name,url}]`，最多登记 40 条。相同名称及地址重复提交无副作用，名称或地址冲突返回 409。POST `/source-feeds/remove`（同一管理前缀）接收单个 name、url，移除订阅，不影响已导入的片库。
- POST `/v1/admin/source-feeds/refresh` 异步刷新，重复启动返回 409。通过 GET 查询完成情况。每 6 小时运行，取一层多仓子项，最多 128 个不同子仓，每份文档每组最多检查 500 个条目，每个入口最多展示 300 项，每轮最多探测 160 个接口。仅对已批准且探测通过的点播接口提供批量预览，仍经片库草稿保存与发布。直播候选由维护者另行核验，不覆盖原有频道。
