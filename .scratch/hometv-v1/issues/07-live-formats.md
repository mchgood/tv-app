# 07: 多协议直播与播放源兼容

**What to build:** 维护者可替换不同格式的播放源，电视能正确识别并播放。

**Blocked by:** 01 家视首次启动与直播播放

**Status:** ready-for-agent

**用户故事**　Q16、Q28

**验收场景**　A14

## 验收标准

- [ ] 用 M3U、M3U8、TVBox TXT 和 JSON 样例核对分类、名称与可选线路。
- [ ] 验证 HTTP、HTTPS、HLS、HTTP-FLV、MPEG-TS 及指定 User-Agent、Referer 的播放效果。
- [ ] 在具备条件的网络验证 RTSP 和 UDP、RTP 组播，逐项记录音画结果和受限条件，单条坏源不影响其他频道。
