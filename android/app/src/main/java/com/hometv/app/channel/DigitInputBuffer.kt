package com.hometv.app.channel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 遥控器数字键频道号缓冲器：
 * - 实时输出当前已输入数字字符串，供右上角回显；
 * - 超过 [confirmDelayMs]（默认 850ms）无新按键自动提交切台；
 * - 达到 [maxDigits] 或按确定键调用 [confirmNow] 立即提交切台。
 */
class DigitInputBuffer(
    private val scope: CoroutineScope,
    private val confirmDelayMs: Long = DEFAULT_CONFIRM_DELAY_MS,
    private val maxDigits: Int = DEFAULT_MAX_DIGITS,
    private val onConfirm: (String) -> Unit,
) {
    private val _input = MutableStateFlow("")
    val input: StateFlow<String> = _input.asStateFlow()

    private var confirmJob: Job? = null

    fun appendDigit(digit: Int) {
        if (digit !in 0..9) return
        confirmJob?.cancel()
        confirmJob = null

        val next = _input.value + digit.toString()
        if (next.length >= maxDigits) {
            _input.value = ""
            onConfirm(next)
            return
        }

        _input.value = next
        confirmJob = scope.launch {
            delay(confirmDelayMs)
            val committed = _input.value
            if (committed.isNotEmpty()) {
                _input.value = ""
                confirmJob = null
                onConfirm(committed)
            }
        }
    }

    fun confirmNow(): Boolean {
        val committed = _input.value
        if (committed.isEmpty()) return false
        confirmJob?.cancel()
        confirmJob = null
        _input.value = ""
        onConfirm(committed)
        return true
    }

    fun clear() {
        confirmJob?.cancel()
        confirmJob = null
        _input.value = ""
    }

    fun hasInput(): Boolean = _input.value.isNotEmpty()

    companion object {
        const val DEFAULT_CONFIRM_DELAY_MS = 850L
        const val DEFAULT_MAX_DIGITS = 4
    }
}
