package com.hometv.app.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.power.AutoStartManager
import com.hometv.app.power.BootCompletedReceiver
import com.hometv.app.power.DataStoreAutoStartPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * MainActivity 设置面板（开机自启）与休眠恢复生命周期端到端接缝测试（Android 6.0 / API 23）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class SettingsAndPowerLifecycleIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private val testScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        app.resetAppContainerForTest()
        testScopes.forEach { it.cancel() }
        testScopes.clear()
        server.shutdown()
    }

    @Test
    fun `遥控器打开设置面板可查看并切换开机自动启动，展示厂商限制提示并按返回键回到直播`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig()))
        val fakePlayer = FakeLivePlayer()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        installTestContainer(app, fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        // 按菜单键打开设置面板
        val opened = activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
        assertTrue("菜单键应打开设置面板", opened)
        shadowOf(activity.mainLooper).idle()

        val settingsRoot = activity.findViewById<View>(R.id.settingsOverlayRoot)
        val autoStartRow = activity.findViewById<View>(R.id.settingsAutoStartItem)
        val autoStartValue = activity.findViewById<TextView>(R.id.settingsAutoStartValue)
        val autoStartHint = activity.findViewById<TextView>(R.id.settingsAutoStartHint)

        assertEquals(View.VISIBLE, settingsRoot.visibility)
        assertTrue("开机自动启动条目应默认获焦", autoStartRow.hasFocus())
        assertEquals(R.id.settingsUpdate, autoStartRow.nextFocusDownId)
        val update = activity.findViewById<View>(R.id.settingsUpdate)
        assertTrue(update.isFocusable && update.performClick())
        shadowOf(activity.mainLooper).idle()
        assertEquals(0, fakePlayer.stopCount)
        assertEquals("已关闭", autoStartValue.text.toString())
        assertEquals(
            "开机自启受部分电视厂商系统限制，关闭或受限时可从桌面手动打开",
            autoStartHint.text.toString(),
        )

        val receiverComponent = ComponentName(app, BootCompletedReceiver::class.java)

        // 点击/确定切换开启
        autoStartRow.performClick()
        waitUntil(activity) { autoStartValue.text.toString() == "已开启" }

        assertEquals("已开启", autoStartValue.text.toString())
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            app.packageManager.getComponentEnabledSetting(receiverComponent),
        )

        // 再次切换关闭
        autoStartRow.performClick()
        waitUntil(activity) { autoStartValue.text.toString() == "已关闭" }

        assertEquals("已关闭", autoStartValue.text.toString())
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            app.packageManager.getComponentEnabledSetting(receiverComponent),
        )

        // 按返回键关闭设置面板
        val backed = activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        assertTrue("设置面板打开时返回键应关闭面板", backed)
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, settingsRoot.visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun `从左侧主菜单点击设置项可直接打开设置面板且不误触切换，按返回键回到直播`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig()))
        val fakePlayer = FakeLivePlayer()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        installTestContainer(app, fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        val menuContainer = activity.findViewById<View>(R.id.mainMenuContainer)
        val settingsRoot = activity.findViewById<View>(R.id.settingsOverlayRoot)
        val autoStartValue = activity.findViewById<TextView>(R.id.settingsAutoStartValue)

        // 全屏按左键呼出主菜单，移至末项“设置”并按确定（含 DOWN/UP 完整按键）
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.VISIBLE, menuContainer.visibility)

        repeat(6) {
            assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        }
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)))
        shadowOf(activity.mainLooper).idle()

        assertEquals(View.GONE, menuContainer.visibility)
        assertEquals(View.VISIBLE, settingsRoot.visibility)
        assertEquals("主菜单进入设置时不应因确定键抬起误切换自启状态", "已关闭", autoStartValue.text.toString())
        assertEquals(0, fakePlayer.stopCount)

        // 按返回键关闭设置回到全屏直播
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        shadowOf(activity.mainLooper).idle()
        assertEquals(View.GONE, settingsRoot.visibility)
        assertEquals(View.GONE, menuContainer.visibility)

        controller.pause().stop().destroy()
    }

    @Test
    fun `MainActivity 休眠息屏与进入后台立即停播，唤醒与返回前台仅重连一次无双重声音`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig()))
        val fakePlayer = FakeLivePlayer()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        installTestContainer(app, fakePlayer)

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        assertEquals(1, fakePlayer.playedRequests.size)
        assertEquals(0, fakePlayer.stopCount)

        // 模拟休眠：先息屏广播，随后 Activity onStop
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(activity.mainLooper).idle()
        controller.pause().stop()
        shadowOf(activity.mainLooper).idle()

        assertEquals("休眠与进后台应立即停播且幂等", 1, fakePlayer.stopCount)

        // 模拟唤醒：亮屏广播 + Activity onStart/onResume
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(activity.mainLooper).idle()
        assertEquals("Activity 回到前台前不应提前起播", 1, fakePlayer.playedRequests.size)

        controller.start().resume()
        shadowOf(activity.mainLooper).idle()
        assertEquals("恢复前台后应仅重连一次当前频道，无双重声音", 2, fakePlayer.playedRequests.size)
        assertEquals("cctv1", fakePlayer.playedRequests.last().channelId)

        controller.pause().stop().destroy()
    }

    @Test
    fun `厂商系统限制修改自启组件时展示中文提示且不影响直播与手动启动`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig()))
        val fakePlayer = FakeLivePlayer()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        installTestContainer(
            app = app,
            fakePlayer = fakePlayer,
            blockComponentUpdate = true,
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
        shadowOf(activity.mainLooper).idle()

        val autoStartRow = activity.findViewById<View>(R.id.settingsAutoStartItem)
        val toastView = activity.findViewById<TextView>(R.id.toastView)
        autoStartRow.performClick()
        waitUntil(activity) { toastView.visibility == View.VISIBLE }

        assertEquals(
            "当前电视系统限制应用修改自启，仍可从桌面手动打开",
            toastView.text.toString(),
        )
        assertEquals("自启受限不应中断正在进行的直播", 0, fakePlayer.stopCount)

        // 自启受限轻提示应在 3000ms 后自动消失，不常驻画面
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(LiveViewModel.DEFAULT_AUTO_DISMISS_TOAST_MS + 100L))
        assertEquals("自启受限提示应自动消失", View.GONE, toastView.visibility)

        controller.pause().stop().destroy()
    }

    private fun waitUntil(activity: MainActivity, timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(activity.mainLooper).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        shadowOf(activity.mainLooper).idle()
    }

    private fun installTestContainer(
        app: HomeTvApplication,
        fakePlayer: FakeLivePlayer,
        blockComponentUpdate: Boolean = false,
    ) {
        val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        testScopes += ioScope
        val prefsFile = File(tempFolder.newFolder(), "settings_integration.preferences_pb")
        val prefs = DataStoreAutoStartPreferences(
            PreferenceDataStoreFactory.create(scope = ioScope, produceFile = { prefsFile }),
        )
        val autoStartManager = if (blockComponentUpdate) {
            AutoStartManager(
                context = app,
                preferences = prefs,
                componentStateSetter = { _, _, _ ->
                    throw SecurityException("Vendor ROM restriction")
                },
            )
        } else {
            AutoStartManager(context = app, preferences = prefs)
        }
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
                autoStartManager = autoStartManager,
            ),
        )
    }

    private fun sampleConfig(): String = """
        {
          "schemaVersion": 1,
          "revision": 6,
          "defaultChannelId": "cctv1",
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
}
