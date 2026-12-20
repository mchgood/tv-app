package com.hometv.app.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.BuildConfig
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.config.CachedConfigRecord
import com.hometv.app.config.CachedConfigRepository
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.FileConfigCacheStore
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.RemoteConfig
import com.hometv.app.playback.DataStoreLineHistoryStore
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
 * Android 6.0 (API 23) 兼容、桌面标识、TV Leanback 入口与 MainActivity 启动展示接缝测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MainActivityLaunchTest {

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
    fun `应用桌面名称为家视，具备图标与 TV Banner，并兼容 Android 6_0 与无触摸屏电视`() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val pm = app.packageManager
        val appInfo = app.applicationInfo

        assertEquals("家视", app.getString(R.string.app_name))
        assertNotEquals(0, appInfo.icon)
        assertNotEquals(0, appInfo.banner)
        assertEquals("https://demo.invalid/config.json", BuildConfig.DEFAULT_CONFIG_URL)

        val pkgInfo = pm.getPackageInfo(app.packageName, PackageManager.GET_CONFIGURATIONS)
        val touchscreenFeature = pkgInfo.reqFeatures?.firstOrNull {
            it.name == PackageManager.FEATURE_TOUCHSCREEN
        }
        assertTrue("应声明 touchscreen 特性", touchscreenFeature != null)
        assertEquals(0, touchscreenFeature!!.flags and android.content.pm.FeatureInfo.FLAG_REQUIRED)

        val leanbackIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
            setPackage(app.packageName)
        }
        val leanbackActivities = pm.queryIntentActivities(leanbackIntent, 0)
        assertTrue("应包含 LEANBACK_LAUNCHER 入口", leanbackActivities.isNotEmpty())

        val launcherIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(app.packageName)
        }
        val launcherActivities = pm.queryIntentActivities(launcherIntent, 0)
        assertTrue("应包含标准 LAUNCHER 入口", launcherActivities.isNotEmpty())
    }

    @Test
    fun `MainActivity 首次启动自动播放默认频道并在首帧后隐藏加载浮层`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig("cctv1")))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()

        assertEquals(1, fakePlayer.playedRequests.size)
        assertEquals("cctv1", fakePlayer.playedRequests.single().channelId)
        assertTrue("播放器应绑定到 PlayerView", fakePlayer.attachedView != null)

        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        assertEquals(View.GONE, activity.findViewById<View>(R.id.loadingOverlay).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.errorOverlayRoot).visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun `首装配置失败与播放失败分别展示规范中文提示并支持重试`() {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig("cctv1")))
        // 全线路失败自动触发 PLAYBACK_ERROR 刷新时服务端无新配置
        server.enqueue(MockResponse().setResponseCode(304))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()

        val errorRoot = activity.findViewById<View>(R.id.errorOverlayRoot)
        val errorTitle = activity.findViewById<TextView>(R.id.errorTitle)
        val errorMessage = activity.findViewById<TextView>(R.id.errorMessage)
        val retryBtn = activity.findViewById<Button>(R.id.errorRetryButton)

        assertEquals(View.VISIBLE, errorRoot.visibility)
        assertEquals("暂时无法获取频道配置", errorTitle.text.toString())
        assertTrue(errorMessage.text.toString().contains("无需手动填写地址"))
        assertEquals("立即重试", retryBtn.text.toString())

        // 触发立即重试 → 拉取配置并自动播放默认台
        retryBtn.performClick()
        shadowOf(activity.mainLooper).idle()
        assertEquals(1, fakePlayer.playedRequests.size)
        assertEquals("cctv1", fakePlayer.playedRequests.single().channelId)

        // 模拟全部线路播放失败 → 展示固定中文故障文案
        fakePlayer.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_500")
        shadowOf(activity.mainLooper).idle()

        assertEquals(View.VISIBLE, errorRoot.visibility)
        assertEquals("当前频道暂时无法播放", errorTitle.text.toString())
        assertEquals("按确定键重试，按上下键切换频道", errorMessage.text.toString())
        assertEquals("重新连接", retryBtn.text.toString())

        // 通过遥控器确定键触发重新连接恢复播放
        val keyHandled = activity.dispatchKeyEvent(
            android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_CENTER),
        )
        assertTrue("故障弹窗状态下确定键应被拦截并触发重试", keyHandled)
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        assertEquals(View.GONE, errorRoot.visibility)
        assertFalse(fakePlayer.playedRequests.size < 2)

        controller.pause().stop().destroy()
    }

    @Test
    fun `全线路失败浮层支持遥控器上下键切台脱离故障台，默认容器注入 DataStoreLineHistoryStore`() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        assertTrue(
            "默认 AppContainer 应提供本机 DataStore 线路历史存储",
            app.appContainer.lineHistoryStore is DataStoreLineHistoryStore,
        )

        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig("cctv1")))
        server.enqueue(MockResponse().setResponseCode(304))
        val fakePlayer = FakeLivePlayer()
        installTestContainer(fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()

        // 默认台 cctv1 失败弹出故障层
        fakePlayer.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        shadowOf(activity.mainLooper).idle()
        val errorRoot = activity.findViewById<View>(R.id.errorOverlayRoot)
        assertEquals(View.VISIBLE, errorRoot.visibility)

        // 按下键脱离故障台切至下一台 nature（推进防抖窗口等待换台生效）
        val handled = activity.dispatchKeyEvent(
            android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN),
        )
        assertTrue("故障弹窗状态下下键应触发切台", handled)
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L))

        assertEquals("nature", fakePlayer.playedRequests.last().channelId)
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, errorRoot.visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun `HomeTvApplication 默认容器装配双版本缓存仓库，且有缓存冷启动时服务 503 仍可先播`() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        assertTrue(
            "默认容器应使用 CachedConfigRepository",
            app.appContainer.configRepository is CachedConfigRepository,
        )
        assertTrue(
            "默认容器应装配 FileConfigCacheStore",
            app.appContainer.configCacheStore is FileConfigCacheStore,
        )

        // 使用独立缓存目录写入有效缓存，再以服务 503 冷启动 MainActivity
        val cacheDir = File(app.filesDir, "test_cached_launch_${System.nanoTime()}")
        val store = FileConfigCacheStore(cacheDir, ioDispatcher = Dispatchers.Unconfined)
        runBlocking {
            store.saveNewCurrent(
                CachedConfigRecord(
                    config = RemoteConfig(
                        schemaVersion = 1,
                        revision = 9,
                        defaultChannelId = "cctv1",
                        channels = listOf(
                            Channel(
                                id = "cctv1",
                                number = 1,
                                name = "综合频道",
                                group = "央视",
                                lines = listOf(
                                    PlaybackLine(id = "l2", url = "https://demo.invalid/cctv1.m3u8", priority = 1),
                                ),
                            ),
                        ),
                    ),
                    etag = "\"rev-9\"",
                    updatedAtMs = 1_000L,
                ),
            )
        }

        server.enqueue(MockResponse().setResponseCode(503))
        val fakePlayer = FakeLivePlayer()
        val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val endpointProvider = DefaultConfigEndpointProvider(overrideUrl = server.url("/config.json").toString())
            val okHttp = OkHttpClient()
            val repo = CachedConfigRepository(
                endpointProvider = endpointProvider,
                fetcher = OkHttpRemoteConfigFetcher(okHttp, ioDispatcher = Dispatchers.Unconfined),
                cacheStore = store,
                backgroundScope = bgScope,
            )
            app.setAppContainerForTest(
                AppContainer(
                    okHttpClient = okHttp,
                    configEndpointProvider = endpointProvider,
                    configRepository = repo,
                    livePlayerFactory = { fakePlayer },
                    configCacheStore = store,
                ),
            )

            val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            val activity = controller.get()
            shadowOf(activity.mainLooper).idle()

            assertEquals(1, fakePlayer.playedRequests.size)
            assertEquals("cctv1", fakePlayer.playedRequests.single().channelId)
            fakePlayer.emitPlayingForLatest()
            shadowOf(activity.mainLooper).idle()

            assertEquals(View.GONE, activity.findViewById<View>(R.id.errorOverlayRoot).visibility)
            assertEquals(View.GONE, activity.findViewById<View>(R.id.loadingOverlay).visibility)

            controller.pause().stop().destroy()
        } finally {
            bgScope.cancel()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun `外部 Intent 传入 EXTRA_CONFIG_URL 仅在 Debug 构建生效，Release 构建严格忽略`() {
        val intent = Intent().apply {
            putExtra(MainActivity.EXTRA_CONFIG_URL, "https://demo.invalid/override.json")
        }

        assertEquals(
            "https://demo.invalid/override.json",
            MainActivity.extractDebugConfigUrlOverride(intent, isDebugBuild = true),
        )
        assertEquals(
            null,
            MainActivity.extractDebugConfigUrlOverride(intent, isDebugBuild = false),
        )
        assertEquals(
            null,
            MainActivity.extractDebugConfigUrlOverride(Intent(), isDebugBuild = true),
        )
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
            ),
        )
    }

    private fun sampleConfig(defaultChannelId: String): String = """
        {
          "schemaVersion": 1,
          "revision": 5,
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
            }
          ],
          "playback": {"firstFrameMs": 5000, "stallMs": 8000, "retryMs": 30000}
        }
    """.trimIndent()
}
