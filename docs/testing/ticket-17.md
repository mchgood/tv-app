# #17 管理后台家庭概览

2026-12-19，基线 `bdffb18`（`feat/p2-live-core`）。覆盖 Q25、Q27、Q30、Q33 与 A10、A11 对应的管理后台首页概览能力：维护者打开后台即可快速定位需处理的设备与播放源，且不涉及观看记录。

## 模拟测试

- **服务端单元测试（`cd server && .venv/bin/pytest -q`）**：全部 42 项通过（含新增 `server/test_dashboard.py` 5 项端到端用例，回归既有 37 项）。
  - 鉴权与空态安全返回：`GET /v1/admin/overview` 未登录返回 401；登录后空数据库安全返回全 0 / 初始默认状态，`probeSource` 明确为 `"server"`，`degradedModules` 为空数组。
  - 频道、发布、回滚与健康检测同步：新增频道未检测时线路计入 `unknownLines`（绝不计入 `okLines`），`hasUnpublishedChanges` 为 `true`；发布后变为 `false`；公网主线路连续失败降级后 `degradedLines`/`failedLines`/`recentFailures` 精确同步，脱敏摘要不含播放 URL、查询令牌或主机 IP，且因发布顺位变化再次提示 `hasUnpublishedChanges=true`；家庭专属线路不可达不降级并标注“以电视端为准”；重新发布与版本回滚后 `revision`/`draftVersion`/`hasUnpublishedChanges` 一致。
  - 设备数量、禁用与接入上限：模拟 4 台设备登记、设置上限 5（`near_limit`）、上限 4 并禁用 1 台（禁用保留名额仍为 `at_limit`，`enabled=3`、`disabled=1`）、上限设为 0（暂停新接入，`at_limit`），并断言响应中绝不含管理员密码、设备 Bearer 凭据或安装编号。
  - 订阅失败脱敏、片库与 APK 更新：模拟 2 个订阅来源（1 个启用且刷新失败含敏感地址/令牌）、2 个片库（1 启用 1 停用）与上传推荐更新 APK，验证 `subscriptions` 脱敏失败摘要、`catalogs` 统计及 `release.appUpdate` 精确同步且不泄露源地址与 IP。
  - 单模块安全降级：破坏 `devices.db` 与 `updates/9/release.json` 后，概览接口仍返回 200，`devices` 降级为 0 且记录在 `degradedModules`，`release.appUpdate` 降级为 `null`，其余模块正常返回。
- **管理后台构建（`cd admin && npm run build`）**：`vue-tsc --noEmit` 与 Vite 生产构建通过。新增 `admin/src/OverviewPanel.vue` 挂载在 `App.vue` 顶部作为首屏首页概览，集成侧栏导航与一键跳转（支持自动展开订阅刷新和应用更新折叠面板）、手动刷新及操作后实时自动同步，按 1280px 桌面（4 列卡片）与 375px 手机（单列折行、无横向溢出）完成响应式样式布局。

## 真实网络测试

未执行。尚未在真实公网服务器与 Docker Compose 生产部署环境中对接真实外部订阅、点播片库和实网线路探测验证首页概览刷新表现。

## 电视真机测试

未执行。尚未在 Android 6.0 电视真机登记、禁用设备或切换已降级播放源后，联合后台首屏概览端到端核对状态同步与受限配置生效（对应 A11）。

## 集成回归（基线 `2cc7c67`）

- 服务端 58 项测试通过，后台类型检查与生产构建通过。
- `bash deploy/verify-publish.sh` 在本机独立 Docker Compose 项目中通过。Chrome 在 375px 和 1280px 下验证从概览进入播放源检测、设备管理，从诊断中心返回家庭分组及概览，禁用和恢复设备后概览计数与设备接口同步，页面无横向溢出。
- 容器重启后设备策略、草稿与已发布配置保留。停止管理 API 后 Android `PublishedConfigTest` 仍成功读取静态配置。

## 未验证项

- 真实网络与电视真机联调验收。
