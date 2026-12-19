package com.hometv.app.config

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.RemoteConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 远端配置双版本缓存、静默刷新、定时重试与故障回退测试（票据 05，验收场景 A01 / A04）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CachedConfigRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun `首装无缓存失败后进入中文失败态并按间隔定时自动重试，恢复后无需手动操作即发出有效配置`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("first-install-retry")
        val store = FileConfigCacheStore(cacheDir, ioDispatcher = dispatcher)

        val attempts = AtomicInteger(0)
        val flakyFetcher = object : RemoteConfigFetcher {
            override suspend fun fetch(url: String, etag: String?): FetchResult {
                val count = attempts.incrementAndGet()
                return if (count < 3) {
                    FetchResult.Failure(ConfigFailureReason.NETWORK_ERROR, "NETWORK_IO_ERROR")
                } else {
                    FetchResult.Success(
                        config = sampleConfig(revision = 5, defaultChannelId = "cctv1"),
                        rawJson = "{}",
                        etag = "\"rev-5\"",
                    )
                }
            }
        }

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json"),
            fetcher = flakyFetcher,
            cacheStore = store,
            backgroundScope = backgroundScope,
            firstInstallRetryIntervalMs = 5_000L,
            clockMs = { testScheduler.currentTime },
        )

        repo.initialize()
        assertEquals(1, attempts.get())
        val failed1 = repo.configState.value
        assertTrue("首装失败应进入 FirstInstallFailed，实际：$failed1", failed1 is ConfigState.FirstInstallFailed)
        assertEquals(5_000L, (failed1 as ConfigState.FirstInstallFailed).nextRetryAtMs)

        // 推进一个重试周期：第 2 次仍失败，保持失败态并继续预约下一次重试
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, attempts.get())
        val failed2 = repo.configState.value
        assertTrue(failed2 is ConfigState.FirstInstallFailed)
        assertEquals(10_000L, (failed2 as ConfigState.FirstInstallFailed).nextRetryAtMs)

        // 再推进一个重试周期：第 3 次恢复成功，自动发出有效配置并落盘，且不再继续重试
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(3, attempts.get())
        val ready = repo.configState.value
        assertTrue("恢复后应自动进入 Ready，实际：$ready", ready is ConfigState.Ready)
        assertEquals(5, (ready as ConfigState.Ready).config.revision)
        assertEquals(ConfigSource.NETWORK, ready.source)
        assertEquals(5, store.readSnapshot().current?.config?.revision)

        // 继续推进时间不应再触发首装自动重试
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(3, attempts.get())
    }

    @Test
    fun `有缓存冷启动立即发出本机缓存先播，同时后台携带 If-None-Match 静默刷新且超时不影响已播配置`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("cold-start-cache")
        val store = FileConfigCacheStore(cacheDir, ioDispatcher = dispatcher)
        val cachedV1 = CachedConfigRecord(
            config = sampleConfig(revision = 10, defaultChannelId = "cctv1"),
            etag = "\"rev-10\"",
            updatedAtMs = 1_000L,
        )
        store.saveNewCurrent(cachedV1)

        val slowGate = CompletableDeferred<FetchResult>()
        var observedEtag: String? = null
        val slowFetcher = object : RemoteConfigFetcher {
            override suspend fun fetch(url: String, etag: String?): FetchResult {
                observedEtag = etag
                return slowGate.await()
            }
        }

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json"),
            fetcher = slowFetcher,
            cacheStore = store,
            backgroundScope = backgroundScope,
        )

        // initialize() 不应被挂起的后台网络请求阻塞，立即发出本地缓存
        repo.initialize()
        val immediate = repo.configState.value
        assertTrue("应立即发出缓存 Ready，实际：$immediate", immediate is ConfigState.Ready)
        assertEquals(ConfigSource.CACHE, (immediate as ConfigState.Ready).source)
        assertEquals(10, immediate.config.revision)

        // 让后台刷新协程启动并验证携带 If-None-Match
        runCurrent()
        assertEquals("\"rev-10\"", observedEtag)

        // 模拟后台刷新超时失败：仍保留本地有效缓存
        slowGate.complete(FetchResult.Failure(ConfigFailureReason.NETWORK_ERROR, "TIMEOUT"))
        advanceUntilIdle()

        val afterTimeout = repo.configState.value as ConfigState.Ready
        assertEquals(10, afterTimeout.config.revision)
        assertEquals(10, store.readSnapshot().current?.config?.revision)
    }

    @Test
    fun `后台刷新遇到超时、错误版本、空频道表、无效默认台和重复 ID 时均拒绝覆盖有效配置`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("reject-invalid-cache")
        val store = FileConfigCacheStore(cacheDir, ioDispatcher = dispatcher)
        val v1 = CachedConfigRecord(
            config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
            etag = "\"rev-1\"",
            updatedAtMs = 1_000L,
        )
        store.saveNewCurrent(v1)

        val shortTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(300, TimeUnit.MILLISECONDS)
            .readTimeout(300, TimeUnit.MILLISECONDS)
            .build()
        val fetcher = OkHttpRemoteConfigFetcher(shortTimeoutClient, ioDispatcher = dispatcher)
        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = fetcher,
            cacheStore = store,
            backgroundScope = backgroundScope,
        )

        // 1. 先 enqueue 一个 304 供冷启动后台刷新完成
        server.enqueue(MockResponse().setResponseCode(304))
        repo.initialize()
        runCurrent()
        advanceUntilIdle()
        assertEquals(1, (repo.configState.value as ConfigState.Ready).config.revision)
        assertEquals("期望冷启动后台静默刷新发出 1 次请求", 1, server.requestCount)
        assertEquals("\"rev-1\"", server.takeRequest(2, TimeUnit.SECONDS)?.getHeader("If-None-Match"))

        // 2. 服务端响应超时（超过客户端 readTimeout）
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(800, TimeUnit.MILLISECONDS)
                .setBody(validJson(revision = 2, defaultChannelId = "nature")),
        )
        val timeoutResult = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertTrue("超时应返回 Failed，实际：$timeoutResult", timeoutResult is RefreshResult.Failed)
        assertEquals(1, (repo.configState.value as ConfigState.Ready).config.revision)

        // 3. 错误 schemaVersion
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "schemaVersion": 99,
                  "revision": 3,
                  "defaultChannelId": "cctv1",
                  "channels": [
                    {"id":"cctv1","number":1,"name":"综合","group":"央视",
                     "lines":[{"id":"l1","url":"https://demo.invalid/a.m3u8","priority":1}]}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val badVersion = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertTrue(badVersion is RefreshResult.Rejected)
        assertEquals(1, (repo.configState.value as ConfigState.Ready).config.revision)

        // 4. 空频道表
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "schemaVersion": 1,
                  "revision": 4,
                  "defaultChannelId": "cctv1",
                  "channels": []
                }
                """.trimIndent(),
            ),
        )
        val emptyChannels = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertTrue(emptyChannels is RefreshResult.Rejected)
        assertEquals(1, (repo.configState.value as ConfigState.Ready).config.revision)

        // 5. 无效默认台
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "schemaVersion": 1,
                  "revision": 5,
                  "defaultChannelId": "does-not-exist",
                  "channels": [
                    {"id":"cctv1","number":1,"name":"综合","group":"央视",
                     "lines":[{"id":"l1","url":"https://demo.invalid/a.m3u8","priority":1}]}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val invalidDefault = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertTrue(invalidDefault is RefreshResult.Rejected)
        assertEquals(1, (repo.configState.value as ConfigState.Ready).config.revision)

        // 6. 重复频道 ID
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "schemaVersion": 1,
                  "revision": 6,
                  "defaultChannelId": "cctv1",
                  "channels": [
                    {"id":"cctv1","number":1,"name":"综合1","group":"央视",
                     "lines":[{"id":"l1","url":"https://demo.invalid/a.m3u8","priority":1}]},
                    {"id":"cctv1","number":2,"name":"综合2","group":"央视",
                     "lines":[{"id":"l2","url":"https://demo.invalid/b.m3u8","priority":1}]}
                  ]
                }
                """.trimIndent(),
            ),
        )
        val duplicateId = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertTrue(duplicateId is RefreshResult.Rejected)
        assertEquals(1, (repo.configState.value as ConfigState.Ready).config.revision)
        assertEquals(1, store.readSnapshot().current?.config?.revision)
    }

    @Test
    fun `后台刷新校验通过后原子切换为新 current 并保留原版本到 previous，支持回退且跨重启持久化`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("switch-and-rollback")
        val store = FileConfigCacheStore(cacheDir, ioDispatcher = dispatcher)
        val fetcher = OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = dispatcher)

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("ETag", "\"rev-1\"")
                .setBody(validJson(revision = 1, defaultChannelId = "cctv1")),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("ETag", "\"rev-2\"")
                .setBody(validJson(revision = 2, defaultChannelId = "nature")),
        )

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = fetcher,
            cacheStore = store,
            backgroundScope = backgroundScope,
        )

        // 首装获取 rev-1
        repo.initialize()
        val stateV1 = repo.configState.value as ConfigState.Ready
        assertEquals(1, stateV1.config.revision)

        // 刷新获取 rev-2
        val updateResult = repo.refreshNow(RefreshTrigger.BACKGROUND)
        assertEquals(RefreshResult.Updated(2), updateResult)
        val stateV2 = repo.configState.value as ConfigState.Ready
        assertEquals(2, stateV2.config.revision)
        assertEquals("nature", stateV2.config.defaultChannelId)

        // 验证磁盘双版本
        val snapshot = store.readSnapshot()
        assertEquals(2, snapshot.current?.config?.revision)
        assertEquals(1, snapshot.previous?.config?.revision)
        assertEquals("\"rev-2\"", snapshot.current?.etag)
        assertEquals("\"rev-1\"", snapshot.previous?.etag)

        // 回退到上一有效版本
        assertTrue(repo.rollbackToPrevious())
        val rolled = repo.configState.value as ConfigState.Ready
        assertEquals(1, rolled.config.revision)
        assertEquals(ConfigSource.CACHE, rolled.source)
        assertEquals(1, store.readSnapshot().current?.config?.revision)

        // 再次回退应返回 false
        assertFalse(repo.rollbackToPrevious())
    }

    @Test
    fun `磁盘 current 损坏但 previous 有效时，冷启动自动恢复 previous 先播`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("recover-from-previous")
        val store = FileConfigCacheStore(cacheDir, ioDispatcher = dispatcher)
        store.saveNewCurrent(
            CachedConfigRecord(
                config = sampleConfig(revision = 7, defaultChannelId = "cctv1"),
                etag = "\"rev-7\"",
                updatedAtMs = 1_000L,
            ),
        )
        store.saveNewCurrent(
            CachedConfigRecord(
                config = sampleConfig(revision = 8, defaultChannelId = "nature"),
                etag = "\"rev-8\"",
                updatedAtMs = 2_000L,
            ),
        )
        // 破坏 current 文件
        File(cacheDir, FileConfigCacheStore.CURRENT_FILE_NAME).writeText("corrupted")

        server.enqueue(MockResponse().setResponseCode(503))
        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = dispatcher),
            cacheStore = store,
            backgroundScope = backgroundScope,
        )

        repo.initialize()
        val state = repo.configState.value
        assertTrue(state is ConfigState.Ready)
        assertEquals(7, (state as ConfigState.Ready).config.revision)
        assertEquals(ConfigSource.CACHE, state.source)
        assertNotNull(store.readSnapshot().current)
    }

    private fun sampleConfig(revision: Int, defaultChannelId: String): RemoteConfig = RemoteConfig(
        schemaVersion = 1,
        revision = revision,
        defaultChannelId = defaultChannelId,
        channels = listOf(
            Channel(
                id = "cctv1",
                number = 1,
                name = "综合频道",
                group = "央视",
                lines = listOf(PlaybackLine(id = "l1", url = "https://demo.invalid/cctv1.m3u8", priority = 1)),
            ),
            Channel(
                id = "nature",
                number = 2,
                name = "自然频道",
                group = "纪录",
                lines = listOf(PlaybackLine(id = "l2", url = "https://demo.invalid/nature.m3u8", priority = 1)),
            ),
        ),
    )

    private fun validJson(revision: Int, defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": $revision,
          "defaultChannelId": "$defaultChannelId",
          "channels": [
            {
              "id": "cctv1",
              "number": 1,
              "name": "综合频道",
              "group": "央视",
              "lines": [{"id": "l1", "url": "https://demo.invalid/cctv1.m3u8", "priority": 1}]
            },
            {
              "id": "nature",
              "number": 2,
              "name": "自然频道",
              "group": "纪录",
              "lines": [{"id": "l2", "url": "https://demo.invalid/nature.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
