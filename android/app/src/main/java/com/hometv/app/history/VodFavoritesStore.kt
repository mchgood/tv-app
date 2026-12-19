package com.hometv.app.history

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hometv.app.movie.Movie
import com.hometv.app.movie.Series
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private const val VOD_FAVORITES_DATASTORE_NAME = "hometv_vod_favorites"

private val Context.vodFavoritesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = VOD_FAVORITES_DATASTORE_NAME,
)

/**
 * 本机影视收藏条目（支持电影与电视剧）。
 * 遵循脱敏原则：[toString] 不输出播放地址或剧集快照内的链接。
 */
@Serializable
data class VodFavoriteItem(
    val workId: String,
    val mediaType: VodMediaType,
    val title: String,
    val year: Int? = null,
    val poster: String? = null,
    val actors: String = "",
    val summary: String = "",
    val playUrl: String? = null,
    val seriesSnapshot: Series? = null,
    val addedAtMs: Long = 0L,
) {
    /** 面向客厅列表展示的副标题信息。 */
    fun formatMetadata(): String {
        val parts = mutableListOf(mediaType.label)
        year?.let { parts.add(it.toString()) }
        if (mediaType == VodMediaType.SERIES && seriesSnapshot != null) {
            parts.add("共 ${seriesSnapshot.totalEpisodeCount} 集")
        }
        return parts.joinToString(" · ")
    }

    override fun toString(): String =
        "VodFavoriteItem(workId=$workId, mediaType=$mediaType, title=$title, year=$year, addedAtMs=$addedAtMs)"

    companion object {
        fun fromMovie(
            movie: Movie,
            addedAtMs: Long = System.currentTimeMillis(),
        ): VodFavoriteItem = VodFavoriteItem(
            workId = VodWorkId.forMovie(movie),
            mediaType = VodMediaType.MOVIE,
            title = movie.title,
            year = movie.year,
            poster = movie.poster,
            actors = movie.actors,
            summary = movie.summary,
            playUrl = movie.url,
            addedAtMs = addedAtMs,
        )

        fun fromSeries(
            series: Series,
            addedAtMs: Long = System.currentTimeMillis(),
        ): VodFavoriteItem = VodFavoriteItem(
            workId = VodWorkId.forSeries(series),
            mediaType = VodMediaType.SERIES,
            title = series.title,
            year = series.year,
            poster = series.poster,
            actors = series.actors,
            summary = series.summary,
            seriesSnapshot = series,
            addedAtMs = addedAtMs,
        )
    }
}

/**
 * 本机影视收藏存储接口：
 * 独立于直播频道收藏与观看历史，绝不上传服务端，不同设备目录互不影响。
 */
interface VodFavoritesStore {
    val favorites: Flow<List<VodFavoriteItem>>

    suspend fun getFavorites(): List<VodFavoriteItem>

    suspend fun isFavorite(workId: String): Boolean

    /** 切换影视收藏状态：加入收藏返回 true，取消收藏返回 false。 */
    suspend fun toggleFavorite(item: VodFavoriteItem): Boolean

    suspend fun setFavorite(item: VodFavoriteItem, favorite: Boolean)

    suspend fun removeFavorite(workId: String)

    suspend fun clearAll()
}

/**
 * 内存影视收藏实现，供单元测试与轻量测试容器使用。
 */
class InMemoryVodFavoritesStore(
    initialItems: List<VodFavoriteItem> = emptyList(),
) : VodFavoritesStore {

    private val lock = Any()
    private val _favorites = MutableStateFlow(normalizeFavoritesList(initialItems))
    override val favorites: Flow<List<VodFavoriteItem>> = _favorites.asStateFlow()

    override suspend fun getFavorites(): List<VodFavoriteItem> = _favorites.value

    override suspend fun isFavorite(workId: String): Boolean {
        val key = workId.trim()
        if (key.isEmpty()) return false
        return _favorites.value.any { it.workId == key }
    }

    override suspend fun toggleFavorite(item: VodFavoriteItem): Boolean {
        val key = item.workId.trim()
        if (key.isEmpty() || item.title.isBlank()) return false
        synchronized(lock) {
            val current = _favorites.value
            val exists = current.any { it.workId == key }
            return if (exists) {
                _favorites.value = current.filterNot { it.workId == key }
                false
            } else {
                val normalized = item.copy(workId = key)
                _favorites.value = listOf(normalized) + current
                true
            }
        }
    }

    override suspend fun setFavorite(item: VodFavoriteItem, favorite: Boolean) {
        val key = item.workId.trim()
        if (key.isEmpty() || item.title.isBlank()) return
        synchronized(lock) {
            val remaining = _favorites.value.filterNot { it.workId == key }
            _favorites.value = if (favorite) {
                listOf(item.copy(workId = key)) + remaining
            } else {
                remaining
            }
        }
    }

    override suspend fun removeFavorite(workId: String) {
        val key = workId.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            _favorites.value = _favorites.value.filterNot { it.workId == key }
        }
    }

    override suspend fun clearAll() {
        synchronized(lock) {
            _favorites.value = emptyList()
        }
    }
}

