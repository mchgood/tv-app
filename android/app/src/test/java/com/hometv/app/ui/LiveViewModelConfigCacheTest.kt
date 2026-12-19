package com.hometv.app.ui

import com.hometv.app.config.CachedConfigRecord
import com.hometv.app.config.CachedConfigRepository
import com.hometv.app.config.ConfigFailureReason
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.FetchResult
import com.hometv.app.config.FileConfigCacheStore
import com.hometv.app.config.RefreshTrigger
import com.hometv.app.config.RemoteConfigFetcher
import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.RemoteConfig
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

/**
 * 票据 05：LiveViewModel 与 CachedConfigRepository 协同行为测试（验收场景 A01 / A04）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelConfigCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `首装断网显示故障提示，网络恢复后定时自动重试成功且无需按键即自动播放默认频道`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = FileConfigCacheStore(tempFolder.newFolder("vm-first-install"), ioDispatcher = dispatcher)

        val attempts = AtomicInteger(0)
        val fetcher = object : RemoteConfigFetcher {
            override suspend fun fetch(url: String, etag: String?): FetchResult {
                return if (attempts.incrementAndGet() < 2) {
                    FetchResult.Failure(ConfigFailureReason.NETWORK_ERROR, "NETWORK_IO_ERROR")
                } else {
                    FetchResult.Success(
                        config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
                        rawJson = "{}",
                        etag = "\"rev-1\"",
                    )
                }
            }
        }

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json"),
            fetcher = fetcher,
            cacheStore = store,
            backgroundScope = backgroundScope,
            firstInstallRetryIntervalMs = 5_000L,
            clockMs = { testScheduler.currentTime },
        )
        val player = FakeLivePlayer()
        val vm = LiveViewModel(repo, LivePlaybackCoordinator(player, backgroundScope), backgroundScope)

        vm.start()
        runCurrent()

        // 首装断网：未播放且展示首装配置故障层
        assertEquals(0, player.playedRequests.size)
        val failedOverlay = vm.uiState.value.errorOverlay
        assertTrue(failedOverlay is ErrorOverlayState.FirstInstallConfigFailed)
        assertNotNull((failedOverlay as ErrorOverlayState.FirstInstallConfigFailed).nextRetryAtMs)

        // 全程不按任何重试键，等待定时自动重试触发并恢复
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals(1, player.playedRequests.size)
        assertEquals("cctv1", player.playedRequests.single().channelId)

        player.emitPlayingForLatest()
        runCurrent()
        assertNull(vm.uiState.value.errorOverlay)
        assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
    }

    @Test
    fun `有缓存冷启动先播再后台刷新，服务超时不中断播放，刷新成功且当前频道与线路有效时不中断稳定直播`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = FileConfigCacheStore(tempFolder.newFolder("vm-cache-first"), ioDispatcher = dispatcher)
        store.saveNewCurrent(
            CachedConfigRecord(
                config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
                etag = "\"rev-1\"",
                updatedAtMs = 1_000L,
            ),
        )

        val refreshGate = CompletableDeferred<FetchResult>()
        val nextRefreshResult = mutableListOf<FetchResult>()
        val fetcher = object : RemoteConfigFetcher {
            override suspend fun fetch(url: String, etag: String?): FetchResult {
                return if (!refreshGate.isCompleted) {
                    refreshGate.await()
                } else {
                    nextRefreshResult.removeAt(0)
                }
            }
        }

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json"),
            fetcher = fetcher,
            cacheStore = store,
            backgroundScope = backgroundScope,
        )
        val player = FakeLivePlayer()
        val vm = LiveViewModel(repo, LivePlaybackCoordinator(player, backgroundScope), backgroundScope)

        // 冷启动：即便后台刷新仍挂起未返回，已立即用本机缓存起播并进入稳定播放
        vm.start()
        runCurrent()

        assertEquals(1, player.playedRequests.size)
        assertEquals("cctv1", player.playedRequests.single().channelId)
        player.emitPlayingForLatest()
        runCurrent()
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)

        // 后台刷新超时失败：仍稳定播放原缓存频道
        refreshGate.complete(FetchResult.Failure(ConfigFailureReason.NETWORK_ERROR, "TIMEOUT"))
        runCurrent()
        assertEquals(1, player.playedRequests.size)
        assertEquals(0, player.stopCount)
        assertEquals(1, vm.uiState.value.config?.revision)

        // 再次后台刷新成功：新配置升级 revision=2、更换默认频道为 nature、为 cctv1 新增备用线路并改名，
        // 但当前正在播放的 cctv1 与线路 l1 地址仍有效 → 绝不打断稳定直播
        val v2 = RemoteConfig(
            schemaVersion = 1,
            revision = 2,
            defaultChannelId = "nature",
            channels = listOf(
                Channel(
                    id = "cctv1",
                    number = 1,
                    name = "综合频道高清",
                    group = "央视",
                    lines = listOf(
                        PlaybackLine(id = "l1", url = "https://demo.invalid/cctv1.m3u8", priority = 2),
                        PlaybackLine(id = "l1-backup", url = "https://demo.invalid/cctv1-alt.m3u8", priority = 1),
                    ),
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
        nextRefreshResult += FetchResult.Success(config = v2, rawJson = "{}", etag = "\"rev-2\"")

        repo.refreshNow(RefreshTrigger.BACKGROUND)
        runCurrent()

        assertEquals(2, vm.uiState.value.config?.revision)
        assertEquals("综合频道高清", vm.uiState.value.currentChannel?.name)
        assertEquals("稳定直播期间不应重新起播", 1, player.playedRequests.size)
        assertEquals("稳定直播期间不应停止播放器", 0, player.stopCount)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
    }

    @Test
    fun `当前频道全线路失败后，后台刷新下发新线路配置应自动恢复起播`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = FileConfigCacheStore(tempFolder.newFolder("vm-recover-failed"), ioDispatcher = dispatcher)
        store.saveNewCurrent(
            CachedConfigRecord(
                config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
                etag = "\"rev-1\"",
                updatedAtMs = 1_000L,
            ),
        )

        val responses = ArrayDeque<FetchResult>()
        responses.addLast(FetchResult.NotModified)
        responses.addLast(
            FetchResult.Success(
                config = RemoteConfig(
                    schemaVersion = 1,
                    revision = 2,
                    defaultChannelId = "cctv1",
                    channels = listOf(
                        Channel(
                            id = "cctv1",
                            number = 1,
                            name = "综合频道",
                            group = "央视",
                            lines = listOf(
                                PlaybackLine(id = "l1-new", url = "https://demo.invalid/cctv1-v2.m3u8", priority = 1),
                            ),
                        ),
                    ),
                ),
                rawJson = "{}",
                etag = "\"rev-2\"",
            ),
        )

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json"),
            fetcher = object : RemoteConfigFetcher {
                override suspend fun fetch(url: String, etag: String?): FetchResult = responses.removeFirst()
            },
            cacheStore = store,
            backgroundScope = backgroundScope,
        )
        val player = FakeLivePlayer()
        val vm = LiveViewModel(repo, LivePlaybackCoordinator(player, backgroundScope), backgroundScope)

        vm.start()
        runCurrent()
        advanceUntilIdle()
        assertEquals(1, player.playedRequests.size)

        // 当前频道全线路失败
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_404")
        runCurrent()
        assertTrue(vm.uiState.value.errorOverlay is ErrorOverlayState.ChannelPlaybackFailed)

        // 后台刷新带来新线路 → 自动重播恢复
        repo.refreshNow(RefreshTrigger.BACKGROUND)
        runCurrent()

        assertEquals(2, player.playedRequests.size)
        assertEquals("l1-new", player.playedRequests.last().lineId)
        assertEquals("https://demo.invalid/cctv1-v2.m3u8", player.playedRequests.last().url)

        player.emitPlayingForLatest()
        runCurrent()
        assertNull(vm.uiState.value.errorOverlay)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
    }

    @Test
    fun `后台刷新生效且当前正在播放的频道已被新配置删除时，应切换到新配置的默认频道`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = FileConfigCacheStore(tempFolder.newFolder("vm-channel-removed"), ioDispatcher = dispatcher)
        store.saveNewCurrent(
            CachedConfigRecord(
                config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
                etag = "\"rev-1\"",
                updatedAtMs = 1_000L,
            ),
        )

        val responses = ArrayDeque<FetchResult>()
        responses.addLast(FetchResult.NotModified)
        responses.addLast(
            FetchResult.Success(
                config = RemoteConfig(
                    schemaVersion = 1,
                    revision = 2,
                    defaultChannelId = "nature",
                    channels = listOf(
                        Channel(
                            id = "nature",
                            number = 1,
                            name = "自然频道",
                            group = "纪录",
                            lines = listOf(PlaybackLine(id = "l2", url = "https://demo.invalid/nature.m3u8", priority = 1)),
                        ),
                    ),
                ),
                rawJson = "{}",
                etag = "\"rev-2\"",
            ),
        )

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json"),
            fetcher = object : RemoteConfigFetcher {
                override suspend fun fetch(url: String, etag: String?): FetchResult = responses.removeFirst()
            },
            cacheStore = store,
            backgroundScope = backgroundScope,
        )
        val player = FakeLivePlayer()
        val vm = LiveViewModel(repo, LivePlaybackCoordinator(player, backgroundScope), backgroundScope)

        vm.start()
        runCurrent()
        advanceUntilIdle()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals("cctv1", player.playedRequests.single().channelId)

        // 新配置删除了 cctv1，只剩默认频道 nature → 平滑切换到默认频道
        repo.refreshNow(RefreshTrigger.BACKGROUND)
        runCurrent()

        assertEquals(2, player.playedRequests.size)
        assertEquals("nature", player.playedRequests.last().channelId)
    }

    @Test
    fun `后台刷新生效且当前播放线路地址已被新配置替换下线时，应平滑切换至新线路`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = FileConfigCacheStore(tempFolder.newFolder("vm-line-replaced"), ioDispatcher = dispatcher)
        store.saveNewCurrent(
            CachedConfigRecord(
                config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
                etag = "\"rev-1\"",
                updatedAtMs = 1_000L,
            ),
        )

        val responses = ArrayDeque<FetchResult>()
        responses.addLast(FetchResult.NotModified)
        responses.addLast(
            FetchResult.Success(
                config = RemoteConfig(
                    schemaVersion = 1,
                    revision = 2,
                    defaultChannelId = "cctv1",
                    channels = listOf(
                        Channel(
                            id = "cctv1",
                            number = 1,
                            name = "综合频道",
                            group = "央视",
                            lines = listOf(
                                PlaybackLine(id = "l1-v2", url = "https://demo.invalid/cctv1-migrated.m3u8", priority = 1),
                            ),
                        ),
                    ),
                ),
                rawJson = "{}",
                etag = "\"rev-2\"",
            ),
        )

        val repo = CachedConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json"),
            fetcher = object : RemoteConfigFetcher {
                override suspend fun fetch(url: String, etag: String?): FetchResult = responses.removeFirst()
            },
            cacheStore = store,
            backgroundScope = backgroundScope,
        )
        val player = FakeLivePlayer()
        val vm = LiveViewModel(repo, LivePlaybackCoordinator(player, backgroundScope), backgroundScope)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals("https://demo.invalid/cctv1.m3u8", player.playedRequests.single().url)

        repo.refreshNow(RefreshTrigger.BACKGROUND)
        runCurrent()

        assertEquals(2, player.playedRequests.size)
        assertEquals("https://demo.invalid/cctv1-migrated.m3u8", player.playedRequests.last().url)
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
}
