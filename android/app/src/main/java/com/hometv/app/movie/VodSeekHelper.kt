package com.hometv.app.movie

/**
 * 点播快进/快退纯逻辑计算与时间格式化工具（电影、电视剧共用，兼容 Android 6.0）。
 */
object VodSeekHelper {
    const val BASE_STEP_MS = 15_000L
    const val MEDIUM_STEP_MS = 30_000L
    const val FAST_STEP_MS = 60_000L
    private const val END_GUARD_MS = 1_000L

    /**
     * 按遥控器长按重复次数分级加速步进：短按 15 秒，连续长按逐步加速至 30 秒、60 秒。
     */
    fun stepMsForRepeat(repeatCount: Int): Long = when {
        repeatCount >= 10 -> FAST_STEP_MS
        repeatCount >= 4 -> MEDIUM_STEP_MS
        else -> BASE_STEP_MS
    }

    /**
     * 计算安全的目标跳转位置：
     * - 永远不小于 0；
     * - 已知总时长时保留片尾 1 秒余量，防止单次快进误触直接跳片/跳集；
     * - 未知总时长时允许向前推进并保证非负。
     */
    fun computeTargetPosition(currentMs: Long, durationMs: Long, deltaMs: Long): Long {
        val base = currentMs.coerceAtLeast(0L)
        val raw = base + deltaMs
        if (raw <= 0L) return 0L
        if (durationMs <= 0L) return raw
        val maxTarget = (durationMs - END_GUARD_MS).coerceAtLeast(0L)
        return raw.coerceAtMost(maxTarget)
    }

    /**
     * 计算 0..1000 精度的进度条比例值。
     */
    fun progressPermille(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L) return 0
        val clamped = positionMs.coerceIn(0L, durationMs)
        return ((clamped * 1000L) / durationMs).toInt().coerceIn(0, 1000)
    }

    /**
     * 将毫秒格式化为 mm:ss 或 H:mm:ss（零 java.time 依赖）。
     */
    fun formatTime(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatSeekLabel(deltaMs: Long): String {
        val forward = deltaMs >= 0L
        val absSec = kotlin.math.abs(deltaMs) / 1000L
        val amount = if (absSec >= 60L && absSec % 60L == 0L) {
            "${absSec / 60L}分钟"
        } else {
            "${absSec}秒"
        }
        return if (forward) "快进 +$amount" else "快退 -$amount"
    }
}
