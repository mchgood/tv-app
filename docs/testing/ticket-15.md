# #15 设备登记与访问授权（A11）

## 模拟及本机回环

基线 b507513，macOS、Python 3.14、JDK 21、Robolectric API 23，使用临时数据目录、随机凭据和占位频道。以下各跑一轮。

- server 下运行 pytest -q。重启后同安装重复登记只占一个名额，换凭据或仅用编号失败，超过上限返回中文提示。验证 30、2、1 天绝对截止时间，禁用后登记及读取均被拒绝，恢复后可读取。公开文件保持不变，捕获日志、设备列表及公开文件无测试凭据。
- android 下运行 bash gradlew testDebugUnitTest assembleDebug。MockWebServer 模拟登记、重启、503、重新授权和禁用。虚拟时钟验证截止前 1 毫秒可读，到点返回空，订阅者收到撤销，禁用后重新创建客户端仍不可读。公开直播沿用原仓库，独立执行已有缓存和播放回归。
- admin 下运行 npm ci、npm run build。临时 Uvicorn 同源托管构建产物及 API，设置 ADMIN_PASSWORD、HOMETV_PORT、CHROME_PATH 后运行 node device-smoke.mjs。Chrome 375、1280 像素各一次，保存策略、禁用、恢复及横向溢出检查均通过。

合入本地 2632499 后，服务端 18 项通过（仅有 TestClient 弃用警告），后台构建及两组浏览器冒烟测试通过，Debug APK 构建成功。使用 admin/smoke.mjs 发布并回滚至 v4 后停止 Uvicorn，以 Python 静态站单独托管公开目录。指定 HOMETV_SMOKE_PORT 后执行 testDebugUnitTest --rerun-tasks，183 项通过，零跳过。PublishedConfigTest 经回环读取 v4 并核对默认频道、两条线路和 4500 毫秒首帧阈值。本轮未验证 Compose 部署。

## 真实网络与电视真机

未使用真实网络、播放源或电视。尚需用配置了 HTTPS 地址的 APK 在两台电视核对设置编号、断网和禁用时公开直播持续性。当前设备配置沿用已发布全局内容，家庭分组由 #16 接入。尚无独立受限媒体可实测停播。A11 清除观看历史与跨设备隔离留待观看历史功能验证。
