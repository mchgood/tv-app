package com.hometv.app.ui

import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.channel.ChannelMemoryStore
import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.ui.input.BackPressHandler
import com.hometv.app.ui.input.CenterKeyLongPressDetector
import kotlinx.coroutines.Dispatchers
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
import java.time.Duration

/**
 * Android 6.0 (API 23) 主菜单、双栏频道列表、长按防误触与返回分层退出端到端接缝测试（票据 03 / A03）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MainActivityNavigationTest {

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
    fun `右键查看已播节目确认回看返回直播`() {
        val now = System.currentTimeMillis() / 1000
        val guide = """
            "guide":[
              {"channelId":"nature","title":"早间","start":${now - 60},"end":$now,
               "replayUrl":"https://demo.invalid/replay.m3u8"},
              {"channelId":"nature","title":"当前","start":$now,"end":${now + 3600},
               "replayUrl":"https://demo.invalid/future.m3u8"}
            ],
        """
        server.enqueue(MockResponse().setBody(fourChannelConfig("nature").replaceFirst("{", "{$guide")))
        val player = FakeLivePlayer()
        installTestContainer(player, InMemoryChannelMemoryStore())
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        player.emitPlayingForLatest()
        loop.idle()
        fun press(key: Int) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            loop.idle()
        }
        val live = player.playedRequests.single().url
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, player.playedRequests.size)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("https://demo.invalid/replay.m3u8", player.playedRequests.last().url)
        player.emitPlayingForLatest()
        loop.idle()
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(live, player.playedRequests.last().url)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        player.emitErrorForLatest()
        loop.idle()
        assertEquals(5, player.playedRequests.size)
        assertEquals(live, player.playedRequests.last().url)
        controller.pause().stop().destroy()
    }

    @Test
    fun `全屏按左键呼出左侧主菜单，展示固定7项且直播不中断，支持上下移动、点击与右键或返回关闭`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer, InMemoryChannelMemoryStore())

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val menuContainer = activity.findViewById<View>(R.id.mainMenuContainer)
        val toastView = activity.findViewById<TextView>(R.id.toastView)
        assertEquals(View.GONE, menuContainer.visibility)

        // 全屏按左键呼出主菜单，原直播持续播放不中断
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, menuContainer.visibility)
        assertEquals(0, fakePlayer.stopCount)

        // 核对侧栏底色对齐原型 #F5081322
        val menuPanel = activity.findViewById<View>(R.id.mainMenuPanel)
        val panelBg = menuPanel.background as? ColorDrawable
        assertNotNull("主菜单面板应使用深色背景", panelBg)
        assertEquals(ContextCompat.getColor(activity, R.color.bg_side_panel), panelBg!!.color)

        // 核对固定 7 项顺序
        val itemsContainer = activity.findViewById<LinearLayout>(R.id.mainMenuItemsContainer)
        assertEquals(7, itemsContainer.childCount)
        val labels = (0 until itemsContainer.childCount).map { idx ->
            itemsContainer.getChildAt(idx).findViewById<TextView>(R.id.menuItemLabel).text.toString()
        }
        assertEquals(
            listOf("电视直播", "电影", "电视剧", "搜索", "我的收藏", "观看历史", "设置"),
            labels,
        )

        // 默认聚焦首项（电视直播），首项按上键仍停留在首项（无焦点死角），且不缩放防抖动
        assertTrue(itemsContainer.getChildAt(0).isSelected)
        assertEquals(1f, itemsContainer.getChildAt(0).scaleX, 0.001f)
        assertEquals(1f, itemsContainer.getChildAt(0).scaleY, 0.001f)
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        shadowOf(activity.mainLooper).idle()
        assertTrue(itemsContainer.getChildAt(0).isSelected)

        // 向下移动至“电影”并按确定 -> 无片库也能打开推荐，不中断直播
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        shadowOf(activity.mainLooper).idle()
        assertTrue(itemsContainer.getChildAt(1).isSelected)
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        val wall = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
        assertTrue(wall.isShowing)
        wall.dismiss()
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        shadowOf(activity.mainLooper).idle()
        assertEquals(0, fakePlayer.stopCount)

        // 连续向下到达末项“设置”，继续按下停留在末项无死角
        repeat(10) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        }
        shadowOf(activity.mainLooper).idle()
        assertTrue(itemsContainer.getChildAt(6).isSelected)

        // 右键关闭主菜单回到直播
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, menuContainer.visibility)
        assertEquals(0, fakePlayer.stopCount)

        // 再次左键打开，按确定选首项“电视直播”关闭回直播
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, menuContainer.visibility)
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, menuContainer.visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun `全屏短按确定打开双栏频道列表，按远端顺序展示分类与补零频道号，左右切栏选台且同台不重载`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("cctv1")))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer, InMemoryChannelMemoryStore())

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val listContainer = activity.findViewById<View>(R.id.channelListContainer)
        val categoryRecycler = activity.findViewById<RecyclerView>(R.id.channelCategoryRecycler)
        val channelRecycler = activity.findViewById<RecyclerView>(R.id.channelItemRecycler)
        val emptyView = activity.findViewById<TextView>(R.id.channelEmptyView)
        assertEquals(View.GONE, listContainer.visibility)

        // 短按确定键打开双栏频道列表，直播持续播放不中断
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(categoryRecycler)
        layoutRecycler(channelRecycler)

        assertEquals(View.VISIBLE, listContainer.visibility)
        assertEquals(0, fakePlayer.stopCount)
        assertEquals(View.GONE, emptyView.visibility)

        // 核对左侧分类顺序：我的收藏、全部频道 + 远端原始出现顺序（纪录、央视、体育）
        assertEquals(5, categoryRecycler.adapter!!.itemCount)
        val categoryTitles = (0 until categoryRecycler.childCount).map { idx ->
            categoryRecycler.getChildAt(idx).findViewById<TextView>(R.id.categoryTitle).text.toString()
        }
        assertEquals(listOf("我的收藏", "全部频道", "纪录", "央视", "体育"), categoryTitles)

        // 核对右侧频道按远端顺序展示补零频道号、名称与当前播放标记，聚焦项不缩放
        assertEquals(4, channelRecycler.adapter!!.itemCount)
        val rowNumbers = (0 until channelRecycler.childCount).map { idx ->
            channelRecycler.getChildAt(idx).findViewById<TextView>(R.id.channelNumber).text.toString()
        }
        val rowNames = (0 until channelRecycler.childCount).map { idx ->
            channelRecycler.getChildAt(idx).findViewById<TextView>(R.id.channelName).text.toString()
        }
        assertEquals(listOf("01", "02", "15", "09"), rowNumbers)
        assertEquals(listOf("自然", "综合频道", "体育频道", "纪录二套"), rowNames)

        // 当前正在播放 cctv1（index=1）：默认聚焦在 index=1 且显示播放图标，不缩放
        val playingRow = channelRecycler.getChildAt(1)
        assertTrue(playingRow.isSelected)
        assertEquals(View.VISIBLE, playingRow.findViewById<View>(R.id.channelPlayingIcon).visibility)
        assertEquals(1f, playingRow.scaleX, 0.001f)
        assertEquals(1f, playingRow.scaleY, 0.001f)

        // 选中当前正在播放的 cctv1 -> 仅关闭列表不重复重载播放器
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, listContainer.visibility)
        assertEquals(1, fakePlayer.playedRequests.size)

        // 再次短按确定打开列表，切到左栏 -> 上键进“我的收藏”（空态）-> 右键不丢焦点 -> 下键回“全部频道” -> 下键进“纪录”
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, listContainer.visibility)

        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, emptyView.visibility)
        assertEquals("暂无收藏", emptyView.text.toString())

        // 空收藏按右键不应逃逸，继续按下切回“全部频道”再按下进入“纪录”分类
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(channelRecycler)

        // “纪录”分类下按远端顺序有 nature(01)、doc2(09) 两台
        assertEquals(View.GONE, emptyView.visibility)
        assertEquals(2, channelRecycler.adapter!!.itemCount)

        // 右键进右栏，下键移至 doc2（09），短按确定立即切台并关闭列表
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()

        assertEquals(View.GONE, listContainer.visibility)
        assertEquals(listOf("cctv1", "doc2"), fakePlayer.playedRequests.map { it.channelId })

        controller.pause().stop().destroy()
    }

    @Test
    fun `全屏长按确定键达到 650ms 时不误弹双栏频道列表，为票据 04 长按收藏预留防误触`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer, InMemoryChannelMemoryStore())

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val listContainer = activity.findViewById<View>(R.id.channelListContainer)
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(CenterKeyLongPressDetector.DEFAULT_LONG_PRESS_TIMEOUT_MS + 50))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
        shadowOf(activity.mainLooper).idle()

        assertEquals(View.GONE, listContainer.visibility)
        assertEquals(0, fakePlayer.stopCount)

        controller.pause().stop().destroy()
    }

    @Test
    fun `返回键先逐层关闭主菜单和频道列表，全屏 2000ms 内连续两次按返回键退出应用`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer, InMemoryChannelMemoryStore())

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val menuContainer = activity.findViewById<View>(R.id.mainMenuContainer)
        val listContainer = activity.findViewById<View>(R.id.channelListContainer)
        val toastView = activity.findViewById<TextView>(R.id.toastView)

        // 1. 打开主菜单 -> 按返回键关闭主菜单而不退出
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, menuContainer.visibility)

        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, menuContainer.visibility)
        assertFalse(activity.isFinishing)

        // 2. 打开频道列表 -> 按返回键关闭频道列表而不退出
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, listContainer.visibility)

        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, listContainer.visibility)
        assertFalse(activity.isFinishing)

        // 3. 全屏首次按返回键 -> 提示“再按一次返回键退出家视”，不退出
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertFalse(activity.isFinishing)
        assertEquals(View.VISIBLE, toastView.visibility)
        assertEquals(BackPressHandler.DEFAULT_EXIT_HINT_MESSAGE, toastView.text.toString())

        // 4. 超过 2000ms 再按返回 -> 重新提示不退出
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(BackPressHandler.DEFAULT_EXIT_WINDOW_MS + 100))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertFalse(activity.isFinishing)
        assertEquals(BackPressHandler.DEFAULT_EXIT_HINT_MESSAGE, toastView.text.toString())

        // 5. 2000ms 内第二次按返回 -> 退出应用
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(800))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertTrue(activity.isFinishing)

        controller.pause().stop().destroy()
    }

    private fun sendShortCenterClick(activity: MainActivity) {
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
    }

    private fun layoutRecycler(recyclerView: RecyclerView) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY)
        recyclerView.measure(widthSpec, heightSpec)
        recyclerView.layout(0, 0, 600, 800)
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
                recommendations = { listOf(com.hometv.app.movie.Movie("星海", null, "", "", "", year = 2022)) },
            ),
        )
    }

    @Test
    fun 电影片库部分失败仍可从直播选片播放并逐层返回() {
        val config = fourChannelConfig("nature").replace("\"channels\":", """
            "catalogs":[{"id":"a","type":"json","endpoint":"${server.url("/a")}"},
                        {"id":"b","type":"json","endpoint":"${server.url("/b")}"}],
            "channels":
        """)
        server.enqueue(MockResponse().setBody(config))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody("""{"movies":[{"title":"星海","year":2022,"actors":"李明","summary":"远航","url":"/film.mp4"}]}"""))
        val player = FakeLivePlayer()
        installTestContainer(player, InMemoryChannelMemoryStore())
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        player.emitPlayingForLatest()
        loop.idle()
        for (key in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN)) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            loop.idle()
        }
        sendShortCenterClick(activity)
        loop.idle()
        val dialog = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
        fun find(label: String): View? = ArrayList<View>().also {
            dialog.window!!.decorView.findViewsWithText(it, label, View.FIND_VIEWS_WITH_TEXT)
        }.firstOrNull()
        val until = System.nanoTime() + 3_000_000_000L
        while (find("星海") == null && System.nanoTime() < until) {
            Thread.sleep(10)
            loop.idle()
        }
        assertEquals(1, server.requestCount)
        assertNotNull(find("星海"))
        assertEquals(0, player.stopCount)
        fun center() {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                dialog.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_CENTER))
            }
            loop.idle()
        }
        center()
        while (find("李明") == null && System.nanoTime() < until) {
            Thread.sleep(10)
            loop.idle()
        }
        assertEquals(3, server.requestCount)
        assertNotNull(find("李明"))
        assertNotNull(find("远航"))
        assertTrue(find("播放")!!.isFocused)
        center()
        assertEquals(server.url("/film.mp4").toString(), shadowOf(activity).nextStartedActivity.getStringExtra("url"))
        dialog.onBackPressed()
        assertNotNull(find("星海"))
        dialog.onBackPressed()
        assertFalse(dialog.isShowing)
        controller.pause().stop().destroy()
    }

    private fun fourChannelConfig(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 20,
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
              "id": "doc2",
              "number": 9,
              "name": "纪录二套",
              "group": "纪录",
              "lines": [{"id": "l4", "url": "https://demo.invalid/doc2.m3u8", "priority": 1}]
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
