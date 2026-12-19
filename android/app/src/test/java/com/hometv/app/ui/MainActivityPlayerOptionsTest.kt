package com.hometv.app.ui

import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.player.AspectRatioMode
import com.hometv.app.player.DecoderMode
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlaybackMetrics
import com.hometv.app.player.TrackOption
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 票据 25 直播主界面高级播放菜单端到端集成测试（Robolectric API 23）：
 * 覆盖默认收起、遥控器展开、手动选线、软硬解切换、4 种画面比例、音轨/字幕、技术信息、
 * 手动刷新配置（成功与失败均不中断直播）、恢复默认及返回关闭。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MainActivityPlayerOptionsTest {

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
    fun `直播主页高级播放菜单默认收起，可经设置或遥控快捷键展开并完成全部播放选项调整`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoLineConfig(revision = 1)))
        val fakePlayer = FakeLivePlayer().apply {
            availableAudioTracks = listOf(
                TrackOption("0:0", "普通话", 0, 0, selected = true),
                TrackOption("0:1", "粤语", 0, 1, selected = false),
            )
            availableSubtitleTracks = listOf(
                TrackOption(TrackOption.SUBTITLE_OFF_ID, "关闭", selected = true, isOff = true),
                TrackOption("1:0", "中文", 1, 0, selected = false),
            )
            currentMetrics = PlaybackMetrics(
                videoWidth = 1920,
                videoHeight = 1080,
                frameRate = 50f,
                bitrateBps = 6_400_000L,
            )
        }
        installContainer(fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        fakePlayer.emitPlayingForLatest()
        loop.idle()

        val optionsRoot = activity.findViewById<View>(R.id.playerOptionsOverlayRoot)
        val playerView = activity.findViewById<PlayerView>(R.id.playerView)

        // 1. 默认收起，保持直播画面干净
        assertEquals(View.GONE, optionsRoot.visibility)

        // 2. 从设置面板点击“高级播放菜单”入口展开（不中断直播）
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
        loop.idle()
        val openOptionsBtn = activity.findViewById<View>(R.id.settingsPlayerOptions)
        assertTrue("设置中应提供高级播放菜单入口", openOptionsBtn.isFocusable)
        openOptionsBtn.performClick()
        loop.idle()

        assertEquals(View.VISIBLE, optionsRoot.visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.playerOptionsRowSpeed).visibility)
        assertEquals("1920 × 1080", activity.findViewById<TextView>(R.id.playerOptionsResolutionValue).text.toString())
        assertEquals("50 fps", activity.findViewById<TextView>(R.id.playerOptionsFpsValue).text.toString())
        assertEquals("6.4 Mbps", activity.findViewById<TextView>(R.id.playerOptionsBitrateValue).text.toString())
        assertEquals(0, fakePlayer.stopCount)

        // 3. 手动切换播放线路（l1 -> l2）
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("l2", fakePlayer.playedRequests.last().lineId)
        fakePlayer.emitPlayingForLatest()
        loop.idle()

        // 4. 切换解码方式（自动 -> 硬件解码 -> 软件解码）
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(DecoderMode.HARDWARE, fakePlayer.getDecoderMode())
        assertEquals("硬件解码", activity.findViewById<TextView>(R.id.playerOptionsDecoderValue).text.toString())

        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(DecoderMode.SOFTWARE, fakePlayer.getDecoderMode())
        assertEquals("软件解码", activity.findViewById<TextView>(R.id.playerOptionsDecoderValue).text.toString())

        // 5. 切换 4 种画面比例（原始 -> 16:9 -> 4:3 -> 铺满）
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(AspectRatioMode.RATIO_16_9, fakePlayer.getAspectRatioMode())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(AspectRatioMode.RATIO_4_3, fakePlayer.getAspectRatioMode())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(AspectRatioMode.FILL, fakePlayer.getAspectRatioMode())
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, playerView.resizeMode)

        // 6. 切换音轨（普通话 -> 粤语）
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("粤语", activity.findViewById<TextView>(R.id.playerOptionsAudioValue).text.toString())

        // 7. 切换字幕（关闭 -> 中文）
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("中文", activity.findViewById<TextView>(R.id.playerOptionsSubtitleValue).text.toString())

        // 8. 恢复默认设置（回到自动解码与原始画面比例）
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN) // 手动刷新配置
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN) // 恢复默认
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(DecoderMode.AUTO, fakePlayer.getDecoderMode())
        assertEquals(AspectRatioMode.ORIGINAL, fakePlayer.getAspectRatioMode())
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)

        // 9. 按返回键立即关闭菜单，恢复无遮挡直播观看
        pressKey(activity, KeyEvent.KEYCODE_BACK)
        assertEquals(View.GONE, optionsRoot.visibility)
        assertEquals(0, fakePlayer.stopCount)

        controller.pause().stop().destroy()
    }

    @Test
    fun `遥控器快捷键打开高级播放菜单后手动刷新配置，刷新失败与更新均不中断直播`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoLineConfig(revision = 1)))
        val fakePlayer = FakeLivePlayer()
        installContainer(fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        fakePlayer.emitPlayingForLatest()
        loop.idle()

        // 遥控器信息键快捷呼出高级播放菜单
        pressKey(activity, KeyEvent.KEYCODE_INFO)
        val optionsRoot = activity.findViewById<View>(R.id.playerOptionsOverlayRoot)
        assertEquals(View.VISIBLE, optionsRoot.visibility)
        assertEquals(1, fakePlayer.playedRequests.size)
        assertEquals(0, fakePlayer.stopCount)

        // 场景一：刷新配置遇到服务端 503 故障
        server.enqueue(MockResponse().setResponseCode(503))
        activity.findViewById<View>(R.id.playerOptionsRowRefreshConfig).performClick()
        loop.idle()

        assertEquals("刷新配置失败不得中断直播", 0, fakePlayer.stopCount)
        assertEquals("刷新配置失败不得重启播放器", 1, fakePlayer.playedRequests.size)
        val toastView = activity.findViewById<TextView>(R.id.toastView)
        assertEquals(View.VISIBLE, toastView.visibility)
        assertTrue(toastView.text.toString().contains("失败"))

        // 场景二：刷新配置返回新版本 revision=2（当前线路仍有效）
        server.enqueue(MockResponse().setResponseCode(200).setBody(twoLineConfig(revision = 2)))
        activity.findViewById<View>(R.id.playerOptionsRowRefreshConfig).performClick()
        loop.idle()

        assertEquals("新配置当前线路仍有效时不得中断直播", 0, fakePlayer.stopCount)
        assertEquals(1, fakePlayer.playedRequests.size)
        assertTrue(toastView.text.toString().contains("已更新"))

        controller.pause().stop().destroy()
    }

    private fun pressKey(activity: MainActivity, keyCode: Int) {
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        shadowOf(activity.mainLooper).idle()
    }

    private fun installContainer(fakePlayer: FakeLivePlayer) {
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
            ),
        )
    }

    private fun twoLineConfig(revision: Int): String = """
        {
          "schemaVersion": 1,
          "revision": $revision,
          "defaultChannelId": "cctv1",
          "channels": [
            {
              "id": "cctv1",
              "number": 1,
              "name": "CCTV-1 综合",
              "group": "央视",
              "lines": [
                {"id": "l1", "url": "https://demo.invalid/cctv1-l1.m3u8", "priority": 1},
                {"id": "l2", "url": "https://demo.invalid/cctv1-l2.m3u8", "priority": 2}
              ]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
