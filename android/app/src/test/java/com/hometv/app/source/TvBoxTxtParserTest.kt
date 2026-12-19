package com.hometv.app.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TVBox 常见 TXT 播放源解析器测试（全部使用 demo.invalid 占位地址）。
 */
class TvBoxTxtParserTest {

    private val parser = TvBoxTxtParser()

    @Test
    fun `解析分组、单行井号多线路、管道请求头并合并跨行同名频道`() {
        val txt = """
            // 注释行应忽略
            央视,#genre#
            CCTV-1,https://demo.invalid/cctv1-a.m3u8|User-Agent=TVBoxTest/1.0&Referer=https://demo.invalid/r1#http://demo.invalid/cctv1-b.flv
            CCTV-1,https://demo.invalid/cctv1-c.ts
            CCTV-2,rtsp://demo.invalid:554/live/cctv2

            组播专区,#genre#
            本地台,rtp://@239.2.2.1:5004#udp://239.2.2.2:5000
        """.trimIndent()

        val result = parser.parse(txt)

        assertEquals(LiveSourceFormat.TVBOX_TXT, result.format)
        assertEquals(0, result.skippedCount)
        assertEquals(3, result.channels.size)

        val cctv1 = result.channels[0]
        assertEquals("CCTV-1", cctv1.name)
        assertEquals("央视", cctv1.group)
        assertEquals(1, cctv1.number)
        assertEquals(3, cctv1.lines.size)
        assertEquals("https://demo.invalid/cctv1-a.m3u8", cctv1.lines[0].url)
        assertEquals("TVBoxTest/1.0", cctv1.lines[0].headers["User-Agent"])
        assertEquals("https://demo.invalid/r1", cctv1.lines[0].headers["Referer"])
        assertEquals("http://demo.invalid/cctv1-b.flv", cctv1.lines[1].url)
        assertEquals("https://demo.invalid/cctv1-c.ts", cctv1.lines[2].url)

        val cctv2 = result.channels[1]
        assertEquals("CCTV-2", cctv2.name)
        assertEquals("央视", cctv2.group)
        assertEquals("rtsp://demo.invalid:554/live/cctv2", cctv2.lines.single().url)

        val local = result.channels[2]
        assertEquals("组播专区", local.group)
        assertEquals(2, local.lines.size)
        assertEquals("rtp://239.2.2.1:5004", local.lines[0].url)
        assertEquals("udp://239.2.2.2:5000", local.lines[1].url)
    }

    @Test
    fun `隔离坏行与单条坏源但不影响同频道有效线路和其他频道`() {
        val txt = """
            卫视,#genre#
            没有逗号的坏行
            ,https://demo.invalid/nameless.m3u8
            坏源台,file:///etc/secret-key
            混杂台,javascript:bad-secret#https://demo.invalid/good.m3u8|User-Agent=SafeUA
            完好台,http://demo.invalid/live.ts
        """.trimIndent()

        val result = parser.parse(txt)

        assertEquals(2, result.channels.size)
        assertEquals("混杂台", result.channels[0].name)
        assertEquals(1, result.channels[0].lines.size)
        assertEquals("https://demo.invalid/good.m3u8", result.channels[0].lines.single().url)
        assertEquals("SafeUA", result.channels[0].lines.single().headers["User-Agent"])

        assertEquals("完好台", result.channels[1].name)
        assertEquals(4, result.skippedCount)
        assertTrue(result.issues.size >= 4)
        result.issues.forEach { issue ->
            assertFalse(issue.message.contains("secret-key"))
            assertFalse(issue.message.contains("bad-secret"))
        }
    }
}
