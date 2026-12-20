package com.hometv.app.ui

import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.ui.overlay.ChannelInfoBarTimer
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
 * Android 6.0 (API 23) MainActivity 换台信息栏端到端交互接缝测试（票据 08 / A03、A06）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MainActivityInfoBarTest {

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
    fun `首次起播自动展示底部信息栏并满 3 秒自动隐藏，连续换台只展示最新频道并在末次换台后 3 秒隐藏`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val infoBarContainer = activity.findViewById<View>(R.id.infoBarContainer)
        val numberView = activity.findViewById<TextView>(R.id.infoBarChannelNumber)
        val nameView = activity.findViewById<TextView>(R.id.infoBarChannelName)
        val clockView = activity.findViewById<TextView>(R.id.infoBarCurrentTime)

        assertEquals(View.VISIBLE, infoBarContainer.visibility)
        assertEquals("01", numberView.text.toString())
        assertEquals("自然", nameView.text.toString())
        assertTrue("当前时间应为 HH:mm 格式", Regex("^\\d{2}:\\d{2}$").matches(clockView.text.toString()))

        // 校验 toastView 位于顶部居中（36dp marginTop），避免与底部换台信息栏和右上角数字输入区叠压
        val toastParams = activity.findViewById<View>(R.id.toastView).layoutParams as FrameLayout.LayoutParams
        val digitParams = activity.findViewById<View>(R.id.digitInputView).layoutParams as FrameLayout.LayoutParams
        assertEquals(Gravity.TOP or Gravity.CENTER_HORIZONTAL, toastParams.gravity)
        assertEquals(activity.resources.getDimensionPixelSize(R.dimen.toast_top_margin), toastParams.topMargin)
        assertEquals(Gravity.TOP or Gravity.END, digitParams.gravity)

        // 满 3000ms 自动隐藏
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(ChannelInfoBarTimer.DEFAULT_HIDE_DELAY_MS))
        assertEquals(View.GONE, infoBarContainer.visibility)

        // 连续两次换台（间隔 1500ms）：nature -> cctv1 -> sports
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, infoBarContainer.visibility)
        assertEquals("02", numberView.text.toString())
        assertEquals("CCTV-1 综合", nameView.text.toString())

        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(1_500))
        assertEquals(View.VISIBLE, infoBarContainer.visibility)

        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, infoBarContainer.visibility)
        assertEquals("15", numberView.text.toString())
        assertEquals("CCTV-5 体育", nameView.text.toString())

        // 末次换台后 2900ms 仍可见，满 3000ms 自动隐藏
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(2_900))
        assertEquals(View.VISIBLE, infoBarContainer.visibility)

        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(150))
        assertEquals(View.GONE, infoBarContainer.visibility)
        assertEquals("sports", fakePlayer.playedRequests.last().channelId)

        controller.pause().stop().destroy()
    }

    @Test
    fun `信息栏可见时按返回键立即隐藏且不退出应用，进入故障浮层时不与故障弹窗重叠`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(threeChannelConfig("nature")))
        server.enqueue(MockResponse().setResponseCode(304))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val infoBarContainer = activity.findViewById<View>(R.id.infoBarContainer)
        assertEquals(View.VISIBLE, infoBarContainer.visibility)

        // 按返回键立即隐藏信息栏，不退出 Activity
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, infoBarContainer.visibility)
        assertFalse(activity.isFinishing)

        // 换台重新显示信息栏后遭遇播放失败 → 故障弹窗可见且信息栏隐藏
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 30))
        assertEquals(View.VISIBLE, infoBarContainer.visibility)

        fakePlayer.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.errorOverlayRoot).visibility)
        assertEquals(View.GONE, infoBarContainer.visibility)

        controller.pause().stop().destroy()
    }

    private fun installTestContainer(fakePlayer: FakeLivePlayer) {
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
                channelMemoryStore = InMemoryChannelMemoryStore(),
            ),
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
              "name": "CCTV-1 综合",
              "group": "央视",
              "lines": [{"id": "l2", "url": "https://demo.invalid/cctv1.m3u8", "priority": 1}]
            },
            {
              "id": "sports",
              "number": 15,
              "name": "CCTV-5 体育",
              "group": "体育",
              "lines": [{"id": "l3", "url": "https://demo.invalid/sports.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
