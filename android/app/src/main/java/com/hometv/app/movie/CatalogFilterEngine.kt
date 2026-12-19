package com.hometv.app.movie

import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 点播作品类型，供电影与电视剧海报墙复用筛选排序逻辑。
 */
enum class CatalogMediaType(val label: String) {
    MOVIE("电影"),
    SERIES("电视剧"),
}

/**
 * 海报墙排序方式（对齐 SPEC.md 与原型：最近更新 / 热度）。
 */
enum class CatalogSortOrder(val label: String) {
    RECENT_UPDATE("最近更新"),
    POPULARITY("热度"),
}

/**
 * 可参与片库筛选与排序的作品元数据视图。
 */
interface CatalogFilterable {
    val title: String
    val recommendationRank: Int? get() = null
    val categories: List<String>
    val area: String
    val year: Int?
    val updatedAtEpochSec: Long
    val popularity: Double
    val mediaType: CatalogMediaType
}

/**
 * 解析后的作品筛选与排序元数据。
 */
data class CatalogMetadata(
    val categories: List<String> = emptyList(),
    val area: String = "",
    val year: Int? = null,
    val updatedAtEpochSec: Long = 0L,
    val popularity: Double = 0.0,
)

/**
 * 当前筛选与排序条件。各筛选字段为 null 表示“全部”。
 */
data class CatalogFilterState(
    val category: String? = null,
    val area: String? = null,
    val year: Int? = null,
    val sortOrder: CatalogSortOrder = CatalogSortOrder.RECENT_UPDATE,
) {
    val hasActiveFilters: Boolean
        get() = category != null || area != null || year != null

    /** 清空类型、地区与年份条件，保留当前排序方式。 */
    fun resetFilters(): CatalogFilterState = copy(category = null, area = null, year = null)
}

/**
 * 从当前片库列表动态汇总的可用筛选项（已去重与确定性排序）。
 */
data class CatalogFilterOptions(
    val categories: List<String> = emptyList(),
    val areas: List<String> = emptyList(),
    val years: List<Int> = emptyList(),
)

/**
 * 影视片库多条件筛选与稳定排序核心引擎（纯函数，电影与电视剧共用）。
 */
object CatalogFilterEngine {

    /**
     * 汇总当前片库中可用的类型、地区、年份选项并去重排序。
     * 年份按新到旧排列；类型与地区按确定性顺序排列，不受多片库并发返回先后影响。
     */
    fun <T : CatalogFilterable> extractOptions(items: List<T>): CatalogFilterOptions {
        val categories = items.asSequence()
            .flatMap { it.categories.asSequence() }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .toList()
        val areas = items.asSequence()
            .map { it.area.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sorted()
            .toList()
        val years = items.asSequence()
            .mapNotNull { it.year }
            .distinct()
            .sortedDescending()
            .toList()
        return CatalogFilterOptions(categories = categories, areas = areas, years = years)
    }

    /**
     * 按当前筛选条件过滤并按指定方式稳定排序。
     */
    fun <T : CatalogFilterable> apply(items: List<T>, state: CatalogFilterState): List<T> {
        val targetCategory = state.category?.trim()?.takeIf { it.isNotEmpty() }
        val targetArea = state.area?.trim()?.takeIf { it.isNotEmpty() }
        val targetYear = state.year

        val filtered = items.filter { item ->
            (targetCategory == null || item.categories.any { it.trim() == targetCategory }) &&
                (targetArea == null || item.area.trim() == targetArea) &&
                (targetYear == null || item.year == targetYear)
        }

        if (items.firstOrNull()?.recommendationRank != null) {
            return if (state.sortOrder == CatalogSortOrder.RECENT_UPDATE) filtered
                else filtered.sortedByDescending { it.popularity }
        }
        val comparator = when (state.sortOrder) {
            CatalogSortOrder.RECENT_UPDATE -> compareByDescending<T> { it.updatedAtEpochSec }
                .thenByDescending { it.year ?: Int.MIN_VALUE }
                .thenByDescending { it.popularity }
                .thenBy { it.title }

            CatalogSortOrder.POPULARITY -> compareByDescending<T> { it.popularity }
                .thenByDescending { it.updatedAtEpochSec }
                .thenByDescending { it.year ?: Int.MIN_VALUE }
                .thenBy { it.title }
        }
        return filtered.sortedWith(comparator)
    }

    /**
     * 清理当前片库选项中已不存在的筛选值，保留仍然有效的条件与排序方式。
     */
    fun sanitizeState(state: CatalogFilterState, options: CatalogFilterOptions): CatalogFilterState {
        return state.copy(
            category = state.category?.takeIf { it in options.categories },
            area = state.area?.takeIf { it in options.areas },
            year = state.year?.takeIf { it in options.years },
        )
    }
}

/**
 * 苹果 CMS 与自定义 JSON 片库元数据安全解析器（兼容 Android 6.0 / API 23）。
 */
object CatalogMetadataParser {
    private val categorySeparator = Regex("[,，/、;；|\\s]+")
    private val yearRegex = Regex("(19\\d{2}|20\\d{2}|2100)")
    private val dateTimeRegex = Regex(
        "^(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})(?:[T\\s](\\d{1,2}):(\\d{1,2})(?::(\\d{1,2}))?(?:\\.\\d+)?)?(?:Z|([+-])(\\d{2}):?(\\d{2}))?$",
    )
    private val utcZone: TimeZone = TimeZone.getTimeZone("UTC")

