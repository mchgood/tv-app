package com.hometv.app.ui

import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.model.Channel
import com.hometv.app.model.ProgramGuideInfo
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.ui.overlay.ChannelInfoBarTimer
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
 * LiveViewModel 换台信息栏触发、连续换台重置计时、精确 3000ms 自动隐藏与浮层互斥接缝测试（票据 08 / A03、A06）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelInfoBarTest {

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
    fun `起播默认频道自动展示信息栏并在精确 3000ms 后自动隐藏`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("cctv1")))
        val player = FakeLivePlayer()
        val vm = createViewModel(player, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()

        assertEquals("cctv1", vm.uiState.value.currentChannel?.id)
        assertTrue("首次起播后应展示换台信息栏", vm.uiState.value.infoBarVisible)

        advanceTimeBy(ChannelInfoBarTimer.DEFAULT_HIDE_DELAY_MS - 1L)
        runCurrent()
        assertTrue("2999ms 时信息栏仍应可见", vm.uiState.value.infoBarVisible)

        advanceTimeBy(1L)
        runCurrent()
        assertFalse("满 3000ms 后信息栏应自动隐藏", vm.uiState.value.infoBarVisible)
    }

    @Test
    fun `连续换台实时刷新当前频道并重置计时，在最后一次换台后精确 3000ms 隐藏`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
        val player = FakeLivePlayer()
        val vm = createViewModel(player, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()

        // 等初始起播信息栏隐藏
        advanceTimeBy(3_000L)
        runCurrent()
        assertFalse(vm.uiState.value.infoBarVisible)

        // 第 1 次换台：nature -> cctv1
        vm.switchToNextChannel()
        runCurrent()
        assertTrue(vm.uiState.value.infoBarVisible)
        assertEquals("cctv1", vm.uiState.value.currentChannel?.id)

        // 过 1500ms（期间防抖已完成起播 cctv1）后再第 2 次换台：cctv1 -> sports
        advanceTimeBy(1_500L)
        runCurrent()
        assertTrue(vm.uiState.value.infoBarVisible)

        vm.switchToNextChannel()
        runCurrent()
        assertTrue(vm.uiState.value.infoBarVisible)
        assertEquals("sports", vm.uiState.value.currentChannel?.id)

        // 再过 2999ms（从第 2 次换台算起）：即使已经过了防抖 220ms，仍应保持可见
        advanceTimeBy(2_999L)
        runCurrent()
        assertTrue("最后一次换台后未满 3000ms 应保持可见", vm.uiState.value.infoBarVisible)
        assertEquals("sports", vm.uiState.value.currentChannel?.id)

        // 最后 1ms：精确在最后一次换台后 3000ms 自动隐藏
        advanceTimeBy(1L)
        runCurrent()
        assertFalse("最后一次换台后满 3000ms 应自动隐藏", vm.uiState.value.infoBarVisible)
    }

    @Test
    fun `数字键直达换台展示信息栏并同步节目单信息，缺节目单时优雅返回 null 不阻塞播放`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
        val player = FakeLivePlayer()
        val guides = mapOf(
            "sports" to ProgramGuideInfo(
                currentProgram = "巅峰挑战",
                currentStartTime = "19:00",
                currentEndTime = "20:00",
                progressPercent = 60,
                nextProgram = "体育新闻",
                nextStartTime = "20:00",
            ),
        )
        val vm = createViewModel(
            player = player,
            dispatcher = dispatcher,
            programGuideProvider = { channel -> guides[channel.id] },
        )

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertNull("缺节目单的频道应返回 null 而不是空白占位", vm.uiState.value.currentProgramGuide)

        // 先等初始隐藏
        advanceTimeBy(3_000L)
        runCurrent()
        assertFalse(vm.uiState.value.infoBarVisible)

        // 数字键直达 15（sports，有节目单）
        vm.onDigitPressed(1)
        vm.onDigitPressed(5)
        vm.confirmDigitInput()
        runCurrent()

        assertTrue(vm.uiState.value.infoBarVisible)
        assertEquals("sports", vm.uiState.value.currentChannel?.id)
        assertEquals("巅峰挑战", vm.uiState.value.currentProgramGuide?.currentProgram)
        assertEquals("体育新闻", vm.uiState.value.currentProgramGuide?.nextProgram)

        advanceTimeBy(3_000L)
        runCurrent()
        assertFalse(vm.uiState.value.infoBarVisible)
    }

    @Test
    fun `手动隐藏、打开其他浮层、播放故障浮层与宿主停止均会立即隐藏信息栏`() = runTest(StandardTestDispatcher()) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
        val player = FakeLivePlayer()
        val vm = createViewModel(player, dispatcher)

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertTrue(vm.uiState.value.infoBarVisible)

        // 1. 手动立即隐藏（如用户按返回键）
        vm.hideInfoBar()
        runCurrent()
        assertFalse(vm.uiState.value.infoBarVisible)

        // 2. 换台重新展示，随后打开主菜单浮层 → 信息栏立即隐藏
        vm.switchToNextChannel()
        runCurrent()
        assertTrue(vm.uiState.value.infoBarVisible)

        vm.setOverlay(OverlayLayer.MAIN_MENU)
        runCurrent()
        assertFalse("打开主菜单浮层时信息栏应立即隐藏", vm.uiState.value.infoBarVisible)

        // 关回无浮层后信息栏不应莫名复现
        vm.setOverlay(OverlayLayer.NONE)
        runCurrent()
        assertFalse(vm.uiState.value.infoBarVisible)

        // 3. 播放失败弹出故障层 → 信息栏不与故障层重叠
        advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS)
        runCurrent()
        vm.showInfoBar()
        runCurrent()
        assertTrue(vm.uiState.value.infoBarVisible)

        server.enqueue(MockResponse().setResponseCode(304))
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        runCurrent()
        assertEquals(OverlayLayer.ERROR, vm.uiState.value.activeOverlay)
        assertFalse("故障浮层可见时信息栏应隐藏", vm.uiState.value.infoBarVisible)

        // 4. 在故障台按上下键切到新台 → 脱离故障并立即展示新台信息栏，onHostStop 立即隐藏
        vm.switchToNextChannel()
        runCurrent()
        assertEquals("sports", vm.uiState.value.currentChannel?.id)
        assertTrue(vm.uiState.value.infoBarVisible)

        vm.onHostStop()
        runCurrent()
        assertFalse("宿主停止时信息栏应隐藏并取消计时", vm.uiState.value.infoBarVisible)
    }

    @Test
    fun `配置节目单驱动当前进度和预告`() = runTest(StandardTestDispatcher()) {
        val guide = """
            "guide": [
              {"channelId":"nature","start":100,"end":200,"title":"晨间"},
              {"channelId":"nature","start":200,"end":300,"title":"新闻"}
            ],
        """
        server.enqueue(MockResponse().setBody(threeChannelConfig("nature").replaceFirst("{", "{$guide")))
        val vm = createViewModel(FakeLivePlayer(), StandardTestDispatcher(testScheduler))
        vm.start()
        runCurrent()
        val info = vm.uiState.value.currentProgramGuide
        assertEquals("晨间", info?.currentProgram)
        assertEquals(50, info?.progressPercent)
        assertEquals("新闻", info?.nextProgram)
        assertEquals(java.text.SimpleDateFormat("HH:mm").format(java.util.Date(200_000L)), info?.nextStartTime)
        val schedule = requireNotNull(vm.uiState.value.config).schedule
        assertFalse(schedule.today("nature", 150).first().canReplay(200))
        assertEquals("新闻", schedule.info("nature", 200)?.currentProgram)
        assertNull(schedule.info("nature", 300))
    }

    private fun kotlinx.coroutines.test.TestScope.createViewModel(
        player: FakeLivePlayer,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        programGuideProvider: ((Channel) -> ProgramGuideInfo?)? = null,
    ): LiveViewModel {
        val repo = OnlineConfigRepository(
            endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString()),
            fetcher = OkHttpRemoteConfigFetcher(OkHttpClient(), ioDispatcher = dispatcher),
        )
        return LiveViewModel(
            configRepository = repo,
            playbackCoordinator = LivePlaybackCoordinator(player, backgroundScope),
            externalScope = backgroundScope,
            clockMs = { 150_000L },
            channelMemoryStore = InMemoryChannelMemoryStore(),
            programGuideProvider = programGuideProvider,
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
              "logo": "https://demo.invalid/logo/nature.png",
              "lines": [{"id": "l1", "url": "https://demo.invalid/nature.m3u8", "priority": 1}]
            },
            {
              "id": "cctv1",
              "number": 2,
              "name": "CCTV-1 综合",
              "group": "央视",
              "lines": [{"id": "l2", "url": "https://demo.invalid/cctv1.m3u8", "priority": 1}]
            },
            {
              "id": "sports",
              "number": 15,
              "name": "CCTV-5 体育",
              "group": "体育",
              "logo": "https://demo.invalid/logo/sports.png",
              "lines": [{"id": "l3", "url": "https://demo.invalid/sports.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
