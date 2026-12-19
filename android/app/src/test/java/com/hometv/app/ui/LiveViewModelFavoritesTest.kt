package com.hometv.app.ui

import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.favorites.ChannelFavoritesStore
import com.hometv.app.favorites.InMemoryChannelFavoritesStore
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.ui.overlay.MainMenuItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * LiveViewModel 频道收藏、反馈提示、主菜单联动与本地隐私边界接缝测试（票据 04 / A03 / A09）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelFavoritesTest {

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
    fun `切换当前频道收藏更新状态并弹出中文反馈，不中断直播且绝不向远端上传`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
            val player = FakeLivePlayer()
            val favoritesStore = InMemoryChannelFavoritesStore()
            val vm = createViewModel(player, favoritesStore, dispatcher)

            vm.start()
            runCurrent()
            player.emitPlayingForLatest()
            runCurrent()
            assertEquals(1, server.requestCount)
            assertTrue(vm.uiState.value.favoriteChannelIds.isEmpty())

            // 首次收藏当前频道“自然”
            vm.toggleCurrentChannelFavorite()
            runCurrent()
            assertEquals(setOf("nature"), vm.uiState.value.favoriteChannelIds)
            assertEquals("已收藏 自然", vm.uiState.value.toastMessage)
            assertEquals(0, player.stopCount)
            assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)

            // 再次切换 -> 取消收藏
            vm.toggleCurrentChannelFavorite()
            runCurrent()
            assertTrue(vm.uiState.value.favoriteChannelIds.isEmpty())
            assertEquals("已取消收藏 自然", vm.uiState.value.toastMessage)
            assertEquals(0, player.stopCount)

            // 提示到达显示时长后自动隐藏
            advanceTimeBy(LiveViewModel.DEFAULT_TOAST_DURATION_MS + 50L)
            runCurrent()
            assertNull(vm.uiState.value.toastMessage)

            // 全程仅发起过 1 次远端配置拉取，收藏变更绝不向远端上传
            assertEquals(1, server.requestCount)
        }

    @Test
    fun `冷启动自动加载本机已保存收藏，主菜单可打开我的收藏且不中断直播，清空收藏后仍可正常换台`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
            val player = FakeLivePlayer()
            val favoritesStore = InMemoryChannelFavoritesStore(initialChannelIds = listOf("sports"))
            val vm = createViewModel(player, favoritesStore, dispatcher)

            vm.start()
            runCurrent()
            player.emitPlayingForLatest()
            runCurrent()
            assertEquals(setOf("sports"), vm.uiState.value.favoriteChannelIds)

            // 主菜单进入“我的收藏” -> 切换到 OverlayLayer.FAVORITES，不中断原直播
            vm.openMainMenu()
            runCurrent()
            vm.onMainMenuItemSelected(MainMenuItem.FAVORITES)
            runCurrent()
            assertEquals(OverlayLayer.FAVORITES, vm.uiState.value.activeOverlay)
            assertEquals(0, player.stopCount)
            assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)

            // 在收藏列表中取消收藏最后一个频道 sports
            val sports = vm.uiState.value.config!!.channels.first { it.id == "sports" }
            vm.toggleChannelFavorite(sports)
            runCurrent()
            assertTrue(vm.uiState.value.favoriteChannelIds.isEmpty())
            assertEquals("已取消收藏 体育频道", vm.uiState.value.toastMessage)

            // 清空收藏后仍可从空态切到全部频道，关闭后全屏仍可顺畅上下键换台
            vm.openChannelList()
            runCurrent()
            assertEquals(OverlayLayer.CHANNEL_LIST, vm.uiState.value.activeOverlay)

            vm.closeOverlay()
            runCurrent()
            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("cctv1", vm.uiState.value.currentChannel?.id)
            assertEquals(listOf("nature", "cctv1"), player.playedRequests.map { it.channelId })
        }

    private fun TestScope.createViewModel(
        player: FakeLivePlayer,
        favoritesStore: ChannelFavoritesStore,
        dispatcher: CoroutineDispatcher,
    ): LiveViewModel {
        val repo = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = dispatcher),
        )
        return LiveViewModel(
            configRepository = repo,
            playbackCoordinator = LivePlaybackCoordinator(player, backgroundScope),
            externalScope = backgroundScope,
            channelMemoryStore = InMemoryChannelMemoryStore(),
            favoritesStore = favoritesStore,
        )
    }

    private fun threeChannelConfig(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 21,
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