    fun parseCms(obj: JsonObject): CatalogMetadata {
        val categories = parseCategories(obj["vod_class"]).ifEmpty {
            parseCategories(obj["type_name"])
        }
        val area = primitiveText(obj["vod_area"]).take(40)
        val year = parseYear(primitiveText(obj["vod_year"]))
        val updatedAt = parseEpochSec(obj["vod_time"]).takeIf { it > 0L }
            ?: parseEpochSec(obj["vod_time_add"])
        val popularity = firstPositivePopularity(
            obj["vod_hits"],
            obj["vod_hits_week"],
            obj["vod_hits_month"],
            obj["vod_hits_day"],
            obj["vod_score"],
            obj["vod_douban_score"],
        )
        return CatalogMetadata(
            categories = categories,
            area = area,
            year = year,
            updatedAtEpochSec = updatedAt,
            popularity = popularity,
        )
    }

    fun parseJson(obj: JsonObject): CatalogMetadata {
        val categories = listOf("categories", "genres", "category", "genre", "type")
            .asSequence()
            .map { parseCategories(obj[it]) }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        val area = (primitiveText(obj["area"]).ifEmpty { primitiveText(obj["region"]) }).take(40)
        val year = parseYear(primitiveText(obj["year"]))
        val updatedAt = listOf("updatedAt", "updated_at", "updateTime", "time")
            .asSequence()
            .map { parseEpochSec(obj[it]) }
            .firstOrNull { it > 0L }
            ?: 0L
        val popularity = firstPositivePopularity(
            obj["popularity"],
            obj["hits"],
            obj["hot"],
            obj["score"],
            obj["rating"],
        )
        return CatalogMetadata(
            categories = categories,
            area = area,
            year = year,
            updatedAtEpochSec = updatedAt,
            popularity = popularity,
        )
    }

    private fun primitiveText(element: JsonElement?): String {
        return (element as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    }

    private fun parseCategories(element: JsonElement?): List<String> {
        return when (element) {
            is JsonArray -> element.asSequence()
                .map { primitiveText(it) }
                .flatMap { splitCategories(it).asSequence() }
                .distinct()
                .take(8)
                .toList()

            is JsonPrimitive -> splitCategories(primitiveText(element)).take(8)
            else -> emptyList()
        }
    }

    private fun splitCategories(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(categorySeparator)
            .map { it.trim().take(24) }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    private fun parseYear(raw: String): Int? {
        if (raw.isBlank()) return null
        val match = yearRegex.find(raw) ?: return null
        return match.value.toIntOrNull()?.takeIf { it in 1900..2100 }
    }

    private fun parseEpochSec(element: JsonElement?): Long {
        val raw = primitiveText(element)
        if (raw.isEmpty()) return 0L

        // 纯数字时间戳：兼容秒级与毫秒级
        raw.toLongOrNull()?.let { numeric ->
            if (numeric <= 0L) return 0L
            return if (numeric > 10_000_000_000L) numeric / 1000L else numeric
        }

        val match = dateTimeRegex.matchEntire(raw) ?: return 0L
        val year = match.groupValues[1].toIntOrNull() ?: return 0L
        val month = match.groupValues[2].toIntOrNull() ?: return 0L
        val day = match.groupValues[3].toIntOrNull() ?: return 0L
        val hour = match.groupValues[4].toIntOrNull() ?: 0
        val minute = match.groupValues[5].toIntOrNull() ?: 0
        val second = match.groupValues[6].toIntOrNull() ?: 0
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59) {
            return 0L
        }

        val calendar = GregorianCalendar(utcZone).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }
        val baseSec = runCatching { calendar.timeInMillis / 1000L }.getOrNull() ?: return 0L
        if (baseSec <= 0L) return 0L

        val sign = match.groupValues[7]
        if (sign.isEmpty()) return baseSec
        val offsetHours = match.groupValues[8].toIntOrNull() ?: return baseSec
        val offsetMinutes = match.groupValues[9].toIntOrNull() ?: return baseSec
        val offsetSec = (offsetHours * 3600L + offsetMinutes * 60L) * if (sign == "+") 1L else -1L
        return (baseSec - offsetSec).coerceAtLeast(0L)
    }

    private fun firstPositivePopularity(vararg elements: JsonElement?): Double {
        for (element in elements) {
            val parsed = parsePopularity(primitiveText(element))
            if (parsed > 0.0) return parsed
        }
        return 0.0
    }

    private fun parsePopularity(raw: String): Double {
        if (raw.isEmpty()) return 0.0
        val normalized = raw.replace(",", "").trim()
        val value = when {
            normalized.endsWith("万") -> normalized.removeSuffix("万").trim().toDoubleOrNull()?.times(10_000.0)
            normalized.endsWith("w", ignoreCase = true) -> normalized.dropLast(1).trim().toDoubleOrNull()?.times(10_000.0)
            else -> normalized.toDoubleOrNull()
        } ?: return 0.0
        return if (value.isFinite() && value > 0.0) value else 0.0
    }
}
