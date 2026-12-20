# #13 播放源健康检测

2026-12-19，基线 `15d623d`（`feat/p2-live-core`）。覆盖 A10 中“服务器无法访问家庭内网线路时不误删、不全局停用”以及公网线路探测、自动降级与恢复能力。

## 模拟测试

- **服务端单元测试（`cd server && .venv/bin/pytest -q`）**：全部 37 项通过（含新增 `server/test_health.py` 5 项端到端用例，回归既有 32 项）。
  - 鉴权校验：`GET /v1/admin/health`、`POST /v1/admin/health/check` 未登录返回 401；登录后读取初始 `unknown` 状态并标明 `probeSource="server"`。
  - 延迟与分辨率记录：通过注入探测函数与本机回环 HTTP 服务（模拟 HLS master playlist `#EXT-X-STREAM-INF:...,RESOLUTION=1920x1080`、302 跳转、503 状态码及未获准来源）验证记录 `latencyMs`、`resolution`、拒绝跳转和未获准来源。
  - 自动降级与恢复：普通公网线路连续失败 1 次不降级，达到阈值 2 次后标记 `degraded=true`，发布生成的 `public/config.json` 中备用健康线路升至 `priority=1`、失效线路保留稳定编号并降为 `priority=2`；线路探测恢复后自动清除降级标记，再次发布恢复原顺序。
  - 家庭专属线路边界：分别通过频道级 `familyOnly`、`skipGlobalDisable`、线路级 `familyOnlyUrls`、环境变量 `HEALTH_FAMILY_ONLY_ORIGINS` 及 `PUT /v1/admin/health/lines/{lineId}` 标记家庭专属线路；模拟服务器连续 3 次探测不可达后，仍保持 `degraded=false` 与原优先级，发布配置完整保留所有专属线路，并展示“服务端不可达（以电视端为准）”。
  - 故障隔离、脱敏与定时后台检测：单条线路抛出含敏感 URL/令牌/内网 IP 的异常或超时，均被脱敏且不影响同频道其他线路探测；慢探测期间并发再次检测返回 409 且不阻塞配置发布；开启 `health_enabled=True` 定时后台检测可按间隔执行且不影响静态配置读取；验证 `health_summary(catalog)` 供后续 #17 概览复用。
- **管理后台构建（`cd admin && npm run build`）**：`vue-tsc --noEmit` 与 Vite 生产构建通过。新增 `admin/src/HealthPanel.vue` 挂载至 `App.vue`，支持查看汇总状态、线路延迟/分辨率/降级与家庭专属标记、一键检测全部或单频道及切换单线家庭专属保护；采用响应式网格与折行样式以适配 375px 与 1280px 视口。

## 真实网络测试

未执行。尚未在真实公网与运营商/家庭局域网环境下连接实际直播流验证延迟、HLS 多码率分辨率提取及长时间定时后台检测。

## 电视真机测试

未执行。尚未在 Android 6.0 电视真机上验证：
- 服务端公网线路降级并重新发布后，电视端按新优先级优先切至健康线路且保持上次成功线路优先策略；
- 服务器不可达而家庭电视可达的专属线路在真机上稳定播放且不受服务端探测失败干扰（对应 A14）。

## 未验证项

- Docker 镜像实际构建与 Docker Compose 编排启动（已同步更新 `server/Dockerfile` 与 `server/.dockerignore` 包含 `health.py`）。
- 无头浏览器 1280 × 800 与 375 × 800 视口交互冒烟测试（本次仅完成 `vue-tsc` 与 Vite 生产构建静态验证）。
- 真实家庭网络多协议直播流与电视真机长稳播放验收。
