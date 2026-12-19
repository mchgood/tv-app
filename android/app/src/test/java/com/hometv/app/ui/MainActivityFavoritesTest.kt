package com.hometv.app.ui

import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
import com.hometv.app.favorites.ChannelFavoritesStore
import com.hometv.app.favorites.DataStoreChannelFavoritesStore
import com.hometv.app.favorites.InMemoryChannelFavoritesStore
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.ui.input.CenterKeyLongPressDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration

/**
 * Android 6.0 (API 23) 频道收藏、长按防误触、双栏列表同步、我的收藏面板与冷启动持久化端到端测试（票据 04 / A03 / A09）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MainActivityFavoritesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
    fun `全屏长按确定切换当前台收藏并弹出反馈，严格拦截抬起不弹列表且同步频道列表星标`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        val favoritesStore = InMemoryChannelFavoritesStore()
        installTestContainer(fakePlayer, InMemoryChannelMemoryStore(), favoritesStore)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val listContainer = activity.findViewById<View>(R.id.channelListContainer)
        val toastView = activity.findViewById<TextView>(R.id.toastView)
        val channelRecycler = activity.findViewById<RecyclerView>(R.id.channelItemRecycler)

        // 1. 全屏长按确定 >= 650ms -> 收藏当前频道“自然”，弹出反馈，绝不触发短按双栏列表
        sendLongCenterPress(activity)
        assertEquals(View.GONE, listContainer.visibility)
        assertEquals(View.VISIBLE, toastView.visibility)
        assertEquals("已收藏 自然", toastView.text.toString())
        assertEquals(0, fakePlayer.stopCount)

        // 2. 短按确定打开双栏频道列表 -> “自然”(index=0) 星标 ★ 可见，“综合频道”(index=1) 无星标
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(channelRecycler)
        assertEquals(View.VISIBLE, listContainer.visibility)
        assertEquals(View.VISIBLE, channelRecycler.getChildAt(0).findViewById<View>(R.id.channelFavoriteBadge).visibility)
        assertEquals(View.GONE, channelRecycler.getChildAt(1).findViewById<View>(R.id.channelFavoriteBadge).visibility)

        // 3. 关闭频道列表，全屏再次长按确定 -> 取消收藏“自然”，不弹列表
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, listContainer.visibility)

        sendLongCenterPress(activity)
        assertEquals(View.GONE, listContainer.visibility)
        assertEquals("已取消收藏 自然", toastView.text.toString())
        assertEquals(1, server.requestCount)

        controller.pause().stop().destroy()
    }

    @Test
    fun `双栏频道列表右栏长按确定同步星标与我的收藏分类，清空最后收藏后焦点安全回退左栏可切回全部频道`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        val favoritesStore = InMemoryChannelFavoritesStore()
        installTestContainer(fakePlayer, InMemoryChannelMemoryStore(), favoritesStore)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val listContainer = activity.findViewById<View>(R.id.channelListContainer)
        val toastView = activity.findViewById<TextView>(R.id.toastView)
        val channelRecycler = activity.findViewById<RecyclerView>(R.id.channelItemRecycler)
        val emptyView = activity.findViewById<TextView>(R.id.channelEmptyView)

        // 打开双栏频道列表，右栏移至第 3 项 sports（体育频道）并长按确定收藏（不得触发短按切台或关闭列表）
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        shadowOf(activity.mainLooper).idle()

        sendLongCenterPress(activity)
        layoutRecycler(channelRecycler)
        assertEquals(View.VISIBLE, listContainer.visibility)
        assertEquals("已收藏 体育频道", toastView.text.toString())
        assertEquals(listOf("nature"), fakePlayer.playedRequests.map { it.channelId })
        assertEquals(View.VISIBLE, channelRecycler.getChildAt(2).findViewById<View>(R.id.channelFavoriteBadge).visibility)

        // 左键回到左栏“全部频道” -> 上键切到“我的收藏” -> 看到“体育频道”且带星标 ★
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(channelRecycler)
        assertEquals(1, channelRecycler.adapter!!.itemCount)
        assertEquals("体育频道", channelRecycler.getChildAt(0).findViewById<TextView>(R.id.channelName).text.toString())
        assertEquals(View.VISIBLE, channelRecycler.getChildAt(0).findViewById<View>(R.id.channelFavoriteBadge).visibility)

        // 右键进右栏，长按确定取消最后一个收藏 -> 弹出反馈，空态可见，焦点回退左栏且松手不误触
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        shadowOf(activity.mainLooper).idle()
        sendLongCenterPress(activity)

        assertEquals(View.VISIBLE, listContainer.visibility)
        assertEquals("已取消收藏 体育频道", toastView.text.toString())
        assertEquals(View.VISIBLE, emptyView.visibility)

        // 焦点已安全回退左栏：按下键直接切回“全部频道”，再按右键和下键选 cctv1 播放
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(channelRecycler)
        assertEquals(View.GONE, emptyView.visibility)
        assertEquals(4, channelRecycler.adapter!!.itemCount)

        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()

        assertEquals(View.GONE, listContainer.visibility)
        assertEquals(listOf("nature", "cctv1"), fakePlayer.playedRequests.map { it.channelId })

        controller.pause().stop().destroy()
    }

    @Test
    fun `主菜单进入我的收藏可选台与长按取消收藏，清空后展示空态提示并可一键进入全部频道与正常上下换台`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val fakePlayer = FakeLivePlayer()
        val favoritesStore = InMemoryChannelFavoritesStore(initialChannelIds = listOf("nature", "sports"))
        installTestContainer(fakePlayer, InMemoryChannelMemoryStore(), favoritesStore)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val menuContainer = activity.findViewById<View>(R.id.mainMenuContainer)
        val secondaryContainer = activity.findViewById<View>(R.id.secondaryPanelContainer)
        val listContainer = activity.findViewById<View>(R.id.channelListContainer)
        val favoritesRecycler = activity.findViewById<RecyclerView>(R.id.favoritesRecycler)
        val emptyContainer = activity.findViewById<View>(R.id.favoritesEmptyContainer)
        val emptyMessage = activity.findViewById<TextView>(R.id.favoritesEmptyMessage)
        val browseAllButton = activity.findViewById<Button>(R.id.favoritesBrowseAllButton)
        val toastView = activity.findViewById<TextView>(R.id.toastView)

        // 1. 左键打开主菜单 -> 下移 4 次到第 5 项“我的收藏” -> 按确定打开我的收藏浮层（直播不中断）
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        shadowOf(activity.mainLooper).idle()
        repeat(4) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        }
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(favoritesRecycler)

        assertEquals(View.GONE, menuContainer.visibility)
        assertEquals(View.VISIBLE, secondaryContainer.visibility)
        assertEquals(View.GONE, emptyContainer.visibility)
        assertEquals(0, fakePlayer.stopCount)

        // 核对展示与星标一致：01 自然、15 体育频道
        assertEquals(2, favoritesRecycler.adapter!!.itemCount)
        assertEquals("自然", favoritesRecycler.getChildAt(0).findViewById<TextView>(R.id.channelName).text.toString())
        assertEquals("体育频道", favoritesRecycler.getChildAt(1).findViewById<TextView>(R.id.channelName).text.toString())
        assertEquals(View.VISIBLE, favoritesRecycler.getChildAt(0).findViewById<View>(R.id.channelFavoriteBadge).visibility)
        assertEquals(View.VISIBLE, favoritesRecycler.getChildAt(1).findViewById<View>(R.id.channelFavoriteBadge).visibility)

        // 2. 在我的收藏浮层按返回键 -> 关闭浮层回全屏直播，不退出应用且直播不中断
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, secondaryContainer.visibility)
        assertEquals(false, activity.isFinishing)
        assertEquals(0, fakePlayer.stopCount)

        // 重新打开我的收藏，下移至“体育频道”并短按确定 -> 立即切台播放并关闭浮层
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        shadowOf(activity.mainLooper).idle()
        repeat(4) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        }
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(favoritesRecycler)
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, secondaryContainer.visibility)
        assertEquals(listOf("nature", "sports"), fakePlayer.playedRequests.map { it.channelId })

        // 3. 再次通过主菜单进入“我的收藏”，连续长按取消全部两项收藏
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        shadowOf(activity.mainLooper).idle()
        repeat(4) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        }
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        layoutRecycler(favoritesRecycler)
        // 当前播放 sports，默认聚焦 sports
        sendLongCenterPress(activity)
        assertEquals("已取消收藏 体育频道", toastView.text.toString())
        layoutRecycler(favoritesRecycler)
        assertEquals(1, favoritesRecycler.adapter!!.itemCount)

        // 长按取消最后一项 nature -> 进入空态，展示清晰中文提示且焦点落在“查看全部频道”按钮
        sendLongCenterPress(activity)
        assertEquals("已取消收藏 自然", toastView.text.toString())
        assertEquals(View.VISIBLE, secondaryContainer.visibility)
        assertEquals(View.VISIBLE, emptyContainer.visibility)
        assertTrue(emptyMessage.text.toString().contains("暂无收藏"))
        assertTrue(browseAllButton.isSelected)

        // 4. 在空态按确定键 -> 顺利进入双栏频道列表（全部频道），不丢焦点
        sendShortCenterClick(activity)
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, secondaryContainer.visibility)
        assertEquals(View.VISIBLE, listContainer.visibility)

        // 5. 返回关闭浮层回到全屏，清空收藏后全屏上下键仍可顺畅换台
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, listContainer.visibility)

        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50))
        assertEquals(listOf("nature", "sports", "doc2"), fakePlayer.playedRequests.map { it.channelId })

        controller.pause().stop().destroy()
    }

    @Test
    fun `应用冷启动重启后完整保留本机收藏，另一独立本机目录模拟另一台设备完全不受影响`() = runBlocking {
        val deviceAFile = File(tempFolder.newFolder("tv_a"), "favorites.preferences_pb")
        val deviceBFile = File(tempFolder.newFolder("tv_b"), "favorites.preferences_pb")

        // 设备 A 首次启动：长按确定收藏当前台 nature
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val jobA1 = SupervisorJob()
        val storeA1 = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA1)) { deviceAFile },
        )
        installTestContainer(FakeLivePlayer(), InMemoryChannelMemoryStore(), storeA1)
        val controllerA1 = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activityA1 = controllerA1.get()
        shadowOf(activityA1.mainLooper).idle()
        sendLongCenterPress(activityA1)
        val toastA1 = activityA1.findViewById<TextView>(R.id.toastView)
        awaitOnMainLooper(activityA1) {
            toastA1.visibility == View.VISIBLE && toastA1.text.toString() == "已收藏 自然"
        }
        assertEquals(setOf("nature"), storeA1.getFavoriteChannelIds())
        controllerA1.pause().stop().destroy()
        shadowOf(activityA1.mainLooper).idle()
        jobA1.cancelAndJoin()

        // 设备 A 模拟冷启动重建：仍完整保留 nature 的收藏与星标 ★
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val jobA2 = SupervisorJob()
        val storeA2 = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA2)) { deviceAFile },
        )
        assertEquals(setOf("nature"), storeA2.getFavoriteChannelIds())
        installTestContainer(FakeLivePlayer(), InMemoryChannelMemoryStore(), storeA2)
        val controllerA2 = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activityA2 = controllerA2.get()
        shadowOf(activityA2.mainLooper).idle()
        sendShortCenterClick(activityA2)
        val recyclerA2 = activityA2.findViewById<RecyclerView>(R.id.channelItemRecycler)
        awaitOnMainLooper(activityA2) {
            layoutRecycler(recyclerA2)
            recyclerA2.childCount > 0 &&
                recyclerA2.getChildAt(0).findViewById<View>(R.id.channelFavoriteBadge).visibility == View.VISIBLE
        }
        assertEquals(View.VISIBLE, recyclerA2.getChildAt(0).findViewById<View>(R.id.channelFavoriteBadge).visibility)
        controllerA2.pause().stop().destroy()
        shadowOf(activityA2.mainLooper).idle()
        jobA2.cancelAndJoin()

        // 设备 B 独立目录启动：完全不受设备 A 收藏影响
        server.enqueue(MockResponse().setResponseCode(200).setBody(fourChannelConfig("nature")))
        val jobB = SupervisorJob()
        val storeB = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobB)) { deviceBFile },
        )
        assertTrue(storeB.getFavoriteChannelIds().isEmpty())
        installTestContainer(FakeLivePlayer(), InMemoryChannelMemoryStore(), storeB)
        val controllerB = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activityB = controllerB.get()
        shadowOf(activityB.mainLooper).idle()
        sendShortCenterClick(activityB)
        shadowOf(activityB.mainLooper).idle()
        val recyclerB = activityB.findViewById<RecyclerView>(R.id.channelItemRecycler)
        layoutRecycler(recyclerB)
        assertEquals(View.GONE, recyclerB.getChildAt(0).findViewById<View>(R.id.channelFavoriteBadge).visibility)
        controllerB.pause().stop().destroy()
        shadowOf(activityB.mainLooper).idle()
        jobB.cancelAndJoin()
    }

    private fun awaitOnMainLooper(
        activity: MainActivity,
        timeoutMs: Long = 2_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(activity.mainLooper).idle()
            if (condition()) return
            Thread.sleep(15L)
        }
        shadowOf(activity.mainLooper).idle()
        assertTrue("等待主线程与本地持久化同步超时", condition())
    }

    private fun sendShortCenterClick(activity: MainActivity) {
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
    }

    private fun sendLongCenterPress(activity: MainActivity) {
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        shadowOf(activity.mainLooper).idleFor(
            Duration.ofMillis(CenterKeyLongPressDetector.DEFAULT_LONG_PRESS_TIMEOUT_MS + 50),
        )
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
        shadowOf(activity.mainLooper).idle()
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
        favoritesStore: ChannelFavoritesStore,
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
                channelFavoritesStore = favoritesStore,
            ),
        )
    }

    private fun fourChannelConfig(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 22,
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
