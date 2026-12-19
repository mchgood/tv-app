package com.hometv.app.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多源作品身份合并引擎接缝测试（票据 #21 / Q45 / A07 / contracts 身份边界）。
 */
class VodIdentityMergerTest {

    @Test
    fun `规范化名称、年份、类型与季数完全一致时合并为一条并保留全部来源线路`() {
        val fromA = VodSearchItem(
            sourceId = "src-a",
            sourceName = "片库A",
            rawId = "a-1",
            title = "《甄嬛传》",
            year = 2011,
            type = VodType.SERIES,
            season = 1,
            episodeCount = 76,
            poster = null,
            actors = "孙俪",
            summary = "",
            lines = listOf(
                VodSourceLine("src-a", "片库A", "线路一", "https://demo.invalid/a/zhz.m3u8"),
            ),
        )
        val fromB = VodSearchItem(
            sourceId = "src-b",
            sourceName = "片库B",
            rawId = "b-9",
            title = "甄嬛传 ",
            year = 2011,
            type = VodType.SERIES,
            season = 1,
            episodeCount = 76,
            poster = "https://demo.invalid/b/cover.jpg",
            actors = "孙俪、陈建斌",
            summary = "经典宫廷剧",
            lines = listOf(
                VodSourceLine("src-b", "片库B", "高清线", "https://demo.invalid/b/zhz.m3u8"),
            ),
        )

        val merged = VodIdentityMerger.merge(listOf(fromA, fromB))

        assertEquals(1, merged.size)
        val item = merged.single()
        assertNotNull(item.identityKey)
        assertEquals(2011, item.year)
        assertEquals(VodType.SERIES, item.type)
        assertEquals(1, item.season)
        assertEquals(76, item.episodeCount)
        assertEquals(2, item.lines.size)
        assertEquals(listOf("片库A", "片库B"), item.sourceNames)
        assertEquals("https://demo.invalid/b/cover.jpg", item.poster)
        assertEquals("经典宫廷剧", item.summary)
        assertEquals(2, item.mergedCount)
    }

    @Test
    fun `同名不同年份作品严禁自动合并，必须独立展示`() {
        val xyj1986 = VodSearchItem(
            sourceId = "src-a",
            sourceName = "片库A",
            title = "西游记",
            year = 1986,
            type = VodType.SERIES,
            lines = listOf(VodSourceLine("src-a", "片库A", "经典线", "https://demo.invalid/1986.m3u8")),
        )
        val xyj2010 = VodSearchItem(
            sourceId = "src-b",
            sourceName = "片库B",
            title = "西游记",
            year = 2010,
            type = VodType.SERIES,
            lines = listOf(VodSourceLine("src-b", "片库B", "新版线", "https://demo.invalid/2010.m3u8")),
        )

        val merged = VodIdentityMerger.merge(listOf(xyj1986, xyj2010))

        assertEquals(2, merged.size)
        assertEquals(listOf(1986, 2010), merged.map { it.year })
        assertEquals(listOf(1, 1), merged.map { it.lines.size })
    }

    @Test
    fun `同名不同类型或不同季数严禁自动合并`() {
        val movie = VodSearchItem(
            sourceId = "src-a",
            sourceName = "片库A",
            title = "西游记",
            year = 2014,
            type = VodType.MOVIE,
            lines = listOf(VodSourceLine("src-a", "片库A", "电影线", "https://demo.invalid/movie.m3u8")),
        )
        val series = VodSearchItem(
            sourceId = "src-b",
            sourceName = "片库B",
            title = "西游记",
            year = 2014,
            type = VodType.SERIES,
            lines = listOf(VodSourceLine("src-b", "片库B", "剧集线", "https://demo.invalid/series.m3u8")),
        )
        val s1 = VodSearchItem(
            sourceId = "src-a",
            sourceName = "片库A",
            title = "庆余年",
            year = 2019,
            type = VodType.SERIES,
            season = 1,
            lines = listOf(VodSourceLine("src-a", "片库A", "线路1", "https://demo.invalid/qyn1.m3u8")),
        )
        val s2 = VodSearchItem(
            sourceId = "src-b",
            sourceName = "片库B",
            title = "庆余年",
            year = 2019,
            type = VodType.SERIES,
            season = 2,
            lines = listOf(VodSourceLine("src-b", "片库B", "线路2", "https://demo.invalid/qyn2.m3u8")),
        )
        val sUnknown = VodSearchItem(
            sourceId = "src-c",
            sourceName = "片库C",
            title = "庆余年",
            year = 2019,
            type = VodType.SERIES,
            season = null,
            lines = listOf(VodSourceLine("src-c", "片库C", "线路3", "https://demo.invalid/qynx.m3u8")),
        )

        val merged = VodIdentityMerger.merge(listOf(movie, series, s1, s2, sUnknown))

        assertEquals(5, merged.size)
    }

