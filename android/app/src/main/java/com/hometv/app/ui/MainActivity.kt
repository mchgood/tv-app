package com.hometv.app.ui

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.config.CachedConfigRepository
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.FileConfigCacheStore
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.RemoteConfigValidator
import com.hometv.app.databinding.ActivityMainBinding
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.player.LivePlayer
import com.hometv.app.power.AutoStartManager
import com.hometv.app.power.DataStoreAutoStartPreferences
import com.hometv.app.power.PlaybackLifecycleController
import com.hometv.app.ui.overlay.ErrorOverlayController
import com.hometv.app.ui.overlay.SettingsOverlayController
import kotlinx.coroutines.launch
import java.io.File

/**
 * 电视端全屏直播主宿主 Activity（薄宿主，具体浮层与交互由独立 Controller/Dispatcher 承接）。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var livePlayer: LivePlayer
    private lateinit var playbackCoordinator: LivePlaybackCoordinator
    private lateinit var playbackLifecycleController: PlaybackLifecycleController
    private lateinit var autoStartManager: AutoStartManager
    private lateinit var viewModel: LiveViewModel
    private lateinit var errorOverlayController: ErrorOverlayController
    private lateinit var settingsOverlayController: SettingsOverlayController
    private var latestAutoStartEnabled: Boolean = DataStoreAutoStartPreferences.DEFAULT_AUTO_START_ENABLED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyImmersiveFullscreen()

        val container = (application as HomeTvApplication).appContainer
        val configRepository = resolveConfigRepository(container)
        autoStartManager = container.autoStartManager
            ?: AutoStartManager(this, DataStoreAutoStartPreferences.create(this))
        livePlayer = container.livePlayerFactory()
        livePlayer.attachSurface(binding.playerView)

        playbackCoordinator = LivePlaybackCoordinator(
            player = livePlayer,
            scope = lifecycleScope,
        )
        viewModel = LiveViewModel(
            configRepository = configRepository,
            playbackCoordinator = playbackCoordinator,
            externalScope = lifecycleScope,
            channelMemoryStore = container.channelMemoryStore,
        )
        playbackLifecycleController = PlaybackLifecycleController(
            onSuspendPlayback = { viewModel.onHostStop() },
            onResumePlayback = { viewModel.onHostStart() },
        )
        playbackLifecycleController.register(this)

        errorOverlayController = ErrorOverlayController(
            loadingOverlay = binding.loadingOverlay,
            loadingMessageView = binding.loadingMessage,
            errorBinding = binding.errorOverlayRoot,
            onRetryClick = { viewModel.onRetryPressed() },
        )
        settingsOverlayController = SettingsOverlayController(
            container = binding.secondaryPanelContainer,
            onToggleAutoStart = { toggleAutoStart() },
            onClose = { viewModel.setOverlay(OverlayLayer.NONE) },
        )

        observeUiState()
        viewModel.start()
    }

    override fun onStart() {
        super.onStart()
        playbackLifecycleController.onHostStart()
    }

    override fun onStop() {
        playbackLifecycleController.onHostStop()
        super.onStop()
    }

    override fun onDestroy() {
        playbackLifecycleController.unregister(this)
        livePlayer.detachSurface()
        playbackCoordinator.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (handleKeyDown(event)) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleKeyDown(event: KeyEvent): Boolean {
        val state = viewModel.uiState.value
        val keyCode = event.keyCode

        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0) {
            if (viewModel.cancelDigitInput()) {
                return true
            }
            if (settingsOverlayController.isVisible()) {
                viewModel.setOverlay(OverlayLayer.NONE)
                return true
            }
        }

        if ((keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) &&
            event.repeatCount == 0 &&
            !errorOverlayController.isErrorVisible()
        ) {
            val target = if (settingsOverlayController.isVisible()) {
                OverlayLayer.NONE
            } else {
                OverlayLayer.SETTINGS
            }
            viewModel.setOverlay(target)
            return true
        }

        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
            if (state.digitInput.isNotEmpty()) {
                if (event.repeatCount == 0) {
                    viewModel.confirmDigitInput()
                }
                return true
            }
            if (errorOverlayController.isErrorVisible()) {
                if (event.repeatCount == 0) {
                    viewModel.onRetryPressed()
                }
                return true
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
                        errorOverlayController.render(state)
                        settingsOverlayController.render(
                            visible = state.activeOverlay == OverlayLayer.SETTINGS,
                            autoStartEnabled = latestAutoStartEnabled,
                        )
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
                        )
                    }
                }
            }
        }
    }

    private fun toggleAutoStart() {
        val targetEnabled = !latestAutoStartEnabled
        lifecycleScope.launch {
            val result = autoStartManager.setAutoStartEnabled(targetEnabled)
            latestAutoStartEnabled = result.enabled
            settingsOverlayController.render(
                visible = viewModel.uiState.value.activeOverlay == OverlayLayer.SETTINGS,
                autoStartEnabled = result.enabled,
            )
            if (result.restrictedBySystem) {
                viewModel.showToast(getString(R.string.settings_auto_start_restricted_toast))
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
        val overrideUrl = intent?.getStringExtra(EXTRA_CONFIG_URL)?.trim().orEmpty()
        if (overrideUrl.isEmpty()) {
            return container.configRepository
        }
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
         * 仅用于自动化测试或显式调试启动传入配置入口，禁止在代码内硬编码真实源。
         */
        const val EXTRA_CONFIG_URL = "com.hometv.app.EXTRA_CONFIG_URL"
    }
}
