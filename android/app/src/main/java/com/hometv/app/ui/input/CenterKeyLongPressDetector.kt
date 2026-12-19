package com.hometv.app.ui.input

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 确定键短按 / 长按（650ms）分离检测器。
 * 规则对齐 prototype/tv.js 与探索笔记：
 * - 首次 ACTION_DOWN（repeatCount == 0）启动 650ms 长按定时器；忽略后续 repeat 事件；
 * - 触发长按后置位 longPressConsumed，并在 ACTION_UP 时拦截短按逻辑，防误触；
 * - 窗口失焦或取消时调用 cancel() 清理定时器。
 */
class CenterKeyLongPressDetector(
    private val scope: CoroutineScope,
    private val longPressTimeoutMs: Long = DEFAULT_LONG_PRESS_TIMEOUT_MS,
) {
    private var trackingPress: Boolean = false
    private var longPressConsumed: Boolean = false
    private var longPressJob: Job? = null

    fun onKeyDown(
        repeatCount: Int,
        onLongPress: () -> Unit,
    ): Boolean {
        if (repeatCount > 0) {
            return trackingPress
        }
        cancel()
        trackingPress = true
        longPressConsumed = false
        longPressJob = scope.launch {
            delay(longPressTimeoutMs)
            if (trackingPress) {
                longPressConsumed = true
                onLongPress()
            }
        }
        return true
    }

    fun onKeyUp(onShortPress: () -> Unit): Boolean {
        if (!trackingPress) {
            return false
        }
        val consumedByLongPress = longPressConsumed
        cancel()
        if (!consumedByLongPress) {
            onShortPress()
        }
        return true
    }

    fun cancel() {
        longPressJob?.cancel()
        longPressJob = null
        trackingPress = false
        longPressConsumed = false
    }

    fun isLongPressConsumed(): Boolean = longPressConsumed

    companion object {
        const val DEFAULT_LONG_PRESS_TIMEOUT_MS = 650L
    }
}
