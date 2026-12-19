package com.hometv.app.ui.overlay

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 换台信息栏自动隐藏计时器（纯协程逻辑，可由测试调度器精确控制）。
 *
 * 规则：
 * - 每次触发 [show] 立即展示信息栏并重置定时任务，在最后一次换台后精确 [hideDelayMs]（默认 3000ms）自动隐藏。
 * - 支持通过 [hide] 手动立即隐藏（例如按返回键或打开主菜单/频道列表等浮层）并取消未到期定时。
 */
class ChannelInfoBarTimer(
    private val scope: CoroutineScope,
    private val hideDelayMs: Long = DEFAULT_HIDE_DELAY_MS,
    private val onAutoHide: (() -> Unit)? = null,
) {
    init {
        require(hideDelayMs > 0L) { "信息栏隐藏延迟必须大于 0 毫秒" }
    }

    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    private var hideJob: Job? = null
    private var generation: Long = 0L

    /**
     * 展示信息栏并重置自动隐藏计时器。
     */
    fun show() {
        hideJob?.cancel()
        val token = ++generation
        _isVisible.value = true
        hideJob = scope.launch {
            delay(hideDelayMs)
            if (generation == token) {
                hideJob = null
                _isVisible.value = false
                onAutoHide?.invoke()
            }
        }
    }

    /**
     * 手动立即隐藏信息栏并取消未到期的自动隐藏任务。
     */
    fun hide() {
        generation++
        hideJob?.cancel()
        hideJob = null
        _isVisible.value = false
    }

    /**
     * 宿主停止或销毁时清理定时器与可见状态。
     */
    fun cancel() {
        hide()
    }

    companion object {
        /**
         * 对齐 SPEC.md 与 prototype/tv.js：最后一次换台后 3000ms 自动隐藏信息栏。
         */
        const val DEFAULT_HIDE_DELAY_MS = 3_000L
    }
}
