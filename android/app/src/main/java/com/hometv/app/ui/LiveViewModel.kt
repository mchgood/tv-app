package com.hometv.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hometv.app.channel.ChannelMemoryStore
import com.hometv.app.channel.ChannelNavigator
import com.hometv.app.channel.DigitInputBuffer
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.ConfigState
import com.hometv.app.config.RefreshTrigger
import com.hometv.app.model.Channel
import com.hometv.app.model.ProgramGuideInfo
import com.hometv.app.model.RemoteConfig
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.ui.overlay.ChannelInfoBarTimer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * 直播主界面状态协调 ViewModel：
 * 协调远端配置状态流、频道切换/记忆/数字直达与播放状态流，供后续 03/04/08/09 按扩展点接入。
 */
class LiveViewModel(
    private val configRepository: ConfigRepository,
    private val playbackCoordinator: LivePlaybackCoordinator,
    externalScope: CoroutineScope? = null,
    private val initialChannelSelector: ((RemoteConfig) -> Channel?)? = null,
    private val channelMemoryStore: ChannelMemoryStore? = null,
    private val channelNavigator: ChannelNavigator = ChannelNavigator(),
    private val switchDebounceMs: Long = DEFAULT_SWITCH_DEBOUNCE_MS,
    digitConfirmDelayMs: Long = DigitInputBuffer.DEFAULT_CONFIRM_DELAY_MS,
    maxDigitLength: Int = DigitInputBuffer.DEFAULT_MAX_DIGITS,
    private val toastDurationMs: Long = DEFAULT_TOAST_DURATION_MS,
    infoBarHideDelayMs: Long = ChannelInfoBarTimer.DEFAULT_HIDE_DELAY_MS,
    private val programGuideProvider: ((Channel) -> ProgramGuideInfo?)? = null,
) : ViewModel() {

    private val scope: CoroutineScope = externalScope ?: viewModelScope

    private val _activeNonErrorOverlay = MutableStateFlow(OverlayLayer.NONE)
    private val _toastMessage = MutableStateFlow<String?>(null)
    private val _selectedChannel = MutableStateFlow<Channel?>(null)
    private val digitInputBuffer = DigitInputBuffer(
        scope = scope,
        confirmDelayMs = digitConfirmDelayMs,
        maxDigits = maxDigitLength,
        onConfirm = { digits -> handleDigitConfirm(digits) },
    )
    private val channelInfoBarTimer = ChannelInfoBarTimer(
        scope = scope,
        hideDelayMs = infoBarHideDelayMs,
    )

    private val _uiState = MutableStateFlow(LiveUiState())
    val uiState: StateFlow<LiveUiState> = _uiState.asStateFlow()

    private var started: Boolean = false
    private var initialPlaybackTriggered: Boolean = false
    private var pendingSwitchJob: Job? = null
    private var toastDismissJob: Job? = null

    init {
        val baseFlow = combine(
            configRepository.configState,
            playbackCoordinator.playbackState,
            _activeNonErrorOverlay,
            _toastMessage,
        ) { configState, playbackState, nonErrorOverlay, toast ->
            BaseSnapshot(configState, playbackState, nonErrorOverlay, toast)
        }

        scope.launch {
            combine(
                baseFlow,
                _selectedChannel,
                digitInputBuffer.input,
                channelInfoBarTimer.isVisible,
            ) { base, selectedChannel, digitInput, infoBarVisible ->
                buildUiState(
                    configState = base.configState,
                    playbackState = base.playbackState,
                    nonErrorOverlay = base.nonErrorOverlay,
                    toast = base.toast,
                    selectedChannel = selectedChannel,
                    digitInput = digitInput,
                    infoBarTimerVisible = infoBarVisible,
                )
            }.collect { snapshot ->
                _uiState.value = snapshot
            }
        }

        scope.launch {
            configRepository.configState.collect { configState ->
                if (configState is ConfigState.Ready && !initialPlaybackTriggered) {
                    val target = resolveInitialChannel(configState.config)
                    if (target != null) {
                        initialPlaybackTriggered = true
                        _selectedChannel.value = target
                        channelInfoBarTimer.show()
                        playbackCoordinator.playChannel(target, configState.config.playback)
                    }
                }
            }
        }
    }

    /**
     * 冷启动入口：拉取远端配置并在就绪后优先恢复上次直播频道，缺省回退默认频道（免登录、免填地址）。
     */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            configRepository.initialize()
        }
    }

    /**
     * 遥控器上键 / 频道+：按远端配置顺序循环切到上一频道（带快速连切防抖）。
     */
    fun switchToPreviousChannel() {
        switchRelative(next = false)
    }

    /**
     * 遥控器下键 / 频道-：按远端配置顺序循环切到下一频道（带快速连切防抖）。
     */
    fun switchToNextChannel() {
        switchRelative(next = true)
    }

    /**
     * 遥控器数字键输入（0..9）：回显已输入数字，超时或达最大位数自动确认切台。
     */
    fun onDigitPressed(digit: Int) {
        if (_uiState.value.config == null) return
        digitInputBuffer.appendDigit(digit)
    }

    /**
     * 遥控器确定键在数字输入中立即提交切台；无待提交数字时返回 false 交由原逻辑处理。
     */
    fun confirmDigitInput(): Boolean = digitInputBuffer.confirmNow()

    /**
     * 遥控器返回键在数字输入中取消当前数字缓冲；无待取消数字时返回 false。
     */
    fun cancelDigitInput(): Boolean {
        if (!digitInputBuffer.hasInput()) return false
        digitInputBuffer.clear()
        return true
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
     * 直接切换并播放指定频道（供数字直达与后续 03/04 频道列表、收藏页调用）。
     */
    fun playChannel(channel: Channel) {
        digitInputBuffer.clear()
        pendingSwitchJob?.cancel()
        pendingSwitchJob = null
        _selectedChannel.value = channel
        channelInfoBarTimer.show()
        commitChannelPlayback(channel)
    }

    /**
     * 手动唤起或刷新换台信息栏（重置 3 秒自动隐藏计时）。
     */
    fun showInfoBar() {
        if (_uiState.value.currentChannel != null && _uiState.value.activeOverlay == OverlayLayer.NONE) {
            channelInfoBarTimer.show()
        }
    }

    /**
     * 手动立即隐藏换台信息栏（例如按返回键或打开其他浮层）。
     */
    fun hideInfoBar() {
        channelInfoBarTimer.hide()
    }

    fun setOverlay(layer: OverlayLayer) {
        if (layer != OverlayLayer.ERROR) {
            if (layer != OverlayLayer.NONE) {
                channelInfoBarTimer.hide()
            }
            _activeNonErrorOverlay.value = layer
        }
    }

    fun showToast(message: String?, autoDismissMs: Long? = null) {
        toastDismissJob?.cancel()
        toastDismissJob = null
        _toastMessage.value = message
        if (!message.isNullOrBlank() && autoDismissMs != null && autoDismissMs > 0L) {
            toastDismissJob = scope.launch {
                delay(autoDismissMs)
                if (_toastMessage.value == message) {
                    _toastMessage.value = null
                }
            }
        }
    }

    fun onHostStart() {
        playbackCoordinator.onHostStart()
    }

    fun onHostStop() {
        pendingSwitchJob?.cancel()
        pendingSwitchJob = null
        digitInputBuffer.clear()
        channelInfoBarTimer.cancel()
        playbackCoordinator.onHostStop()
    }

    override fun onCleared() {
        super.onCleared()
        pendingSwitchJob?.cancel()
        toastDismissJob?.cancel()
        digitInputBuffer.clear()
        channelInfoBarTimer.cancel()
        playbackCoordinator.release()
    }

    private suspend fun resolveInitialChannel(config: RemoteConfig): Channel? {
        if (initialChannelSelector != null) {
            return initialChannelSelector.invoke(config)
        }
        val savedChannelId = runCatching { channelMemoryStore?.getLastLiveChannelId() }.getOrNull()
        return channelNavigator.resolveInitialChannel(config, savedChannelId)
    }

    private fun switchRelative(next: Boolean) {
        val config = _uiState.value.config ?: return
        digitInputBuffer.clear()
        val baseChannelId = _selectedChannel.value?.id ?: _uiState.value.currentChannel?.id
        val target = if (next) {
            channelNavigator.next(config.channels, baseChannelId)
        } else {
            channelNavigator.previous(config.channels, baseChannelId)
        } ?: return

        _selectedChannel.value = target
        channelInfoBarTimer.show()
        pendingSwitchJob?.cancel()
        if (switchDebounceMs <= 0L) {
            pendingSwitchJob = null
            commitChannelPlayback(target)
            return
        }

        pendingSwitchJob = scope.launch {
            delay(switchDebounceMs)
            pendingSwitchJob = null
            commitChannelPlayback(target)
        }
    }

    private fun handleDigitConfirm(rawDigits: String) {
        val config = _uiState.value.config ?: return
        val matched = channelNavigator.findByDigitInput(config.channels, rawDigits)
        if (matched == null) {
            showToast(CHANNEL_NOT_FOUND_MESSAGE, autoDismissMs = toastDurationMs)
            return
        }
        playChannel(matched)
    }

    private fun commitChannelPlayback(channel: Channel) {
        val currentPlayback = playbackCoordinator.playbackState.value
        val alreadyPlayingTarget =
            currentPlayback is LivePlaybackState.Playing && currentPlayback.channel.id == channel.id
        if (!alreadyPlayingTarget) {
            val policy = _uiState.value.config?.playback
            if (policy != null) {
                playbackCoordinator.playChannel(channel, policy)
            } else {
                playbackCoordinator.playChannel(channel)
            }
        }
        persistLastLiveChannel(channel.id)
    }

    private fun persistLastLiveChannel(channelId: String) {
        val store = channelMemoryStore ?: return
        scope.launch {
            runCatching {
                store.saveLastLiveChannelId(channelId)
            }
        }
    }

    private fun buildUiState(
        configState: ConfigState,
        playbackState: LivePlaybackState,
        nonErrorOverlay: OverlayLayer,
        toast: String?,
        selectedChannel: Channel?,
        digitInput: String,
        infoBarTimerVisible: Boolean,
    ): LiveUiState {
        val config = (configState as? ConfigState.Ready)?.config
        val playbackChannel = when (playbackState) {
            is LivePlaybackState.Connecting -> playbackState.channel
            is LivePlaybackState.Playing -> playbackState.channel
            is LivePlaybackState.SwitchingLine -> playbackState.channel
            is LivePlaybackState.AllLinesFailed -> playbackState.channel
            is LivePlaybackState.PausedForLifecycle -> playbackState.channel
            LivePlaybackState.Idle -> null
        }

        val isPendingSwitch = selectedChannel != null && selectedChannel.id != playbackChannel?.id
        val channel = selectedChannel ?: playbackChannel ?: config?.findDefaultChannel()
        val lineId = if (isPendingSwitch) {
            null
        } else {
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

            playbackState is LivePlaybackState.AllLinesFailed && !isPendingSwitch ->
                ErrorOverlayState.ChannelPlaybackFailed(channel = playbackState.channel)

            else -> null
        }

        val effectiveOverlay = if (errorOverlay != null) OverlayLayer.ERROR else nonErrorOverlay
        val effectiveInfoBarVisible =
            infoBarTimerVisible && channel != null && effectiveOverlay == OverlayLayer.NONE
        val programGuide = channel?.let { targetChannel ->
            runCatching { programGuideProvider?.invoke(targetChannel) }.getOrNull()
        }

        return LiveUiState(
            isLoadingConfig = configState is ConfigState.Loading,
            isBufferingPlayback = isPendingSwitch ||
                playbackState is LivePlaybackState.Connecting ||
                playbackState is LivePlaybackState.SwitchingLine,
            config = config,
            currentChannel = channel,
            currentLineId = lineId,
            playbackState = playbackState,
            activeOverlay = effectiveOverlay,
            errorOverlay = errorOverlay,
            toastMessage = toast,
            digitInput = digitInput,
            infoBarVisible = effectiveInfoBarVisible,
            currentProgramGuide = programGuide,
        )
    }

    private data class BaseSnapshot(
        val configState: ConfigState,
        val playbackState: LivePlaybackState,
        val nonErrorOverlay: OverlayLayer,
        val toast: String?,
    )

    companion object {
        /**
         * 快速连续换台防抖窗口：兼顾单次点击跟手性与连按上下键仅起播最后选定频道。
         */
        const val DEFAULT_SWITCH_DEBOUNCE_MS = 220L

        /**
         * 通用轻提示自动隐藏时长（对齐 prototype/tv.js）。
         */
        const val DEFAULT_TOAST_DURATION_MS = 1_800L

        const val CHANNEL_NOT_FOUND_MESSAGE = "没有这个频道"
    }
}
