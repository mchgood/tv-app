# 家视 APK 更新协议（#29）

与频道 revision 独立。电视仅从构建配置入口同源 HTTPS 获取，禁止重定向，不读取频道 JSON 中的 update 草案，也不携带设备凭据。部署时将 /v1/ 转发给 API，外层代理需允许 101 MiB 请求体。

- 管理员使用与频道相同的 Bearer 会话，向 `POST /v1/admin/updates` 提交 multipart/form-data。apk 是不超过 100 MiB、含 AndroidManifest.xml 和 classes.dex 的单个 APK。versionCode 为 1 到 2100000000 的递增整数，versionName 最长 64 字，notes 最长 1000 字，均不得为空。mode 默认 recommended，可选 silent、required。required 必须同时传 critical=true，限重大兼容或安全问题。未登录 401、版本冲突 409、字段或包结构错误 422。成功返回公开元数据。
- `GET /v1/updates/latest` 返回 versionCode、versionName、notes、mode、size（字节数）、sha256（64 位小写十六进制），未发布返回 404。所有说明和 APK 公开，不得包含秘密。单进程 API 在 HOMETV_DATA/updates 按版本原子发布，历史包保留供在途下载。
- `GET /v1/updates/{versionCode}.apk` 返回二进制，版本不存在返回 404。电视比较本机版本、实际包名、包内版本号、当前签名证书全集、字节数和 SHA-256。服务端只筛查结构并计算摘要，不能替代签名校验。签名轮换不在本期范围。最终安装由系统确认。
