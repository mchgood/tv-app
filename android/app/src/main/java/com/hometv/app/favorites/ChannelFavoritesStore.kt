package com.hometv.app.favorites

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.IOException

private const val CHANNEL_FAVORITES_DATASTORE_NAME = "hometv_channel_favorites"

private val Context.channelFavoritesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = CHANNEL_FAVORITES_DATASTORE_NAME,
)

/**
 * 本机直播频道收藏存储接口：
 * 仅在本机持久化收藏的直播频道 ID 集合（保持添加顺序），绝不向远端上传，不同设备互不影响。
 */
interface ChannelFavoritesStore {
    val favoriteChannelIds: Flow<Set<String>>

    suspend fun getFavoriteChannelIds(): Set<String>

    /**
     * 切换指定频道的收藏状态：
     * - 未收藏 -> 加入收藏并返回 true；
     * - 已收藏 -> 取消收藏并返回 false；
     * - 空白编号 -> 忽略并返回 false。
     */
    suspend fun toggleFavorite(channelId: String): Boolean

    suspend fun setFavorite(channelId: String, favorite: Boolean)

    suspend fun clear()
}

/**
 * 内存实现，供轻量测试或未配置磁盘存储的默认测试容器使用。
 */
class InMemoryChannelFavoritesStore(
    initialChannelIds: Collection<String> = emptyList(),
) : ChannelFavoritesStore {

    private val lock = Any()
    private val _favoriteChannelIds = MutableStateFlow(normalizeIds(initialChannelIds))
    override val favoriteChannelIds: Flow<Set<String>> = _favoriteChannelIds.asStateFlow()

    override suspend fun getFavoriteChannelIds(): Set<String> = _favoriteChannelIds.value

    override suspend fun toggleFavorite(channelId: String): Boolean {
        val normalized = channelId.trim()
        if (normalized.isEmpty()) return false
        synchronized(lock) {
            val next = LinkedHashSet(_favoriteChannelIds.value)
            val nowFavorited = if (next.contains(normalized)) {
                next.remove(normalized)
                false
            } else {
                next.add(normalized)
                true
            }
            _favoriteChannelIds.value = next
            return nowFavorited
        }
    }

    override suspend fun setFavorite(channelId: String, favorite: Boolean) {
        val normalized = channelId.trim()
        if (normalized.isEmpty()) return
        synchronized(lock) {
            val next = LinkedHashSet(_favoriteChannelIds.value)
            if (favorite) {
                next.add(normalized)
            } else {
                next.remove(normalized)
            }
            _favoriteChannelIds.value = next
        }
    }

    override suspend fun clear() {
        synchronized(lock) {
            _favoriteChannelIds.value = emptySet()
        }
    }

    private fun normalizeIds(ids: Collection<String>): Set<String> {
        val result = LinkedHashSet<String>()
        ids.forEach { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                result.add(trimmed)
            }
        }
        return result
    }
}

/**
 * 基于 Jetpack DataStore Preferences 的本机频道收藏持久化实现。
 * 使用有序 JSON 数组保存频道 ID 列表，完整保留添加顺序且跨冷启动持久留存；
 * 发生底层读取 IO 或解析异常时降级为空集合，绝不阻塞正常直播。
 */
class DataStoreChannelFavoritesStore(
    private val dataStore: DataStore<Preferences>,
) : ChannelFavoritesStore {

    constructor(context: Context) : this(context.applicationContext.channelFavoritesDataStore)

    override val favoriteChannelIds: Flow<Set<String>> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> decodeIds(prefs[FAVORITE_CHANNEL_IDS_KEY]) }

    override suspend fun getFavoriteChannelIds(): Set<String> = favoriteChannelIds.first()

    override suspend fun toggleFavorite(channelId: String): Boolean {
        val normalized = channelId.trim()
        if (normalized.isEmpty()) return false
        var nowFavorited = false
        dataStore.edit { prefs ->
            val next = LinkedHashSet(decodeIds(prefs[FAVORITE_CHANNEL_IDS_KEY]))
            nowFavorited = if (next.contains(normalized)) {
                next.remove(normalized)
                false
            } else {
                next.add(normalized)
                true
            }
            prefs[FAVORITE_CHANNEL_IDS_KEY] = encodeIds(next)
        }
        return nowFavorited
    }

    override suspend fun setFavorite(channelId: String, favorite: Boolean) {
        val normalized = channelId.trim()
        if (normalized.isEmpty()) return
        dataStore.edit { prefs ->
            val next = LinkedHashSet(decodeIds(prefs[FAVORITE_CHANNEL_IDS_KEY]))
            if (favorite) {
                next.add(normalized)
            } else {
                next.remove(normalized)
            }
            prefs[FAVORITE_CHANNEL_IDS_KEY] = encodeIds(next)
        }
    }

    override suspend fun clear() {
        dataStore.edit { prefs ->
            prefs.remove(FAVORITE_CHANNEL_IDS_KEY)
        }
    }

    private fun decodeIds(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return runCatching {
            val list = json.decodeFromString(stringListSerializer, raw)
            val ordered = LinkedHashSet<String>()
            list.forEach { item ->
                val trimmed = item.trim()
                if (trimmed.isNotEmpty()) {
                    ordered.add(trimmed)
                }
            }
            ordered as Set<String>
        }.getOrDefault(emptySet())
    }

    private fun encodeIds(ids: Set<String>): String =
        json.encodeToString(stringListSerializer, ids.toList())

    companion object {
        private val FAVORITE_CHANNEL_IDS_KEY = stringPreferencesKey("favorite_channel_ids_json")
        private val json = Json { ignoreUnknownKeys = true }
        private val stringListSerializer = ListSerializer(String.serializer())
    }
}
