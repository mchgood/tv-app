package com.hometv.app.movie

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 影视片库筛选、排序与元数据解析单元测试（票据 #20 / A07）。
 */
class CatalogFilterEngineTest {

    private data class TestCatalogItem(
        override val title: String,
        override val categories: List<String> = emptyList(),
        override val area: String = "",
        override val year: Int? = null,
        override val updatedAtEpochSec: Long = 0L,
        override val popularity: Double = 0.0,
        override val mediaType: CatalogMediaType = CatalogMediaType.MOVIE,
    ) : CatalogFilterable

    private val movieSamples = listOf(
        TestCatalogItem(
            title = "深海回声",
            categories = listOf("纪录", "自然"),
            area = "中国大陆",
            year = 2025,
            updatedAtEpochSec = 1_740_000_000L,
            popularity = 8500.0,
        ),
        TestCatalogItem(
            title = "星际漫游",
            categories = listOf("科幻", "剧情"),
            area = "美国",
            year = 2024,
            updatedAtEpochSec = 1_742_000_000L,
            popularity = 12_000.0,
        ),
        TestCatalogItem(
            title = "山海之间",
            categories = listOf("剧情"),
            area = "中国大陆",
            year = 2024,
            updatedAtEpochSec = 1_738_000_000L,
            popularity = 9800.0,
        ),
        TestCatalogItem(
            title = "古堡往事",
            categories = listOf("悬疑", "剧情"),
            area = "英国",
            year = 2022,
            updatedAtEpochSec = 1_730_000_000L,
            popularity = 6200.0,
        ),
    )

    private val seriesSamples = listOf(
        TestCatalogItem(
            title = "甄嬛传",
            categories = listOf("古装", "剧情"),
            area = "中国大陆",
            year = 2011,
            updatedAtEpochSec = 1_735_000_000L,
            popularity = 99_000.0,
            mediaType = CatalogMediaType.SERIES,
        ),
        TestCatalogItem(
            title = "繁花岁月",
            categories = listOf("剧情", "年代"),
            area = "中国大陆",
            year = 2024,
            updatedAtEpochSec = 1_743_000_000L,
            popularity = 42_000.0,
            mediaType = CatalogMediaType.SERIES,
        ),
        TestCatalogItem(
            title = "东京深夜食堂",
            categories = listOf("治愈", "剧情"),
            area = "日本",
            year = 2024,
            updatedAtEpochSec = 1_741_000_000L,
            popularity = 21_000.0,
            mediaType = CatalogMediaType.SERIES,
        ),
    )

    @Test
    fun `动态汇总电影与电视剧片库可用筛选项并去重排序`() {
        val options = CatalogFilterEngine.extractOptions(movieSamples)
        assertEquals(listOf("剧情", "悬疑", "科幻", "纪录", "自然"), options.categories)
        assertEquals(listOf("中国大陆", "美国", "英国"), options.areas)
        assertEquals(listOf(2025, 2024, 2022), options.years)

        val seriesOptions = CatalogFilterEngine.extractOptions(seriesSamples)
        assertEquals(listOf("剧情", "古装", "年代", "治愈"), seriesOptions.categories)
        assertEquals(listOf("中国大陆", "日本"), seriesOptions.areas)
        assertEquals(listOf(2024, 2011), seriesOptions.years)
    }

    @Test
    fun `电影样例支持按类型、地区、年份单条件与多条件组合筛选，重置恢复全部`() {
        // 按类型筛选
        val drama = CatalogFilterEngine.apply(movieSamples, CatalogFilterState(category = "剧情"))
        assertEquals(listOf("星际漫游", "山海之间", "古堡往事"), drama.map { it.title })

        // 按地区筛选
        val mainland = CatalogFilterEngine.apply(movieSamples, CatalogFilterState(area = "中国大陆"))
        assertEquals(listOf("深海回声", "山海之间"), mainland.map { it.title })

        // 按年份筛选
        val year2024 = CatalogFilterEngine.apply(movieSamples, CatalogFilterState(year = 2024))
        assertEquals(listOf("星际漫游", "山海之间"), year2024.map { it.title })

        // 多条件组合：剧情 + 中国大陆 + 2024
        val combined = CatalogFilterState(category = "剧情", area = "中国大陆", year = 2024)
        assertTrue(combined.hasActiveFilters)
        assertEquals(listOf("山海之间"), CatalogFilterEngine.apply(movieSamples, combined).map { it.title })

        // 无匹配组合返回空列表，重置筛选后恢复全部
        val emptyState = CatalogFilterState(category = "科幻", area = "中国大陆", year = 2025)
        assertTrue(CatalogFilterEngine.apply(movieSamples, emptyState).isEmpty())

        val resetState = emptyState.resetFilters()
        assertFalse(resetState.hasActiveFilters)
        assertEquals(movieSamples.size, CatalogFilterEngine.apply(movieSamples, resetState).size)
    }

