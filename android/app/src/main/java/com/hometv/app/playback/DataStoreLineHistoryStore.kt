package com.hometv.app.playback

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import java.util.concurrent.ConcurrentHashMap

private val Context.lineHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "hometv_line_history",
)

/**
 * 基于 DataStore Preferences 的本机线路历史存储：
 * - 持久化记录每个频道上次播放成功的线路编号，跨重启保留；
 * - 近期失败线路的冷却时间戳仅保存在内存中，避免临时网络抖动导致永久降级；
 * - 仅保存频道 ID 与线路 ID，绝不写入播放地址或请求头凭据。
 */
class DataStoreLineHistoryStore(
    private val dataStore: DataStore<Preferences>,
    failureCooldownMs: Long = LineHistoryStore.DEFAULT_FAILURE_COOLDOWN_MS,
    private val clock: () -> Long = { System.currentTimeMillis() },
) : LineHistoryStore {

    constructor(
        context: Context,
        failureCooldownMs: Long = LineHistoryStore.DEFAULT_FAILURE_COOLDOWN_MS,
        clock: () -> Long = { System.currentTimeMillis() },
    ) : this(
        dataStore = context.applicationContext.lineHistoryDataStore,
        failureCooldownMs = failureCooldownMs,
        clock = clock,
    )

    private val memoryCache = ConcurrentHashMap<String, String>()
    private val failureTracker = RecentFailureTracker(failureCooldownMs)

    override suspend fun getLastSuccessLineId(channelId: String): String? {
        memoryCache[channelId]?.let { return it }
        val persisted = runCatching {
            dataStore.data.first()[keyFor(channelId)]
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (persisted != null) {
            memoryCache[channelId] = persisted
        }
        return persisted
    }

    override suspend fun recordSuccess(channelId: String, lineId: String) {
        if (channelId.isBlank() || lineId.isBlank()) return
        memoryCache[channelId] = lineId
        failureTracker.clearFailure(channelId, lineId)
        runCatching {
            dataStore.edit { prefs ->
                prefs[keyFor(channelId)] = lineId
            }
        }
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

    private fun keyFor(channelId: String): Preferences.Key<String> =
        stringPreferencesKey("$KEY_PREFIX$channelId")

    companion object {
        private const val KEY_PREFIX = "last_success_line_"
    }
}
