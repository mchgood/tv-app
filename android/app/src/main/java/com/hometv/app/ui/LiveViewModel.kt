package com.hometv.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.hometv.app.channel.ChannelMemoryStore
import com.hometv.app.channel.ChannelNavigator
import com.hometv.app.channel.DigitInputBuffer
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.ConfigSource
import com.hometv.app.config.ConfigState
import com.hometv.app.config.RefreshResult
import com.hometv.app.config.RefreshTrigger
import com.hometv.app.favorites.ChannelFavoritesStore
import com.hometv.app.favorites.InMemoryChannelFavoritesStore
import com.hometv.app.model.Programme
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.model.ProgramGuideInfo
import com.hometv.app.model.RemoteConfig
import com.hometv.app.model.restricted
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.ui.overlay.ChannelInfoBarTimer
import com.hometv.app.ui.overlay.MainMenuItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * 直播主界面状态协调 ViewModel：
 * 协调远端配置状态流、配置热更新不中断稳定播放、频道切换/记忆/数字直达与播放状态流，供后续 03/04/08/09 按扩展点接入。
 */
class LiveViewModel(
    private val configRepository: ConfigRepository,
    private val playbackCoordinator: LivePlaybackCoordinator,
    externalScope: CoroutineScope? = null,
    private val initialChannelSelector: ((RemoteConfig) -> Channel?)? = null,
    private val channelMemoryStore: ChannelMemoryStore? = null,
    private val favoritesStore: ChannelFavoritesStore = InMemoryChannelFavoritesStore(),
    private val channelNavigator: ChannelNavigator = ChannelNavigator(),
    private val switchDebounceMs: Long = DEFAULT_SWITCH_DEBOUNCE_MS,
    digitConfirmDelayMs: Long = DigitInputBuffer.DEFAULT_CONFIRM_DELAY_MS,
    maxDigitLength: Int = DigitInputBuffer.DEFAULT_MAX_DIGITS,
    private val toastDurationMs: Long = DEFAULT_TOAST_DURATION_MS,
    infoBarHideDelayMs: Long = ChannelInfoBarTimer.DEFAULT_HIDE_DELAY_MS,
    private val programGuideProvider: ((Channel) -> ProgramGuideInfo?)? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val savedFamily: () -> com.hometv.app.model.FamilyRules? = { null },
    private val deviceConfigFlow: Flow<RemoteConfig?> = flowOf(null),
) : ViewModel() {

    private val scope: CoroutineScope = externalScope ?: viewModelScope

    private val _activeNonErrorOverlay = MutableStateFlow(OverlayLayer.NONE)
    private val _toastMessage = MutableStateFlow<String?>(null)
    private val _selectedChannel = MutableStateFlow<Channel?>(null)
    private val _favoriteChannelIds = MutableStateFlow<Set<String>>(emptySet())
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
    private var lastAppliedConfig: RemoteConfig? = null
    private var pendingSwitchJob: Job? = null
    private var toastDismissJob: Job? = null
    private val lastErrorRefreshAtMs = mutableMapOf<String, Long>()

    private val effectiveConfigState: Flow<ConfigState> = combine(
        configRepository.configState,
        deviceConfigFlow,
    ) { publicState, deviceConfig ->
        // 设备分组配置优先于公开配置生效；设备服务故障、禁用或未配置时自动回退公开配置，不阻塞直播
        if (deviceConfig != null) {
            ConfigState.Ready(
                config = deviceConfig.restricted(deviceConfig.family),
                source = ConfigSource.NETWORK,
            )
        } else {
            if (publicState is ConfigState.Ready) publicState.copy(config = publicState.config.restricted(savedFamily() ?: publicState.config.family)) else publicState
        }
    }

    init {
        val baseFlow = combine(
            effectiveConfigState,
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
                _favoriteChannelIds,
                channelInfoBarTimer.isVisible,
            ) { base, selectedChannel, digitInput, favoriteIds, infoBarVisible ->
                buildUiState(
                    configState = base.configState,
                    playbackState = base.playbackState,
                    nonErrorOverlay = base.nonErrorOverlay,
                    toast = base.toast,
                    selectedChannel = selectedChannel,
                    digitInput = digitInput,
                    favoriteChannelIds = favoriteIds,
                    infoBarTimerVisible = infoBarVisible,
                )
            }.collect { snapshot ->
                _uiState.value = snapshot
            }
        }

        scope.launch {
            runCatching {
                favoritesStore.favoriteChannelIds.collect { ids ->
                    _favoriteChannelIds.value = ids
                }
            }
        }

        scope.launch {
            effectiveConfigState.collect { configState ->
                if (configState is ConfigState.Ready) {
                    handleConfigReady(configState.config)
                }
            }
        }

        scope.launch {
            playbackCoordinator.playbackState.collect { playbackState ->
                if (playbackState is LivePlaybackState.AllLinesFailed) {
                    if (playbackState.channel.id == replayId) returnToLive()
                    else triggerPlaybackErrorConfigRefreshIfAllowed(playbackState.channel.id)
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

    /**
     * 全屏按左键打开左侧主菜单（不中断当前直播）。
     */
    fun openMainMenu() {
        if (_uiState.value.errorOverlay != null) return
        digitInputBuffer.clear()
        channelInfoBarTimer.hide()
        _activeNonErrorOverlay.value = OverlayLayer.MAIN_MENU
    }

    /**
     * 全屏短按确定键打开双栏频道列表（不中断当前直播）。
     */
    fun openChannelList() {
        if (_uiState.value.errorOverlay != null) return
        val channels = _uiState.value.config?.channels.orEmpty()
        if (channels.isEmpty()) return
        digitInputBuffer.clear()
        channelInfoBarTimer.hide()
        _activeNonErrorOverlay.value = OverlayLayer.CHANNEL_LIST
    }

    /**
     * 打开“我的收藏”面板（不中断当前直播）。
     */
    fun openFavorites() {
        if (_uiState.value.errorOverlay != null) return
        digitInputBuffer.clear()
        channelInfoBarTimer.hide()
        _activeNonErrorOverlay.value = OverlayLayer.FAVORITES
    }

    /**
     * 打开高级播放菜单（默认收起，打开不中断当前直播）。
     */
    fun openPlayerOptions() {
        if (_uiState.value.elderMode) return
        if (_uiState.value.errorOverlay != null) return
        digitInputBuffer.clear()
        channelInfoBarTimer.hide()
        _activeNonErrorOverlay.value = OverlayLayer.PLAYER_OPTIONS
    }

    /**
     * 手动切换当前直播频道至指定播放线路。
     */
    fun selectPlaybackLine(lineId: String): Boolean {
        if (replay != null) return false
        return playbackCoordinator.selectLine(lineId)
    }

    /**
     * 手动刷新远端配置：刷新中及失败均不中断当前稳定直播，并通过轻提示反馈结果。
     */
    fun refreshConfigManually(onComplete: ((RefreshResult) -> Unit)? = null) {
        scope.launch {
            val result = runCatching {
                configRepository.refreshNow(RefreshTrigger.MANUAL)
            }.getOrElse {
                RefreshResult.Failed("MANUAL_REFRESH_ERROR")
            }
            val message = when (result) {
                is RefreshResult.Updated -> "配置已更新（版本 ${result.revision}）"
                RefreshResult.NotModified -> "当前已是最新配置"
                is RefreshResult.Rejected -> "远端配置格式异常，继续使用当前配置"
                is RefreshResult.Failed -> "刷新配置失败，继续播放当前内容"
            }
            showToast(message, autoDismissMs = DEFAULT_AUTO_DISMISS_TOAST_MS)
            onComplete?.invoke(result)
        }
    }

    /**
     * 切换当前正在观看频道的本机收藏状态，并弹出清晰中文反馈。
     */
    fun toggleCurrentChannelFavorite() {
        val current = _uiState.value.currentChannel ?: return
        toggleChannelFavorite(current)
    }

    /**
     * 切换指定频道的本机收藏状态，并弹出清晰中文反馈（绝不向远端上传）。
     */
    fun toggleChannelFavorite(channel: Channel) {
        scope.launch {
            val nowFavorited = runCatching {
                favoritesStore.toggleFavorite(channel.id)
            }.getOrNull() ?: return@launch
            val message = if (nowFavorited) {
                formatFavoritedMessage(channel.name)
            } else {
                formatUnfavoritedMessage(channel.name)
            }
            showToast(message, autoDismissMs = toastDurationMs)
        }
    }

    /**
     * 关闭当前导航浮层回到全屏直播（不中断当前直播）。
     */
    fun closeOverlay() {
        _activeNonErrorOverlay.value = OverlayLayer.NONE
    }

    /**
     * 从双栏频道列表选择频道：
     * - 若选中当前正在播放的频道，仅关闭浮层回到直播，不重复重载播放器；
     * - 若选中新频道，立即切台、持久化频道记忆并关闭浮层。
     */
    fun selectChannelFromList(channel: Channel) {
        closeOverlay()
        val currentPlayback = playbackCoordinator.playbackState.value
        val alreadyActiveTarget = when (currentPlayback) {
            is LivePlaybackState.Playing -> currentPlayback.channel.id == channel.id
            is LivePlaybackState.Connecting -> currentPlayback.channel.id == channel.id
            is LivePlaybackState.SwitchingLine -> currentPlayback.channel.id == channel.id
            else -> false
        }
        if (alreadyActiveTarget) {
            digitInputBuffer.clear()
            pendingSwitchJob?.cancel()
            pendingSwitchJob = null
            _selectedChannel.value = channel
            return
        }
        playChannel(channel)
    }

    /**
     * 主菜单 7 项点击分发：
     * - 电视直播：关闭主菜单回到直播；
     * - 电影 / 电视剧 / 搜索：有可用片库且功能开启时打开对应浮层，浏览期间不中断直播；
     * - 我的收藏：直接打开本机收藏浮层；
     * - 设置：优先调用回调打开设置面板，未接入时友好提示且不中断直播；
     * - 观看历史：打开本机记录，不中断直播。
     */
    fun onMainMenuItemSelected(
        item: MainMenuItem,
        onOpenMovies: ((List<com.hometv.app.model.CatalogSource>) -> Unit)? = null,
        onOpenSeries: ((List<com.hometv.app.model.CatalogSource>) -> Unit)? = null,
        onOpenSearch: ((List<com.hometv.app.model.CatalogSource>) -> Unit)? = null,
        onOpenHistory: (() -> Unit)? = null,
        onOpenSettings: (() -> Unit)? = null,
    ) {
        when (item) {
            MainMenuItem.LIVE_TV -> closeOverlay()
            MainMenuItem.MOVIES -> {
                val config = uiState.value.config
                if (config == null || !config.features.movies || config.catalogs.isEmpty() || onOpenMovies == null) {
                    showToast("暂无可用电影片库")
                } else {
                    closeOverlay()
                    onOpenMovies(config.catalogs)
                }
            }
            MainMenuItem.SERIES -> {
                val config = uiState.value.config
                if (config == null || !config.features.series || config.catalogs.isEmpty() || onOpenSeries == null) {
                    showToast("暂无可用电视剧片库")
                } else {
                    closeOverlay()
                    onOpenSeries(config.catalogs)
                }
            }
            MainMenuItem.SEARCH -> {
                val config = uiState.value.config
                if (config == null || !config.features.search || onOpenSearch == null) {
                    showToast(SEARCH_UNAVAILABLE_MESSAGE, autoDismissMs = toastDurationMs)
                } else {
                    closeOverlay()
                    onOpenSearch(config.catalogs)
                }
            }

            MainMenuItem.FAVORITES -> openFavorites()

            MainMenuItem.HISTORY -> {
                if (onOpenHistory != null) {
                    closeOverlay()
                    onOpenHistory()
                } else showToast(NO_HISTORY_MESSAGE, autoDismissMs = toastDurationMs)
            }

            MainMenuItem.SETTINGS -> {
                if (onOpenSettings != null) {
                    onOpenSettings()
                } else {
                    showToast(SETTINGS_COMING_SOON_MESSAGE, autoDismissMs = toastDurationMs)
                }
            }
        }
    }
    fun setOverlay(layer: OverlayLayer) {
        if (layer != OverlayLayer.ERROR) {
            if (layer != OverlayLayer.NONE) {
                channelInfoBarTimer.hide()
            }
            _activeNonErrorOverlay.value = layer
        }
    }

    fun showToast(message: String?, autoDismissMs: Long? = DEFAULT_AUTO_DISMISS_TOAST_MS) {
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

    private var replayId: String? = null
    private var replay: Programme? = null

    fun playReplay(row: Programme) {
        val config = _uiState.value.config ?: return
        val channel = _uiState.value.currentChannel ?: return
        val now = clockMs() / 1000
        if (!row.canReplay(now) || row !in config.schedule.today(channel.id, now)) return
        pendingSwitchJob?.cancel()
        digitInputBuffer.clear()
        hideInfoBar()
        replay = row
        val id = "replay:" + channel.id
        replayId = id
        playbackCoordinator.playChannel(
            channel.copy(id = id, lines = listOf(PlaybackLine(id, requireNotNull(row.replayUrl)))),
            config.playback,
        )
        showToast("正在回看 · ${row.title}　返回键恢复直播")
    }

    fun returnToLive(): Boolean {
        if (replay == null) return false
        val config = lastAppliedConfig ?: return false
        val target = config.channels.firstOrNull { it.id == _selectedChannel.value?.id }
            ?: config.findDefaultChannel() ?: return false
        showToast(null)
        playChannel(target)
        return true
    }

    private suspend fun handleConfigReady(newConfig: RemoteConfig) {
        if (newConfig.channels.isEmpty()) {
            pendingSwitchJob?.cancel()
            lastAppliedConfig = newConfig
            initialPlaybackTriggered = false
            _selectedChannel.value = null
            replay = null
            replayId = null
            playbackCoordinator.clearChannel()
            showToast("没有允许观看的频道，请联系维护者")
            return
        }
        if (!initialPlaybackTriggered) {
            val target = resolveInitialChannel(newConfig)
            if (target != null) {
                initialPlaybackTriggered = true
                lastAppliedConfig = newConfig
                _selectedChannel.value = target
                channelInfoBarTimer.show()
                playbackCoordinator.playChannel(target, newConfig.playback)
            }
            return
        }

        if (lastAppliedConfig == newConfig) return
        lastAppliedConfig = newConfig
        playbackCoordinator.updatePolicy(newConfig.playback)

        // 如果当前用户正在等待防抖换台，刷新待选频道元数据但不强行打断
        val pendingSelected = _selectedChannel.value
        if (pendingSelected != null) {
            newConfig.channels.firstOrNull { it.id == pendingSelected.id }?.let { updated ->
                _selectedChannel.value = updated
            }
        }

        replay?.let { row ->
            if (row !in newConfig.schedule.today(row.channelId, clockMs() / 1000)) returnToLive()
            return
        }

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
                    _selectedChannel.value = target
                    playbackCoordinator.playChannel(target, newConfig.playback)
                }
            }

            LivePlaybackState.Idle -> {
                val target = resolveInitialChannel(newConfig)
                if (target != null) {
                    _selectedChannel.value = target
                    playbackCoordinator.playChannel(target, newConfig.playback)
                }
            }

            is LivePlaybackState.PausedForLifecycle -> {
                // 休眠/后台期间不主动起播，避免后台出声；但同步暂停态目标频道，使唤醒后使用最新线路或新默认台
                val updated = newConfig.channels.firstOrNull { it.id == playbackState.channel.id }
                if (updated != null) {
                    playbackCoordinator.updateChannelDefinition(updated)
                    _selectedChannel.value = updated
                } else {
                    val fallback = newConfig.findDefaultChannel()
                    if (fallback != null) {
                        playbackCoordinator.updatePausedChannel(fallback)
                        _selectedChannel.value = fallback
                    }
                }
            }
        }
    }

    /**
     * 当当前频道所有播放线路均失效时，按同频道每 retryMs 最多一次的节流保护触发远端配置刷新换线。
     */
    private fun triggerPlaybackErrorConfigRefreshIfAllowed(channelId: String) {
        val activeConfig = _uiState.value.config ?: lastAppliedConfig ?: return
        val throttleMs = activeConfig.playback.retryMs.coerceAtLeast(1L)
        val now = clockMs()
        val lastAt = lastErrorRefreshAtMs[channelId]
        if (lastAt != null && now - lastAt < throttleMs) {
            return
        }
        lastErrorRefreshAtMs[channelId] = now
        scope.launch {
            configRepository.refreshNow(RefreshTrigger.PLAYBACK_ERROR)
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
                _selectedChannel.value = fallback
                playbackCoordinator.playChannel(fallback, newConfig.playback)
            }
            return
        }

        val currentLine = playingChannel.lines.firstOrNull { it.id == activeLineId }
        val currentLineStillValid = currentLine != null && updatedChannel.lines.any { line ->
            line.url == currentLine.url && line.headers == currentLine.headers
        }
        if (currentLineStillValid) {
            // 频道存在且当前播放线路仍然有效：更新频道备用线路定义，但绝不打断稳定直播
            playbackCoordinator.updateChannelDefinition(updatedChannel)
            return
        }

        _selectedChannel.value = updatedChannel
        playbackCoordinator.playChannel(updatedChannel, newConfig.playback)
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
        val favoriteIds = _favoriteChannelIds.value
        val favoritesOnly = config.features.favoritesOnly
        val target = if (next) {
            channelNavigator.nextInEffectiveRange(
                allowedChannels = config.channels,
                favoriteChannelIds = favoriteIds,
                favoritesOnly = favoritesOnly,
                currentChannelId = baseChannelId,
            )
        } else {
            channelNavigator.previousInEffectiveRange(
                allowedChannels = config.channels,
                favoriteChannelIds = favoriteIds,
                favoritesOnly = favoritesOnly,
                currentChannelId = baseChannelId,
            )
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
            showToast(
                ElderModePolicy.channelNotFoundMessage(config.features.elder),
                autoDismissMs = toastDurationMs,
            )
            return
        }
        playChannel(matched)
    }

    private fun commitChannelPlayback(channel: Channel) {
        if (lastAppliedConfig?.channels?.contains(channel) == false) return
        if (replay != null) showToast(null)
        replay = null
        replayId = null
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
        favoriteChannelIds: Set<String>,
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
        val baseChannel = selectedChannel ?: playbackChannel ?: config?.findDefaultChannel()
        val channel = if (baseChannel != null && config != null) {
            config.channels.firstOrNull { it.id == baseChannel.id } ?: config.findDefaultChannel()
        } else {
            baseChannel
        }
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

        val elderMode = config?.features?.elder == true
        val favoritesOnly = config?.features?.favoritesOnly == true
        val effectiveSwitchableChannels = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = config?.channels.orEmpty(),
            favoriteChannelIds = favoriteChannelIds,
            favoritesOnly = favoritesOnly,
        )

        val errorOverlay: ErrorOverlayState? = when {
            configState is ConfigState.FirstInstallFailed -> ErrorOverlayState.FirstInstallConfigFailed(
                safeCode = configState.safeCode,
                nextRetryAtMs = configState.nextRetryAtMs,
            )

            playbackState is LivePlaybackState.AllLinesFailed && !isPendingSwitch ->
                ErrorOverlayState.ChannelPlaybackFailed(
                    channel = playbackState.channel,
                    message = if (elderMode) {
                        ElderModePolicy.playbackErrorCopy(elderMode = true).message
                    } else {
                        playbackState.message
                    },
                )

            else -> null
        }

        val effectiveOverlay = if (errorOverlay != null) OverlayLayer.ERROR else nonErrorOverlay
        val effectiveInfoBarVisible =
            infoBarTimerVisible && channel != null && effectiveOverlay == OverlayLayer.NONE
        val programGuide = channel?.let { targetChannel ->
            runCatching { programGuideProvider?.invoke(targetChannel) }.getOrNull()
                ?: config?.schedule?.info(targetChannel.id, clockMs() / 1000)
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
            favoriteChannelIds = favoriteChannelIds,
            infoBarVisible = effectiveInfoBarVisible,
            currentProgramGuide = programGuide,
            elderMode = elderMode,
            favoritesOnly = favoritesOnly,
            effectiveSwitchableChannels = effectiveSwitchableChannels,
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

        /**
         * 未显式指定时长时的默认轻提示自动消失时长，防止提示常驻屏幕。
         */
        const val DEFAULT_AUTO_DISMISS_TOAST_MS = 3_000L

        const val CHANNEL_NOT_FOUND_MESSAGE = "没有这个频道"
        const val VOD_COMING_SOON_MESSAGE = "点播功能即将上线"
        const val SEARCH_UNAVAILABLE_MESSAGE = "当前暂不可使用搜索功能"
        const val NO_HISTORY_MESSAGE = "暂无观看历史"
        const val SETTINGS_COMING_SOON_MESSAGE = "设置功能即将上线"
        const val NO_PROGRAM_GUIDE_MESSAGE = "暂无节目单"

        fun formatFavoritedMessage(channelName: String): String = "已收藏 $channelName"

        fun formatUnfavoritedMessage(channelName: String): String = "已取消收藏 $channelName"
    }
}
