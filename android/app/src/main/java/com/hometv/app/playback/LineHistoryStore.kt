package com.hometv.app.playback

import java.util.concurrent.ConcurrentHashMap

/**
 * 播放线路历史与健康状态存储接口：
 * - 持久化记录每个频道上次播放成功的播放线路编号；
 * - 在内存中维护近期失败线路的冷却时间戳，用于临时降级。
 */
interface LineHistoryStore {

    suspend fun getLastSuccessLineId(channelId: String): String?

    suspend fun recordSuccess(channelId: String, lineId: String)

    fun recordFailure(channelId: String, lineId: String, nowMs: Long = currentTimeMs())

    fun isRecentlyFailed(channelId: String, lineId: String, nowMs: Long = currentTimeMs()): Boolean

    fun clearFailure(channelId: String, lineId: String)

    fun currentTimeMs(): Long

    companion object {
        /** 近期失败线路的默认临时降级冷却时长（毫秒）。 */
        const val DEFAULT_FAILURE_COOLDOWN_MS: Long = 120_000L
    }
}

internal data class ChannelLineKey(
    val channelId: String,
    val lineId: String,
)

/**
 * 内存级线路失败冷却跟踪器，供内存实现与 DataStore 实现复用。
 */
internal class RecentFailureTracker(
    private val failureCooldownMs: Long,
) {
    private val failureTimestamps = ConcurrentHashMap<ChannelLineKey, Long>()

    fun recordFailure(channelId: String, lineId: String, nowMs: Long) {
        if (failureCooldownMs <= 0L) return
        failureTimestamps[ChannelLineKey(channelId, lineId)] = nowMs
    }

    fun isRecentlyFailed(channelId: String, lineId: String, nowMs: Long): Boolean {
        if (failureCooldownMs <= 0L) return false
        val key = ChannelLineKey(channelId, lineId)
        val failedAt = failureTimestamps[key] ?: return false
        val elapsed = nowMs - failedAt
        if (elapsed >= failureCooldownMs) {
            failureTimestamps.remove(key, failedAt)
            return false
        }
        return elapsed >= 0L
    }

    fun clearFailure(channelId: String, lineId: String) {
        failureTimestamps.remove(ChannelLineKey(channelId, lineId))
    }
}

/**
 * 纯内存线路历史与失败冷却实现，适用于单元测试及轻量无持久化场景。
 */
class InMemoryLineHistoryStore(
    failureCooldownMs: Long = LineHistoryStore.DEFAULT_FAILURE_COOLDOWN_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : LineHistoryStore {

    private val lastSuccessByChannel = ConcurrentHashMap<String, String>()
    private val failureTracker = RecentFailureTracker(failureCooldownMs)

    override suspend fun getLastSuccessLineId(channelId: String): String? =
        lastSuccessByChannel[channelId]

    override suspend fun recordSuccess(channelId: String, lineId: String) {
        lastSuccessByChannel[channelId] = lineId
        failureTracker.clearFailure(channelId, lineId)
    }

    override fun recordFailure(channelId: String, lineId: String, nowMs: Long) {
        failureTracker.recordFailure(channelId, lineId, nowMs)
    }

    override fun isRecentlyFailed(channelId: String, lineId: String, nowMs: Long): Boolean =
        failureTracker.isRecentlyFailed(channelId, lineId, nowMs)

    override fun clearFailure(channelId: String, lineId: String) {
        failureTracker.clearFailure(channelId, lineId)
    }

    override fun currentTimeMs(): Long = clock()
}
