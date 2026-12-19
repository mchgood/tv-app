package com.hometv.app.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M3U / M3U8 播放源解析器测试（全部使用 demo.invalid 占位地址）。
 */
class M3uPlaylistParserTest {

    private val parser = M3uPlaylistParser()

    @Test
    fun `解析标准 M3U 属性、VLC 请求头与管道请求头并合并同名频道多线路`() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1 综合" tvg-logo="logos/cctv1.png" group-title="央视",CCTV-1
            #EXTVLCOPT:http-user-agent=HomeTV-VLC/1.0
            #EXTVLCOPT:http-referrer=https://demo.invalid/ref1
            https://demo.invalid/cctv1-primary.m3u8

            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1 综合" group-title="央视",CCTV-1
            #EXTVLCOPT:http-user-agent=FallbackUA/1.0
            http://demo.invalid/cctv1-backup.flv|User-Agent=PipeUA/2.0&Referer=https://demo.invalid/ref2

            #EXTINF:-1 tvg-id="doc" tvg-logo="https://demo.invalid/abs.png" group-title="纪录",自然频道
            rtsp://demo.invalid:554/live/nature

            #EXTINF:-1 group-title="组播",本地新闻
            udp://@239.1.1.10:5000
        """.trimIndent()

        val result = parser.parse(m3u, baseUrl = "https://demo.invalid/playlists/home.m3u8")

        assertEquals(LiveSourceFormat.M3U, result.format)
        assertEquals(0, result.skippedCount)
        assertEquals(3, result.channels.size)

        val cctv1 = result.channels[0]
        assertEquals("cctv1", cctv1.id)
        assertEquals(1, cctv1.number)
        assertEquals("CCTV-1", cctv1.name)
        assertEquals("央视", cctv1.group)
        assertEquals("https://demo.invalid/playlists/logos/cctv1.png", cctv1.logo)
        assertEquals(2, cctv1.lines.size)

        assertEquals("https://demo.invalid/cctv1-primary.m3u8", cctv1.lines[0].url)
        assertEquals(1, cctv1.lines[0].priority)
        assertEquals("HomeTV-VLC/1.0", cctv1.lines[0].headers["User-Agent"])
        assertEquals("https://demo.invalid/ref1", cctv1.lines[0].headers["Referer"])

        assertEquals("http://demo.invalid/cctv1-backup.flv", cctv1.lines[1].url)
        assertEquals(2, cctv1.lines[1].priority)
        assertEquals("PipeUA/2.0", cctv1.lines[1].headers["User-Agent"])
        assertEquals("https://demo.invalid/ref2", cctv1.lines[1].headers["Referer"])

        val nature = result.channels[1]
        assertEquals(2, nature.number)
        assertEquals("纪录", nature.group)
        assertEquals("https://demo.invalid/abs.png", nature.logo)
        assertEquals("rtsp://demo.invalid:554/live/nature", nature.lines.single().url)

        val multicast = result.channels[2]
        assertEquals("组播", multicast.group)
        assertEquals("udp://239.1.1.10:5000", multicast.lines.single().url)
    }

    @Test
    fun `隔离损坏条目与非法协议且错误说明不泄露完整地址或凭据`() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="央视",缺地址频道
            #EXTINF:-1 group-title="央视",坏协议频道
            javascript:alert(1)
            #EXTINF:-1 group-title="央视",非法本地文件
            file:///etc/secret-token-file
            #EXTINF:-1 group-title="央视",正常频道
            https://demo.invalid/live/good.ts|Authorization=BearerSecretToken
            #EXTINF:-1 group-title="央视",正常频道
            https://demo.invalid/live/good.ts|Authorization=BearerSecretToken
        """.trimIndent()

        val result = parser.parse(m3u)

        assertEquals(1, result.channels.size)
        assertEquals("正常频道", result.channels.single().name)
        // 完全重复的线路应被去重
        assertEquals(1, result.channels.single().lines.size)
        assertEquals(3, result.skippedCount)
        assertTrue(result.issues.size >= 3)
        result.issues.forEach { issue ->
            assertFalse("错误说明不应包含敏感路径", issue.message.contains("secret-token"))
            assertFalse("错误说明不应包含令牌", issue.message.contains("BearerSecretToken"))
        }
    }
}
