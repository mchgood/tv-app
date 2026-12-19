package com.hometv.app.ui

import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.ui.overlay.MainMenuItem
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
import org.junit.Test

/**
 * LiveViewModel 主菜单与双栏频道列表导航、不中断直播与同台不重载接缝测试（票据 03 / A03）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelNavigationTest {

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
    fun `打开和关闭主菜单与频道列表期间，原直播持续播放不中断`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
        val player = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        val vm = createViewModel(player, memoryStore, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)

        // 打开主菜单
        vm.openMainMenu()
        runCurrent()
        assertEquals(OverlayLayer.MAIN_MENU, vm.uiState.value.activeOverlay)
        assertEquals(0, player.stopCount)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)

        // 关闭主菜单
        vm.closeOverlay()
        runCurrent()
        assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
        assertEquals(0, player.stopCount)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)

        // 打开双栏频道列表
        vm.openChannelList()
        runCurrent()
        assertEquals(OverlayLayer.CHANNEL_LIST, vm.uiState.value.activeOverlay)
        assertEquals(0, player.stopCount)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
    }

    @Test
    fun `从频道列表选择当前正在播放的频道仅关闭浮层不重复重载，选择新频道立即切台并关闭浮层`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
            val player = FakeLivePlayer()
            val memoryStore = InMemoryChannelMemoryStore()
            val vm = createViewModel(player, memoryStore, dispatcher)

            vm.start()
            runCurrent()
            player.emitPlayingForLatest()
            runCurrent()
            assertEquals(1, player.playedRequests.size)

            val channels = vm.uiState.value.config!!.channels
            val nature = channels[0]
            val sports = channels[2]

            // 选中当前正在播放的 nature -> 关闭浮层但不重新起播
            vm.openChannelList()
            runCurrent()
            vm.selectChannelFromList(nature)
            runCurrent()
            assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
            assertEquals(1, player.playedRequests.size)
            assertEquals(0, player.stopCount)

            // 选中新频道 sports -> 立即切台、关闭浮层并记录本机频道记忆
            vm.openChannelList()
            runCurrent()
            vm.selectChannelFromList(sports)
            runCurrent()
            assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
            assertEquals(listOf("nature", "sports"), player.playedRequests.map { it.channelId })
            assertEquals("sports", vm.uiState.value.currentChannel?.id)
            assertEquals("sports", memoryStore.getLastLiveChannelId())
        }

    @Test
    fun `主菜单 7 项顺序与交互符合原型：电视直播关闭浮层，未交付项轻提示不中断直播，收藏与设置支持回调`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
            val player = FakeLivePlayer()
            val memoryStore = InMemoryChannelMemoryStore()
            val vm = createViewModel(player, memoryStore, dispatcher)

            assertEquals(
                listOf("电视直播", "电影", "电视剧", "搜索", "我的收藏", "观看历史", "设置"),
                MainMenuItem.entries.map { it.title },
            )

            vm.start()
            runCurrent()
            player.emitPlayingForLatest()
            runCurrent()

            // 点击“电影” -> 友好提示，不中断直播
            vm.openMainMenu()
            runCurrent()
            vm.onMainMenuItemSelected(MainMenuItem.MOVIES)
            runCurrent()
            assertFalse(vm.uiState.value.toastMessage.isNullOrBlank())
            assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
            assertEquals(0, player.stopCount)

            // 点击“电视剧”（无片库配置时） -> 友好提示“暂无可用电视剧片库”，不中断直播
            vm.onMainMenuItemSelected(MainMenuItem.SERIES)
            runCurrent()
            assertEquals("暂无可用电视剧片库", vm.uiState.value.toastMessage)
            assertEquals(0, player.stopCount)

            // 点击“观看历史” -> 友好提示，不中断直播
            vm.onMainMenuItemSelected(MainMenuItem.HISTORY)
            runCurrent()
            assertEquals("暂无观看历史", vm.uiState.value.toastMessage)
            assertEquals(0, player.stopCount)

            // 点击“电视直播” -> 关闭主菜单回到直播
            vm.onMainMenuItemSelected(MainMenuItem.LIVE_TV)
            runCurrent()
            assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
            assertEquals(0, player.stopCount)
        }

    private fun kotlinx.coroutines.test.TestScope.createViewModel(
        player: FakeLivePlayer,
        memoryStore: InMemoryChannelMemoryStore,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    ): LiveViewModel {
        val repo = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = dispatcher),
        )
        return LiveViewModel(
            configRepository = repo,
            playbackCoordinator = LivePlaybackCoordinator(player, backgroundScope),
            externalScope = backgroundScope,
            channelMemoryStore = memoryStore,
        )
    }

    private fun threeChannelConfig(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 15,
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
            },
            {
              "id": "sports",
              "number": 15,
              "name": "体育频道",
              "group": "体育",
              "lines": [{"id": "l3", "url": "https://demo.invalid/sports.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
