# 家视 HomeTV 首版票据索引

[产品与工程规格](../../SPEC.md) · [验收计划](../../docs/testing/acceptance.md)

按直接前置票的完成情况选取可开工票。ready-for-agent 表示描述已就绪，不代表依赖已解除。创建时只有 01 可开工，完成后可并行推进 02、05、06、07、09、10。

用户故事沿用规格编号，验收编号表示本票涉及的场景。分票验证各自负责的行为，32 统一执行完整场景。每票完成时同步更新文档，注明实际验证环境与未验证项。

## P2 直播核心

| 票据 | 前置 | 用户故事 | 验收场景 |
| --- | --- | --- | --- |
| [01 家视首次启动与直播播放](issues/01-first-live-playback.md) | 无 | Q1、Q2、Q3、Q4、Q24、Q28、Q31、Q32、Q37、Q38、Q48 | A01、A13 |
| [02 遥控器换台与频道记忆](issues/02-channel-switching.md) | 01 | Q3、Q8、Q13 | A02、A03 |
| [03 主菜单与双栏频道列表](issues/03-channel-navigation.md) | 02 | Q7、Q8、Q9、Q14、Q32 | A03 |
| [04 频道收藏与收藏列表](issues/04-channel-favorites.md) | 03 | Q8、Q9、Q44 | A03、A09 |
| [05 远端配置缓存与故障回退](issues/05-config-cache.md) | 01 | Q15、Q18、Q24、Q40 | A01、A04 |
| [06 多线路自动选择与故障恢复](issues/06-live-failover.md) | 01 | Q5、Q19、Q20 | A05 |
| [07 多协议直播与播放源兼容](issues/07-live-formats.md) | 01 | Q16、Q28 | A14 |
| [08 换台信息栏与直播视觉体验](issues/08-channel-overlay.md) | 02 | Q10、Q14 | A03、A06 |
| [09 开机自启与休眠恢复](issues/09-power-resume.md) | 01 | Q34 | A13 |

## P3 服务端与远程管理

| 票据 | 前置 | 用户故事 | 验收场景 |
| --- | --- | --- | --- |
| [10 管理后台登录与频道发布](issues/10-admin-publish.md) | 01 | Q6、Q15、Q24、Q25、Q29、Q33、Q38、Q48 | A10 |
| [11 频道编排与多线路管理](issues/11-channel-management.md) | 10、06 | Q5、Q9、Q15、Q25 | A05、A10 |
| [12 外部订阅导入与定时刷新](issues/12-subscription-import.md) | 11 | Q16、Q27 | A10 |
| [13 播放源健康检测](issues/13-source-health.md) | 12 | Q19、Q27 | A10、A14 |
| [14 配置版本发布与回滚](issues/14-config-releases.md) | 10、05 | Q6、Q15、Q18、Q25 | A04、A10 |
| [15 设备登记与访问授权](issues/15-device-access.md) | 10、05 | Q4、Q24、Q30、Q43 | A11 |
| [16 家庭分组与差异化配置](issues/16-family-groups.md) | 15 | Q15、Q26、Q34 | A09、A11 |
| [17 管理后台家庭概览](issues/17-dashboard.md) | 13、15 | Q25、Q27、Q30、Q33 | A10、A11 |

## P4 电影与电视剧点播

| 票据 | 前置 | 用户故事 | 验收场景 |
| --- | --- | --- | --- |
| [18 影视接口接入与电影播放](issues/18-movie-playback.md) | 03、10 | Q2、Q11、Q15、Q17 | A07 |
| [19 电视剧选集与自动连播](issues/19-series-playback.md) | 18 | Q2、Q11 | A07 |
| [20 影视分类、筛选与排序](issues/20-catalog-filters.md) | 18 | Q11 | A07 |
| [21 多源影视搜索与结果合并](issues/21-catalog-search.md) | 18 | Q2、Q12、Q17、Q44、Q45 | A07、A08 |
| [22 影视收藏、观看历史与续播](issues/22-watch-history.md) | 19 | Q11、Q13、Q44 | A02、A11 |
| [23 点播线路切换与进度恢复](issues/23-vod-failover.md) | 19、21 | Q17、Q20、Q45 | A07 |

## P5 家庭增强功能

| 票据 | 前置 | 用户故事 | 验收场景 |
| --- | --- | --- | --- |
| [24 EPG 节目单与电视回看](issues/24-epg-replay.md) | 08、10 | Q10、Q21 | A03、A06 |
| [25 高级播放菜单与解码兼容](issues/25-player-options.md) | 06、07、18 | Q16、Q22、Q28 | A14 |
| [26 手机扫码搜索](issues/26-phone-search.md) | 21 | Q12、Q46 | A08 |
| [27 长辈模式](issues/27-elder-mode.md) | 04、16 | Q14、Q35、Q41 | A03、A09 |
| [28 家长控制与内容限制](issues/28-family-controls.md) | 16、21、22 | Q26、Q47 | A09、A11 |
| [29 APK 远程升级](issues/29-apk-update.md) | 10 | Q6、Q15、Q42 | A12 |
| [30 远程故障诊断](issues/30-remote-diagnostics.md) | 06、15 | Q23、Q25、Q30 | A12 |

## P6 真机验收与正式交付

| 票据 | 前置 | 用户故事 | 验收场景 |
| --- | --- | --- | --- |
| [31 Android 6.0 真机兼容与播放性能验收](issues/31-device-acceptance.md) | 01、02、03、04、05、06、07、08、09、25 | Q1、Q14、Q16、Q28、Q34、Q36、Q37、Q39 | A03、A05、A13、A14 |
| [32 家庭全链路验收与正式发布](issues/32-family-release.md) | 01–31 | Q1、Q2、Q6、Q25、Q26、Q29、Q32、Q33、Q36、Q37、Q38、Q39、Q48 | A01–A14 |
