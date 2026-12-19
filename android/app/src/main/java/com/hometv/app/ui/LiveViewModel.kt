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
    private var lastAppliedConfig: RemoteConfig? = null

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
                    handleConfigReady(configState.config)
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

    private fun handleConfigReady(newConfig: RemoteConfig) {
        if (!initialPlaybackTriggered) {
            val target = initialChannelSelector(newConfig)
            if (target != null) {
                initialPlaybackTriggered = true
                lastAppliedConfig = newConfig
                playbackCoordinator.playChannel(target, newConfig.playback)
            }
            return
        }

        if (lastAppliedConfig == newConfig) return
        lastAppliedConfig = newConfig

        when (val playbackState = playbackCoordinator.playbackState.value) {
            is LivePlaybackState.Playing -> reconcileActivePlayback(
                playingChannel = playbackState.channel,
                activeLineId = playbackState.lineId,
                newConfig = newConfig,
            )

            is LivePlaybackState.Connecting -> reconcileActivePlayback(
                playingChannel = playbackState.channel,
                activeLineId = playbackState.lineId,
                newConfig = newConfig,
            )

            is LivePlaybackState.SwitchingLine -> reconcileActivePlayback(
                playingChannel = playbackState.channel,
                activeLineId = playbackState.lineId,
                newConfig = newConfig,
            )

            is LivePlaybackState.AllLinesFailed -> {
                val target = newConfig.channels.firstOrNull { it.id == playbackState.channel.id }
                    ?: newConfig.findDefaultChannel()
                if (target != null) {
                    playbackCoordinator.playChannel(target, newConfig.playback)
                }
            }

            LivePlaybackState.Idle -> {
                val target = initialChannelSelector(newConfig)
                if (target != null) {
                    playbackCoordinator.playChannel(target, newConfig.playback)
                }
            }

            is LivePlaybackState.PausedForLifecycle -> {
                // 休眠/后台期间不主动起播，避免后台出声
            }
        }
    }

    /**
     * 后台配置刷新生效时的直播协调策略：
     * - 当前正在播放的频道仍存在于新配置中，且当前线路地址与请求头仍有效 → 不打断稳定直播；
     * - 当前频道已被新配置删除 → 回退至新配置的默认频道；
     * - 当前频道仍在但当前线路已被下线/替换为新地址 → 切换到新配置下该频道的可用线路。
     */
    private fun reconcileActivePlayback(
        playingChannel: Channel,
        activeLineId: String,
        newConfig: RemoteConfig,
    ) {
        val updatedChannel = newConfig.channels.firstOrNull { it.id == playingChannel.id }
        if (updatedChannel == null) {
            val fallback = newConfig.findDefaultChannel()
            if (fallback != null) {
                playbackCoordinator.playChannel(fallback, newConfig.playback)
            }
            return
        }

        val currentLine = playingChannel.lines.firstOrNull { it.id == activeLineId }
        val currentLineStillValid = currentLine != null && updatedChannel.lines.any { line ->
            line.url == currentLine.url && line.headers == currentLine.headers
        }
        if (currentLineStillValid) {
            // 频道存在且当前播放线路仍然有效，绝不打断稳定直播
            return
        }

        playbackCoordinator.playChannel(updatedChannel, newConfig.playback)
    }

    private fun buildUiState(
        configState: ConfigState,
        playbackState: LivePlaybackState,
        nonErrorOverlay: OverlayLayer,
        toast: String?,
    ): LiveUiState {
        val config = (configState as? ConfigState.Ready)?.config
        val rawChannel = when (playbackState) {
            is LivePlaybackState.Connecting -> playbackState.channel
            is LivePlaybackState.Playing -> playbackState.channel
            is LivePlaybackState.SwitchingLine -> playbackState.channel
            is LivePlaybackState.AllLinesFailed -> playbackState.channel
            is LivePlaybackState.PausedForLifecycle -> playbackState.channel
            LivePlaybackState.Idle -> config?.findDefaultChannel()
        }
        val channel = if (rawChannel != null && config != null) {
            config.channels.firstOrNull { it.id == rawChannel.id } ?: rawChannel
        } else {
            rawChannel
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