    @Test
    fun `电视剧样例同样支持类型、地区和年份组合筛选`() {
        val state = CatalogFilterState(category = "剧情", area = "中国大陆", year = 2011)
        val filtered = CatalogFilterEngine.apply(seriesSamples, state)
        assertEquals(listOf("甄嬛传"), filtered.map { it.title })

        val jp2024 = CatalogFilterEngine.apply(
            seriesSamples,
            CatalogFilterState(area = "日本", year = 2024),
        )
        assertEquals(listOf("东京深夜食堂"), jp2024.map { it.title })
    }

    @Test
    fun `按最近更新与热度稳定排序，切换排序即时生效且顺序确定`() {
        val byRecent = CatalogFilterEngine.apply(
            movieSamples.reversed(),
            CatalogFilterState(sortOrder = CatalogSortOrder.RECENT_UPDATE),
        )
        assertEquals(listOf("星际漫游", "深海回声", "山海之间", "古堡往事"), byRecent.map { it.title })

        val byPopularity = CatalogFilterEngine.apply(
            movieSamples,
            CatalogFilterState(sortOrder = CatalogSortOrder.POPULARITY),
        )
        assertEquals(listOf("星际漫游", "山海之间", "深海回声", "古堡往事"), byPopularity.map { it.title })

        // 电视剧按热度排序：甄嬛传(99000) > 繁花岁月(42000) > 东京深夜食堂(21000)
        val seriesByHot = CatalogFilterEngine.apply(
            seriesSamples,
            CatalogFilterState(sortOrder = CatalogSortOrder.POPULARITY),
        )
        assertEquals(listOf("甄嬛传", "繁花岁月", "东京深夜食堂"), seriesByHot.map { it.title })

        // 电视剧按最近更新排序：繁花岁月 > 东京深夜食堂 > 甄嬛传
        val seriesByRecent = CatalogFilterEngine.apply(
            seriesSamples,
            CatalogFilterState(sortOrder = CatalogSortOrder.RECENT_UPDATE),
        )
        assertEquals(listOf("繁花岁月", "东京深夜食堂", "甄嬛传"), seriesByRecent.map { it.title })
    }

    @Test
    fun `缺失更新时间与热度时排序安全降级且顺序确定`() {
        val sparse = listOf(
            TestCatalogItem(title = "无元数据B"),
            TestCatalogItem(title = "有年份无时间", year = 2025),
            TestCatalogItem(title = "无元数据A"),
            TestCatalogItem(title = "有时间有热度", year = 2023, updatedAtEpochSec = 1_700_000_000L, popularity = 50.0),
        )
        val recent = CatalogFilterEngine.apply(sparse, CatalogFilterState(sortOrder = CatalogSortOrder.RECENT_UPDATE))
        assertEquals(listOf("有时间有热度", "有年份无时间", "无元数据A", "无元数据B"), recent.map { it.title })

        val hot = CatalogFilterEngine.apply(sparse, CatalogFilterState(sortOrder = CatalogSortOrder.POPULARITY))
        assertEquals(listOf("有时间有热度", "有年份无时间", "无元数据A", "无元数据B"), hot.map { it.title })
    }

    @Test
    fun `片库列表变化后清理失效筛选条件并保留有效条件`() {
        val options = CatalogFilterOptions(
            categories = listOf("剧情"),
            areas = listOf("中国大陆"),
            years = listOf(2024),
        )
        val sanitized = CatalogFilterEngine.sanitizeState(
            CatalogFilterState(
                category = "科幻",
                area = "中国大陆",
                year = 2020,
                sortOrder = CatalogSortOrder.POPULARITY,
            ),
            options,
        )
        assertNull(sanitized.category)
        assertEquals("中国大陆", sanitized.area)
        assertNull(sanitized.year)
        assertEquals(CatalogSortOrder.POPULARITY, sanitized.sortOrder)
    }

