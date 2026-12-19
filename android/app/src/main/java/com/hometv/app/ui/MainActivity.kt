package com.hometv.app.ui

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hometv.app.BuildConfig
import com.hometv.app.model.allowsVod
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.config.CachedConfigRepository
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.FileConfigCacheStore
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.RemoteConfigValidator
import com.hometv.app.databinding.ActivityMainBinding
import com.hometv.app.diagnostics.DataStoreDiagnosticsConsentStore
import com.hometv.app.diagnostics.DiagnosticsConsentStore
import com.hometv.app.diagnostics.PlaybackDiagnosticsReporter
import com.hometv.app.model.Channel
import com.hometv.app.playback.DefaultLivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.player.LivePlayer
import com.hometv.app.power.AutoStartManager
import com.hometv.app.power.DataStoreAutoStartPreferences
import com.hometv.app.power.PlaybackLifecycleController
import com.hometv.app.search.MultiSourceSearchEngine
import com.hometv.app.search.SearchDialog
import com.hometv.app.search.SearchHistoryStore
import com.hometv.app.ui.input.BackPressAction
import com.hometv.app.ui.input.BackPressHandler
import com.hometv.app.ui.input.CenterKeyLongPressDetector
import com.hometv.app.ui.overlay.ChannelInfoBarController
import com.hometv.app.ui.overlay.ChannelListOverlayController
import com.hometv.app.ui.overlay.ErrorOverlayController
import com.hometv.app.ui.overlay.FavoritesOverlayController
import com.hometv.app.ui.overlay.MainMenuOverlayController
import com.hometv.app.ui.overlay.*
import com.hometv.app.update.UpdateController
import com.hometv.app.update.UpdateService
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 电视端全屏直播主宿主 Activity（薄宿主，具体浮层与交互由独立 Controller/Handler 承接）。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var updates: UpdateController
    private lateinit var binding: ActivityMainBinding
    private lateinit var livePlayer: LivePlayer
    private lateinit var playbackCoordinator: LivePlaybackCoordinator
    private lateinit var playbackLifecycleController: PlaybackLifecycleController
    private lateinit var autoStartManager: AutoStartManager
    private lateinit var diagnosticsConsentStore: DiagnosticsConsentStore
    private var diagnosticsReporter: PlaybackDiagnosticsReporter? = null
    private lateinit var viewModel: LiveViewModel
    private lateinit var errorOverlayController: ErrorOverlayController
    private lateinit var channelInfoBarController: ChannelInfoBarController
    private lateinit var mainMenuOverlayController: MainMenuOverlayController
    private lateinit var channelListOverlayController: ChannelListOverlayController
    private lateinit var favoritesOverlayController: FavoritesOverlayController
    private lateinit var settingsOverlayController: SettingsOverlayController
    private lateinit var liveCenterKeyDetector: CenterKeyLongPressDetector
    private lateinit var guidePanel: com.hometv.app.ui.overlay.GuidePanel
    private lateinit var backPressHandler: BackPressHandler
    private lateinit var searchEngine: MultiSourceSearchEngine
    private lateinit var searchHistoryStore: SearchHistoryStore
    private var settingsAccess: com.hometv.app.device.DeviceAccess? = null
    private var catalogDialog: android.app.Dialog? = null
    private var lastRules: com.hometv.app.model.FamilyRules? = null
    private var activeSearchDialog: SearchDialog? = null
    private var consumeCenterUpFromOverlay: Boolean = false
    private var latestAutoStartEnabled: Boolean = DataStoreAutoStartPreferences.DEFAULT_AUTO_START_ENABLED
    private var latestDiagnosticsEnabled: Boolean = DataStoreDiagnosticsConsentStore.DEFAULT_CONSENT_ENABLED

    private lateinit var options: PlayerOptionsMenuController
    private var refreshingOptions = false

    private fun renderOptions() {
        val state = viewModel.uiState.value
        if (state.activeOverlay != OverlayLayer.PLAYER_OPTIONS || state.elderMode) {
            options.render(PlayerOptionsMenuState())
            if (state.activeOverlay == OverlayLayer.PLAYER_OPTIONS) viewModel.closeOverlay()
            return
        }
        val snapshot = livePlayer.getOptionsSnapshot()
        options.render(PlayerOptionsMenuState(
            visible = true,
            lines = state.currentChannel?.lines.orEmpty().mapIndexed { index, line -> LineChoice(line.id, "线路${index + 1}") },
            activeLineId = state.currentLineId,
            decoderMode = snapshot.decoderMode,
            aspectRatioMode = snapshot.aspectRatioMode,
            audioTracks = snapshot.audioTracks,
            subtitleTracks = snapshot.subtitleTracks,
            metrics = snapshot.metrics,
            isRefreshingConfig = refreshingOptions,
        ))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyImmersiveFullscreen()

        val container = (application as HomeTvApplication).appContainer
        settingsAccess = container.deviceAccess
        val configRepository = resolveConfigRepository(container)
        autoStartManager = container.autoStartManager
            ?: AutoStartManager(this, DataStoreAutoStartPreferences.create(this))
        diagnosticsConsentStore = container.diagnosticsConsentStore
            ?: DataStoreDiagnosticsConsentStore.create(this)
        diagnosticsReporter = container.diagnosticsReporter
        livePlayer = container.livePlayerFactory()
        livePlayer.attachSurface(binding.playerView)
        searchEngine = MultiSourceSearchEngine(container.okHttpClient)
        searchHistoryStore = container.searchHistoryStore

        playbackCoordinator = DefaultLivePlaybackCoordinator(
            player = livePlayer,
            scope = lifecycleScope,
            lineHistoryStore = container.lineHistoryStore,
            onDiagnosticEvent = { event ->
                diagnosticsReporter?.reportAsync(event)
            },
        )
        viewModel = LiveViewModel(
            configRepository = configRepository,
            playbackCoordinator = playbackCoordinator,
            externalScope = lifecycleScope,
            channelMemoryStore = container.channelMemoryStore,
            favoritesStore = container.channelFavoritesStore,
            savedFamily = { container.deviceAccess?.family() },
            deviceConfigFlow = container.deviceAccess?.configs() ?: flowOf(null),
        )
        playbackLifecycleController = PlaybackLifecycleController(
            onSuspendPlayback = { viewModel.onHostStop() },
            onResumePlayback = { viewModel.onHostStart() },
        )
        playbackLifecycleController.register(this)
        container.deviceAccess?.let { access ->
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    var previous: String? = null
                    while (true) {
                        val notice = withContext(Dispatchers.IO) { access.refresh() }
                        access.deviceLabel()?.let { settingsOverlayController.showDeviceLabel(it) }
                        if (notice != null && notice != previous) viewModel.showToast(notice)
                        previous = notice
                        delay(300_000L)
                    }
                }
            }
        }

        liveCenterKeyDetector = CenterKeyLongPressDetector(scope = lifecycleScope)
        guidePanel = com.hometv.app.ui.overlay.GuidePanel(binding.root, viewModel::playReplay)
        backPressHandler = BackPressHandler(
            clockMs = { SystemClock.elapsedRealtime() },
        )

        errorOverlayController = ErrorOverlayController(
            loadingOverlay = binding.loadingOverlay,
            loadingMessageView = binding.loadingMessage,
            errorBinding = binding.errorOverlayRoot,
            onRetryClick = { viewModel.onRetryPressed() },
        )
        channelInfoBarController = ChannelInfoBarController(
            container = binding.infoBarContainer,
        )
        settingsOverlayController = SettingsOverlayController(
            container = binding.secondaryPanelContainer,
            onToggleAutoStart = { toggleAutoStart() },
            onClose = { viewModel.setOverlay(OverlayLayer.NONE) },
            onToggleDiagnostics = { toggleDiagnosticsConsent() },
        )

        options = PlayerOptionsMenuController(
            container = binding.secondaryPanelContainer,
            onSelectLine = { viewModel.selectPlaybackLine(it) },
            onSelectDecoderMode = { livePlayer.setDecoderMode(it); renderOptions() },
            onSelectAspectRatioMode = { livePlayer.setAspectRatioMode(it); renderOptions() },
            onSelectAudioTrack = { livePlayer.selectAudioTrack(it); renderOptions() },
            onSelectSubtitleTrack = { livePlayer.selectSubtitleTrack(it); renderOptions() },
            onResetDefaults = { livePlayer.resetOptionsToDefault(); renderOptions() },
            onRefreshConfig = {
                refreshingOptions = true
                renderOptions()
                viewModel.refreshConfigManually { refreshingOptions = false; renderOptions() }
            },
            onFeedback = { viewModel.showToast(it) },
            onDismiss = { viewModel.closeOverlay() },
        )
        findViewById<android.view.View>(com.hometv.app.R.id.settingsPlayerOptions).setOnClickListener { viewModel.openPlayerOptions() }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    kotlinx.coroutines.delay(1000)
                    if (options.isVisible()) renderOptions()
                }
            }
        }

        mainMenuOverlayController = MainMenuOverlayController(
            container = binding.mainMenuContainer,
            onItemSelected = { item ->
                viewModel.onMainMenuItemSelected(
                    item = item,
                    onOpenMovies = { com.hometv.app.movie.MovieDialog(this, it, reader = container.recommendations, family = viewModel.uiState.value.config!!.family).also { catalogDialog = it; it.show() } },
                    onOpenSeries = { com.hometv.app.movie.MovieDialog(this, it, com.hometv.app.movie.CatalogMediaType.SERIES, reader = container.recommendations, family = viewModel.uiState.value.config!!.family).also { catalogDialog = it; it.show() } },
                    onOpenSearch = { catalogs -> openSearchDialog(catalogs) },
                    onOpenHistory = {
                        com.hometv.app.ui.overlay.showLibrary(this, container) { type, title ->
                            val config = viewModel.uiState.value.config
                            config != null && config.catalogs.isNotEmpty() &&
                                (if (type == com.hometv.app.history.VodMediaType.MOVIE) config.features.movies else config.features.series) &&
                                config.family.allowsVod(title, "")
                        }
                    },
                    onOpenSettings = { openProtectedSettings(container.deviceAccess) },
                )
            },
            onDismiss = { viewModel.closeOverlay() },
        )

        channelListOverlayController = ChannelListOverlayController(
            container = binding.channelListContainer,
            scope = lifecycleScope,
            onChannelSelected = { channel -> viewModel.selectChannelFromList(channel) },
            onDismiss = { viewModel.closeOverlay() },
            onChannelLongPress = { channel -> onChannelLongPressed(channel) },
        )

        favoritesOverlayController = FavoritesOverlayController(
            container = binding.secondaryPanelContainer,
            scope = lifecycleScope,
            onChannelSelected = { channel -> viewModel.selectChannelFromList(channel) },
            onChannelLongPress = { channel -> onChannelLongPressed(channel) },
            onOpenAllChannels = { viewModel.openChannelList() },
            onDismiss = { viewModel.closeOverlay() },
        )

        updates = UpdateController(
            this,
            UpdateService(container.configEndpointProvider.getConfigUrl(), container.okHttpClient),
            mainMenuOverlayController::showUpdate,
        )
        observeUiState()
        viewModel.start()
    }

    private fun openProtectedSettings(access: com.hometv.app.device.DeviceAccess?) {
        val rules = viewModel.uiState.value.config?.family ?: access?.family() ?: com.hometv.app.model.FamilyRules()
        if (!rules.pinRequired) {
            viewModel.setOverlay(OverlayLayer.SETTINGS)
            return
        }
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            isSaveEnabled = false
        }
        android.app.AlertDialog.Builder(this).setTitle("请输入家庭 PIN").setView(input)
            .setNegativeButton("取消", null).setPositiveButton("确定") { _, _ ->
                val pin = input.text.toString()
                input.text.clear()
                lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { access?.verifySettings(pin) == true }
                    if (ok && rules == viewModel.uiState.value.config?.family && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                        viewModel.setOverlay(OverlayLayer.SETTINGS)
                    } else android.widget.Toast.makeText(this@MainActivity, "校验失败，请检查 PIN 和网络", android.widget.Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    override fun onStart() {
        super.onStart()
        playbackLifecycleController.onHostStart()
    }

    override fun onStop() {
        updates.leave()
        consumeCenterUpFromOverlay = false
        liveCenterKeyDetector.cancel()
        channelListOverlayController.cancelPendingGestures()
        favoritesOverlayController.cancelPendingGestures()
        playbackLifecycleController.onHostStop()
        guidePanel.close()
        super.onStop()
    }

    override fun onDestroy() {
        activeSearchDialog?.dismiss()
        activeSearchDialog = null
        channelInfoBarController.clear()
        liveCenterKeyDetector.cancel()
        channelListOverlayController.cancelPendingGestures()
        favoritesOverlayController.cancelPendingGestures()
        playbackLifecycleController.unregister(this)
        livePlayer.detachSurface()
        playbackCoordinator.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
        } else {
            liveCenterKeyDetector.cancel()
            channelListOverlayController.cancelPendingGestures()
            favoritesOverlayController.cancelPendingGestures()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val state = viewModel.uiState.value
        val keyCode = event.keyCode
        if (options.isVisible()) return options.dispatchKeyEvent(event)
        if (keyCode == KeyEvent.KEYCODE_INFO && !state.elderMode && state.activeOverlay == OverlayLayer.NONE) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) viewModel.openPlayerOptions()
            return true
        }

        if (guidePanel.dispatch(event)) return true

        // 1. 返回键分层处理（数字输入取消 -> 关浮层回直播 -> 全屏 2000ms 双击退出）
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                liveCenterKeyDetector.cancel()
                channelListOverlayController.cancelPendingGestures()
                favoritesOverlayController.cancelPendingGestures()
                handleBackPressed(state)
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            backPressHandler.reset()
        }

        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) &&
            event.action == KeyEvent.ACTION_UP &&
            consumeCenterUpFromOverlay
        ) {
            consumeCenterUpFromOverlay = false
            return true
        }

        // 2. 遥控器菜单键/设置键快捷切换设置面板
        if ((keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) &&
            !errorOverlayController.isErrorVisible()
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                liveCenterKeyDetector.cancel()
                channelListOverlayController.cancelPendingGestures()
                favoritesOverlayController.cancelPendingGestures()
                viewModel.cancelDigitInput()
                if (state.activeOverlay == OverlayLayer.SETTINGS) {
                    viewModel.setOverlay(OverlayLayer.NONE)
                } else {
                    openProtectedSettings(settingsAccess)
                }
            }
            return true
        }

        // 3. 导航浮层按键分发（打开期间不穿透触发底层全屏换台）
        if (state.activeOverlay == OverlayLayer.MAIN_MENU) {
            if (mainMenuOverlayController.dispatchKeyEvent(event)) {
                if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) &&
                    event.action == KeyEvent.ACTION_DOWN
                ) {
                    consumeCenterUpFromOverlay = true
                }
                return true
            }
            if (isNavigationOrLiveControlKey(keyCode)) {
                return true
            }
        }

        if (state.activeOverlay == OverlayLayer.CHANNEL_LIST) {
            if (channelListOverlayController.dispatchKeyEvent(event)) {
                return true
            }
            if (isNavigationOrLiveControlKey(keyCode)) {
                return true
            }
        }

        if (state.activeOverlay == OverlayLayer.FAVORITES) {
            if (favoritesOverlayController.dispatchKeyEvent(event)) {
                return true
            }
            if (isNavigationOrLiveControlKey(keyCode)) {
                return true
            }
        }

        if (state.activeOverlay == OverlayLayer.SETTINGS) {
            if (keyCode == KeyEvent.KEYCODE_CHANNEL_UP ||
                keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN ||
                mapKeyCodeToDigit(keyCode) != null
            ) {
                return true
            }
            return super.dispatchKeyEvent(event)
        }

        // 4. 全屏直播与故障浮层按键处理
        if (handleLiveOrErrorKeyEvent(event, state)) {
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    private fun handleBackPressed(state: LiveUiState) {
        if (state.activeOverlay == OverlayLayer.NONE &&
            state.digitInput.isEmpty() &&
            state.infoBarVisible
        ) {
            backPressHandler.reset()
            viewModel.hideInfoBar()
            return
        }
        if (state.activeOverlay == OverlayLayer.NONE && state.digitInput.isEmpty() && viewModel.returnToLive()) return
        when (val action = backPressHandler.onBackPressed(state.activeOverlay, state.digitInput.isNotEmpty())) {
            BackPressAction.CancelDigitInput -> viewModel.cancelDigitInput()
            is BackPressAction.CloseOverlay -> viewModel.closeOverlay()
            is BackPressAction.ShowExitHint -> {
                viewModel.showToast(
                    message = action.message,
                    autoDismissMs = BackPressHandler.DEFAULT_EXIT_WINDOW_MS,
                )
            }

            BackPressAction.ExitApp -> finish()
        }
    }

    private fun handleLiveOrErrorKeyEvent(event: KeyEvent, state: LiveUiState): Boolean {
        val keyCode = event.keyCode

        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (state.digitInput.isNotEmpty()) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    viewModel.confirmDigitInput()
                }
                return true
            }
            if (errorOverlayController.isErrorVisible()) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    viewModel.onRetryPressed()
                }
                return true
            }
            if (state.activeOverlay == OverlayLayer.NONE) {
                return when (event.action) {
                    KeyEvent.ACTION_DOWN -> liveCenterKeyDetector.onKeyDown(event.repeatCount) {
                        onLiveCenterLongPressed()
                    }

                    KeyEvent.ACTION_UP -> liveCenterKeyDetector.onKeyUp {
                        viewModel.openChannelList()
                    }

                    else -> false
                }
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) {
            return false
        }

        if (state.activeOverlay == OverlayLayer.NONE) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.repeatCount == 0) {
                        viewModel.openMainMenu()
                    }
                    return true
                }

                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.repeatCount == 0) {
                        val now = System.currentTimeMillis() / 1000
                        val channel = state.currentChannel
                        val rows = channel?.let { state.config?.schedule?.today(it.id, now) }
                        if (channel == null || rows.isNullOrEmpty()) {
                            viewModel.showToast(LiveViewModel.NO_PROGRAM_GUIDE_MESSAGE)
                        } else {
                            viewModel.cancelDigitInput()
                            viewModel.hideInfoBar()
                            liveCenterKeyDetector.cancel()
                            guidePanel.open(channel.name, rows, now)
                        }
                    }
                    return true
                }
            }
        }

        if (canSwitchChannelInOverlay(state)) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    viewModel.switchToPreviousChannel()
                    return true
                }

                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    viewModel.switchToNextChannel()
                    return true
                }

                else -> {
                    val digit = mapKeyCodeToDigit(keyCode)
                    if (digit != null) {
                        if (event.repeatCount == 0) {
                            viewModel.onDigitPressed(digit)
                        }
                        return true
                    }
                }
            }
        }

        return false
    }

    /**
     * 全屏长按确定键（650ms）：切换当前正在观看频道的本机收藏状态并弹出反馈，不触发短按列表。
     */
    private fun onLiveCenterLongPressed() {
        viewModel.toggleCurrentChannelFavorite()
    }

    /**
     * 双栏频道列表右栏 / 我的收藏面板长按确定键（650ms）：切换焦点频道本机收藏状态并同步星标与列表。
     */
    private fun onChannelLongPressed(channel: Channel) {
        viewModel.toggleChannelFavorite(channel)
    }

    private fun isNavigationOrLiveControlKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_CHANNEL_UP,
        KeyEvent.KEYCODE_CHANNEL_DOWN -> true

        else -> mapKeyCodeToDigit(keyCode) != null
    }

    private fun canSwitchChannelInOverlay(state: LiveUiState): Boolean =
        state.activeOverlay == OverlayLayer.NONE ||
            (state.activeOverlay == OverlayLayer.ERROR && state.errorOverlay is ErrorOverlayState.ChannelPlaybackFailed)

    private fun mapKeyCodeToDigit(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }

    private fun observeUiState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        if (lastRules != state.config?.family) {
                            if (lastRules != null) {
                                guidePanel.close()
                                activeSearchDialog?.dismiss()
                                catalogDialog?.dismiss()
                                viewModel.setOverlay(OverlayLayer.NONE)
                            }
                            lastRules = state.config?.family
                        }
                        renderOptions()
                        errorOverlayController.render(state)
                        channelInfoBarController.render(state)
                        mainMenuOverlayController.render(state)
                        channelListOverlayController.render(state)
                        favoritesOverlayController.render(state)
                        settingsOverlayController.render(
                            visible = state.activeOverlay == OverlayLayer.SETTINGS,
                            autoStartEnabled = latestAutoStartEnabled,
                            diagnosticsEnabled = latestDiagnosticsEnabled,
                            elderMode = viewModel.uiState.value.elderMode,
                        )
                        updates.render(state.activeOverlay)
                        renderDigitInput(state.digitInput)
                        renderToast(state.toastMessage)
                    }
                }
                launch {
                    autoStartManager.autoStartEnabled.collect { enabled ->
                        latestAutoStartEnabled = enabled
                        settingsOverlayController.render(
                            visible = viewModel.uiState.value.activeOverlay == OverlayLayer.SETTINGS,
                            autoStartEnabled = enabled,
                            diagnosticsEnabled = latestDiagnosticsEnabled,
                            elderMode = viewModel.uiState.value.elderMode,
                        )
                    }
                }
                launch {
                    diagnosticsConsentStore.consentEnabled.collect { enabled ->
                        latestDiagnosticsEnabled = enabled
                        settingsOverlayController.render(
                            visible = viewModel.uiState.value.activeOverlay == OverlayLayer.SETTINGS,
                            autoStartEnabled = latestAutoStartEnabled,
                            diagnosticsEnabled = enabled,
                            elderMode = viewModel.uiState.value.elderMode,
                        )
                    }
                }
            }
        }
    }

    /**
     * 预留给 #26（局域网手机扫码搜索）的宿主级公开接入点：
     * 若当前已打开搜索浮层则直接推入关键词，未打开时若配置允许则先打开搜索浮层再执行检索。
     */
    fun onExternalKeywordSubmitted(keyword: String) {
        val current = activeSearchDialog
        if (current != null && current.isShowing) {
            current.onExternalKeywordSubmitted(keyword)
            return
        }
        val config = viewModel.uiState.value.config ?: return
        if (!config.features.search) return
        val dialog = openSearchDialog(config.catalogs)
        dialog.onExternalKeywordSubmitted(keyword)
    }

    private fun openSearchDialog(catalogs: List<com.hometv.app.model.CatalogSource>): SearchDialog {
        activeSearchDialog?.dismiss()
        val family = viewModel.uiState.value.config?.family
        lateinit var dialog: SearchDialog
        dialog = SearchDialog(
            host = this,
            sources = catalogs,
            searchEngine = searchEngine,
            historyStore = searchHistoryStore,
            blockedKeywords = family?.blockedKeywords.orEmpty(),
            blockedCategories = family?.blockedCategories.orEmpty(),
            onDialogDismissed = {
                if (activeSearchDialog === dialog) {
                    activeSearchDialog = null
                }
            },
        )
        activeSearchDialog = dialog
        dialog.show()
        return dialog
    }

    private fun toggleAutoStart() {
        val targetEnabled = !latestAutoStartEnabled
        lifecycleScope.launch {
            val result = autoStartManager.setAutoStartEnabled(targetEnabled)
            latestAutoStartEnabled = result.enabled
            settingsOverlayController.render(
                visible = viewModel.uiState.value.activeOverlay == OverlayLayer.SETTINGS,
                autoStartEnabled = result.enabled,
                diagnosticsEnabled = latestDiagnosticsEnabled,
                elderMode = viewModel.uiState.value.elderMode,
            )
            if (result.restrictedBySystem) {
                viewModel.showToast(
                    message = getString(R.string.settings_auto_start_restricted_toast),
                    autoDismissMs = LiveViewModel.DEFAULT_AUTO_DISMISS_TOAST_MS,
                )
            }
        }
    }

    private fun toggleDiagnosticsConsent() {
        val targetEnabled = !latestDiagnosticsEnabled
        lifecycleScope.launch {
            runCatching {
                diagnosticsConsentStore.setConsentEnabled(targetEnabled)
            }.onSuccess {
                latestDiagnosticsEnabled = targetEnabled
                settingsOverlayController.render(
                    visible = viewModel.uiState.value.activeOverlay == OverlayLayer.SETTINGS,
                    autoStartEnabled = latestAutoStartEnabled,
                    diagnosticsEnabled = targetEnabled,
                    elderMode = viewModel.uiState.value.elderMode,
                )
            }
        }
    }

    private fun renderDigitInput(digits: String) {
        if (digits.isEmpty()) {
            binding.digitInputView.visibility = View.GONE
        } else {
            binding.digitInputView.text = digits
            binding.digitInputView.visibility = View.VISIBLE
        }
    }

    private fun renderToast(message: String?) {
        if (message.isNullOrBlank()) {
            binding.toastView.visibility = View.GONE
        } else {
            binding.toastView.text = message
            binding.toastView.visibility = View.VISIBLE
        }
    }

    private fun resolveConfigRepository(container: com.hometv.app.AppContainer): ConfigRepository {
        val overrideUrl = extractDebugConfigUrlOverride(intent, BuildConfig.DEBUG)
            ?: return container.configRepository
        val endpointProvider = DefaultConfigEndpointProvider(overrideUrl = overrideUrl)
        val validator = RemoteConfigValidator()
        return CachedConfigRepository(
            endpointProvider = endpointProvider,
            fetcher = OkHttpRemoteConfigFetcher(container.okHttpClient, validator = validator),
            cacheStore = FileConfigCacheStore(
                cacheDir = File(filesDir, "config_cache_override"),
                validator = validator,
            ),
            backgroundScope = lifecycleScope,
            validator = validator,
        )
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    companion object {
        /**
         * 仅用于 Debug 构建自动化测试或显式调试启动传入配置入口，Release 构建严格忽略，防止被第三方劫持。
         */
        const val EXTRA_CONFIG_URL = "com.hometv.app.EXTRA_CONFIG_URL"

        internal fun extractDebugConfigUrlOverride(
            intent: Intent?,
            isDebugBuild: Boolean = BuildConfig.DEBUG,
        ): String? {
            if (!isDebugBuild) return null
            return intent?.getStringExtra(EXTRA_CONFIG_URL)?.trim()?.takeIf { it.isNotEmpty() }
        }
    }
}
