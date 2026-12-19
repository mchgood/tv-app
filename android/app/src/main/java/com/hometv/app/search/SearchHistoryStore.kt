package com.hometv.app.search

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

private const val SEARCH_HISTORY_DATASTORE_NAME = "hometv_search_history"

private val Context.searchHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = SEARCH_HISTORY_DATASTORE_NAME,
)

/**
 * 本机影视搜索历史存储接口（Q44 / A11）：
 * 仅保存在当前电视本机，绝不向远端上传；支持去重置顶、限制条数与一键清空，且不同设备互不影响。
 */
interface SearchHistoryStore {
    val history: Flow<List<String>>

    suspend fun getHistory(): List<String>

    suspend fun record(keyword: String)

    suspend fun remove(keyword: String)

    suspend fun clear()
}

/**
 * 内存实现，供轻量测试或测试容器使用。
 */
class InMemorySearchHistoryStore(
    initialKeywords: Collection<String> = emptyList(),
    private val maxItems: Int = DEFAULT_MAX_HISTORY,
) : SearchHistoryStore {

    private val lock = Any()
    private val _history = MutableStateFlow(sanitizeList(initialKeywords, maxItems))
    override val history: Flow<List<String>> = _history.asStateFlow()

    override suspend fun getHistory(): List<String> = _history.value

    override suspend fun record(keyword: String) {
        val cleaned = cleanKeyword(keyword) ?: return
        synchronized(lock) {
            _history.value = prependUnique(_history.value, cleaned, maxItems)
        }
    }

    override suspend fun remove(keyword: String) {
        val cleaned = cleanKeyword(keyword) ?: return
        synchronized(lock) {
            _history.value = _history.value.filterNot { it == cleaned }
        }
    }

    override suspend fun clear() {
        synchronized(lock) {
            _history.value = emptyList()
        }
    }

    companion object {
        const val DEFAULT_MAX_HISTORY = 12
        const val MAX_KEYWORD_LENGTH = 32

        internal fun cleanKeyword(raw: String): String? =
            raw.trim().take(MAX_KEYWORD_LENGTH).takeIf { it.isNotEmpty() }

        internal fun prependUnique(current: List<String>, keyword: String, maxItems: Int): List<String> {
            val limit = maxItems.coerceAtLeast(1)
            val result = ArrayList<String>(minOf(current.size + 1, limit))
            result.add(keyword)
            for (item in current) {
                if (result.size >= limit) break
                if (item != keyword) {
                    result.add(item)
                }
            }
            return result
        }

        internal fun sanitizeList(raw: Collection<String>, maxItems: Int): List<String> {
            val limit = maxItems.coerceAtLeast(1)
            val ordered = LinkedHashSet<String>()
            for (item in raw) {
                val cleaned = cleanKeyword(item) ?: continue
                ordered.add(cleaned)
                if (ordered.size >= limit) break
            }
            return ordered.toList()
        }
    }
}

/**
 * 基于 Jetpack DataStore Preferences 的本机搜索历史持久化实现。
 * 发生底层读取 IO 或 JSON 格式损坏时安全降级为空列表，绝不阻塞正常直播。
 */
class DataStoreSearchHistoryStore(
    private val dataStore: DataStore<Preferences>,
    private val maxItems: Int = InMemorySearchHistoryStore.DEFAULT_MAX_HISTORY,
) : SearchHistoryStore {

    constructor(
        context: Context,
        maxItems: Int = InMemorySearchHistoryStore.DEFAULT_MAX_HISTORY,
    ) : this(context.applicationContext.searchHistoryDataStore, maxItems)

    override val history: Flow<List<String>> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> decodeKeywords(prefs[SEARCH_HISTORY_KEY]) }

    override suspend fun getHistory(): List<String> = history.first()

    override suspend fun record(keyword: String) {
        val cleaned = InMemorySearchHistoryStore.cleanKeyword(keyword) ?: return
        dataStore.edit { prefs ->
            val current = decodeKeywords(prefs[SEARCH_HISTORY_KEY])
            val updated = InMemorySearchHistoryStore.prependUnique(current, cleaned, maxItems)
            prefs[SEARCH_HISTORY_KEY] = encodeKeywords(updated)
        }
    }

    override suspend fun remove(keyword: String) {
        val cleaned = InMemorySearchHistoryStore.cleanKeyword(keyword) ?: return
        dataStore.edit { prefs ->
            val current = decodeKeywords(prefs[SEARCH_HISTORY_KEY])
            val updated = current.filterNot { it == cleaned }
            prefs[SEARCH_HISTORY_KEY] = encodeKeywords(updated)
        }
    }

    override suspend fun clear() {
        dataStore.edit { prefs ->
            prefs.remove(SEARCH_HISTORY_KEY)
        }
    }

    private fun decodeKeywords(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val decoded = json.decodeFromString(stringListSerializer, raw)
            InMemorySearchHistoryStore.sanitizeList(decoded, maxItems)
        }.getOrDefault(emptyList())
    }

    private fun encodeKeywords(keywords: List<String>): String =
        json.encodeToString(stringListSerializer, keywords)

    companion object {
        private val SEARCH_HISTORY_KEY = stringPreferencesKey("search_history_keywords_json")
        private val json = Json { ignoreUnknownKeys = true }
        private val stringListSerializer = ListSerializer(String.serializer())
    }
}
