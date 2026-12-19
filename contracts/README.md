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

update.mode 取 silent、recommended 或 required。应用校验版本、包名、摘要与可信签名，异常时阻止安装。演示摘要为占位符。点播接口适配器输出作品标识、名称、年份、类型、季、集及对应线路，缺失身份信息时禁止自动跨源合并。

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

## 频道编排与版本恢复（#11、#14）

草稿频道保留 url 作为首选线路。可选 group、number、logo、backups 分别指定分类、频道号、台标和按优先级排列的备用地址。省略频道号时按列表顺序分配未占用的正整数。所有资源都受公开来源名单约束。草稿顶层可选 playback，首帧及卡顿阈值范围 1000–60000 毫秒，重试间隔 3000–300000 毫秒。

管理员 GET /v1/admin/releases 按新到旧列出版本和频道数。POST /v1/admin/releases/{revision}/rollback 携带当前 version 与 revision，将选中版本的频道草稿与播放策略恢复并重新发布。并发变化返回 409，已撤销的来源不能借回滚重新公开。历史记录自启用此功能起建立。

本机通过服务端编排、重复编号、来源限制、并发回滚和静态配置内容测试。桌面和手机视口、重启持久化、停止 API 后 Android JVM 读取回归通过。电视真机切换备用源待测。

## #24 节目单与电视回看

管理端沿用频道草稿和发布接口。草稿与静态配置可选顶层 `guide` 数组，最多 5000 项，按频道稳定编号关联。每项含 `channelId`、`title`（1–96 字符）、`start` 和 `end`（Unix 秒，含开始不含结束）。同频道时段不重叠。可选 `replayUrl` 是该节目独立的绝对公开播放地址，遵守频道来源白名单和无凭据限制。保存及发布均校验来源。删台同步删除关联节目，清空用空数组。编辑时保留其余草稿字段。旧编辑器省略 guide 或 playback 时沿用草稿已有值，显式传空数组或 null 分别重置节目单或播放策略。

管理端按浏览器本地时间录入，电视按设备本地日历展示与今日相交的时段。仅已结束且有地址的节目提供回看。节目单随有效配置原子缓存，未配置时照常直播。原 `epg` 地址字段仍保留，本票不抓取外部 XML。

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
- `family`：预留给 #28 的家庭限制覆盖字段（`blockedChannels`、`blockedCategories`、`blockedKeywords`、`pinRequired`、`pinHash`）；`pinHash` 仅存于服务端，绝不下发到公开 `/config.json` 或电视端 `GET /v1/config`。

`GET /v1/config` 根据已鉴权设备当前所属分组实时合并全局已发布配置与分组覆盖配置返回。未分组或新登记设备自动继承全局配置。电视端在 `DeviceAccess` 校验通过后优先应用设备合并配置，设备服务故障、未配置、超期或被禁用时独立回退公开配置，不阻塞正常直播，且不影响本机按设备保存的开机自启偏好。Nginx `/v1/` 反向代理放行 `GET`、`POST`、`PUT`、`DELETE`（其中 `/v1/admin/` 仅对可信维护网络开放）。
