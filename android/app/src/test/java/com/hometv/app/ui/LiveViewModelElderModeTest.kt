package com.hometv.app.ui

import com.hometv.app.channel.InMemoryChannelMemoryStore
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.ConfigSource
import com.hometv.app.config.ConfigState
import com.hometv.app.config.RefreshResult
import com.hometv.app.config.RefreshTrigger
import com.hometv.app.favorites.InMemoryChannelFavoritesStore
import com.hometv.app.model.Channel
import com.hometv.app.model.FeatureFlags
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.RemoteConfig
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.player.FakeLivePlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 票据 #27：LiveViewModel 长辈模式与只看收藏换台范围、清空回退与恢复限定测试（Q41 / A09）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveViewModelElderModeTest {

    @Test
    fun `只看收藏时上下换台仅在收藏内循环，清空收藏自动回退全部允许频道，重新收藏后恢复限定`() =
        runTest(StandardTestDispatcher()) {
            val configFlow = MutableStateFlow(
                sampleConfig(
                    features = FeatureFlags(
                        elder = true,
                        favoritesOnly = true,
                        movies = false,
                        series = false,
                        search = false,
                    ),
                ),
            )
            val favoritesStore = InMemoryChannelFavoritesStore(initialChannelIds = listOf("cctv1", "opera"))
            val player = FakeLivePlayer()
            val vm = LiveViewModel(
                configRepository = MutableConfigRepository(configFlow),
                playbackCoordinator = LivePlaybackCoordinator(player, backgroundScope),
                externalScope = backgroundScope,
                channelMemoryStore = InMemoryChannelMemoryStore(),
                favoritesStore = favoritesStore,
            )

            vm.start()
            runCurrent()
            player.emitPlayingForLatest()
            runCurrent()

            // 1. 初始状态正确透传 elderMode / favoritesOnly / effectiveSwitchableChannels
            assertTrue(vm.uiState.value.elderMode)
            assertTrue(vm.uiState.value.favoritesOnly)
            assertEquals(listOf("cctv1", "opera"), vm.uiState.value.effectiveSwitchableChannels.map { it.id })
            assertEquals("cctv1", vm.uiState.value.currentChannel?.id)

            // 2. 下键应跳过未收藏的 sports，直接切到 opera，再按下键循环回 cctv1
            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("opera", vm.uiState.value.currentChannel?.id)

            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("cctv1", vm.uiState.value.currentChannel?.id)

            // 上键同样仅在收藏内循环回到 opera
            vm.switchToPreviousChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("opera", vm.uiState.value.currentChannel?.id)

            // 3. 清空全部收藏 -> 自动回退到全部 4 个允许频道，绝不困在空列表
            favoritesStore.clear()
            runCurrent()
            assertEquals(
                listOf("cctv1", "sports", "opera", "zjtv"),
                vm.uiState.value.effectiveSwitchableChannels.map { it.id },
            )

            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("zjtv", vm.uiState.value.currentChannel?.id)

            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("cctv1", vm.uiState.value.currentChannel?.id)

            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("sports", vm.uiState.value.currentChannel?.id)

            // 4. 家人重新添加收藏（sports + zjtv）-> 立即恢复仅在收藏范围内循环
            favoritesStore.setFavorite("sports", true)
            favoritesStore.setFavorite("zjtv", true)
            runCurrent()
            assertEquals(listOf("sports", "zjtv"), vm.uiState.value.effectiveSwitchableChannels.map { it.id })

            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("zjtv", vm.uiState.value.currentChannel?.id)

            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("sports", vm.uiState.value.currentChannel?.id)
        }

    @Test
    fun `已收藏频道从配置被删除后自动回退全部允许频道，且切回标准模式完整恢复标准状态`() =
        runTest(StandardTestDispatcher()) {
            val configFlow = MutableStateFlow(
                sampleConfig(
                    features = FeatureFlags(elder = true, favoritesOnly = true),
                ),
            )
            // 仅收藏一个不存在于允许列表中的旧频道 ID
            val favoritesStore = InMemoryChannelFavoritesStore(initialChannelIds = listOf("deleted-old-channel"))
            val player = FakeLivePlayer()
            val vm = LiveViewModel(
                configRepository = MutableConfigRepository(configFlow),
                playbackCoordinator = LivePlaybackCoordinator(player, backgroundScope),
                externalScope = backgroundScope,
                channelMemoryStore = InMemoryChannelMemoryStore(),
                favoritesStore = favoritesStore,
            )

            vm.start()
            runCurrent()
            player.emitPlayingForLatest()
            runCurrent()

            // 已收藏频道全部不可用 -> 自动回退到全部 4 个频道
            assertEquals(
                listOf("cctv1", "sports", "opera", "zjtv"),
                vm.uiState.value.effectiveSwitchableChannels.map { it.id },
            )
            vm.switchToNextChannel()
            advanceTimeBy(LiveViewModel.DEFAULT_SWITCH_DEBOUNCE_MS + 50L)
            runCurrent()
            assertEquals("sports", vm.uiState.value.currentChannel?.id)

            // 长辈模式下输入不存在频道号 -> 简化中文提示
            vm.onDigitPressed(9)
            vm.onDigitPressed(9)
            vm.confirmDigitInput()
            runCurrent()
            assertEquals("没有这个台，按上下换台", vm.uiState.value.toastMessage)

            // 切回标准模式 -> elderMode 与 favoritesOnly 均为 false
            configFlow.value = sampleConfig(features = FeatureFlags())
            runCurrent()
            assertFalse(vm.uiState.value.elderMode)
            assertFalse(vm.uiState.value.favoritesOnly)
            assertEquals(4, vm.uiState.value.effectiveSwitchableChannels.size)
        }

    private fun sampleConfig(features: FeatureFlags): RemoteConfig = RemoteConfig(
        schemaVersion = 1,
        revision = 27,
        defaultChannelId = "cctv1",
        channels = listOf(
            channel("cctv1", 1, "CCTV-1 综合", "央视"),
            channel("sports", 5, "CCTV-5 体育", "体育"),
            channel("opera", 11, "CCTV-11 戏曲", "戏曲"),
            channel("zjtv", 20, "浙江卫视", "卫视"),
        ),
        features = features,
    )

    private fun channel(id: String, number: Int, name: String, group: String): Channel = Channel(
        id = id,
        number = number,
        name = name,
        group = group,
        lines = listOf(PlaybackLine("l-$id", "https://demo.invalid/$id.m3u8", 1)),
    )

    private class MutableConfigRepository(
        private val configFlow: MutableStateFlow<RemoteConfig>,
    ) : ConfigRepository {
        private val _state = MutableStateFlow<ConfigState>(ConfigState.Loading)
        override val configState: StateFlow<ConfigState> = _state.asStateFlow()

        override suspend fun initialize() {
            _state.value = ConfigState.Ready(configFlow.value, ConfigSource.NETWORK)
            configFlow.collect { cfg ->
                _state.value = ConfigState.Ready(cfg, ConfigSource.NETWORK)
            }
        }

        override suspend fun refreshNow(trigger: RefreshTrigger): RefreshResult = RefreshResult.NotModified

        override suspend fun rollbackToPrevious(): Boolean = false
    }
}
