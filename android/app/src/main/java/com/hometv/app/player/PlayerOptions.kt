package com.hometv.app.player

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 播放解码模式（票据 25）：自动 / 硬件解码 / 软件解码。
 */
enum class DecoderMode(val label: String) {
    AUTO("自动"),
    HARDWARE("硬件解码"),
    SOFTWARE("软件解码"),
    ;

    fun next(): DecoderMode = entries[(ordinal + 1) % entries.size]

    fun previous(): DecoderMode = entries[(ordinal - 1 + entries.size) % entries.size]
}

/**
 * 画面比例模式（票据 25）：原始 / 16:9 / 4:3 / 铺满。
 */
enum class AspectRatioMode(val label: String) {
    ORIGINAL("原始"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3"),
    FILL("铺满"),
    ;

    fun next(): AspectRatioMode = entries[(ordinal + 1) % entries.size]

    fun previous(): AspectRatioMode = entries[(ordinal - 1 + entries.size) % entries.size]
}

/**
 * 点播倍速预设与格式化工具（直播场景隐藏/禁用）。
 */
object PlaybackSpeed {
    const val DEFAULT: Float = 1.0f

    val PRESETS: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    fun normalize(speed: Float): Float =
        PRESETS.minByOrNull { abs(it - speed) } ?: DEFAULT

    fun next(current: Float): Float {
        val index = PRESETS.indexOfFirst { abs(it - current) < 0.01f }
            .takeIf { it >= 0 }
            ?: PRESETS.indexOf(DEFAULT)
        return PRESETS[(index + 1) % PRESETS.size]
    }

    fun previous(current: Float): Float {
        val index = PRESETS.indexOfFirst { abs(it - current) < 0.01f }
            .takeIf { it >= 0 }
            ?: PRESETS.indexOf(DEFAULT)
        return PRESETS[(index - 1 + PRESETS.size) % PRESETS.size]
    }

    fun format(speed: Float): String {
        val normalized = normalize(speed)
        return when {
            abs(normalized - 0.75f) < 0.01f -> "0.75x"
            abs(normalized - 1.0f) < 0.01f -> "1.0x"
            abs(normalized - 1.25f) < 0.01f -> "1.25x"
            abs(normalized - 1.5f) < 0.01f -> "1.5x"
            abs(normalized - 2.0f) < 0.01f -> "2.0x"
            else -> String.format(Locale.US, "%.2gx", normalized)
        }
    }
}

/**
 * 音轨 / 字幕轨道选项。
 */
data class TrackOption(
    val id: String,
    val label: String,
    val groupIndex: Int = -1,
    val trackIndex: Int = -1,
    val selected: Boolean = false,
    val isOff: Boolean = false,
) {
    companion object {
        const val SUBTITLE_OFF_ID = "off"
    }
}

/**
 * 实时播放技术信息快照（缺失字段安全展示为“—”）。
 */
data class PlaybackMetrics(
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val frameRate: Float = 0f,
    val bitrateBps: Long = 0L,
) {
    fun formattedResolution(): String =
        if (videoWidth > 0 && videoHeight > 0) "$videoWidth × $videoHeight" else PLACEHOLDER

    fun formattedFrameRate(): String {
        if (frameRate <= 0f || frameRate.isNaN() || frameRate.isInfinite()) return PLACEHOLDER
        val rounded = frameRate.roundToInt()
        return if (abs(frameRate - rounded) < 0.005f) {
            "$rounded fps"
        } else {
            val formatted = String.format(Locale.US, "%.2f", frameRate)
                .trimEnd('0')
                .trimEnd('.')
            "$formatted fps"
        }
    }

    fun formattedBitrate(): String {
        if (bitrateBps <= 0L) return PLACEHOLDER
        return when {
            bitrateBps >= 1_000_000L ->
                String.format(Locale.US, "%.1f Mbps", bitrateBps / 1_000_000.0)
            bitrateBps >= 1_000L ->
                String.format(Locale.US, "%.0f Kbps", bitrateBps / 1_000.0)
            else -> "$bitrateBps bps"
        }
    }

    fun formatSummary(): String =
        "分辨率 ${formattedResolution()} · 帧率 ${formattedFrameRate()} · 网速 ${formattedBitrate()}"

    companion object {
        const val PLACEHOLDER = "—"
    }
}

/**
 * 播放选项当前状态聚合快照。
 */
data class PlayerOptionsSnapshot(
    val decoderMode: DecoderMode = DecoderMode.AUTO,
    val aspectRatioMode: AspectRatioMode = AspectRatioMode.ORIGINAL,
    val playbackSpeed: Float = PlaybackSpeed.DEFAULT,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val metrics: PlaybackMetrics = PlaybackMetrics(),
)