    @Test
    fun `任一条目缺失年份或缺失作品类型时严禁自动合并，独立展示`() {
        val missingYearA = VodSearchItem(
            sourceId = "src-a",
            sourceName = "片库A",
            title = "山海之间",
            year = null,
            type = VodType.MOVIE,
            lines = listOf(VodSourceLine("src-a", "片库A", "线路1", "https://demo.invalid/a.m3u8")),
        )
        val missingYearB = VodSearchItem(
            sourceId = "src-b",
            sourceName = "片库B",
            title = "山海之间",
            year = null,
            type = VodType.MOVIE,
            lines = listOf(VodSourceLine("src-b", "片库B", "线路2", "https://demo.invalid/b.m3u8")),
        )
        val missingTypeA = VodSearchItem(
            sourceId = "src-a",
            sourceName = "片库A",
            title = "星海",
            year = 2024,
            type = VodType.UNKNOWN,
            lines = listOf(VodSourceLine("src-a", "片库A", "线路1", "https://demo.invalid/c.m3u8")),
        )
        val missingTypeB = VodSearchItem(
            sourceId = "src-b",
            sourceName = "片库B",
            title = "星海",
            year = 2024,
            type = VodType.UNKNOWN,
            lines = listOf(VodSourceLine("src-b", "片库B", "线路2", "https://demo.invalid/d.m3u8")),
        )

        val merged = VodIdentityMerger.merge(listOf(missingYearA, missingYearB, missingTypeA, missingTypeB))

        assertEquals(4, merged.size)
        assertTrue(merged.all { it.identityKey == null && it.lines.size == 1 })
    }

    @Test
    fun `剧集缺集号或集数不一致时禁止自动合并，集号与集数确认一致才合并`() {
        val epGoodA = VodSearchItem(
            sourceId = "src-a",
            sourceName = "片库A",
            title = "三体",
            year = 2023,
            type = VodType.SERIES,
            episodeCount = 2,
            lines = listOf(
                VodSourceLine(
                    sourceId = "src-a",
                    sourceName = "片库A",
                    lineLabel = "A线",
                    url = "https://demo.invalid/a/1.m3u8",
                    episodes = listOf(
                        VodEpisode(1, "第1集", "https://demo.invalid/a/1.m3u8"),
                        VodEpisode(2, "第2集", "https://demo.invalid/a/2.m3u8"),
                    ),
                ),
            ),
        )
        val epGoodB = VodSearchItem(
            sourceId = "src-b",
            sourceName = "片库B",
            title = "三体",
            year = 2023,
            type = VodType.SERIES,
            episodeCount = 2,
            lines = listOf(
                VodSourceLine(
                    sourceId = "src-b",
                    sourceName = "片库B",
                    lineLabel = "B线",
                    url = "https://demo.invalid/b/1.m3u8",
                    episodes = listOf(
                        VodEpisode(1, "第1集", "https://demo.invalid/b/1.m3u8"),
                        VodEpisode(2, "第2集", "https://demo.invalid/b/2.m3u8"),
                    ),
                ),
            ),
        )
        val epMissingNumber = VodSearchItem(
            sourceId = "src-c",
            sourceName = "片库C",
            title = "三体",
            year = 2023,
            type = VodType.SERIES,
            episodeCount = 2,
            lines = listOf(
                VodSourceLine(
                    sourceId = "src-c",
                    sourceName = "片库C",
                    lineLabel = "C线",
                    url = "https://demo.invalid/c/x.m3u8",
                    episodes = listOf(
                        VodEpisode(null, "花絮", "https://demo.invalid/c/x.m3u8"),
                        VodEpisode(null, "番外", "https://demo.invalid/c/y.m3u8"),
                    ),
                ),
            ),
        )
        val epCountMismatch = VodSearchItem(
            sourceId = "src-d",
            sourceName = "片库D",
            title = "三体",
            year = 2023,
            type = VodType.SERIES,
            episodeCount = 30,
            lines = listOf(
                VodSourceLine("src-d", "片库D", "D线", "https://demo.invalid/d/1.m3u8"),
            ),
        )

        val merged = VodIdentityMerger.merge(listOf(epGoodA, epGoodB, epMissingNumber, epCountMismatch))

        assertEquals(3, merged.size)
        // A 与 B 合并，保留 2 条线路
        assertEquals(2, merged[0].lines.size)
        assertEquals(listOf("片库A", "片库B"), merged[0].sourceNames)
        // C（缺集号）独立展示
        assertNull(merged[1].identityKey)
        assertEquals(listOf("片库C"), merged[1].sourceNames)
        // D（集数不同）独立展示
        assertEquals(listOf("片库D"), merged[2].sourceNames)
    }

    @Test
    fun `线路对象 toString 脱敏不暴露播放地址`() {
        val line = VodSourceLine(
            sourceId = "src-a",
            sourceName = "片库A",
            lineLabel = "高清",
            url = "https://demo.invalid/secret-token-path/play.m3u8",
        )
        val text = line.toString()
        assertTrue(!text.contains("secret-token-path"))
        assertTrue(!text.contains("demo.invalid"))
    }
}
