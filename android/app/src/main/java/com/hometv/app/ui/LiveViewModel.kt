package com.hometv.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.ConfigState
import com.hometv.app.config.RefreshTrigger
import com.hometv.app.model.Channel
import com.hometv.app.model.RemoteConfig
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 直播主界面状态协调 ViewModel：
 * 协调远端配置状态流与播放状态流，供后续 02/03/04/08/09 按扩展点接入。
 */
class LiveViewModel(
    private val configRepository: ConfigRepository,
    private val playbackCoordinator: LivePlaybackCoordinator,
    externalScope: CoroutineScope? = null,
    private val initialChannelSelector: (RemoteConfig) -> Channel? = { it.findDefaultChannel() },
) : ViewModel() {

    private val scope: CoroutineScope = externalScope ?: viewModelScope

    private val _activeNonErrorOverlay = MutableStateFlow(OverlayLayer.NONE)
    private val _toastMessage = MutableStateFlow<String?>(null)
    private val _uiState = MutableStateFlow(LiveUiState())
    val uiState: StateFlow<LiveUiState> = _uiState.asStateFlow()

    private var started: Boolean = false
    private var initialPlaybackTriggered: Boolean = false

    init {
        scope.launch {
            combine(
                configRepository.configState,
                playbackCoordinator.playbackState,
                _activeNonErrorOverlay,
                _toastMessage,
            ) { configState, playbackState, nonErrorOverlay, toast ->
                buildUiState(configState, playbackState, nonErrorOverlay, toast)
            }.collect { snapshot ->
                _uiState.value = snapshot
            }
        }

        scope.launch {
            configRepository.configState.collect { configState ->
                if (configState is ConfigState.Ready) {
                    val config = configState.config
                    if (!initialPlaybackTriggered) {
                        val target = initialChannelSelector(config)
                        if (target != null) {
                            initialPlaybackTriggered = true
                            playbackCoordinator.playChannel(target, config.playback)
                        }
                    } else {
                        playbackCoordinator.updatePolicy(config.playback)
                        val activeChannelId = _uiState.value.currentChannel?.id
                        if (activeChannelId != null) {
                            config.channels.firstOrNull { it.id == activeChannelId }?.let { updated ->
                                playbackCoordinator.updateChannelDefinition(updated)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 冷启动入口：拉取远端配置并在就绪后自动播放默认频道（免登录、免填地址）。
     */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            configRepository.initialize()
        }
    }

    /**
     * 故障弹窗按确定键/点击重试按钮。
     */
    fun onRetryPressed() {
        when (_uiState.value.errorOverlay) {
            is ErrorOverlayState.FirstInstallConfigFailed -> {
                scope.launch {
                    configRepository.refreshNow(RefreshTrigger.MANUAL)
                }
            }

            is ErrorOverlayState.ChannelPlaybackFailed -> {
                playbackCoordinator.retryCurrentChannel()
            }

            null -> Unit
        }
    }

    /**
     * 供后续票据（02/03/04）切换频道时调用。
     */
    fun playChannel(channel: Channel) {
        val policy = _uiState.value.config?.playback
        if (policy != null) {
            playbackCoordinator.playChannel(channel, policy)
        } else {
            playbackCoordinator.playChannel(channel)
        }
    }

    /**
     * 切换至上一频道（循环），保障全线路失败状态下仍可通过遥控器上键脱离故障频道。
     */
    fun switchToPreviousChannel() {
        switchChannelByDelta(-1)
    }

    /**
     * 切换至下一频道（循环），保障全线路失败状态下仍可通过遥控器下键脱离故障频道。
     */
    fun switchToNextChannel() {
        switchChannelByDelta(+1)
    }

    private fun switchChannelByDelta(delta: Int) {
        val channels = _uiState.value.config?.channels.orEmpty()
        if (channels.isEmpty()) return
        val currentId = _uiState.value.currentChannel?.id
        val currentIndex = channels.indexOfFirst { it.id == currentId }
        val targetIndex = if (currentIndex < 0) {
            0
        } else {
            (currentIndex + delta).mod(channels.size)
        }
        playChannel(channels[targetIndex])
    }

    fun setOverlay(layer: OverlayLayer) {
        if (layer != OverlayLayer.ERROR) {
            _activeNonErrorOverlay.value = layer
        }
    }

    fun showToast(message: String?) {
        _toastMessage.value = message
    }

    fun onHostStart() {
        playbackCoordinator.onHostStart()
    }

    fun onHostStop() {
        playbackCoordinator.onHostStop()
    }

    override fun onCleared() {
        super.onCleared()
        playbackCoordinator.release()
    }

    private fun buildUiState(
        configState: ConfigState,
        playbackState: LivePlaybackState,
        nonErrorOverlay: OverlayLayer,
        toast: String?,
    ): LiveUiState {
        val config = (configState as? ConfigState.Ready)?.config
        val channel = when (playbackState) {
            is LivePlaybackState.Connecting -> playbackState.channel
            is LivePlaybackState.Playing -> playbackState.channel
            is LivePlaybackState.SwitchingLine -> playbackState.channel
            is LivePlaybackState.AllLinesFailed -> playbackState.channel
            is LivePlaybackState.PausedForLifecycle -> playbackState.channel
            LivePlaybackState.Idle -> config?.findDefaultChannel()
        }
        val lineId = when (playbackState) {
            is LivePlaybackState.Connecting -> playbackState.channel
            is LivePlaybackState.Playing -> playbackState.channel
            is LivePlaybackState.SwitchingLine -> playbackState.channel
            else -> null
        }?.let {
            when (playbackState) {
                is LivePlaybackState.Connecting -> playbackState.lineId
                is LivePlaybackState.Playing -> playbackState.lineId
                is LivePlaybackState.SwitchingLine -> playbackState.lineId
                else -> null
            }
        }

        val errorOverlay: ErrorOverlayState? = when {
            configState is ConfigState.FirstInstallFailed -> ErrorOverlayState.FirstInstallConfigFailed(
                safeCode = configState.safeCode,
                nextRetryAtMs = configState.nextRetryAtMs,
            )

            playbackState is LivePlaybackState.AllLinesFailed -> ErrorOverlayState.ChannelPlaybackFailed(
                channel = playbackState.channel,
                message = playbackState.message,
            )

            else -> null
        }

        val effectiveOverlay = if (errorOverlay != null) OverlayLayer.ERROR else nonErrorOverlay

        return LiveUiState(
            isLoadingConfig = configState is ConfigState.Loading,
            isBufferingPlayback = playbackState is LivePlaybackState.Connecting ||
                playbackState is LivePlaybackState.SwitchingLine,
            config = config,
            currentChannel = channel,
            currentLineId = lineId,
            playbackState = playbackState,
            activeOverlay = effectiveOverlay,
            errorOverlay = errorOverlay,
            toastMessage = toast,
        )
    }
}
