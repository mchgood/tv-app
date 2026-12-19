package com.hometv.app.ui.overlay

/**
 * 频道号统一格式化工具（对齐 prototype/tv.js 的 2 位补零规则）：
 * 确保双栏频道列表、我的收藏面板与底部换台信息栏三处展示完全一致。
 * 示例：1 -> "01"、15 -> "15"、108 -> "108"、0 -> "00"、负数 -> "--"。
 */
object ChannelNumberFormatter {
    private const val MIN_DIGITS = 2

    fun format(number: Int): String {
        if (number < 0) return "--"
        return number.toString().padStart(MIN_DIGITS, '0')
    }
}
