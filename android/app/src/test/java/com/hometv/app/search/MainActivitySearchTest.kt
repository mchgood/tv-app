package com.hometv.app.search

import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
 * Android 6.0 (API 23) 遥控器多源影视搜索、结果合并、详情选线与搜索历史端到端测试（票据 #21 / A07 / A08）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MainActivitySearchTest {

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
    fun `从主菜单进入搜索支持 ZHZ 软键盘与中英数字搜索、单源故障隔离、严格合并分展、选线播放及清空历史`() {
        val configBody = """
            {
              "schemaVersion": 1,
              "revision": 21,
              "defaultChannelId": "cctv1",
              "catalogs": [
                {"id": "cms-a", "name": "片库A", "type": "cms", "endpoint": "${server.url("/cms-a")}"},
                {"id": "json-b", "name": "片库B", "type": "json", "endpoint": "${server.url("/json-b")}"},
                {"id": "bad-c", "name": "故障片库", "type": "json", "endpoint": "${server.url("/bad-c")}"}
              ],
              "channels": [
                {
                  "id": "cctv1",
                  "number": 1,
                  "name": "综合频道",
                  "group": "央视",
                  "lines": [{"id": "l1", "url": "https://demo.invalid/cctv1.m3u8", "priority": 1}]
                }
              ],
              "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
            }
        """.trimIndent()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/config.json") -> MockResponse().setBody(configBody)
                    path.startsWith("/bad-c") -> MockResponse().setResponseCode(503)
                    path.startsWith("/cms-a") && request.requestUrl?.queryParameter("wd") == "ZHZ" ->
                        MockResponse().setBody("""{"list":[]}""")

                    path.startsWith("/cms-a") -> MockResponse().setBody(
                        """
                        {
                          "list": [
                            {
                              "vod_name": "甄嬛传",
                              "vod_year": "2011",
                              "type_name": "电视剧",
                              "vod_actor": "孙俪、陈建斌",
                              "vod_content": "经典宫廷剧",
                              "vod_play_from": "高清线",
                              "vod_play_url": "第1集$/a/zhz1.m3u8"
                            },
                            {
                              "vod_name": "西游记",
                              "vod_year": "1986",
                              "type_name": "电视剧",
                              "vod_play_from": "经典线",
                              "vod_play_url": "第1集$/a/xyj86.m3u8"
                            },
                            {
                              "vod_name": "西游记",
                              "vod_year": "2010",
                              "type_name": "电视剧",
                              "vod_play_from": "新版线",
                              "vod_play_url": "第1集$/a/xyj10.m3u8"
                            },
                            {
                              "vod_name": "西游记",
                              "vod_year": "",
                              "type_name": "电视剧",
                              "vod_play_from": "未知年份线",
                              "vod_play_url": "正片$/a/xyj-unknown.m3u8"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )

                    path.startsWith("/json-b") -> MockResponse().setBody(
                        """
                        {
                          "movies": [
                            {
                              "title": "甄嬛传",
                              "year": 2011,
                              "type": "series",
                              "actors": "孙俪",
                              "summary": "后宫风云",
                              "lineLabel": "备用线",
                              "episodes": [{"number": 1, "title": "第1集", "url": "/b/zhz1.m3u8"}]
                            },
                            {
                              "title": "Star Odyssey 2024",
                              "year": 2024,
                              "type": "movie",
                              "lineLabel": "电影主线",
                              "url": "/b/star2024.mp4"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val fakePlayer = FakeLivePlayer()
        val historyStore = InMemorySearchHistoryStore()
        installTestContainer(fakePlayer, historyStore)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        fakePlayer.emitPlayingForLatest()
        loop.idle()

        // 1. 全屏按左键打开主菜单 -> 下移 3 项到「搜索」-> 确定打开搜索浮层（直播不中断）
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        loop.idle()
        repeat(3) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
            loop.idle()
        }
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()

        val dialog = ShadowDialog.getLatestDialog() as? SearchDialog
        assertNotNull("应弹出 SearchDialog 搜索浮层", dialog)
        dialog!!
        assertEquals("打开搜索浮层不应中断直播", 0, fakePlayer.stopCount)

        fun findExactButton(text: String): Button? {
            val matches = ArrayList<View>()
            dialog.window!!.decorView.findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT)
            return matches.filterIsInstance<Button>().firstOrNull { it.text.toString() == text }
        }

        fun findContains(text: String): View? {
            val matches = ArrayList<View>()
            dialog.window!!.decorView.findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT)
            return matches.firstOrNull()
        }

        fun waitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (!predicate() && System.nanoTime() < deadline) {
                Thread.sleep(10)
                loop.idle()
            }
            loop.idle()
        }

        // 2. 用遥控器屏上软键盘依次点击 Z、H、Z 并点击「搜索」
        findExactButton("Z")!!.performClick()
        findExactButton("H")!!.performClick()
        findExactButton("Z")!!.performClick()
        findExactButton("搜索")!!.performClick()

        val resultsList = dialog.findViewById<ListView>(R.id.searchResultsList)
        waitUntil {
            !dialog.controller.uiState.value.isSearching &&
                dialog.controller.uiState.value.results.size == 1 &&
                resultsList.adapter.count == 1
        }
        val zhz = dialog.controller.uiState.value.results.single()
        assertEquals("甄嬛传", zhz.title)
        assertEquals(2011, zhz.year)
        assertEquals(2, zhz.lines.size)
        assertNotNull("应提示部分片库不可用降级状态", findContains("故障片库"))
        assertNotNull("搜索历史应展示 ZHZ", findExactButton("ZHZ"))

        // 3. 点击结果进入详情页，校验 2 条可选播放线路并点击片库B线路播放
        resultsList.performItemClick(resultsList.getChildAt(0), 0, 0L)
        loop.idle()
        assertNotNull(findContains("孙俪"))
        assertNotNull(findContains("2 条"))
        val lineBButton = findContains("片库B")
        assertNotNull("详情页应保留片库B播放线路", lineBButton)
        lineBButton!!.performClick()
        loop.idle()
        assertEquals(
            server.url("/b/zhz1.m3u8").toString(),
            shadowOf(activity).nextStartedActivity.getStringExtra("url"),
        )

        // 返回键从详情退回搜索列表
        @Suppress("DEPRECATION")
        dialog.onBackPressed()
        loop.idle()
        assertNotNull(dialog.findViewById<EditText>(R.id.searchKeywordInput))

        // 4. 输入中文「西游记」验证同名不同年与缺年份全部独立展示不合并
        val input = dialog.findViewById<EditText>(R.id.searchKeywordInput)
        input.setText("西游记")
        findExactButton("搜索")!!.performClick()
        waitUntil {
            !dialog.controller.uiState.value.isSearching &&
                dialog.controller.uiState.value.keyword == "西游记" &&
                dialog.controller.uiState.value.results.size == 3
        }
        assertEquals(3, dialog.controller.uiState.value.results.size)
        assertEquals(listOf(1986, 2010, null), dialog.controller.uiState.value.results.map { it.year })

        // 5. 验证英文与数字检索
        input.setText("2024")
        findExactButton("搜索")!!.performClick()
        waitUntil {
            !dialog.controller.uiState.value.isSearching &&
                dialog.controller.uiState.value.results.firstOrNull()?.title == "Star Odyssey 2024"
        }
        assertEquals("Star Odyssey 2024", dialog.controller.uiState.value.results.single().title)

        // 6. 验证外部扫码接入点 onExternalKeywordSubmitted
        activity.onExternalKeywordSubmitted("Odyssey")
        waitUntil {
            !dialog.controller.uiState.value.isSearching &&
                dialog.controller.uiState.value.keyword == "Odyssey" &&
                dialog.controller.uiState.value.results.firstOrNull()?.title == "Star Odyssey 2024"
        }
        assertEquals("Odyssey", input.text.toString())

        // 7. 验证点击历史重搜与一键清空本机搜索历史
        findExactButton("ZHZ")!!.performClick()
        waitUntil {
            !dialog.controller.uiState.value.isSearching &&
                dialog.controller.uiState.value.keyword == "ZHZ" &&
                dialog.controller.uiState.value.results.firstOrNull()?.title == "甄嬛传"
        }
        findExactButton("清空历史")!!.performClick()
        waitUntil { dialog.controller.uiState.value.history.isEmpty() }
        assertTrue(dialog.controller.uiState.value.history.isEmpty())
        assertNotNull(findContains("暂无搜索历史"))

        // 8. 返回键关闭搜索浮层回到全屏直播，全程不中断直播
        @Suppress("DEPRECATION")
        dialog.onBackPressed()
        loop.idle()
        assertFalse(dialog.isShowing)
        assertEquals("整个搜索浏览与返回过程不应停止原直播", 0, fakePlayer.stopCount)

        controller.pause().stop().destroy()
    }

    private fun installTestContainer(
        fakePlayer: FakeLivePlayer,
        searchHistoryStore: SearchHistoryStore,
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
                channelMemoryStore = InMemoryChannelMemoryStore(),
                searchHistoryStore = searchHistoryStore,
            ),
        )
    }
}
