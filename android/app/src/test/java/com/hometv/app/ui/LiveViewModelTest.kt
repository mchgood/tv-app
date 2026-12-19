package com.hometv.app.ui

import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 首次启动与默认频道直播闭环测试（验收场景 A01 / 票据 01）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun `首次启动免输入拉取远端配置并自动播放默认频道，首帧渲染后隐藏加载浮层`() = runTest(testDispatcher) {
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoChannelConfig("cctv1")))
        val player = FakeLivePlayer()
        val repo = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = testDispatcher),
        )
        val vm = LiveViewModel(repo, LivePlaybackCoordinator(player, backgroundScope), backgroundScope)

        vm.start()

        assertEquals(1, player.playedRequests.size)
        assertEquals("cctv1", player.playedRequests.first().channelId)
        assertEquals("cctv1", vm.uiState.value.currentChannel?.id)
        assertTrue(vm.uiState.value.isBufferingPlayback)

        player.emitPlayingForLatest()
        val state = vm.uiState.value
        assertFalse(state.isLoadingConfig)
        assertFalse(state.isBufferingPlayback)
        assertEquals(OverlayLayer.NONE, state.activeOverlay)
        assertNull(state.errorOverlay)
        assertTrue(state.playbackState is LivePlaybackState.Playing)
    }

    @Test
    fun `更换测试配置中的默认频道并全新启动时直接播放新默认台`() = runTest(testDispatcher) {
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoChannelConfig("nature")))
        val player1 = FakeLivePlayer()
        val vm1 = LiveViewModel(
            OnlineConfigRepository(
                DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
                OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = testDispatcher),
            ),
            LivePlaybackCoordinator(player1, backgroundScope),
            backgroundScope,
        )
        vm1.start()
        assertEquals("nature", player1.playedRequests.single().channelId)

        // 更换默认频道为列表第二台 cctv1 并全新实例启动
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoChannelConfig("cctv1")))
        val player2 = FakeLivePlayer()
        val vm2 = LiveViewModel(
            OnlineConfigRepository(
                DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
                OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = testDispatcher),
            ),
            LivePlaybackCoordinator(player2, backgroundScope),
            backgroundScope,
        )
        vm2.start()
        assertEquals("cctv1", player2.playedRequests.single().channelId)
        assertEquals("综合频道", vm2.uiState.value.currentChannel?.name)
    }

    @Test
    fun `首装配置不可达时展示配置故障浮层，恢复后重试自动进入默认频道直播`() = runTest(testDispatcher) {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoChannelConfig("cctv1")))
        val player = FakeLivePlayer()
        val vm = LiveViewModel(
            OnlineConfigRepository(
                DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
                OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = testDispatcher),
            ),
            LivePlaybackCoordinator(player, backgroundScope),
            backgroundScope,
        )

        vm.start()

        assertEquals(0, player.playedRequests.size)
        assertEquals(OverlayLayer.ERROR, vm.uiState.value.activeOverlay)
        assertTrue(vm.uiState.value.errorOverlay is ErrorOverlayState.FirstInstallConfigFailed)

        vm.onRetryPressed()
        assertEquals(1, player.playedRequests.size)
        assertEquals("cctv1", player.playedRequests.single().channelId)
        player.emitPlayingForLatest()
        assertNull(vm.uiState.value.errorOverlay)
        assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
    }

    @Test
    fun `全部播放线路失败时展示播放故障浮层，按重试可恢复当前频道播放`() = runTest(testDispatcher) {
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoChannelConfig("cctv1")))
        val player = FakeLivePlayer()
        val vm = LiveViewModel(
            OnlineConfigRepository(
                DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
                OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = testDispatcher),
            ),
            LivePlaybackCoordinator(player, backgroundScope),
            backgroundScope,
        )

        vm.start()
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_404")

        assertEquals(OverlayLayer.ERROR, vm.uiState.value.activeOverlay)
        val err = vm.uiState.value.errorOverlay as ErrorOverlayState.ChannelPlaybackFailed
        assertEquals("cctv1", err.channel.id)

        vm.onRetryPressed()
        player.emitPlayingForLatest()
        assertNull(vm.uiState.value.errorOverlay)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
    }

    private fun twoChannelConfig(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 1,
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
              "id": "cctv1",
              "number": 2,
              "name": "综合频道",
              "group": "央视",
              "lines": [{"id": "l2", "url": "https://demo.invalid/cctv1.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
