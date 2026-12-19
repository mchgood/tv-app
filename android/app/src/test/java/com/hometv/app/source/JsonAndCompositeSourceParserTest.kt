package com.hometv.app.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JSON 播放源解析器与综合调度器测试（全部使用 demo.invalid 占位地址）。
 */
class JsonAndCompositeSourceParserTest {

    private val jsonParser = JsonChannelSourceParser()
    private val compositeParser = CompositeLiveSourceParser()

    @Test
    fun `解析标准 HomeTV JSON 配置并保留多线路优先级、请求头与相对台标`() {
        val rawJson = """
            {
              "schemaVersion": 1,
              "revision": 12,
              "defaultChannelId": "nature",
              "channels": [
                {
                  "id": "nature",
                  "number": 1,
                  "name": "自然",
                  "group": "纪录",
                  "logo": "img/nature.png",
                  "lines": [
                    {
                      "id": "l1",
                      "url": "https://demo.invalid/nature.m3u8",
                      "priority": 1,
                      "headers": {
                        "User-Agent": "HomeTV-JSON/1.0",
                        "Referer": "https://demo.invalid/"
                      }
                    },
                    {
                      "id": "l2",
                      "url": "http://demo.invalid/nature.flv",
                      "priority": 2
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val result = jsonParser.parse(rawJson, baseUrl = "https://demo.invalid/conf/config.json")

        assertEquals(LiveSourceFormat.JSON, result.format)
        assertEquals(0, result.skippedCount)
        assertEquals(1, result.channels.size)
        val channel = result.channels.single()
        assertEquals("nature", channel.id)
        assertEquals(1, channel.number)
        assertEquals("自然", channel.name)
        assertEquals("纪录", channel.group)
        assertEquals("https://demo.invalid/conf/img/nature.png", channel.logo)
        assertEquals(2, channel.lines.size)
        assertEquals("l1", channel.lines[0].id)
        assertEquals("HomeTV-JSON/1.0", channel.lines[0].headers["User-Agent"])
        assertEquals("https://demo.invalid/", channel.lines[0].headers["Referer"])
        assertEquals("l2", channel.lines[1].id)
        assertEquals("http://demo.invalid/nature.flv", channel.lines[1].url)
    }

    @Test
    fun `解析常见电视 JSON 频道数组并隔离坏条目与非法线路`() {
        val rawJson = """
            [
              "not-an-object",
              {
                "name": "",
                "group": "央视",
                "url": "https://demo.invalid/empty-name.m3u8"
              },
              {
                "title": "综合频道",
                "category": "央视",
                "icon": "https://demo.invalid/logo.png",
                "urls": [
                  "file:///etc/secret-password",
                  "https://demo.invalid/cctv1-a.m3u8|Referer=https://demo.invalid/pipe-ref"
                ],
                "headers": {
                  "User-Agent": "ArrayUA/1.0"
                }
              },
              {
                "name": "综合频道",
                "group": "央视",
                "url": "http://demo.invalid/cctv1-b.ts",
                "headers": {
                  "Referer": "https://demo.invalid/ref-b"
                }
              },
              {
                "name": "纯坏台",
                "group": "卫视",
                "url": "javascript:secretLeak()"
              }
            ]
        """.trimIndent()

        val result = jsonParser.parse(rawJson)

        assertEquals(1, result.channels.size)
        val ch = result.channels.single()
        assertEquals("综合频道", ch.name)
        assertEquals("央视", ch.group)
        assertEquals("https://demo.invalid/logo.png", ch.logo)
        assertEquals(2, ch.lines.size)
        assertEquals("https://demo.invalid/cctv1-a.m3u8", ch.lines[0].url)
        assertEquals("ArrayUA/1.0", ch.lines[0].headers["User-Agent"])
        assertEquals("https://demo.invalid/pipe-ref", ch.lines[0].headers["Referer"])
        assertEquals("http://demo.invalid/cctv1-b.ts", ch.lines[1].url)
        assertEquals("https://demo.invalid/ref-b", ch.lines[1].headers["Referer"])

        assertEquals(4, result.skippedCount)
        assertTrue(result.issues.size >= 4)
        result.issues.forEach { issue ->
            assertFalse(issue.message.contains("secret-password"))
            assertFalse(issue.message.contains("secretLeak"))
        }
    }

    @Test
    fun `彻底损坏的 JSON 不崩溃并返回结构化错误`() {
        val result = jsonParser.parse("{ broken json !!!")
        assertTrue(result.channels.isEmpty())
        assertEquals("INVALID_JSON", result.issues.firstOrNull()?.reasonCode)
    }

    @Test
    fun `综合调度器自动识别 M3U、TVBox TXT 与 JSON 播放源`() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="央视",CCTV-1
            https://demo.invalid/c1.m3u8
        """.trimIndent()
        val txt = """
            卫视,#genre#
            东方卫视,http://demo.invalid/df.flv
        """.trimIndent()
        val json = """
            {"channels":[{"name":"纪录频道","group":"纪录","url":"https://demo.invalid/doc.ts"}]}
        """.trimIndent()

        val r1 = compositeParser.parse(m3u)
        assertEquals(LiveSourceFormat.M3U, r1.format)
        assertEquals("CCTV-1", r1.channels.single().name)

        val r2 = compositeParser.parse(txt)
        assertEquals(LiveSourceFormat.TVBOX_TXT, r2.format)
        assertEquals("东方卫视", r2.channels.single().name)

        val r3 = compositeParser.parse(json)
        assertEquals(LiveSourceFormat.JSON, r3.format)
        assertEquals("纪录频道", r3.channels.single().name)
    }
}
