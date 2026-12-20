# A10 · #10 频道发布验收

2026-12-19，macOS、Python 3.12、Docker Compose、Chrome、JDK 17。仅验证维护者登录、单线路频道草稿及公开发布。订阅、编排、历史回滚分别留给后续票据。

## 模拟与本机联调

- 在 server 目录用独立虚拟环境安装 `pip install -r requirements-test.txt` 后运行 `pytest -q`。13 项通过，覆盖鉴权、退出、重启、编辑删除、非法输入、撤销来源、版本冲突、发布文件字段白名单及失败保留旧版。测试客户端存在 httpx 弃用提示。
- Compose 构建通过，包含 Vue 类型检查与生产打包。对照后台原型保留桌面侧栏、移动端紧凑导航、添加与编辑弹窗、删除确认。Chrome 桌面 1280×800 和模拟手机 375×800 通过登录、新增、发布、退出及页面宽度检查。手机视口另验证设为默认、编辑、删除，未发布的修改没有改变静态文件。
- 两容器重启、重新登录后，草稿保留 1 台，公开 v2 仍有 2 台。停止 API 并单独重启 Nginx，管理请求返回 502。Android JVM 测试 PublishedConfigTest 实际经回环 HTTP 读取静态文件，校验通过并找到第二台“测试频道375”，1 项通过，未跳过。既有 OkHttpRemoteConfigFetcherTest 也通过。

从仓库根目录复现，须使用全新隔离项目、空卷及可用端口，指定本机 Chrome 路径，配置 Android SDK 和 JDK 17。测试会写入占位频道。

```sh
export COMPOSE_FILE=deploy/compose.yaml COMPOSE_PROJECT_NAME=hometv10test
export ADMIN_PASSWORD="$(openssl rand -hex 32)" PUBLIC_ORIGINS=https://tv.example.org
export HOMETV_PORT=18763 CHROME_PATH='/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
docker compose up -d --build
(cd admin && npm ci && node smoke.mjs)
docker compose restart
# 服务就绪后重新登录比对草稿和 /config.json
docker compose stop api
docker compose restart web
(cd android && HOMETV_SMOKE_PORT=$HOMETV_PORT ./gradlew testDebugUnitTest --tests '*PublishedConfigTest' --rerun-tasks)
docker compose down
```

## 隔离环境一键回归

本机准备 Docker Compose、Python 3、OpenSSL、JDK、Android SDK 和 Chrome。先在 admin 目录执行 `npm ci`，再从仓库根目录运行 [发布联调脚本](../../deploy/verify-publish.sh)。非 macOS 环境需指定 CHROME_PATH。脚本随机生成测试项目名和维护密码，只绑定本机动态端口，退出时清理本次测试容器和卷。

本次复测通过。1280 和 375 像素视口均完成发布。重启后草稿仍为 1 台，已发布版本仍为 2 台。停止 API 后重启静态站，确认管理请求返回 502，Android JVM 配置读取测试实际运行且成功。每次重启后重新获取映射端口，防止连到过期端口。

## 真实网络及真机

未使用真实播放源，未测试家庭网络、实体手机或电视。待用已配置固定 HTTPS 地址的同一 APK，确认首次观看或上次频道被移除后能播放新默认频道，验证管理服务停止时仍能起播，配置不可达时缓存直播不受影响。记录首帧、频道切换和异常情况，避免记录地址和凭据。

## #11 与 #14 扩展回归

在 375 像素视口添加纪录频道、台标和备用线路，设置首帧阈值 4500 毫秒，发布 v2。通过发布历史先恢复 v1、再恢复 v2，产生 v3、v4。对比 v4 与 v2，除版本号外内容一致。编辑删除草稿后重启两容器，验证草稿与公开版本分别保留。停止 API 并重启静态站后，Android JVM 客户端取得 v4，默认频道、分类、两条线路优先级及首帧阈值符合预期。使用占位资源，未解码真实视频。
