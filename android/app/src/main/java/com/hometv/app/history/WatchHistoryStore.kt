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

private const val WATCH_HISTORY_DATASTORE_NAME = "hometv_watch_history"

private val Context.watchHistoryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = WATCH_HISTORY_DATASTORE_NAME,
)

/**
 * 点播作品类型（用于观看历史与影视收藏区分电影与电视剧）。
 */
@Serializable
enum class VodMediaType(val label: String) {
    MOVIE("电影"),
    SERIES("电视剧"),
}

/**
 * 作品稳定标识生成器：
 * - 电影按“规范化标题 + 年份”区分，确保同名不同年份作品不会错误合并进度（Q45）；
 * - 电视剧直接复用具备片库前缀与身份语义的 [Series.id]。
 */
object VodWorkId {
    fun forMovie(movie: Movie): String {
        val normalizedTitle = movie.title.trim()
        val yearPart = movie.year?.toString() ?: "0"
        return "movie:$normalizedTitle|$yearPart"
    }

    fun forSeries(series: Series): String = series.id.trim()
}

/**
 * 本机观看历史单条记录：
 * 保存作品标识、类型、集数、播放位置与总时长，以及可直接续播的元数据快照。
 * 遵循脱敏原则：[toString] 不输出播放地址或剧集快照内的链接。
 */
@Serializable
data class WatchHistoryRecord(
    val workId: String,
    val mediaType: VodMediaType,
    val title: String,
    val year: Int? = null,
    val poster: String? = null,
    val actors: String = "",
    val summary: String = "",
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val watchedAtMs: Long = 0L,
    val playUrl: String? = null,
    val seriesSnapshot: Series? = null,
) {
    /** 0..1 区间播放进度比例，总时长未知时返回 0。 */
    val progressRatio: Float
        get() = if (durationMs > 0L) {
            (positionMs.coerceAtLeast(0L).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    /** 0..1000 进度条刻度值。 */
    val progressPermille: Int
        get() = (progressRatio * 1000f).toInt().coerceIn(0, 1000)

    /** 供续播时的安全起播位置（若已接近尾声，重新播放时从头开始避免直接播完退出）。 */
    fun resolveResumePositionMs(): Long {
        val safePos = positionMs.coerceAtLeast(0L)
        if (durationMs > END_THRESHOLD_MS && safePos >= durationMs - END_THRESHOLD_MS) {
            return 0L
        }
        return safePos
    }

    /** 面向客厅遥控界面的清晰集数与进度摘要文案。 */
    fun formatSubtitle(): String {
        val parts = mutableListOf<String>()
        if (mediaType == VodMediaType.SERIES && episodeNumber != null) {
            val hasMultiSeasons = (seriesSnapshot?.seasons?.size ?: 1) > 1
            val epLabel = if (hasMultiSeasons && seasonNumber != null) {
                "第 $seasonNumber 季 第 $episodeNumber 集"
            } else {
                "第 $episodeNumber 集"
            }
            parts.add(epLabel)
        }
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)
        val progressText = when {
            safeDur > 0L -> "已看 ${formatClock(safePos)} / ${formatClock(safeDur)}"
            safePos > 0L -> "已看 ${formatClock(safePos)}"
            else -> "刚刚观看"
        }
        parts.add(progressText)
        return parts.joinToString(" · ")
    }

    override fun toString(): String =
        "WatchHistoryRecord(workId=$workId, mediaType=$mediaType, title=$title, " +
            "season=$seasonNumber, episode=$episodeNumber, positionMs=$positionMs, " +
            "durationMs=$durationMs, watchedAtMs=$watchedAtMs)"

    companion object {
        private const val END_THRESHOLD_MS = 3_000L

        fun formatClock(ms: Long): String {
            val totalSec = (ms.coerceAtLeast(0L) / 1_000L)
            val hours = totalSec / 3_600L
            val minutes = (totalSec % 3_600L) / 60L
            val seconds = totalSec % 60L
            return if (hours > 0L) {
                "%d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "%02d:%02d".format(minutes, seconds)
            }
        }

        fun forMovie(
            movie: Movie,
            positionMs: Long,
            durationMs: Long,
            watchedAtMs: Long = System.currentTimeMillis(),
            workId: String = VodWorkId.forMovie(movie),
        ): WatchHistoryRecord = WatchHistoryRecord(
            workId = workId,
            mediaType = VodMediaType.MOVIE,
            title = movie.title,
            year = movie.year,
            poster = movie.poster,
            actors = movie.actors,
            summary = movie.summary,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            watchedAtMs = watchedAtMs,
            playUrl = movie.url,
        )

        fun forSeries(
            series: Series,
            seasonNumber: Int,
            episodeNumber: Int,
            episodeTitle: String = "",
            positionMs: Long,
            durationMs: Long,
            watchedAtMs: Long = System.currentTimeMillis(),
        ): WatchHistoryRecord = WatchHistoryRecord(
            workId = VodWorkId.forSeries(series),
            mediaType = VodMediaType.SERIES,
            title = series.title,
            year = series.year,
            poster = series.poster,
            actors = series.actors,
            summary = series.summary,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            episodeTitle = episodeTitle,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
            watchedAtMs = watchedAtMs,
            seriesSnapshot = series,
        )
    }
}

/**
 * 本机观看历史存储接口：
 * 仅保存于当前电视本机，绝不上传服务端，不同设备目录完全隔离。
 */
interface WatchHistoryStore {
    val records: Flow<List<WatchHistoryRecord>>

    suspend fun getRecords(): List<WatchHistoryRecord>

    suspend fun findByWorkId(workId: String): WatchHistoryRecord?

    /** 写入或更新某作品的观看进度，按最近观看时间置顶且不重复堆积。 */
    suspend fun upsert(record: WatchHistoryRecord)

    suspend fun remove(workId: String)

    /** 一键清空本机全部观看历史（不影响收藏与直播配置）。 */
    suspend fun clearAll()

    companion object {
        const val DEFAULT_MAX_RECORDS = 100
    }
}

/**
 * 内存观看历史实现，供单元测试与轻量测试容器使用。
 */
class InMemoryWatchHistoryStore(
    initialRecords: List<WatchHistoryRecord> = emptyList(),
    private val maxRecords: Int = WatchHistoryStore.DEFAULT_MAX_RECORDS,
) : WatchHistoryStore {

    private val lock = Any()
    private val _records = MutableStateFlow(normalizeHistoryList(initialRecords, maxRecords))
    override val records: Flow<List<WatchHistoryRecord>> = _records.asStateFlow()

    override suspend fun getRecords(): List<WatchHistoryRecord> = _records.value

    override suspend fun findByWorkId(workId: String): WatchHistoryRecord? {
        val key = workId.trim()
        if (key.isEmpty()) return null
        return _records.value.firstOrNull { it.workId == key }
    }

    override suspend fun upsert(record: WatchHistoryRecord) {
        val key = record.workId.trim()
        if (key.isEmpty() || record.title.isBlank()) return
        synchronized(lock) {
            val merged = mergeHistoryRecord(_records.value, record.copy(workId = key), maxRecords)
            _records.value = merged
        }
    }

    override suspend fun remove(workId: String) {
        val key = workId.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            _records.value = _records.value.filterNot { it.workId == key }
        }
    }

    override suspend fun clearAll() {
        synchronized(lock) {
            _records.value = emptyList()
        }
    }
}

