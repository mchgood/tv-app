package com.hometv.app.channel

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.IOException

private const val CHANNEL_MEMORY_DATASTORE_NAME = "hometv_channel_memory"

private val Context.channelMemoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = CHANNEL_MEMORY_DATASTORE_NAME,
)

/**
 * 本机直播频道记忆存储接口：
 * 仅记录上次观看的直播频道编号（点播退出不影响本记录，供冷启动优先恢复）。
 */
interface ChannelMemoryStore {
    suspend fun getLastLiveChannelId(): String?

    suspend fun saveLastLiveChannelId(channelId: String)

    suspend fun clear()
}

/**
 * 内存实现，供轻量测试或未配置磁盘存储的默认容器使用。
 */
class InMemoryChannelMemoryStore(
    initialChannelId: String? = null,
) : ChannelMemoryStore {

    @Volatile
    private var lastLiveChannelId: String? = initialChannelId?.trim()?.takeIf { it.isNotEmpty() }

    override suspend fun getLastLiveChannelId(): String? = lastLiveChannelId

    override suspend fun saveLastLiveChannelId(channelId: String) {
        val normalized = channelId.trim()
        if (normalized.isEmpty()) return
        lastLiveChannelId = normalized
    }

    override suspend fun clear() {
        lastLiveChannelId = null
    }
}

/**
 * 基于 Jetpack DataStore Preferences 的本机频道记忆持久化实现。
 * 发生底层读取 IO 异常时降级为空记录，确保不阻塞正常直播。
 */
class DataStoreChannelMemoryStore(
    private val dataStore: DataStore<Preferences>,
) : ChannelMemoryStore {

    constructor(context: Context) : this(context.applicationContext.channelMemoryDataStore)

    override suspend fun getLastLiveChannelId(): String? {
        val prefs = dataStore.data
            .catch { cause ->
                if (cause is IOException) {
                    emit(emptyPreferences())
                } else {
                    throw cause
                }
            }
            .first()
        return prefs[LAST_LIVE_CHANNEL_ID_KEY]?.trim()?.takeIf { it.isNotEmpty() }
    }

    override suspend fun saveLastLiveChannelId(channelId: String) {
        val normalized = channelId.trim()
        if (normalized.isEmpty()) return
        dataStore.edit { prefs ->
            prefs[LAST_LIVE_CHANNEL_ID_KEY] = normalized
        }
    }

    override suspend fun clear() {
        dataStore.edit { prefs ->
            prefs.remove(LAST_LIVE_CHANNEL_ID_KEY)
        }
    }

    companion object {
        private val LAST_LIVE_CHANNEL_ID_KEY = stringPreferencesKey("last_live_channel_id")
    }
}
