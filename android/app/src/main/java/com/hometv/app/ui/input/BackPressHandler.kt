package com.hometv.app.ui.input

import com.hometv.app.ui.OverlayLayer

/**
 * 返回键决策结果。
 */
sealed interface BackPressAction {
    data object CancelDigitInput : BackPressAction
    data class CloseOverlay(val layer: OverlayLayer) : BackPressAction
    data class ShowExitHint(val message: String) : BackPressAction
    data object ExitApp : BackPressAction
}

/**
 * 返回键分层关闭与退出策略：
 * 1. 数字键输入态优先取消数字输入；
 * 2. 任一导航浮层打开时先关闭当前浮层回到全屏直播；
 * 3. 全屏状态下 2000ms 内连续两次按返回键退出应用，首次给出中文提示。
 */
class BackPressHandler(
    private val exitWindowMs: Long = DEFAULT_EXIT_WINDOW_MS,
    private val exitHintMessage: String = DEFAULT_EXIT_HINT_MESSAGE,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private var lastBackPressAtMs: Long? = null

    fun onBackPressed(
        activeOverlay: OverlayLayer,
        hasDigitInput: Boolean = false,
    ): BackPressAction {
        if (hasDigitInput) {
            reset()
            return BackPressAction.CancelDigitInput
        }

        if (isClosableOverlay(activeOverlay)) {
            reset()
            return BackPressAction.CloseOverlay(activeOverlay)
        }

        val now = clockMs()
        val previous = lastBackPressAtMs
        if (previous != null && now - previous in 0L..exitWindowMs) {
            reset()
            return BackPressAction.ExitApp
        }

        lastBackPressAtMs = now
        return BackPressAction.ShowExitHint(exitHintMessage)
    }

    fun reset() {
        lastBackPressAtMs = null
    }

    private fun isClosableOverlay(layer: OverlayLayer): Boolean = when (layer) {
        OverlayLayer.MAIN_MENU,
        OverlayLayer.CHANNEL_LIST,
        OverlayLayer.FAVORITES,
        OverlayLayer.SETTINGS,
        OverlayLayer.PLAYER_OPTIONS -> true

        OverlayLayer.NONE,
        OverlayLayer.ERROR -> false
    }

    companion object {
        const val DEFAULT_EXIT_WINDOW_MS = 2_000L
        const val DEFAULT_EXIT_HINT_MESSAGE = "再按一次返回键退出家视"
    }
}