/**
 * 基于 Jetpack DataStore Preferences 的本机观看历史持久化实现。
 * 读取异常时安全降级为空列表，绝不阻塞正常直播。
 */
class DataStoreWatchHistoryStore(
    private val dataStore: DataStore<Preferences>,
    private val maxRecords: Int = WatchHistoryStore.DEFAULT_MAX_RECORDS,
) : WatchHistoryStore {

    constructor(context: Context) : this(context.applicationContext.watchHistoryDataStore)

    override val records: Flow<List<WatchHistoryRecord>> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> decodeRecords(prefs[WATCH_HISTORY_KEY]) }

    override suspend fun getRecords(): List<WatchHistoryRecord> = records.first()

    override suspend fun findByWorkId(workId: String): WatchHistoryRecord? {
        val key = workId.trim()
        if (key.isEmpty()) return null
        return getRecords().firstOrNull { it.workId == key }
    }

    override suspend fun upsert(record: WatchHistoryRecord) {
        val key = record.workId.trim()
        if (key.isEmpty() || record.title.isBlank()) return
        dataStore.edit { prefs ->
            val current = decodeRecords(prefs[WATCH_HISTORY_KEY])
            val merged = mergeHistoryRecord(current, record.copy(workId = key), maxRecords)
            prefs[WATCH_HISTORY_KEY] = encodeRecords(merged)
        }
    }

    override suspend fun remove(workId: String) {
        val key = workId.trim()
        if (key.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodeRecords(prefs[WATCH_HISTORY_KEY])
            prefs[WATCH_HISTORY_KEY] = encodeRecords(current.filterNot { it.workId == key })
        }
    }

    override suspend fun clearAll() {
        dataStore.edit { prefs ->
            prefs.remove(WATCH_HISTORY_KEY)
        }
    }

    private fun decodeRecords(raw: String?): List<WatchHistoryRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val decoded = json.decodeFromString(recordListSerializer, raw)
            normalizeHistoryList(decoded, maxRecords)
        }.getOrDefault(emptyList())
    }

    private fun encodeRecords(items: List<WatchHistoryRecord>): String =
        json.encodeToString(recordListSerializer, items)

    companion object {
        private val WATCH_HISTORY_KEY = stringPreferencesKey("watch_history_records_json")
        private val json = Json { ignoreUnknownKeys = true }
        private val recordListSerializer = ListSerializer(WatchHistoryRecord.serializer())
    }
}

private fun mergeHistoryRecord(
    existing: List<WatchHistoryRecord>,
    incoming: WatchHistoryRecord,
    maxRecords: Int,
): List<WatchHistoryRecord> {
    val previous = existing.firstOrNull { it.workId == incoming.workId }
    val resolved = if (previous != null) {
        incoming.copy(
            poster = incoming.poster ?: previous.poster,
            actors = incoming.actors.ifBlank { previous.actors },
            summary = incoming.summary.ifBlank { previous.summary },
            year = incoming.year ?: previous.year,
            playUrl = incoming.playUrl ?: previous.playUrl,
            seriesSnapshot = incoming.seriesSnapshot ?: previous.seriesSnapshot,
        )
    } else {
        incoming
    }
    val remaining = existing.filterNot { it.workId == resolved.workId }
    return (listOf(resolved) + remaining)
        .sortedByDescending { it.watchedAtMs }
        .take(maxRecords.coerceAtLeast(1))
}

private fun normalizeHistoryList(
    items: List<WatchHistoryRecord>,
    maxRecords: Int,
): List<WatchHistoryRecord> {
    val deduped = LinkedHashMap<String, WatchHistoryRecord>()
    items
        .filter { it.workId.isNotBlank() && it.title.isNotBlank() }
        .sortedByDescending { it.watchedAtMs }
        .forEach { record ->
            val key = record.workId.trim()
            if (!deduped.containsKey(key)) {
                deduped[key] = record.copy(workId = key)
            }
        }
    return deduped.values.take(maxRecords.coerceAtLeast(1))
}
