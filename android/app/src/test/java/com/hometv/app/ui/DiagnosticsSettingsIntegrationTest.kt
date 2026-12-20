package com.hometv.app.ui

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
import com.hometv.app.diagnostics.DataStoreDiagnosticsConsentStore
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.power.AutoStartManager
import com.hometv.app.power.DataStoreAutoStartPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/**
 * 设置面板“允许远程故障诊断”开关与隐私说明端到端验证（Android 6.0 / API 23）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class DiagnosticsSettingsIntegrationTest {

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
    fun `设置面板默认关闭远程故障诊断并展示隐私说明，遥控切换授权状态不中断直播`() {
        server.enqueue(MockResponse().setResponseCode(200).setBody(sampleConfig()))
        val fakePlayer = FakeLivePlayer()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        testScopes += ioScope

        val autoStartStore = DataStoreAutoStartPreferences(
            PreferenceDataStoreFactory.create(
                scope = ioScope,
                produceFile = { File(tempFolder.newFolder(), "autostart.preferences_pb") },
            ),
        )
        val consentStore = DataStoreDiagnosticsConsentStore(
            PreferenceDataStoreFactory.create(
                scope = ioScope,
                produceFile = { File(tempFolder.newFolder(), "diag_consent.preferences_pb") },
            ),
        )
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
                autoStartManager = AutoStartManager(context = app, preferences = autoStartStore),
                diagnosticsConsentStore = consentStore,
            ),
        )

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(activity.mainLooper).idle()
        fakePlayer.emitPlayingForLatest()
        shadowOf(activity.mainLooper).idle()

        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU)))
        shadowOf(activity.mainLooper).idle()

        val diagRow = activity.findViewById<View>(R.id.settingsDiagnosticsItem)
        val diagValue = activity.findViewById<TextView>(R.id.settingsDiagnosticsValue)
        val diagHint = activity.findViewById<TextView>(R.id.settingsDiagnosticsHint)

        assertEquals("默认必须显示已关闭", "已关闭", diagValue.text.toString())
        assertTrue(diagHint.text.toString().contains("默认关闭"))
        assertTrue(diagHint.text.toString().contains("绝不上报观看历史、搜索记录、播放地址或访问凭据"))
        assertFalse(runBlocking { consentStore.isConsentEnabled() })

        // 切换为开启
        diagRow.performClick()
        waitUntil(activity) { diagValue.text.toString() == "已开启" }
        assertTrue(runBlocking { consentStore.isConsentEnabled() })
        assertEquals("切换诊断开关不得中断直播", 0, fakePlayer.stopCount)

        // 再次切换回关闭
        diagRow.performClick()
        waitUntil(activity) { diagValue.text.toString() == "已关闭" }
        assertFalse(runBlocking { consentStore.isConsentEnabled() })
        assertEquals(0, fakePlayer.stopCount)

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
