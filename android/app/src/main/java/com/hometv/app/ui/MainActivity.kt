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
import com.hometv.app.config.ConfigRepository
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.databinding.ActivityMainBinding
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.player.LivePlayer
import com.hometv.app.power.AutoStartManager
import com.hometv.app.power.DataStoreAutoStartPreferences
import com.hometv.app.power.PlaybackLifecycleController
import com.hometv.app.ui.overlay.ErrorOverlayController
import com.hometv.app.ui.overlay.SettingsOverlayController
import kotlinx.coroutines.launch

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
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (errorOverlayController.isErrorVisible() &&
                (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                viewModel.onRetryPressed()
                return true
            }
            if (settingsOverlayController.isVisible() && event.keyCode == KeyEvent.KEYCODE_BACK) {
                viewModel.setOverlay(OverlayLayer.NONE)
                return true
            }
            if (!errorOverlayController.isErrorVisible() &&
                (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_SETTINGS)
            ) {
                val target = if (settingsOverlayController.isVisible()) {
                    OverlayLayer.NONE
                } else {
                    OverlayLayer.SETTINGS
                }
                viewModel.setOverlay(target)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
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
        return OnlineConfigRepository(
            endpointProvider = endpointProvider,
            fetcher = OkHttpRemoteConfigFetcher(container.okHttpClient),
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
