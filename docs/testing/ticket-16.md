# #16 家庭分组与差异化配置验收记录

对应用户故事 Q15、Q26、Q34，验收场景 A09、A11。协议约定见[接口草案](../../contracts/README.md)。

## 模拟测试

环境：macOS、Python 3.12（`server/.venv`）、Node.js + Vue 3 / TypeScript、JDK 21、Android Gradle + Robolectric API 23（minSdk 23），基于合入最新 `feat/p2-live-core`（`bdffb18`）后的本地分支构建，使用临时数据目录、随机设备凭据与占位播放地址。

- **服务端（FastAPI TestClient + SQLite）**
  - 命令：`cd server && uv pip install -q --python .venv/bin/python -r requirements-test.txt && .venv/bin/pytest -q`
  - 实测结果：`41 passed`（其中新增 `server/test_groups.py` 4 组完整场景）。
  - 覆盖要点：
    - 新登记设备默认未分组（`groupId: null`），`GET /v1/config` 自动继承全局已发布配置。
    - `/v1/admin/groups` 鉴权、新建、重命名、重名 409 冲突、编辑覆盖配置、删除分组后组内设备自动回退全局默认组，以及重启服务后数据持久化。
    - 两组差异化覆盖：分别覆盖默认频道、整表替换频道及受限/内网播放线路与备用线路、部分覆盖功能开关（`elder`、`favoritesOnly`、`movies`、`series`、`search`）与预留 `family` 字段；未覆盖项继承全局配置（包括全局播放策略 `playback` 与其余开关）。
    - 移组隔离：通过 `PUT /v1/admin/devices/{deviceId}` 将设备 A 从组 1 移至组 2 或移回全局默认组，仅目标设备配置变化，另一组设备互不影响。
    - 安全隔离：`pinHash` 不回传管理端原文、不下发至 `GET /v1/config`；分组受限线路与限制规则绝不写入公开 `public/config.json`。
    - 校验与兜底：非法默认频道/协议/重复线路返回 422；全局重发布删除了某分组引用的默认台时，`GET /v1/config` 实时合并安全兜底到有效默认台；兼容迁移旧版不含 `groupId` 列的 `devices.db`。

- **管理后台（Vue 3 + TypeScript + Element Plus）**
  - 命令：`cd admin && npm run build`（含 `vue-tsc --noEmit` 严格类型检查与 Vite 生产打包）
  - 实测结果：构建通过（0 错误），产物正常输出。
  - 实现覆盖：`GroupsPanel.vue`（新建/编辑/删除家庭分组、默认台选择、频道列表覆盖编辑器、5 项功能开关三态覆盖）、`DevicePanel.vue`（每台设备所属家庭分组下拉移组与计数联动）、`App.vue` 挂载与响应式样式适配。

- **Android 端（JVM + MockWebServer + Robolectric API 23）**
  - 命令：`cd android && JAVA_HOME=$(mise where java@21.0.2) ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew testDebugUnitTest assembleDebug --max-workers=1`
  - 实测结果：`207 total, 0 failures, 0 errors, 1 skipped`（1 项跳过为既有的环境触发型 `PublishedConfigTest`），Debug APK 打包成功。
  - 新增 `FamilyGroupConfigIntegrationTest` 覆盖：
    - 两台模拟设备分属“父母家”和“客厅”分组，通过 `MockWebServer` 分别拉取差异化配置并优先应用到 `LiveViewModel`，互不干扰；主菜单按分组 `features` 动态显隐入口且遥控器上下焦点自动跳过隐藏项。
    - 维护者将设备 A 移组并刷新配置后，仅设备 A 切换至新分组频道与开关，设备 B 不受影响；两台设备各自保存在 `AutoStartPreferences` 的开机自启开关（开启 vs 关闭）在移组与刷新后互不干扰。
    - 设备服务返回 503 故障或返回 403 `DEVICE_DISABLED` 撤销受限配置时，`LiveViewModel` 自动回退公开配置仓库继续播放，绝不阻塞公开直播。

## 真实网络测试

- 未执行。尚需在家庭局域网与公网环境部署 Docker Compose（含 Nginx 反向代理放行 `/v1/` `DELETE` 方法），验证两台以上客户端在真实 HTTPS 与内网受限源下的实时切换与回退。

## 电视真机测试

- 未执行。尚需在 Android 6.0 及以上两台真机安装配置了正式 HTTPS 入口的 APK，实测不同家庭分组的默认台起播、受限源真实解码播放、后台移组后的刷新切换，以及两台真机各自开机自启偏好在重启后的独立表现。

## 未验证项

1. 管理后台在真实浏览器 375px（手机）与 1280px（桌面）视口下的交互冒烟与横向溢出实测尚未在真浏览器中运行。
2. Docker 镜像全量构建（验证包含 `groups.py` 的 `server/Dockerfile` 与 `deploy/compose.yaml` 联动）尚未在本机执行。
3. 预留 `family` 限制字段的电视端过滤拦截与 PIN 校验界面由票据 #28 实现，长辈模式特大字与简化排版由票据 #27 实现，本次仅完成分组数据结构、安全隔离与基础开关透传。
