package com.hometv.app.ui.overlay

import com.hometv.app.model.Channel
import com.hometv.app.model.ProgramGuideInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 换台信息栏纯展示状态快照（纯逻辑无 Android 依赖，便于单元测试与控制器渲染解耦）。
 */
data class ChannelInfoBarState(
    val isVisible: Boolean = false,
    val channelNumberText: String = "",
    val channelName: String = "",
    val channelGroup: String? = null,
    val logoUrl: String? = null,
    val logoFallbackText: String = DEFAULT_FALLBACK_TEXT,
    val currentTimeText: String = "",
    val currentProgram: String? = null,
    val currentProgramTimeRange: String? = null,
    val progressPercent: Int? = null,
    val nextProgram: String? = null,
    val nextStartTime: String? = null,
) {
    val hasCurrentProgram: Boolean
        get() = currentProgram != null

    val hasProgress: Boolean
        get() = hasCurrentProgram && progressPercent != null

    val hasNextProgram: Boolean
        get() = nextProgram != null

    companion object {
        const val DEFAULT_FALLBACK_TEXT = "TV"
        private const val MIN_CHANNEL_NUMBER_DIGITS = 3
        private const val MAX_ASCII_FALLBACK_LENGTH = 8
        private const val MAX_CJK_FALLBACK_LENGTH = 4

        fun hidden(): ChannelInfoBarState = ChannelInfoBarState(isVisible = false)

        /**
         * 将当前频道、实时时钟和可选节目单映射为展示状态。
         * 缺台标或节目单时只保留已有信息，不生成空白占位字段。
         */
        fun from(
            channel: Channel?,
            visible: Boolean,
            currentTimeMillis: Long,
            programGuide: ProgramGuideInfo? = null,
            timeZone: TimeZone = TimeZone.getDefault(),
        ): ChannelInfoBarState {
            if (!visible || channel == null) {
                return hidden()
            }

            val cleanName = channel.name.trim()
            val cleanGroup = channel.group.trim().takeIf { it.isNotEmpty() }
            val cleanLogoUrl = channel.logo?.trim()?.takeIf { it.isNotEmpty() }

            val cleanCurrentProgram = programGuide?.currentProgram?.trim()?.takeIf { it.isNotEmpty() }
            val currentTimeRange = if (cleanCurrentProgram != null) {
                formatProgramTimeRange(
                    start = programGuide.currentStartTime,
                    end = programGuide.currentEndTime,
                )
            } else {
                null
            }
            val clampedProgress = if (cleanCurrentProgram != null) {
                programGuide.progressPercent?.coerceIn(0, 100)
            } else {
                null
            }

            val cleanNextProgram = programGuide?.nextProgram?.trim()?.takeIf { it.isNotEmpty() }
            val cleanNextStartTime = if (cleanNextProgram != null) {
                programGuide.nextStartTime?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }

            return ChannelInfoBarState(
                isVisible = true,
                channelNumberText = formatChannelNumber(channel.number),
                channelName = cleanName,
                channelGroup = cleanGroup,
                logoUrl = cleanLogoUrl,
                logoFallbackText = buildLogoFallbackText(cleanName),
                currentTimeText = formatClockTime(currentTimeMillis, timeZone),
                currentProgram = cleanCurrentProgram,
                currentProgramTimeRange = currentTimeRange,
                progressPercent = clampedProgress,
                nextProgram = cleanNextProgram,
                nextStartTime = cleanNextStartTime,
            )
        }

        /**
         * 频道号补零格式化（至少 3 位，如 1 -> "001"、15 -> "015"、108 -> "108"）。
         */
        fun formatChannelNumber(number: Int): String {
            if (number < 0) return "---"
            return number.toString().padStart(MIN_CHANNEL_NUMBER_DIGITS, '0')
        }

        /**
         * 将时间戳格式化为 24 小时制 HH:mm（兼容 Android 6.0 / API 23）。
         */
        fun formatClockTime(
            timeMillis: Long,
            timeZone: TimeZone = TimeZone.getDefault(),
        ): String {
            val formatter = SimpleDateFormat("HH:mm", Locale.US)
            formatter.timeZone = timeZone
            return formatter.format(Date(timeMillis))
        }

        /**
         * 缺台标或台标加载失败时的清晰频道缩写生成逻辑。
         */
        fun buildLogoFallbackText(channelName: String): String {
            val trimmed = channelName.trim()
            if (trimmed.isEmpty()) return DEFAULT_FALLBACK_TEXT

            val firstToken = trimmed.split(Regex("\\s+")).firstOrNull().orEmpty()
            val hasAsciiAlnum = firstToken.any { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
            if (hasAsciiAlnum) {
                return firstToken.take(MAX_ASCII_FALLBACK_LENGTH)
            }
            return trimmed.take(MAX_CJK_FALLBACK_LENGTH)
        }

        private fun formatProgramTimeRange(start: String?, end: String?): String? {
            val cleanStart = start?.trim()?.takeIf { it.isNotEmpty() }
            val cleanEnd = end?.trim()?.takeIf { it.isNotEmpty() }
            return when {
                cleanStart != null && cleanEnd != null -> "$cleanStart - $cleanEnd"
                cleanStart != null -> cleanStart
                else -> null
            }
        }
    }
}
