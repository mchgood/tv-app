# #24 节目单与电视回看验收

对应 Q10、Q21、A03、A06。基于 b507513 的本地开发构建，接口见[节目单契约](../../contracts/README.md)。

## 模拟与本机联调

- FastAPI TestClient、临时 SQLite 和静态文件验证草稿保存、发布、拒绝重叠时段、无效频道及未批准地址。运行 `cd server && uv run --with-requirements requirements-test.txt pytest -q`。
- Vue 生产构建加本机 FastAPI 临时数据目录，Chrome 1280 和 375 像素宽各运行一次 [后台脚本](../../admin/smoke.mjs)，录入节目和公开回看地址并发布，检查静态配置。两种宽度均通过。
- Android 单测使用 MockWebServer、文件缓存、模拟播放器及 Robolectric API 23。验证当前节目、50% 进度、下一节目、三秒隐藏、冷启动刷新超时后保留节目、缺数据换台，以及右键浏览不重播、确定回看、返回和回看错误恢复直播。运行 `cd android && ./gradlew :app:testDebugUnitTest`。

## 真实网络与电视真机

均未执行。待在 Android 6 电视配置有回看、无回看、无节目单三台。换台检查预告时间与三秒隐藏，右键上下浏览今日节目，核对仅已播且有地址的行提示回看。确认播放内容与时段一致，按返回恢复原台。保持播放源可达、断开配置服务后冷启动，核对缓存与换台。另测跨日、真实流结束、三米焦点可读性和首帧耗时。模拟播放器不能验证真实解码。
