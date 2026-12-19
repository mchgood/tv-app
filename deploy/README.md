# 家视后台部署与发布

在仓库根目录使用 Docker Compose v2。创建仅部署者可读的本地环境文件，勿提交、打印或分享。以下命令只在首次部署时运行，示例域名仅用于测试。

```sh
(umask 077 && set -C && {
  printf 'ADMIN_PASSWORD=%s\n' "$(openssl rand -hex 32)"
  printf 'PUBLIC_ORIGINS=https://tv.example.org\n'
  printf 'HOMETV_PORT=8080\n'
} > deploy/.env)
docker compose -f deploy/compose.yaml up -d --build
```

- 用密码管理器保存维护密码，最少 16 字节。将 PUBLIC_ORIGINS 改为确认可公开分发的独立播放站点，以逗号分隔，包含协议和可选端口，不带路径、空格或尾斜杠。更改后重新执行 up。仅允许 HTTP(S) 及普通路径，不支持用户名、查询、片段、百分号编码和目录跳转。禁止将内网、受限、带口令的路径或重定向到受限内容的站点列入名单。程序不能判断站点授权或从任意路径识别秘密，发布前须人工核实。移除来源不会撤回已公开的文件，须更换线路后重新发布。
- 默认只监听本机 127.0.0.1:8080。对外接入时用现有 HTTPS 反向代理，公开基础播放只需开放精确路径 /config.json。启用设备授权与远程诊断时，另向电视开放同源 HTTPS 的 POST /v1/devices、GET /v1/config 和 POST /v1/diagnostics，保留 Authorization 请求头，禁用响应缓存及重定向（Nginx 已限定 /v1/diagnostics 仅放行 POST 且限制请求体大小）。后台根路径、/v1/admin/ 与其他未明确开放的接口仅允许可信维护网络访问，限制登录频率，不记录请求体、认证头和查询参数。不要暴露 API 容器、数据库或 Docker 管理权限。保持单 API 进程。
- 在手机或电脑打开后台，登录后添加频道，确认可公开再保存。首台自动设为默认，可编辑、删除或指定其他默认频道。删除默认频道后改用剩余首台。保存只更新草稿，点击“发布配置”才更新电视读取的文件。首次使用须将 Android 构建参数 `-PhometvConfigUrl` 指向该固定 HTTPS 配置地址。已指向该地址的 APK 后续无需重装。默认占位构建无法自动发现服务器。
- SQLite 草稿、设备授权与诊断事件（含 `devices.db` 与 `diagnostics.db`）和公开文件分别持久化在 database 和 public 卷中，切勿将 database 卷对外静态托管；备份时暂停 api 并同时保存两个卷。重启后重新登录。维护时运行 `docker compose -f deploy/compose.yaml stop api`，恢复用 `start api`。勿对生产环境执行 down -v。协议见[接口说明](../contracts/README.md)，验证见[验收记录](../docs/testing/admin-publish.md)。

### 可选的外部订阅

默认仅允许粘贴内容。要开启定时拉取，在部署环境中设置 `SUBSCRIPTION_FEEDS` 为 JSON 对象，键是后台显示的来源名，值包含 `url`（完整 HTTPS 地址，默认 443 端口，不带凭据、查询或片段）和 `ip`（经批准的公网 IPv4 字符串）。仅配置可公开的订阅。服务端直连指定 IP，以原域名校验证书，不通过代理、不跟随跳转。读取上限 900000 字节，套接字超时 6 秒。地址或 IP 变化需重新核准并重建 API 容器。撤销时移除该项并重建容器，不要将旧名称复用于其他来源。

在“订阅导入与刷新”选择来源，预览并确认公开后导入。单进程 API 每小时刷新已导入的来源，重启后重新计时。可立即刷新查看状态。核对草稿后另行发布。
