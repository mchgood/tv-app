package com.hometv.app.config

import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.model.RemoteConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 远端公开配置拉取与解析接缝测试（使用本地 MockWebServer，禁止真实播放源与凭据）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OkHttpRemoteConfigFetcherTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    @Test
    fun `远端返回 M3U 列表时通过 CompositeLiveSourceParser 自动解析装配为合法 RemoteConfig`() = runTest {
        val m3uBody = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" tvg-logo="logos/cctv1.png" group-title="央视",CCTV-1 综合
            #EXTVLCOPT:http-user-agent=HomeTV-M3U/1.0
            https://demo.invalid/live/cctv1.m3u8
            #EXTINF:-1 group-title="纪录",自然频道
            https://demo.invalid/live/nature.ts|Referer=https://demo.invalid/
            #EXTINF:-1 group-title="无效",坏源频道
            javascript:alert(1)
        """.trimIndent()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("ETag", "\"m3u-1\"")
                .setBody(m3uBody),
        )

        val result = fetcher.fetch(server.url("/lists/home.m3u").toString())

        assertTrue("期望 M3U 解析成功，实际：$result", result is FetchResult.Success)
        val success = result as FetchResult.Success
        assertEquals(RemoteConfig.SUPPORTED_SCHEMA_VERSION, success.config.schemaVersion)
        assertEquals(2, success.config.channels.size)
        assertEquals(success.config.channels.first().id, success.config.defaultChannelId)
        assertEquals(PlaybackPolicy(), success.config.playback)
        assertEquals("\"m3u-1\"", success.etag)

        val first = success.config.channels[0]
        assertEquals("CCTV-1 综合", first.name)
        assertEquals("央视", first.group)
        assertEquals(server.url("/lists/logos/cctv1.png").toString(), first.logo)
        assertEquals("HomeTV-M3U/1.0", first.lines.single().headers["User-Agent"])

        val second = success.config.channels[1]
        assertEquals("自然频道", second.name)
        assertEquals("https://demo.invalid/", second.lines.single().headers["Referer"])
    }

    @Test
    fun `远端返回 TVBox TXT 与简易 JSON 均可被 CachedConfigRepository 正常拉取、校验并缓存`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val okHttp = OkHttpClient()
        val customFetcher = OkHttpRemoteConfigFetcher(okHttp, ioDispatcher = dispatcher)
        val cacheDir = tempFolder.newFolder("multi-format-cache")
        val cacheStore = FileConfigCacheStore(cacheDir, ioDispatcher = dispatcher)

        // 1. 远端返回 TVBox TXT
        val txtBody = """
            央视频道,#genre#
            CCTV-1 综合,https://demo.invalid/cctv1-a.m3u8#https://demo.invalid/cctv1-b.ts|User-Agent=TVBox/1.0
            纪录频道,#genre#
            自然频道,rtsp://demo.invalid:554/nature
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", "\"txt-1\"").setBody(txtBody))

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/tvbox.txt").toString()),
            fetcher = customFetcher,
            cacheStore = cacheStore,
            backgroundScope = backgroundScope,
        )
        repo.initialize()
        runCurrent()

        val state1 = repo.configState.value
        assertTrue("TVBox TXT 应成功就绪，实际：$state1", state1 is ConfigState.Ready)
        val txtConfig = (state1 as ConfigState.Ready).config
        assertEquals(2, txtConfig.channels.size)
        assertEquals(txtConfig.channels.first().id, txtConfig.defaultChannelId)
        assertEquals(2, txtConfig.channels[0].lines.size)
        assertEquals("TVBox/1.0", txtConfig.channels[0].lines[1].headers["User-Agent"])
        assertEquals(txtConfig, cacheStore.readSnapshot().current?.config)

        // 2. 随后远端切换为简易电视 JSON（不含 schemaVersion）
        val simpleJsonBody = """
            [
              {
                "name": "体育频道",
                "group": "体育",
                "logo": "img/sports.png",
                "urls": ["https://demo.invalid/sports-1.m3u8", "https://demo.invalid/sports-2.flv"]
              }
            ]
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("ETag", "\"simple-json-2\"").setBody(simpleJsonBody))

        val refreshResult = repo.refreshNow(RefreshTrigger.MANUAL)
        runCurrent()
        assertTrue("简易 JSON 刷新应成功，实际：$refreshResult", refreshResult is RefreshResult.Updated)

        val state2 = repo.configState.value as ConfigState.Ready
        assertEquals(1, state2.config.channels.size)
        assertEquals("体育频道", state2.config.channels.single().name)
        assertEquals(server.url("/img/sports.png").toString(), state2.config.channels.single().logo)
        assertEquals(2, state2.config.channels.single().lines.size)
        assertEquals(state2.config, cacheStore.readSnapshot().current?.config)
        assertEquals(txtConfig, cacheStore.readSnapshot().previous?.config)
    }

    @Test
    fun `带 schemaVersion 的空频道标准 JSON 以及无法解析的源仍被严格拒绝且错误信息脱敏`() = runTest {
        val emptyChannelsStandardJson = """
            {
              "schemaVersion": 1,
              "revision": 3,
              "defaultChannelId": "cctv1",
              "channels": []
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(emptyChannelsStandardJson))

        val r1 = fetcher.fetch(server.url("/empty.json").toString())
        assertTrue(r1 is FetchResult.Failure)
        assertEquals(ConfigFailureReason.INVALID_CONFIG, (r1 as FetchResult.Failure).reason)
        assertEquals("EMPTY_CHANNELS", r1.safeCode)

        val garbageBody = "not-a-valid-playlist https://demo.invalid/secret-token-xyz"
        server.enqueue(MockResponse().setResponseCode(200).setBody(garbageBody))

        val r2 = fetcher.fetch(server.url("/garbage.txt").toString())
        assertTrue(r2 is FetchResult.Failure)
        val f2 = r2 as FetchResult.Failure
        assertFalse("脱敏错误码不得包含敏感串", f2.safeCode.contains("secret-token"))
        assertFalse("脱敏错误说明不得包含敏感串", f2.safeMessage.orEmpty().contains("secret-token"))
    }
}
