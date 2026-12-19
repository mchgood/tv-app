package com.hometv.app.config

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 远端公开配置拉取与解析接缝测试（使用本地 MockWebServer，禁止真实播放源与凭据）。
 */
class OkHttpRemoteConfigFetcherTest {

    private lateinit var server: MockWebServer
    private lateinit var fetcher: OkHttpRemoteConfigFetcher

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        fetcher = OkHttpRemoteConfigFetcher(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `从公开静态 JSON 成功解析默认频道、播放策略、请求头与相对台标地址`() = runTest {
        val body = """
            {
              "schemaVersion": 1,
              "revision": 12,
              "defaultChannelId": "cctv1",
              "channels": [
                {
                  "id": "nature",
                  "number": 1,
                  "name": "自然",
                  "group": "纪录",
                  "logo": "logos/nature.png",
                  "lines": [
                    {
                      "id": "l1",
                      "url": "https://demo.invalid/nature.m3u8",
                      "priority": 1,
                      "headers": {
                        "User-Agent": "HomeTV-Test/1.0",
                        "Referer": "https://demo.invalid/"
                      }
                    }
                  ]
                },
                {
                  "id": "cctv1",
                  "number": 2,
                  "name": "综合频道",
                  "group": "央视",
                  "logo": "https://demo.invalid/abs-logo.png",
                  "lines": [
                    {
                      "id": "l2",
                      "url": "https://demo.invalid/cctv1.m3u8",
                      "priority": 1
                    }
                  ]
                }
              ],
              "epg": "https://demo.invalid/guide.xml",
              "playback": { "firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000 },
              "offlineDays": 30,
              "features": { "elder": false, "favoritesOnly": false, "movies": true, "series": true, "search": true },
              "family": { "blockedChannels": [], "blockedCategories": ["成人"], "blockedKeywords": [], "pinRequired": false }
            }
        """.trimIndent()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("ETag", "\"rev-12\"")
                .setBody(body),
        )

        val configUrl = server.url("/pub/config.json").toString()
        val result = fetcher.fetch(configUrl)

        assertTrue("期望拉取成功，实际：$result", result is FetchResult.Success)
        val success = result as FetchResult.Success
        assertEquals(12, success.config.revision)
        assertEquals("cctv1", success.config.defaultChannelId)
        assertEquals("cctv1", success.config.findDefaultChannel()?.id)
        assertEquals("\"rev-12\"", success.etag)

        val natureChannel = success.config.channels.first { it.id == "nature" }
        assertEquals(server.url("/pub/logos/nature.png").toString(), natureChannel.logo)
        assertEquals("HomeTV-Test/1.0", natureChannel.lines.first().headers["User-Agent"])

        val cctv1Channel = success.config.channels.first { it.id == "cctv1" }
        assertEquals("https://demo.invalid/abs-logo.png", cctv1Channel.logo)

        val recorded = server.takeRequest()
        assertEquals("/pub/config.json", recorded.path)
        assertEquals("GET", recorded.method)
    }

    @Test
    fun `携带 ETag 且服务端返回 304 时返回 NotModified`() = runTest {
        server.enqueue(MockResponse().setResponseCode(304))

        val result = fetcher.fetch(server.url("/config.json").toString(), etag = "\"rev-12\"")

        assertEquals(FetchResult.NotModified, result)
        val recorded = server.takeRequest()
        assertEquals("\"rev-12\"", recorded.getHeader("If-None-Match"))
    }

    @Test
    fun `协议版本未知或默认频道不存在时拒绝该配置`() = runTest {
        val unknownSchema = """
            {
              "schemaVersion": 99,
              "revision": 1,
              "defaultChannelId": "nature",
              "channels": [
                {"id": "nature", "number": 1, "name": "自然", "group": "纪录",
                 "lines": [{"id": "l1", "url": "https://demo.invalid/a.m3u8", "priority": 1}]}
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(unknownSchema))

        val r1 = fetcher.fetch(server.url("/config.json").toString())
        assertTrue(r1 is FetchResult.Failure)
        assertEquals(ConfigFailureReason.INVALID_CONFIG, (r1 as FetchResult.Failure).reason)

        val missingDefault = """
            {
              "schemaVersion": 1,
              "revision": 2,
              "defaultChannelId": "missing",
              "channels": [
                {"id": "nature", "number": 1, "name": "自然", "group": "纪录",
                 "lines": [{"id": "l1", "url": "https://demo.invalid/a.m3u8", "priority": 1}]}
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(missingDefault))

        val r2 = fetcher.fetch(server.url("/config.json").toString())
        assertTrue(r2 is FetchResult.Failure)
        assertEquals(ConfigFailureReason.INVALID_CONFIG, (r2 as FetchResult.Failure).reason)
    }

    @Test
    fun `服务端返回 500 时返回 HTTP 失败且不暴露完整地址`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("internal error"))

        val url = server.url("/secret-path/config.json").toString()
        val result = fetcher.fetch(url)

        assertTrue(result is FetchResult.Failure)
        val failure = result as FetchResult.Failure
        assertEquals(ConfigFailureReason.HTTP_ERROR, failure.reason)
        assertEquals("HTTP_500", failure.safeCode)
        assertTrue("safeCode 不应包含 URL", !failure.safeCode.contains("secret-path"))
    }
}
