package com.hometv.app.config

import com.hometv.app.BuildConfig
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
 * 配置入口与在线配置仓库接缝测试。
 */
class OnlineConfigRepositoryTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `默认配置入口为无害占位地址且支持测试覆盖`() {
        val defaultProvider = DefaultConfigEndpointProvider()
        assertEquals("https://demo.invalid/config.json", BuildConfig.DEFAULT_CONFIG_URL)
        assertEquals("https://demo.invalid/config.json", defaultProvider.getConfigUrl())

        val overridden = DefaultConfigEndpointProvider(overrideUrl = server.url("/custom.json").toString())
        assertEquals(server.url("/custom.json").toString(), overridden.getConfigUrl())
    }

    @Test
    fun `首次启动拉取公开配置并解析默认频道，更换默认频道后全新初始化切换生效`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(configJson(revision = 1, defaultChannelId = "nature")))
        val repo1 = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient()),
        )

        repo1.initialize()

        val state1 = repo1.configState.value
        assertTrue(state1 is ConfigState.Ready)
        assertEquals("nature", (state1 as ConfigState.Ready).config.defaultChannelId)
        assertEquals(ConfigSource.NETWORK, state1.source)

        // 模拟维护者更换默认频道后全新安装/冷启动
        server.enqueue(MockResponse().setResponseCode(200).setBody(configJson(revision = 2, defaultChannelId = "news")))
        val repo2 = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient()),
        )

        repo2.initialize()

        val state2 = repo2.configState.value
        assertTrue(state2 is ConfigState.Ready)
        assertEquals("news", (state2 as ConfigState.Ready).config.defaultChannelId)
        assertEquals("新闻频道", state2.config.findDefaultChannel()?.name)
    }

    @Test
    fun `首装配置不可达进入失败态，网络恢复后重试进入就绪态`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).setBody(configJson(revision = 3, defaultChannelId = "nature")))
        val repo = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient()),
        )

        repo.initialize()
        assertTrue(repo.configState.value is ConfigState.FirstInstallFailed)

        val refreshResult = repo.refreshNow(RefreshTrigger.MANUAL)
        assertTrue(refreshResult is RefreshResult.Updated)
        val ready = repo.configState.value as ConfigState.Ready
        assertEquals(3, ready.config.revision)
    }

    @Test
    fun `已有就绪配置时遇到 304 或刷新失败不覆盖当前有效配置`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("ETag", "\"v10\"")
                .setBody(configJson(revision = 10, defaultChannelId = "nature")),
        )
        server.enqueue(MockResponse().setResponseCode(304))
        server.enqueue(MockResponse().setResponseCode(500))

        val repo = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient()),
        )

        repo.initialize()
        assertEquals(10, (repo.configState.value as ConfigState.Ready).config.revision)

        val r304 = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertEquals(RefreshResult.NotModified, r304)
        assertEquals(10, (repo.configState.value as ConfigState.Ready).config.revision)

        val r500 = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertTrue(r500 is RefreshResult.Failed)
        assertEquals(10, (repo.configState.value as ConfigState.Ready).config.revision)
    }

    private fun configJson(revision: Int, defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": $revision,
          "defaultChannelId": "$defaultChannelId",
          "channels": [
            {
              "id": "nature",
              "number": 1,
              "name": "自然",
              "group": "纪录",
              "lines": [{"id": "l1", "url": "https://demo.invalid/nature.m3u8", "priority": 1}]
            },
            {
              "id": "news",
              "number": 2,
              "name": "新闻频道",
              "group": "新闻",
              "lines": [{"id": "l2", "url": "https://demo.invalid/news.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
