package com.hometv.app.ui

import android.view.KeyEvent
import android.view.View
import android.widget.Button
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.channel.ChannelMemoryStore
import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.movie.MoviePlayerActivity
import com.hometv.app.movie.Series
import com.hometv.app.player.FakeLivePlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * Android 6.0 (API 23) 主菜单「电视剧」入口、海报墙、详情选集与返回恢复直播端到端测试（票据 #19）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class SeriesNavigationTest {

    private lateinit var server: MockWebServer
    private val jsonFormat = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        MoviePlayerActivity.consumeReturnToLiveRequest()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        app.resetAppContainerForTest()
        server.shutdown()
    }

    @Test
    fun `从直播主菜单进入电视剧海报墙，直接选第2集起播，退出后原直播恢复正常`() {
        val config = """
            {
              "schemaVersion": 1,
              "revision": 30,
              "defaultChannelId": "nature",
              "catalogs": [
                {"id": "bad", "name": "备用库", "type": "json", "endpoint": "${server.url("/bad")}"},
                {"id": "drama", "name": "影视主库", "type": "json", "endpoint": "${server.url("/drama")}"}
              ],
              "channels": [
                {
                  "id": "nature",
                  "number": 1,
                  "name": "自然",
                  "group": "纪录",
                  "lines": [{"id": "l1", "url": "https://demo.invalid/nature.m3u8", "priority": 1}]
                }
              ],
              "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
            }
        """.trimIndent()
        val dramaCatalog = """
            {
              "series": [
                {
                  "id": "zhenhuan",
                  "title": "甄嬛传",
                  "year": 2011,
                  "poster": "/zh.jpg",
                  "actors": "孙俪 陈建斌",
                  "summary": "后宫岁月长卷",
                  "episodes": [
                    {"episode": 1, "title": "选秀", "url": "/ep1.m3u8"},
                    {"episode": 2, "title": "入宫", "url": "/ep2.m3u8"},
                    {"episode": 3, "title": "风起", "url": "/ep3.m3u8"}
                  ]
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setBody(config))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody(dramaCatalog))

        val player = FakeLivePlayer()
        installTestContainer(player, InMemoryChannelMemoryStore())
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        player.emitPlayingForLatest()
        loop.idle()

        val initialLiveUrl = player.playedRequests.single().url
        assertEquals("https://demo.invalid/nature.m3u8", initialLiveUrl)

        // 1. 左键呼出主菜单 -> 向下两次到「电视剧」（0:直播, 1:电影, 2:电视剧）-> 确定打开电视剧墙
        for (key in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            loop.idle()
        }
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()

        val dialog = requireNotNull(ShadowDialog.getLatestDialog()) { "点击电视剧应打开 SeriesDialog" }
        fun findInDialog(text: String): View? = ArrayList<View>().also {
            requireNotNull(ShadowDialog.getLatestDialog()).window!!.decorView.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT)
        }.firstOrNull()

        val deadline = System.nanoTime() + 3_000_000_000L
        while (findInDialog("甄嬛传") == null && System.nanoTime() < deadline) {
            Thread.sleep(10)
            loop.idle()
        }

        // 单库 503 隔离，另一库正常展示；浏览期间原直播从未中断
        assertEquals(1, server.requestCount)
        assertNotNull(findInDialog("甄嬛传"))

        assertEquals(0, player.stopCount)

        // 2. 按确定进入详情选集页，核对演员、简介、选集按钮全部可见
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()

        while (findInDialog("共 3 集") == null && System.nanoTime() < deadline) {
            Thread.sleep(10)
            loop.idle()
        }
        assertEquals(3, server.requestCount)
        assertNotNull(findInDialog("共 3 集"))
        assertNotNull(findInDialog("孙俪 陈建斌"))
        assertNotNull(findInDialog("后宫岁月长卷"))
        assertNotNull(findInDialog("第 1 集"))
        val ep2Btn = findInDialog("第 2 集") as? Button
        assertNotNull("详情页应提供可聚焦的第 2 集按钮", ep2Btn)
        assertTrue(ep2Btn!!.isFocusable)

        // 3. 直接选中第 2 集起播，验证传入播放器的季号、集号与播放地址精准匹配
        ep2Btn.requestFocus()
        ep2Btn.performClick()
        loop.idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(startedIntent)
        assertEquals(MoviePlayerActivity::class.java.name, startedIntent.component?.className)
        assertEquals(1, startedIntent.getIntExtra(MoviePlayerActivity.EXTRA_SEASON_NUMBER, -1))
        assertEquals(2, startedIntent.getIntExtra(MoviePlayerActivity.EXTRA_EPISODE_NUMBER, -1))
        val passedSeries = jsonFormat
            .decodeFromString<Series>(requireNotNull(startedIntent.getStringExtra(MoviePlayerActivity.EXTRA_SERIES_JSON)))
        assertEquals(server.url("/ep2.m3u8").toString(), passedSeries.findEpisode(1, 2)?.primaryUrl)

        // 4. 模拟进入全屏播放器（MainActivity onStop 挂起直播）再退出播放器回到前台（onStart/onResume 恢复原直播）
        controller.pause().stop()
        loop.idle()
        assertTrue("进入全屏点播时后台直播应暂停防重音", player.stopCount >= 1)

        controller.start().resume()
        loop.idle()
        assertEquals(initialLiveUrl, player.playedRequests.last().url)
        player.emitPlayingForLatest()
        loop.idle()

        // 5. 返回键从详情退回海报墙，再按返回关闭弹窗回到原直播
        @Suppress("DEPRECATION")
        requireNotNull(ShadowDialog.getLatestDialog()).onBackPressed()
        loop.idle()
        assertTrue(dialog.isShowing)
        @Suppress("DEPRECATION")
        dialog.onBackPressed()
        assertFalse(dialog.isShowing)

        controller.pause().stop().destroy()
    }

    @Test
    fun `多季电视剧详情支持切季选集且播放器点击退出到直播时直达原直播`() {
        val config = """
            {
              "schemaVersion": 1,
              "revision": 31,
              "defaultChannelId": "nature",
              "catalogs": [
                {"id": "drama", "name": "影视主库", "type": "json", "endpoint": "${server.url("/multi")}"}
              ],
              "channels": [
                {
                  "id": "nature",
                  "number": 1,
                  "name": "自然",
                  "group": "纪录",
                  "lines": [{"id": "l1", "url": "https://demo.invalid/nature.m3u8", "priority": 1}]
                }
              ],
              "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
            }
        """.trimIndent()
        recommendation = "长风渡"
        val multiSeasonCatalog = """
            {
              "series": [
                {
                  "id": "changfeng",
                  "title": "长风渡",
                  "year": 2023,
                  "seasons": [
                    {
                      "season": 1,
                      "title": "第一季",
                      "episodes": [
                        {"episode": 1, "url": "/s1e1.m3u8"}
                      ]
                    },
                    {
                      "season": 2,
                      "title": "第二季",
                      "episodes": [
                        {"episode": 1, "url": "/s2e1.m3u8"},
                        {"episode": 2, "url": "/s2e2.m3u8"}
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setBody(config))
        server.enqueue(MockResponse().setBody(multiSeasonCatalog))

        val player = FakeLivePlayer()
        installTestContainer(player, InMemoryChannelMemoryStore())
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        player.emitPlayingForLatest()
        loop.idle()

        for (key in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            loop.idle()
        }
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()

        val dialog = requireNotNull(ShadowDialog.getLatestDialog())
        fun findInDialog(text: String): View? = ArrayList<View>().also {
            requireNotNull(ShadowDialog.getLatestDialog()).window!!.decorView.findViewsWithText(it, text, View.FIND_VIEWS_WITH_TEXT)
        }.firstOrNull()

        val deadline = System.nanoTime() + 3_000_000_000L
        while (findInDialog("长风渡") == null && System.nanoTime() < deadline) {
            Thread.sleep(10)
            loop.idle()
        }
        assertEquals(1, server.requestCount)

        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()

        while (findInDialog("第二季") == null && System.nanoTime() < deadline) {
            Thread.sleep(10)
            loop.idle()
        }
        assertNotNull(findInDialog("共 3 集"))
        // 切换到第二季并直接选择第 2 集起播
        val s2Btn = findInDialog("第二季") as? Button
        assertNotNull(s2Btn)
        s2Btn!!.performClick()
        loop.idle()

        val s2Ep2Btn = findInDialog("第 2 集") as? Button
        assertNotNull(s2Ep2Btn)
        s2Ep2Btn!!.performClick()
        loop.idle()

        val startedIntent = shadowOf(activity).nextStartedActivity
        assertEquals(2, startedIntent.getIntExtra(MoviePlayerActivity.EXTRA_SEASON_NUMBER, -1))
        assertEquals(2, startedIntent.getIntExtra(MoviePlayerActivity.EXTRA_EPISODE_NUMBER, -1))

        controller.pause().stop().destroy()
    }

    private var recommendation = "甄嬛传"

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
                recommendations = { type -> listOf(com.hometv.app.movie.Movie(
                    recommendation, null, "", "", "", mediaType = type,
                    year = if (recommendation == "甄嬛传") 2011 else 2023,
                )) },
            ),
        )
    }
}
