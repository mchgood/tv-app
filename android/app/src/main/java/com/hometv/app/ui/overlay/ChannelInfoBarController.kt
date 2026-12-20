package com.hometv.app.ui.overlay

import com.hometv.app.ui.ElderModePolicy

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import coil.ImageLoader
import coil.imageLoader
import coil.request.Disposable
import coil.request.ImageRequest
import com.hometv.app.R
import com.hometv.app.databinding.OverlayChannelInfoBarBinding
import com.hometv.app.ui.LiveUiState
import java.util.TimeZone

/**
 * 底部半透明换台信息栏控制器（独立挂载于 activity_main 预留的 infoBarContainer）。
 *
 * 视觉与交互边界：
 * - 仅占屏幕底部半透明渐变区域，不遮挡中心直播画面；
 * - 严格禁止抢占焦点与拦截按键，避免干扰遥控器换台与其他浮层；
 * - 通过 Coil 异步加载台标，缺失或失败时平滑展示清晰频道缩写 + 电视图标占位，绝不显示破图或阻塞播放；
 * - 缺节目单时完全隐藏当前节目、进度条与下一节目区域，不留空白占位。
 */
class ChannelInfoBarController(
    private val container: ViewGroup,
    private val imageLoader: ImageLoader? = null,
    private val clockMillisProvider: () -> Long = System::currentTimeMillis,
    private val timeZoneProvider: () -> TimeZone = TimeZone::getDefault,
) {
    private val binding: OverlayChannelInfoBarBinding
    private var activeLogoDisposable: Disposable? = null
    private var logoRequestGeneration: Long = 0L
    private var lastLoadedLogoUrl: String? = null

    init {
        container.isFocusable = false
        container.isFocusableInTouchMode = false
        container.isClickable = false
        container.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        container.removeAllViews()
        binding = OverlayChannelInfoBarBinding.inflate(
            LayoutInflater.from(container.context),
            container,
            true,
        )
        container.visibility = View.GONE
    }

    /**
     * 将主界面状态快照映射并渲染至底部换台信息栏。
     */
    private val textSizes by lazy(LazyThreadSafetyMode.NONE) {
        with(binding) {
            ElderTextSizes(infoBarChannelName, infoBarChannelNumber, infoBarCurrentProgram,
                infoBarNextProgram, infoBarCurrentTime, infoBarHintText)
        }
    }

    fun render(uiState: LiveUiState) {
        textSizes.applyMode(uiState.elderMode)
        val onlyFavorites = uiState.favoritesOnly && uiState.config?.channels.orEmpty().any {
            it.id in uiState.favoriteChannelIds
        }
        binding.infoBarHintText.text = ElderModePolicy.infoBarHint(uiState.elderMode, onlyFavorites)
        val state = ChannelInfoBarState.from(
            channel = uiState.currentChannel,
            visible = uiState.infoBarVisible,
            currentTimeMillis = clockMillisProvider(),
            programGuide = uiState.currentProgramGuide,
            timeZone = timeZoneProvider(),
        )
        renderState(state)
    }

    /**
     * 直接按纯展示状态快照渲染信息栏。
     */
    fun renderState(state: ChannelInfoBarState) {
        if (!state.isVisible) {
            cancelPendingLogoRequest()
            container.visibility = View.GONE
            return
        }

        container.visibility = View.VISIBLE
        binding.infoBarChannelNumber.text = state.channelNumberText
        binding.infoBarChannelName.text = state.channelName
        binding.infoBarCurrentTime.text = state.currentTimeText

        if (state.channelGroup != null) {
            binding.infoBarChannelGroup.text = state.channelGroup
            binding.infoBarChannelGroup.visibility = View.VISIBLE
        } else {
            binding.infoBarChannelGroup.visibility = View.GONE
        }

        bindLogo(logoUrl = state.logoUrl, fallbackText = state.logoFallbackText)
        bindCurrentProgram(state)
        bindNextProgram(state)
    }

    fun isVisible(): Boolean = container.visibility == View.VISIBLE

    /**
     * 释放未完成的异步台标请求，供宿主销毁时调用。
     */
    fun clear() {
        cancelPendingLogoRequest()
        lastLoadedLogoUrl = null
    }

    private fun bindLogo(logoUrl: String?, fallbackText: String) {
        binding.infoBarLogoFallbackText.text = fallbackText

        if (logoUrl.isNullOrBlank()) {
            cancelPendingLogoRequest()
            lastLoadedLogoUrl = null
            showLogoFallback()
            return
        }

        val alreadyRenderedSameLogo =
            logoUrl == lastLoadedLogoUrl &&
                binding.infoBarLogoImage.visibility == View.VISIBLE &&
                binding.infoBarLogoImage.drawable != null
        if (alreadyRenderedSameLogo) {
            return
        }

        cancelPendingLogoRequest()
        lastLoadedLogoUrl = null
        showLogoFallback()

        val token = ++logoRequestGeneration
        val context = container.context
        val loader = imageLoader ?: context.imageLoader
        val request = ImageRequest.Builder(context)
            .data(logoUrl)
            .allowHardware(false)
            .target(
                onStart = {
                    if (logoRequestGeneration == token) {
                        showLogoFallback()
                    }
                },
                onSuccess = { drawable ->
                    if (logoRequestGeneration == token) {
                        lastLoadedLogoUrl = logoUrl
                        binding.infoBarLogoImage.setImageDrawable(drawable)
                        binding.infoBarLogoImage.visibility = View.VISIBLE
                        binding.infoBarLogoFallback.visibility = View.GONE
                    }
                },
                onError = {
                    if (logoRequestGeneration == token) {
                        lastLoadedLogoUrl = null
                        showLogoFallback()
                    }
                },
            )
            .build()

        activeLogoDisposable = loader.enqueue(request)
    }

    private fun bindCurrentProgram(state: ChannelInfoBarState) {
        if (!state.hasCurrentProgram) {
            binding.infoBarCurrentProgramContainer.visibility = View.GONE
            return
        }

        binding.infoBarCurrentProgramContainer.visibility = View.VISIBLE
        binding.infoBarCurrentProgram.text = state.currentProgram

        val timeRange = state.currentProgramTimeRange
        if (timeRange != null) {
            binding.infoBarProgramTimeRange.text = timeRange
            binding.infoBarProgramTimeRange.visibility = View.VISIBLE
        } else {
            binding.infoBarProgramTimeRange.visibility = View.GONE
        }

        val progress = state.progressPercent
        if (state.hasProgress && progress != null) {
            binding.infoBarProgress.progress = progress
            binding.infoBarProgress.visibility = View.VISIBLE
        } else {
            binding.infoBarProgress.visibility = View.GONE
        }
    }

    private fun bindNextProgram(state: ChannelInfoBarState) {
        if (!state.hasNextProgram) {
            binding.infoBarNextProgramContainer.visibility = View.GONE
            return
        }

        val context = container.context
        binding.infoBarNextProgramContainer.visibility = View.VISIBLE
        binding.infoBarNextLabel.text = if (state.nextStartTime != null) {
            context.getString(R.string.info_bar_next_with_time, state.nextStartTime)
        } else {
            context.getString(R.string.info_bar_next_prefix)
        }
        binding.infoBarNextProgram.text = state.nextProgram
    }

    private fun showLogoFallback() {
        binding.infoBarLogoImage.setImageDrawable(null)
        binding.infoBarLogoImage.visibility = View.GONE
        binding.infoBarLogoFallback.visibility = View.VISIBLE
    }

    private fun cancelPendingLogoRequest() {
        logoRequestGeneration++
        activeLogoDisposable?.dispose()
        activeLogoDisposable = null
    }
}
