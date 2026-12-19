package com.hometv.app.ui

import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.player.PlayerEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
 * 遥控器换台、防抖只播最后选中、数字直达与频道记忆接缝测试（票据 02 / A02、A03）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelChannelSwitchingTest {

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
    fun `上下键按远端配置顺序循环换台并保存上次直播频道`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("cctv1")))
        val player = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        val vm = createViewModel(player, memoryStore, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals("cctv1", vm.uiState.value.currentChannel?.id)

        // 下一台：cctv1 -> sports
        vm.switchToNextChannel()
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals("sports", player.playedRequests.last().channelId)
        assertEquals("sports", vm.uiState.value.currentChannel?.id)
        assertEquals("sports", memoryStore.getLastLiveChannelId())

        // 连续两次上一台：sports -> cctv1 -> nature -> 再次上一台循环回末台 movie
        vm.switchToPreviousChannel()
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        assertEquals("cctv1", player.playedRequests.last().channelId)

        vm.switchToPreviousChannel()
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        assertEquals("nature", player.playedRequests.last().channelId)

        vm.switchToPreviousChannel()
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals("movie", player.playedRequests.last().channelId)
        assertEquals("movie", memoryStore.getLastLiveChannelId())
    }

    @Test
    fun `快速连续换台只起播最后选中的频道，并忽略前序未完成切换与迟到播放事件`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val player = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        val vm = createViewModel(player, memoryStore, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(listOf("nature"), player.playedRequests.map { it.channelId })

        // 在防抖窗口内快速连按 3 次下键：nature -> cctv1 -> sports -> movie
        vm.switchToNextChannel()
        runCurrent()
        assertEquals("cctv1", vm.uiState.value.currentChannel?.id)
        advanceTimeBy(50)

        vm.switchToNextChannel()
        runCurrent()
        assertEquals("sports", vm.uiState.value.currentChannel?.id)
        advanceTimeBy(50)

        vm.switchToNextChannel()
        runCurrent()
        assertEquals("movie", vm.uiState.value.currentChannel?.id)

        // 尚未到防抖结束时，不应向播放器发起任何中间台起播请求
        assertEquals(listOf("nature"), player.playedRequests.map { it.channelId })

        // 防抖结束：仅起播最后选中的 movie
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("nature", "movie"), player.playedRequests.map { it.channelId })
        val movieReqId = player.playedRequests.last().requestId

        // 若紧接着在 movie 尚未出帧时切到 nature，且 movie 迟到发出 Playing，状态仍锁定为最后选中的 nature
        vm.switchToNextChannel()
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("nature", "movie", "nature"), player.playedRequests.map { it.channelId })

        player.emit(PlayerEvent.Playing(movieReqId))
        runCurrent()
        assertEquals("nature", vm.uiState.value.currentChannel?.id)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Connecting)

        player.emitPlayingForLatest()
        runCurrent()
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
        assertEquals("nature", (vm.uiState.value.playbackState as LivePlaybackState.Playing).channel.id)
        assertEquals("nature", memoryStore.getLastLiveChannelId())
    }

    @Test
    fun `数字键缓冲 850ms 自动直达频道，确定键立即提交，无效频道号提示没有这个频道且不中断当前播放`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val player = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        val vm = createViewModel(player, memoryStore, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()

        // 输入 15 -> 回显 "1" -> "15" -> 850ms 后直达 sports（频道号 15）
        vm.onDigitPressed(1)
        runCurrent()
        assertEquals("1", vm.uiState.value.digitInput)

        advanceTimeBy(300)
        vm.onDigitPressed(5)
        runCurrent()
        assertEquals("15", vm.uiState.value.digitInput)

        advanceTimeBy(850)
        runCurrent()
        assertEquals("", vm.uiState.value.digitInput)
        assertEquals("sports", player.playedRequests.last().channelId)
        assertEquals("sports", memoryStore.getLastLiveChannelId())
        player.emitPlayingForLatest()
        runCurrent()

        // 输入 2 后立刻按确定键 → 立即直达 cctv1（频道号 2）
        vm.onDigitPressed(2)
        runCurrent()
        assertEquals("2", vm.uiState.value.digitInput)
        assertTrue(vm.confirmDigitInput())
        runCurrent()
        assertEquals("", vm.uiState.value.digitInput)
        assertEquals("cctv1", player.playedRequests.last().channelId)
        player.emitPlayingForLatest()
        runCurrent()

        // 输入不存在的频道号 99 → 提示"没有这个频道"，当前频道 cctv1 保持播放不中断
        vm.onDigitPressed(9)
        vm.onDigitPressed(9)
        advanceTimeBy(850)
        runCurrent()
        assertEquals("没有这个频道", vm.uiState.value.toastMessage)
        assertEquals("cctv1", vm.uiState.value.currentChannel?.id)
        assertEquals("cctv1", player.playedRequests.last().channelId)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)

        // 轻提示在超时后自动隐藏
        advanceTimeBy(LiveViewModel.DEFAULT_TOAST_DURATION_MS)
        runCurrent()
        assertNull(vm.uiState.value.toastMessage)
    }

    @Test
    fun `输入数字过程中按取消或上下换台应清空数字缓冲不触发旧数字跳台`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val player = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        val vm = createViewModel(player, memoryStore, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()

        vm.onDigitPressed(1)
        vm.onDigitPressed(5)
        runCurrent()
        assertEquals("15", vm.uiState.value.digitInput)
        assertTrue(vm.cancelDigitInput())
        runCurrent()
        assertEquals("", vm.uiState.value.digitInput)
        assertFalse(vm.cancelDigitInput())

        advanceTimeBy(1000)
        runCurrent()
        assertEquals("nature", player.playedRequests.last().channelId)

        // 再次输入 15 后在 850ms 前按下键换台，应清空数字缓冲并切至 cctv1
        vm.onDigitPressed(1)
        vm.onDigitPressed(5)
        vm.switchToNextChannel()
        advanceTimeBy(1000)
        runCurrent()
        assertEquals("", vm.uiState.value.digitInput)
        assertEquals("cctv1", player.playedRequests.last().channelId)
    }

    @Test
    fun `冷启动优先恢复上次直播频道，该频道在新配置中被删除后重启回退至默认频道`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val memoryStore = InMemoryChannelMemoryStore()

        // 第 1 次启动：默认台 cctv1 -> 用户换台至 sports 并记忆
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("cctv1")))
        val player1 = FakeLivePlayer()
        val vm1 = createViewModel(player1, memoryStore, dispatcher)
        vm1.start()
        runCurrent()
        assertEquals("cctv1", player1.playedRequests.single().channelId)

        vm1.switchToNextChannel()
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        assertEquals("sports", player1.playedRequests.last().channelId)
        assertEquals("sports", memoryStore.getLastLiveChannelId())

        // 第 2 次冷启动（配置未删 sports）：直接恢复 sports，而非默认台 cctv1
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("cctv1")))
        val player2 = FakeLivePlayer()
        val vm2 = createViewModel(player2, memoryStore, dispatcher)
        vm2.start()
        runCurrent()
        assertEquals("sports", player2.playedRequests.single().channelId)
        assertEquals("sports", vm2.uiState.value.currentChannel?.id)

        // 第 3 次冷启动（新配置已删除 sports，默认台仍为 cctv1）：回退至默认台 cctv1（而非列表第一台 nature）
        server.enqueue(MockResponse().setResponseCode(200).setBody(configWithoutSports(defaultChannelId = "cctv1")))
        val player3 = FakeLivePlayer()
        val vm3 = createViewModel(player3, memoryStore, dispatcher)
        vm3.start()
        runCurrent()
        assertEquals("cctv1", player3.playedRequests.single().channelId)
        assertEquals("cctv1", vm3.uiState.value.currentChannel?.id)
    }

    @Test
    fun `全线路播放失败时按上下键可切换频道并脱离故障浮层`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("cctv1")))
        server.enqueue(MockResponse().setResponseCode(304))
        val player = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        val vm = createViewModel(player, memoryStore, dispatcher)

        vm.start()
        runCurrent()
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        runCurrent()
        assertEquals(OverlayLayer.ERROR, vm.uiState.value.activeOverlay)
        assertTrue(vm.uiState.value.errorOverlay is ErrorOverlayState.ChannelPlaybackFailed)

        // 按下键切台脱离故障台
        vm.switchToNextChannel()
        runCurrent()
        assertEquals("sports", vm.uiState.value.currentChannel?.id)
        assertNull(vm.uiState.value.errorOverlay)

        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals("sports", player.playedRequests.last().channelId)
        assertEquals(OverlayLayer.NONE, vm.uiState.value.activeOverlay)
        assertTrue(vm.uiState.value.playbackState is LivePlaybackState.Playing)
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

    private fun fourChannelConfig(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 10,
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
            },
            {
              "id": "movie",
              "number": 28,
              "name": "电影频道",
              "group": "影视",
              "lines": [{"id": "l4", "url": "https://demo.invalid/movie.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()

    private fun configWithoutSports(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 11,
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
              "id": "movie",
              "number": 28,
              "name": "电影频道",
              "group": "影视",
              "lines": [{"id": "l4", "url": "https://demo.invalid/movie.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