    @Test
    fun `解析苹果 CMS 元数据并安全降级缺失或异常字段`() {
        val full = Json.parseToJsonElement(
            """
            {
              "vod_class": "动作, 科幻/冒险",
              "type_name": "动作片",
              "vod_area": "美国",
              "vod_year": "2024年",
              "vod_time": "2025-03-18 14:20:00",
              "vod_hits": "15800"
            }
            """.trimIndent(),
        ).jsonObject
        val fullMeta = CatalogMetadataParser.parseCms(full)
        assertEquals(listOf("动作", "科幻", "冒险"), fullMeta.categories)
        assertEquals("美国", fullMeta.area)
        assertEquals(2024, fullMeta.year)
        assertEquals(1_742_307_600L, fullMeta.updatedAtEpochSec)
        assertEquals(15800.0, fullMeta.popularity, 0.001)

        // 缺少 vod_class 与 vod_hits 时分别回退 type_name 与 vod_score
        val fallback = Json.parseToJsonElement(
            """
            {
              "type_name": "国产剧",
              "vod_area": "中国大陆",
              "vod_year": 2011,
              "vod_time_add": 1735000000,
              "vod_score": "9.4"
            }
            """.trimIndent(),
        ).jsonObject
        val fallbackMeta = CatalogMetadataParser.parseCms(fallback)
        assertEquals(listOf("国产剧"), fallbackMeta.categories)
        assertEquals("中国大陆", fallbackMeta.area)
        assertEquals(2011, fallbackMeta.year)
        assertEquals(1_735_000_000L, fallbackMeta.updatedAtEpochSec)
        assertEquals(9.4, fallbackMeta.popularity, 0.001)

        // 字段全缺失或非法值时安全降级不抛异常
        val broken = Json.parseToJsonElement(
            """
            {
              "vod_class": "  ",
              "vod_area": "",
              "vod_year": "未知",
              "vod_time": "not-a-date",
              "vod_hits": "N/A"
            }
            """.trimIndent(),
        ).jsonObject
        val brokenMeta = CatalogMetadataParser.parseCms(broken)
        assertTrue(brokenMeta.categories.isEmpty())
        assertEquals("", brokenMeta.area)
        assertNull(brokenMeta.year)
        assertEquals(0L, brokenMeta.updatedAtEpochSec)
        assertEquals(0.0, brokenMeta.popularity, 0.001)
    }

    @Test
    fun `解析自定义 JSON 元数据支持多种常见字段与时间格式`() {
        val obj = Json.parseToJsonElement(
            """
            {
              "categories": ["纪录", "海洋"],
              "region": "中国大陆",
              "year": 2025,
              "updatedAt": "2025-03-18T14:20:00Z",
              "popularity": "1.2万"
            }
            """.trimIndent(),
        ).jsonObject
        val meta = CatalogMetadataParser.parseJson(obj)
        assertEquals(listOf("纪录", "海洋"), meta.categories)
        assertEquals("中国大陆", meta.area)
        assertEquals(2025, meta.year)
        assertEquals(1_742_307_600L, meta.updatedAtEpochSec)
        assertEquals(12_000.0, meta.popularity, 0.001)

        // 毫秒时间戳与单字符串 genre/score 同样兼容
        val alt = Json.parseToJsonElement(
            """
            {
              "genre": "古装、剧情",
              "area": "中国香港",
              "year": "2019",
              "time": 1742307600000,
              "rating": 8.7
            }
            """.trimIndent(),
        ).jsonObject
        val altMeta = CatalogMetadataParser.parseJson(alt)
        assertEquals(listOf("古装", "剧情"), altMeta.categories)
        assertEquals("中国香港", altMeta.area)
        assertEquals(2019, altMeta.year)
        assertEquals(1_742_307_600L, altMeta.updatedAtEpochSec)
        assertEquals(8.7, altMeta.popularity, 0.001)
    }
}
