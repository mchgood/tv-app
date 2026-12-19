package com.hometv.app.source

import com.hometv.app.player.ProtocolHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 流协议识别与管道请求头解析测试（全部使用合成 demo.invalid 占位地址）。
 */
class StreamProtocolDetectorTest {

    @Test
    fun `正确识别 HTTP HTTPS HLS HTTP-FLV MPEG-TS RTSP 与 UDP RTP 组播协议`() {
        assertEquals(
            StreamProtocol.HLS,
            StreamProtocolDetector.detect("https://demo.invalid/live/cctv1.m3u8?token=abc"),
        )
        assertEquals(
            StreamProtocol.HLS,
            StreamProtocolDetector.detect(
                url = "https://demo.invalid/live/stream",
                mimeType = "application/vnd.apple.mpegurl",
            ),
        )
        assertEquals(
            StreamProtocol.HTTP_FLV,
            StreamProtocolDetector.detect("http://demo.invalid/live/channel.flv?auth=1"),
        )
        assertEquals(
            StreamProtocol.MPEG_TS,
            StreamProtocolDetector.detect("https://demo.invalid/live/channel.ts"),
        )
        assertEquals(
            StreamProtocol.HTTP,
            StreamProtocolDetector.detect("http://demo.invalid/live/stream"),
        )
        assertEquals(
            StreamProtocol.HTTPS,
            StreamProtocolDetector.detect("https://demo.invalid/live/stream"),
        )
        assertEquals(
            StreamProtocol.RTSP,
            StreamProtocolDetector.detect("rtsp://demo.invalid:554/live/ch1"),
        )
        assertEquals(
            StreamProtocol.UDP_MULTICAST,
            StreamProtocolDetector.detect("udp://239.1.1.1:5000"),
        )
        assertEquals(
            StreamProtocol.UDP_MULTICAST,
            StreamProtocolDetector.detect("udp://@239.1.1.1:5000"),
        )
        assertEquals(
            StreamProtocol.RTP_MULTICAST,
            StreamProtocolDetector.detect("rtp://239.1.1.2:5002"),
        )
        assertEquals(
            StreamProtocol.RTP_MULTICAST,
            StreamProtocolDetector.detect("rtp://@239.1.1.2:5002"),
        )
    }

    @Test
    fun `支持显式 ProtocolHint 覆盖无扩展名 HTTP 流识别`() {
        assertEquals(
            StreamProtocol.HLS,
            StreamProtocolDetector.detect(
                url = "https://demo.invalid/play/1001",
                protocolHint = ProtocolHint.HLS,
            ),
        )
        assertEquals(
            StreamProtocol.HTTP_FLV,
            StreamProtocolDetector.detect(
                url = "https://demo.invalid/play/1002",
                protocolHint = ProtocolHint.HTTP_FLV,
            ),
        )
        assertEquals(
            StreamProtocol.MPEG_TS,
            StreamProtocolDetector.detect(
                url = "http://demo.invalid/play/1003",
                protocolHint = ProtocolHint.MPEG_TS,
            ),
        )
    }

    @Test
    fun `安全拒绝空地址 非法协议 缺失主机与含控制字符的坏源`() {
        val invalidUrls = listOf(
            "",
            "   ",
            "not-a-url",
            "http://",
            "https:///path.m3u8",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "content://com.example/stream",
            "ftp://demo.invalid/live.ts",
            "udp://",
            "rtp://",
            "https://demo.invalid/live.m3u8\r\nInjected: 1",
        )
        invalidUrls.forEach { url ->
            assertEquals("期望拒绝非法地址", StreamProtocol.UNSUPPORTED, StreamProtocolDetector.detect(url))
            assertFalse("期望不可播放", StreamProtocolDetector.isPlayable(url))
        }
        assertTrue(StreamProtocolDetector.isPlayable("https://demo.invalid/ok.m3u8"))
    }

    @Test
    fun `解析管道请求头并规范化 User-Agent 与 Referer 键名`() {
        val parsed = StreamProtocolDetector.parseUrlWithPipeHeaders(
            "https://demo.invalid/live.m3u8|user-agent=HomeTV%20Player/1.0&referer=https://demo.invalid/ref&X-Region=CN",
        )

        assertEquals("https://demo.invalid/live.m3u8", parsed.url)
        assertEquals("HomeTV Player/1.0", parsed.headers["User-Agent"])
        assertEquals("https://demo.invalid/ref", parsed.headers["Referer"])
        assertEquals("CN", parsed.headers["X-Region"])
    }
}
