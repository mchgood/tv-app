# #30 远程故障诊断验收记录（A12 诊断部分）

对应用户故事 Q23、Q25、Q30 与验收场景 A12（诊断部分），接口契约见[接口说明](../../contracts/README.md)。

## 模拟测试与本机回环

测试环境：macOS、Python 3.12（`server/.venv`）、Node.js 26、Vue 3 + TypeScript + Vite、JDK 21、Android Gradle Plugin / Robolectric API 23（模拟 Android 6.0）、Chrome 无头浏览器。使用临时 SQLite 数据目录、随机生成凭据与占位频道，未写入真实播放源或隐私数据。

1. **服务端测试（`server/test_diagnostics.py` 及全量 `pytest`）**：
   - 执行命令：`cd server && .venv/bin/pytest -q`
   - 实际结果：合并最新 `feat/p2-live-core` 后全量 **53 项通过**（含新增 12 项诊断用例，零失败）。
   - 覆盖验证：
     - 未携带凭据、格式非法、未登记凭据调用 `POST /v1/diagnostics` 均返回 `401`；未登录调用 `GET /v1/admin/diagnostics` 返回 `401`。
     - 已禁用设备上报返回 `403 DEVICE_DISABLED`；伪造其他设备 `deviceId` 返回 `403`；未受影响的其他启用设备仍正常返回 `202`。
     - 携带 `watchHistory`、`searchHistory`、`url`、`playUrl`、`headers`、`token`、`pin`、`channelName`、`installationId` 等额外字段均被 `extra="forbid"` 拒绝返回 `422`，且错误响应不回显任何敏感键值。
     - 文本字段中的 `http://`、`https://`、`rtsp://`、`udp://`、`user:pass@host`、查询参数、`Authorization: Bearer`、`password=`、`pin=` 均经二次脱敏清除；设备 Bearer 凭据与 `installationId` 不出现在接口输出中。
     - 持久化于非公开目录 `diagnostics.db`，重启后仍可读取；按时间倒序返回，支持按匿名 `deviceId` 过滤与 `limit` 限制，达到保留上限后自动裁剪最早事件。
2. **管理后台构建与本机回环浏览器验证（375px & 1280px）**：
   - 执行命令：`cd admin && npm run build`
   - 实际结果：`vue-tsc --noEmit && vite build` 通过，零类型错误。
   - 同源 Uvicorn 托管 `admin/dist` 与 FastAPI API，Chrome 375px（手机）与 1280px（桌面）视口分别验证：
     - 既有 `admin/device-smoke.mjs` 回归在 375px 与 1280px 均通过。
     - “诊断中心”在 375px 与 1280px 均正确展示匿名设备编号、型号、系统/应用版本、配置版本与刷新时间、线路编号、失败原因、解码异常、首帧耗时与卡顿次数；按匿名设备编号筛选与重置生效；确认页面 DOM 不含被清洗的播放地址或 Token；两种宽度均满足 `scrollWidth <= innerWidth`（无横向溢出）。
3. **Android 端单元测试与 Debug APK 构建**：
   - 执行命令：`cd android && JAVA_HOME=$(mise where java@21.0.2) ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew testDebugUnitTest assembleDebug --max-workers=1`
   - 实际结果：合并最新 `feat/p2-live-core` 后 **216 项单元测试中 215 项通过、0 失败、1 项环境条件跳过（`PublishedConfigTest`）**，Debug APK 构建成功。
   - 新增用例覆盖：
     - `DiagnosticsConsentStoreTest`：DataStore 授权默认 `false`（未授权），开启/关闭并重建实例后持久化生效。
     - `DiagnosticsSanitizerAndReporterTest`：未授权时对 `MockWebServer` 发出 **0 请求**；授权后 `POST /v1/diagnostics` 仅包含 12 个白名单键，错误文本与字段中的 URL/凭据/Token/PIN 彻底剥离；服务端 500、请求后断连及服务不可达均静默返回且不抛异常；`DeviceAccess` 仅在成功登记后提供同源诊断凭据。
     - `LivePlaybackDiagnosticsIntegrationTest`：未授权时首帧超时自动切线且零诊断请求；授权后分别验证首帧超时（`FIRST_FRAME_TIMEOUT`）、持续卡顿换线（`STALL_SWITCH`）、解码异常（`DECODER_ERROR` 且含敏感串脱敏）与全线路失败（`ALL_LINES_FAILED`）上报字段合规；诊断服务 500 与断连时不影响切线与正常直播播放。
     - `DiagnosticsSettingsIntegrationTest`（Robolectric API 23）：设置面板默认显示“允许远程故障诊断：已关闭”及隐私范围说明，遥控切换开关可持久化且不中断直播（`stopCount == 0`）。

## 真实网络测试

未执行。尚未在真实公网 HTTPS 反向代理与家庭宽带环境下实测 `POST /v1/diagnostics` 经 Nginx 转发、16 KB 请求体限制与非 POST 方法拒绝。

## 电视真机测试

未执行。尚待在 Android 6.0 电视真机验证：
- 距电视三米检查设置面板新增“允许远程故障诊断”开关及隐私说明的字体清晰度、蓝色焦点框与遥控器上下键焦点衔接；
- 真实弱网/失效播放源触发超时、卡顿与硬解异常后，核对真机上报字段（真实 `Build.MODEL`、`Build.VERSION.RELEASE`）与后台“诊断中心”实时定位效果；
- 真机上断网或停止诊断服务时确认直播与换台全程无卡顿或弹窗；
- A12 其余部分（静默/推荐/强制三种 APK 更新策略、损坏包与签名校验）由独立更新票据验证。
