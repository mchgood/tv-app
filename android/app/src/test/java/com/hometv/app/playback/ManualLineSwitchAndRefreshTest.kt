package com.hometv.app.playback

import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.ConfigSource
import com.hometv.app.config.ConfigState
import com.hometv.app.config.RefreshResult
import com.hometv.app.config.RefreshTrigger
import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.model.RemoteConfig
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.ui.LiveViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 票据 25 手动选线与手动刷新远端配置不中断直播测试（JVM 边界）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManualLineSwitchAndRefreshTest {

    @Test
    fun `手动切换播放线路立即起播目标线路，失败后仍可自动切往其余备用线路`() = runTest {
        val player = FakeLivePlayer()
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
        )
        val channel = Channel(
            id = "cctv1",
            number = 1,
            name = "CCTV-1 综合",
            group = "央视",
            lines = listOf(
                PlaybackLine(id = "l1", url = "https://demo.invalid/l1.m3u8", priority = 1),
                PlaybackLine(id = "l2", url = "https://demo.invalid/l2.m3u8", priority = 2),
                PlaybackLine(id = "l3", url = "https://demo.invalid/l3.m3u8", priority = 3),
            ),
        )

        coordinator.playChannel(channel, PlaybackPolicy())
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(LivePlaybackState.Playing(channel, "l1"), coordinator.playbackState.value)

        // 手动切至线路 l3
        assertTrue(coordinator.selectLine("l3"))
        runCurrent()
        assertEquals("l3", player.playedRequests.last().lineId)
        assertEquals(LivePlaybackState.SwitchingLine(channel, "l3"), coordinator.playbackState.value)

        // 若手动选中的线路 l3 播放失败，仍应自动回退至剩余线路 l1
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_L3")
        runCurrent()
        assertEquals("l1", player.playedRequests.last().lineId)

        // 非法线路编号安全返回 false 且不打断当前状态
        assertFalse(coordinator.selectLine("non-existent"))
    }

    @Test
    fun `手动刷新远端配置在更新成功与网络失败时均不中断当前稳定直播`() = runTest {
        val initialConfig = sampleConfig(revision = 1)
        val fakeRepo = ScriptedConfigRepository(initialConfig)
        val player = FakeLivePlayer()
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
        )
        val vm = LiveViewModel(
            configRepository = fakeRepo,
            playbackCoordinator = coordinator,
            externalScope = backgroundScope,
        )

        vm.start()
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(1, player.playedRequests.size)
        assertEquals(0, player.stopCount)

        // 场景一：手动刷新失败（如超时/503）
        fakeRepo.nextRefreshAction = { RefreshResult.Failed("HTTP_503") }
        vm.refreshConfigManually()
        runCurrent()

        assertEquals(RefreshTrigger.MANUAL, fakeRepo.lastTrigger)
        assertEquals("刷新失败不得停播", 0, player.stopCount)
        assertEquals("刷新失败不得重启当前频道", 1, player.playedRequests.size)
        assertTrue(vm.uiState.value.toastMessage.orEmpty().contains("失败"))

        // 场景二：手动刷新拉取到新版本但当前频道与当前线路仍有效
        fakeRepo.nextRefreshAction = {
            fakeRepo.emitConfig(sampleConfig(revision = 2))
            RefreshResult.Updated(2)
        }
        vm.refreshConfigManually()
        runCurrent()

        assertEquals("有效配置热更新不得打断稳定直播", 0, player.stopCount)
        assertEquals("当前线路仍有效时不得重复起播", 1, player.playedRequests.size)
        assertEquals(2, vm.uiState.value.config?.revision)
        assertTrue(vm.uiState.value.toastMessage.orEmpty().contains("已更新"))
    }

    private fun sampleConfig(revision: Int): RemoteConfig = RemoteConfig(
        schemaVersion = 1,
        revision = revision,
        defaultChannelId = "cctv1",
        channels = listOf(
            Channel(
                id = "cctv1",
                number = 1,
                name = "CCTV-1 综合",
                group = "央视",
                lines = listOf(
                    PlaybackLine(id = "l1", url = "https://demo.invalid/l1.m3u8", priority = 1),
                    PlaybackLine(id = "l2", url = "https://demo.invalid/l2.m3u8", priority = 2),
                ),
            ),
        ),
    )

    private class ScriptedConfigRepository(initial: RemoteConfig) : ConfigRepository {
        private val _state = MutableStateFlow<ConfigState>(ConfigState.Ready(initial, ConfigSource.CACHE))
        override val configState: StateFlow<ConfigState> = _state

        var lastTrigger: RefreshTrigger? = null
        var nextRefreshAction: suspend () -> RefreshResult = { RefreshResult.NotModified }

        override suspend fun initialize() = Unit

        override suspend fun refreshNow(trigger: RefreshTrigger): RefreshResult {
            lastTrigger = trigger
            return nextRefreshAction()
        }

        override suspend fun rollbackToPrevious(): Boolean = false

        fun emitConfig(config: RemoteConfig) {
            _state.value = ConfigState.Ready(config, ConfigSource.NETWORK)
        }
    }
}
