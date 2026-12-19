package com.hometv.app.device

import android.content.Context
import android.widget.FrameLayout
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.ConfigSource
import com.hometv.app.config.ConfigState
import com.hometv.app.config.RefreshResult
import com.hometv.app.config.RefreshTrigger
import com.hometv.app.model.Channel
import com.hometv.app.model.FeatureFlags
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.RemoteConfig
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.power.AutoStartManager
import com.hometv.app.power.AutoStartPreferences
import com.hometv.app.ui.LiveViewModel
import com.hometv.app.ui.overlay.MainMenuItem
import com.hometv.app.ui.overlay.MainMenuOverlayController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

/**
 * 票据 #16：家庭分组与差异化配置 Android 端集成单测（A09 / A11）。
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
@Config(sdk = [23])
class FamilyGroupConfigIntegrationTest {

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `两台设备分属不同家庭分组互不干扰，移组后仅目标设备切换且本机自启偏好独立保留`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val app = RuntimeEnvironment.getApplication()

        val publicConfig = RemoteConfig(
            schemaVersion = 1,
            revision = 1,
            defaultChannelId = "global-1",
            channels = listOf(
                Channel(
                    id = "global-1",
                    number = 1,
                    name = "公开综合",
                    group = "直播",
                    lines = listOf(PlaybackLine("g1-1", "https://demo.invalid/global1.m3u8", 1)),
                ),
            ),
        )

        val parentsGroupConfigJson = """
            {
              "schemaVersion": 1,
              "revision": 1,
              "defaultChannelId": "parents-opera",
              "channels": [
                {
                  "id": "parents-opera",
                  "number": 1,
                  "name": "戏曲频道",
                  "group": "长辈",
                  "lines": [{"id": "p1-1", "url": "https://demo.invalid/parents-opera.m3u8", "priority": 1}]
                },
                {
                  "id": "parents-news",
                  "number": 2,
                  "name": "新闻频道",
                  "group": "资讯",
                  "lines": [{"id": "p2-1", "url": "https://demo.invalid/parents-news.m3u8", "priority": 1}]
                }
              ],
              "features": {"elder": true, "favoritesOnly": false, "movies": false, "series": true, "search": false}
            }
        """.trimIndent()

        val livingRoomGroupConfigJson = """
            {
              "schemaVersion": 1,
              "revision": 1,
              "defaultChannelId": "living-hd",
              "channels": [
                {
                  "id": "living-hd",
                  "number": 8,
                  "name": "客厅高清",
                  "group": "高清",
                  "lines": [{"id": "l1-1", "url": "http://192.168.10.2/living-hd.m3u8", "priority": 1}]
                }
              ],
              "features": {"elder": false, "favoritesOnly": true, "movies": true, "series": true, "search": true}
            }
        """.trimIndent()

        val tokenToDeviceId = ConcurrentHashMap<String, String>()
        val deviceGroup = ConcurrentHashMap<String, String>()
        var nextDeviceIndex = 1

        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val auth = request.getHeader("Authorization") ?: return MockResponse().setResponseCode(401)
                    val deviceId = tokenToDeviceId.computeIfAbsent(auth) {
                        val id = "tv-${nextDeviceIndex++}"
                        deviceGroup[id] = if (id == "tv-1") "parents" else "living"
                        id
                    }
                    return when (request.path) {
                        "/v1/devices" -> MockResponse().setBody(
                            """{"deviceId":"$deviceId","graceDays":30,"expiresAt":9999999999999}"""
                        )

                        "/v1/config" -> {
                            val group = deviceGroup[deviceId]
                            val cfgJson = if (group == "parents") parentsGroupConfigJson else livingRoomGroupConfigJson
                            MockResponse().setBody(
                                """{"deviceId":"$deviceId","graceDays":30,"expiresAt":9999999999999,"config":$cfgJson}"""
                            )
                        }

                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()

            val prefsA = app.getSharedPreferences("device_a_group_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
            val prefsB = app.getSharedPreferences("device_b_group_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
            val accessA = DeviceAccess(prefsA, OkHttpClient(), server.url("/")) { 1_000L }
            val accessB = DeviceAccess(prefsB, OkHttpClient(), server.url("/")) { 1_000L }

            // 两台设备各自刷新拿到对应家庭分组配置
            accessA.refresh()
            accessB.refresh()

            // 两台设备各自独立的本机开机自启偏好
            val autoStartPrefsA = InMemoryAutoStartPreferences(initial = false)
            val autoStartPrefsB = InMemoryAutoStartPreferences(initial = false)
            val autoStartA = AutoStartManager(app, autoStartPrefsA) { _, _, _ -> }
            val autoStartB = AutoStartManager(app, autoStartPrefsB) { _, _, _ -> }
            autoStartA.setAutoStartEnabled(true)
            assertTrue(autoStartA.isAutoStartEnabled())
            assertFalse(autoStartB.isAutoStartEnabled())

            val playerA = FakeLivePlayer()
            val playerB = FakeLivePlayer()
            val vmA = LiveViewModel(
                configRepository = FixedPublicConfigRepository(publicConfig),
                playbackCoordinator = LivePlaybackCoordinator(playerA, backgroundScope),
                externalScope = backgroundScope,
                deviceConfigFlow = accessA.configs(),
            )
            val vmB = LiveViewModel(
                configRepository = FixedPublicConfigRepository(publicConfig),
                playbackCoordinator = LivePlaybackCoordinator(playerB, backgroundScope),
                externalScope = backgroundScope,
                deviceConfigFlow = accessB.configs(),
            )

            vmA.start()
            vmB.start()
            runCurrent()

            // 设备 A 生效“父母家”分组配置（默认戏曲频道、长辈模式开启、电影与搜索隐藏）
            assertEquals("parents-opera", playerA.playedRequests.last().channelId)
            assertEquals("https://demo.invalid/parents-opera.m3u8", playerA.playedRequests.last().url)
            assertEquals(
                FeatureFlags(elder = true, favoritesOnly = false, movies = false, series = true, search = false),
                vmA.uiState.value.config?.features,
            )

            // 验证主菜单响应分组功能开关（设备 A 隐藏电影与搜索，设备 B 保留全部）
            val menuA = MainMenuOverlayController(FrameLayout(app), {}, {})
            vmA.openMainMenu()
            runCurrent()
            menuA.render(vmA.uiState.value)
            assertFalse(menuA.visibleItems().contains(MainMenuItem.MOVIES))
            assertFalse(menuA.visibleItems().contains(MainMenuItem.SEARCH))
            assertTrue(menuA.visibleItems().contains(MainMenuItem.SERIES))
            // 遥控器下键应跳过隐藏的“电影”直接聚焦“电视剧”
            assertEquals(MainMenuItem.LIVE_TV, menuA.getFocusedItem())
            menuA.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
            assertEquals(MainMenuItem.SERIES, menuA.getFocusedItem())
            // 继续下键跳过隐藏的“搜索”直接聚焦“我的收藏”
            menuA.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN))
            assertEquals(MainMenuItem.FAVORITES, menuA.getFocusedItem())

            // 设备 B 生效“客厅”分组配置（默认客厅高清、受限内网源、只看收藏开启）
            assertEquals("living-hd", playerB.playedRequests.last().channelId)
            assertEquals("http://192.168.10.2/living-hd.m3u8", playerB.playedRequests.last().url)
            assertEquals(
                FeatureFlags(elder = false, favoritesOnly = true, movies = true, series = true, search = true),
                vmB.uiState.value.config?.features,
            )
            playerA.emitPlayingForLatest()
            playerB.emitPlayingForLatest()
            runCurrent()

            // 维护者将设备 A（tv-1）移至“客厅”分组，仅设备 A 刷新到新分组，设备 B 不受影响
            deviceGroup["tv-1"] = "living"
            accessA.refresh()
            accessB.refresh()
            runCurrent()

            assertEquals("living-hd", vmA.uiState.value.config?.defaultChannelId)
            assertEquals("living-hd", playerA.playedRequests.last().channelId)
            assertEquals("http://192.168.10.2/living-hd.m3u8", playerA.playedRequests.last().url)
            assertEquals(true, vmA.uiState.value.config?.features?.movies)
            assertEquals("living-hd", vmB.uiState.value.config?.defaultChannelId)
            assertEquals("设备 B 未变更配置不应重播", 1, playerB.playedRequests.size)

            // 移组后两台设备的开机自启偏好互不干扰
            assertTrue("设备 A 的自启偏好应独立保留为开启", autoStartA.isAutoStartEnabled())
            assertFalse("设备 B 的自启偏好应独立保留为关闭", autoStartB.isAutoStartEnabled())
        }
    }

    @Test
    fun `设备服务故障或设备禁用撤销受限配置时，公开配置回退独立生效不阻塞直播`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val app = RuntimeEnvironment.getApplication()

        val publicConfig = RemoteConfig(
            schemaVersion = 1,
            revision = 2,
            defaultChannelId = "public-cctv1",
            channels = listOf(
                Channel(
                    id = "public-cctv1",
                    number = 1,
                    name = "公开综合台",
                    group = "直播",
                    lines = listOf(PlaybackLine("pub-1", "https://demo.invalid/public-cctv1.m3u8", 1)),
                ),
            ),
        )

        MockWebServer().use { server ->
            // 首次设备服务 503 故障
            server.enqueue(MockResponse().setResponseCode(503))
            server.start()

            val prefs = app.getSharedPreferences("device_fallback_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
            val access = DeviceAccess(prefs, OkHttpClient(), server.url("/")) { 1_000L }
            access.refresh()

            val player = FakeLivePlayer()
            val vm = LiveViewModel(
                configRepository = FixedPublicConfigRepository(publicConfig),
                playbackCoordinator = LivePlaybackCoordinator(player, backgroundScope),
                externalScope = backgroundScope,
                deviceConfigFlow = access.configs(),
            )
            vm.start()
            runCurrent()

            // 设备服务不可达时，公开配置独立起播，绝不阻塞
            assertEquals("public-cctv1", player.playedRequests.last().channelId)
            assertEquals("https://demo.invalid/public-cctv1.m3u8", player.playedRequests.last().url)
            player.emitPlayingForLatest()
            runCurrent()

            // 设备服务恢复并下发分组专属配置
            server.enqueue(MockResponse().setBody("""{"deviceId":"tv-9","graceDays":30,"expiresAt":9999999999999}"""))
            server.enqueue(
                MockResponse().setBody(
                    """{"deviceId":"tv-9","graceDays":30,"expiresAt":9999999999999,"config":{"schemaVersion":1,"revision":2,"defaultChannelId":"group-only","channels":[{"id":"group-only","number":1,"name":"分组专属台","group":"专属","lines":[{"id":"g-1","url":"https://demo.invalid/group-only.m3u8","priority":1}]}]}}"""
                )
            )
            access.refresh()
            runCurrent()
            assertEquals("group-only", player.playedRequests.last().channelId)
            player.emitPlayingForLatest()
            runCurrent()

            // 收到禁用 403 后立即撤销受限分组配置，自动回退到公开配置继续直播
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"code":"DEVICE_DISABLED"}"""))
            val notice = access.refresh()
            assertTrue(notice!!.contains("禁用"))
            runCurrent()

            assertEquals("public-cctv1", vm.uiState.value.config?.defaultChannelId)
            assertEquals("public-cctv1", player.playedRequests.last().channelId)
            assertEquals("https://demo.invalid/public-cctv1.m3u8", player.playedRequests.last().url)
        }
    }

    private class FixedPublicConfigRepository(
        private val config: RemoteConfig,
    ) : ConfigRepository {
        private val _state = MutableStateFlow<ConfigState>(ConfigState.Loading)
        override val configState: StateFlow<ConfigState> = _state.asStateFlow()

        override suspend fun initialize() {
            _state.value = ConfigState.Ready(config, ConfigSource.NETWORK)
        }

        override suspend fun refreshNow(trigger: RefreshTrigger): RefreshResult =
            RefreshResult.NotModified

        override suspend fun rollbackToPrevious(): Boolean = false
    }

    private class InMemoryAutoStartPreferences(initial: Boolean) : AutoStartPreferences {
        private val state = MutableStateFlow(initial)
        override val autoStartEnabled: Flow<Boolean> = state.asStateFlow()
        override suspend fun isAutoStartEnabled(): Boolean = state.value
        override suspend fun setAutoStartEnabled(enabled: Boolean) {
            state.value = enabled
        }
    }
}