/**
 * 基于 Jetpack DataStore Preferences 的本机影视收藏持久化实现。
 * 发生底层读取异常时安全降级为空列表，绝不阻塞正常直播。
 */
class DataStoreVodFavoritesStore(
    private val dataStore: DataStore<Preferences>,
) : VodFavoritesStore {

    constructor(context: Context) : this(context.applicationContext.vodFavoritesDataStore)

    override val favorites: Flow<List<VodFavoriteItem>> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> decodeItems(prefs[VOD_FAVORITES_KEY]) }

    override suspend fun getFavorites(): List<VodFavoriteItem> = favorites.first()

    override suspend fun isFavorite(workId: String): Boolean {
        val key = workId.trim()
        if (key.isEmpty()) return false
        return getFavorites().any { it.workId == key }
    }

    override suspend fun toggleFavorite(item: VodFavoriteItem): Boolean {
        val key = item.workId.trim()
        if (key.isEmpty() || item.title.isBlank()) return false
        var nowFavorited = false
        dataStore.edit { prefs ->
            val current = decodeItems(prefs[VOD_FAVORITES_KEY])
            val exists = current.any { it.workId == key }
            val next = if (exists) {
                nowFavorited = false
                current.filterNot { it.workId == key }
            } else {
                nowFavorited = true
                listOf(item.copy(workId = key)) + current
            }
            prefs[VOD_FAVORITES_KEY] = encodeItems(next)
        }
        return nowFavorited
    }

    override suspend fun setFavorite(item: VodFavoriteItem, favorite: Boolean) {
        val key = item.workId.trim()
        if (key.isEmpty() || item.title.isBlank()) return
        dataStore.edit { prefs ->
            val current = decodeItems(prefs[VOD_FAVORITES_KEY])
            val remaining = current.filterNot { it.workId == key }
            val next = if (favorite) listOf(item.copy(workId = key)) + remaining else remaining
            prefs[VOD_FAVORITES_KEY] = encodeItems(next)
        }
    }

    override suspend fun removeFavorite(workId: String) {
        val key = workId.trim()
        if (key.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodeItems(prefs[VOD_FAVORITES_KEY])
            prefs[VOD_FAVORITES_KEY] = encodeItems(current.filterNot { it.workId == key })
        }
    }

    override suspend fun clearAll() {
        dataStore.edit { prefs ->
            prefs.remove(VOD_FAVORITES_KEY)
        }
    }

    private fun decodeItems(raw: String?): List<VodFavoriteItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val decoded = json.decodeFromString(itemListSerializer, raw)
            normalizeFavoritesList(decoded)
        }.getOrDefault(emptyList())
    }

    private fun encodeItems(items: List<VodFavoriteItem>): String =
        json.encodeToString(itemListSerializer, items)

    companion object {
        private val VOD_FAVORITES_KEY = stringPreferencesKey("vod_favorites_items_json")
        private val json = Json { ignoreUnknownKeys = true }
        private val itemListSerializer = ListSerializer(VodFavoriteItem.serializer())
    }
}

private fun normalizeFavoritesList(items: List<VodFavoriteItem>): List<VodFavoriteItem> {
    val deduped = LinkedHashMap<String, VodFavoriteItem>()
    items
        .filter { it.workId.isNotBlank() && it.title.isNotBlank() }
        .forEach { item ->
            val key = item.workId.trim()
            if (!deduped.containsKey(key)) {
                deduped[key] = item.copy(workId = key)
            }
        }
    return deduped.values.toList()
}
