package com.hometv.app.ui

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.channel.ChannelMemoryStore
import com.hometv.app.channel.DataStoreChannelMemoryStore
import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Android 6.0 (API 23) MainActivity 遥控器换台、数字键右上角回显、快速连切与频道记忆恢复接缝测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MainActivityChannelSwitchingTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        app.resetAppContainerForTest()
        server.shutdown()
    }

    @Test
    fun `HomeTvApplication 默认容器装配 DataStoreChannelMemoryStore`() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        assertTrue(app.appContainer.channelMemoryStore is DataStoreChannelMemoryStore)
    }

    @Test
    fun `方向上下键与频道加减键循环换台，快速连按仅起播最后一个目标频道`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        installTestContainer(fakePlayer, memoryStore)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()
        assertEquals(listOf("nature"), fakePlayer.playedRequests.map { it.channelId })

        // 快速连按 3 次下键（间隔 40ms）：nature -> cctv1 -> sports -> movie
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(40))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN)))
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(40))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))

        // 防抖结束前不应起播中间频道
        assertEquals(listOf("nature"), fakePlayer.playedRequests.map { it.channelId })

        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 30))
        assertEquals(listOf("nature", "movie"), fakePlayer.playedRequests.map { it.channelId })
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        // 按频道+（上一台）：movie -> sports
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP)))
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 30))
        assertEquals("sports", fakePlayer.playedRequests.last().channelId)

        controller.pause().stop().destroy()
    }

    @Test
    fun `数字键在右上角回显输入，支持 850ms 自动切台、确定键立即切台、返回取消与无效号提示`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        val memoryStore = InMemoryChannelMemoryStore()
        installTestContainer(fakePlayer, memoryStore)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val digitView = activity.findViewById<TextView>(R.id.digitInputView)
        val toastView = activity.findViewById<TextView>(R.id.toastView)
        assertEquals(View.GONE, digitView.visibility)

        // 输入 "15" → 右上角显示 "1" -> "15"，等待 850ms 自动直达 sports
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_1)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, digitView.visibility)
        assertEquals("1", digitView.text.toString())

        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_5)))
        shadowOf(activity.mainLooper).idle()
        assertEquals("15", digitView.text.toString())

        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(900))
        assertEquals(View.GONE, digitView.visibility)
        assertEquals("sports", fakePlayer.playedRequests.last().channelId)
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        // 输入 "2" 后按确定键立即切台至 cctv1
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_2)))
        shadowOf(activity.mainLooper).idle()
        assertEquals("2", digitView.text.toString())
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, digitView.visibility)
        assertEquals("cctv1", fakePlayer.playedRequests.last().channelId)
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        // 输入 "9" 后按返回键取消输入，不退出 Activity
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_9)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, digitView.visibility)
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, digitView.visibility)
        assertFalse(activity.isFinishing)

        // 输入无效频道号 "99" + 确定 → 展示"没有这个频道"提示
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_9)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_9)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, toastView.visibility)
        assertEquals("没有这个频道", toastView.text.toString())
        assertEquals("cctv1", fakePlayer.playedRequests.last().channelId)

        controller.pause().stop().destroy()
    }

    @Test
    fun `播放失败浮层状态下按上下键可脱离故障台，重启恢复上次频道且频道被删后回退默认台`() {
        val memoryStore = InMemoryChannelMemoryStore()

        // 第 1 次启动：默认台 nature 播放失败 -> 按下键脱离故障台切至 cctv1
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        server.enqueue(MockResponse().setResponseCode(304))
        val player1 = FakeLivePlayer()
        installTestContainer(player1, memoryStore)
        val controller1 = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity1 = controller1.get()
        shadowOf(activity1.mainLooper).idle()

        player1.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_500")
        shadowOf(activity1.mainLooper).idle()
        assertEquals(View.VISIBLE, activity1.findViewById<View>(R.id.errorOverlayRoot).visibility)

        assertTrue(activity1.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        shadowOf(activity1.mainLooper).idleFor(Duration.ofMillis(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 30))
        assertEquals("cctv1", player1.playedRequests.last().channelId)
        player1.emitPlayingForLatest()
        shadowOf(activity1.mainLooper).idle()
        assertEquals(View.GONE, activity1.findViewById<View>(R.id.errorOverlayRoot).visibility)
        controller1.pause().stop().destroy()

        // 第 2 次启动（冷启动恢复记忆）：直接起播上次观看的 cctv1
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val player2 = FakeLivePlayer()
        installTestContainer(player2, memoryStore)
        val controller2 = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(controller2.get().mainLooper).idle()
        assertEquals("cctv1", player2.playedRequests.single().channelId)
        controller2.pause().stop().destroy()

        // 第 3 次启动（新配置删除了 cctv1，默认台设为 sports）：自动回退至默认台 sports
        server.enqueue(MockResponse().setResponseCode(200).setBody(configWithoutCctv1(defaultChannelId = "sports")))
        val player3 = FakeLivePlayer()
        installTestContainer(player3, memoryStore)
        val controller3 = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(controller3.get().mainLooper).idle()
        assertEquals("sports", player3.playedRequests.single().channelId)
        controller3.pause().stop().destroy()
    }

    private fun installTestContainer(
        fakePlayer: FakeLivePlayer,
        memoryStore: ChannelMemoryStore,
    ) {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString())
        val okHttp = OkHttpClient()
        val repo = OnlineConfigRepository(
            endpointProvider = endpointProvider,
            fetcher = OkHttpRemoteConfigFetcher(okHttp, ioDispatcher = Dispatchers.Unconfined),
        )
        app.setAppContainerForTest(
            AppContainer(
                okHttpClient = okHttp,
                configEndpointProvider = endpointProvider,
                configRepository = repo,
                livePlayerFactory = { fakePlayer },
                channelMemoryStore = memoryStore,
            ),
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

    private fun configWithoutCctv1(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 12,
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
}
