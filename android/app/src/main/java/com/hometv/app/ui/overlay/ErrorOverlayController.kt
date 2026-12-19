package com.hometv.app.ui.overlay

import com.hometv.app.ui.ElderModePolicy

import android.view.View
import android.widget.Button
import android.widget.TextView
import com.hometv.app.R
import com.hometv.app.databinding.OverlayErrorBinding
import com.hometv.app.ui.ErrorOverlayState
import com.hometv.app.ui.LiveUiState

/**
 * 首装断网配置失败、全线路播放失败与加载态独立控制器。
 * 文案严格对齐 SPEC.md、docs/playback.md 与电视原型 prototype/tv.js。
 */
class ErrorOverlayController(
    private val loadingOverlay: View,
    private val loadingMessageView: TextView,
    private val errorBinding: OverlayErrorBinding,
    private val onRetryClick: () -> Unit,
) {
    private val retryButton: Button = errorBinding.errorRetryButton
    private var lastErrorVisible: Boolean = false

    init {
        retryButton.setOnClickListener {
            onRetryClick()
        }
    }

    private val textSizes = ElderTextSizes(loadingMessageView, errorBinding.errorTitle,
        errorBinding.errorMessage, retryButton)

    fun render(state: LiveUiState) {
        textSizes.applyMode(state.elderMode)
        val error = state.errorOverlay
        if (error != null) {
            loadingOverlay.visibility = View.GONE
            errorBinding.errorOverlayRoot.visibility = View.VISIBLE
            if (state.elderMode) {
                val prompt = when (error) {
                    is ErrorOverlayState.FirstInstallConfigFailed -> ElderModePolicy.firstInstallErrorCopy(true)
                    is ErrorOverlayState.ChannelPlaybackFailed -> ElderModePolicy.playbackErrorCopy(true)
                }
                errorBinding.errorTitle.text = prompt.title
                errorBinding.errorMessage.text = prompt.message
                retryButton.text = prompt.retryLabel
            } else {
                bindErrorText(error)
            }
            if (!lastErrorVisible) {
                retryButton.requestFocus()
            }
            lastErrorVisible = true
            return
        }

        lastErrorVisible = false
        errorBinding.errorOverlayRoot.visibility = View.GONE

        val context = loadingOverlay.context
        when {
            state.isLoadingConfig -> {
                loadingMessageView.text = if (state.elderMode) ElderModePolicy.loadingConfigMessage(true) else context.getString(R.string.loading_config)
                loadingOverlay.visibility = View.VISIBLE
            }

            state.isBufferingPlayback -> {
                val channelName = state.currentChannel?.name
                loadingMessageView.text = if (!channelName.isNullOrBlank()) {
                    if (state.elderMode) ElderModePolicy.loadingChannelMessage(channelName, true)
                    else context.getString(R.string.loading_channel, channelName)
                } else {
                    if (state.elderMode) ElderModePolicy.loadingConfigMessage(true) else context.getString(R.string.loading_config)
                }
                loadingOverlay.visibility = View.VISIBLE
            }

            else -> {
                loadingOverlay.visibility = View.GONE
            }
        }
    }

    fun isErrorVisible(): Boolean = errorBinding.errorOverlayRoot.visibility == View.VISIBLE

    private fun bindErrorText(error: ErrorOverlayState) {
        val context = errorBinding.errorOverlayRoot.context
        when (error) {
            is ErrorOverlayState.FirstInstallConfigFailed -> {
                errorBinding.errorTitle.text = context.getString(R.string.error_first_install_title)
                errorBinding.errorMessage.text = context.getString(R.string.error_first_install_message)
                retryButton.text = context.getString(R.string.action_retry_now)
            }

            is ErrorOverlayState.ChannelPlaybackFailed -> {
                errorBinding.errorTitle.text = context.getString(R.string.error_playback_title)
                errorBinding.errorMessage.text = context.getString(R.string.error_playback_message)
                retryButton.text = context.getString(R.string.action_reconnect)
            }
        }
    }
}
