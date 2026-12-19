package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 电视剧分集解析与片库读取接缝测试（票据 #19 / A07）。
 */
class SeriesReaderTest {

    @Test
    fun `解析分集标签时提取准确集号并拒绝无集号标签`() {
        assertEquals(1, SeriesEpisodeParser.parseEpisodeRef("第01集")?.episodeNumber)
        assertEquals(12, SeriesEpisodeParser.parseEpisodeRef("第 12 话")?.episodeNumber)
        assertEquals(3, SeriesEpisodeParser.parseEpisodeRef("EP03")?.episodeNumber)
        assertEquals(2 to 5, SeriesEpisodeParser.parseEpisodeRef("S02E05")?.let { it.seasonNumber to it.episodeNumber })
        assertEquals(2 to 4, SeriesEpisodeParser.parseEpisodeRef("第2季第04集")?.let { it.seasonNumber to it.episodeNumber })
        assertEquals(7, SeriesEpisodeParser.parseEpisodeRef("07")?.episodeNumber)
        assertEquals(8, SeriesEpisodeParser.parseEpisodeRef("08-重逢")?.episodeNumber)

        // 严禁把无集号线路误当同集或自动编号
        assertNull(SeriesEpisodeParser.parseEpisodeRef("高清"))
        assertNull(SeriesEpisodeParser.parseEpisodeRef("超清蓝光"))
        assertNull(SeriesEpisodeParser.parseEpisodeRef("正片"))
        assertNull(SeriesEpisodeParser.parseEpisodeRef("BD1080P"))
        assertNull(SeriesEpisodeParser.parseEpisodeRef(""))
    }

    @Test
    fun `苹果CMS解析电视剧按集号排序合并多线路并过滤无集号与电影条目`() {
        MockWebServer().use { server ->
            val sep = "$" + "$" + "$"
            val cmsPayload = """
                {
                  "list": [
                    {
                      "vod_id": 101,
                      "vod_name": "甄嬛传",
                      "vod_year": "2011",
                      "vod_pic": "/zhenhuan.jpg",
                      "vod_actor": "孙俪 陈建斌",
                      "vod_content": "<p>后宫长剧</p>",
                      "type_name": "国产剧",
                      "vod_play_from": "主线${sep}备线",
                      "vod_play_url": "第03集$/ep3.m3u8#第01集$/ep1.m3u8#高清$/no-ep.m3u8#第02集$/ep2.m3u8${sep}第01集$/ep1-b.m3u8#第02集$/ep2-b.m3u8#正片$/bad.m3u8"
                    },
                    {
                      "vod_id": 102,
                      "vod_name": "山海电影",
                      "vod_pic": "/movie.jpg",
                      "type_name": "动作片",
                      "vod_play_url": "高清$/movie.m3u8"
                    },
                    {
                      "vod_id": 103,
                      "vod_name": "缺集号剧",
                      "type_name": "电视剧",
                      "vod_play_url": "高清$/only-hd.m3u8"
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setBody(cmsPayload))

            val source = CatalogSource(id = "cms1", type = "cms", endpoint = server.url("/cms").toString(), name = "主片库")
            val result = SeriesReader.read(source)

            assertEquals("/cms?ac=detail", server.takeRequest().path)
            assertEquals(1, result.size)

            val drama = result.single()
            assertEquals("甄嬛传", drama.title)
            assertEquals(2011, drama.year)
            assertEquals("孙俪 陈建斌", drama.actors)
            assertEquals("后宫长剧", drama.summary)
            assertEquals(server.url("/zhenhuan.jpg").toString(), drama.poster)
            assertEquals(1, drama.seasons.size)

            val episodes = drama.seasons.single().episodes
            assertEquals(listOf(1, 2, 3), episodes.map { it.episodeNumber })
            assertEquals(
                listOf(server.url("/ep1.m3u8").toString(), server.url("/ep1-b.m3u8").toString()),
                episodes[0].lines.map { it.url },
            )
            assertEquals(listOf("主线", "备线"), episodes[0].lines.map { it.label })
            assertEquals(
                listOf(server.url("/ep2.m3u8").toString(), server.url("/ep2-b.m3u8").toString()),
                episodes[1].lines.map { it.url },
            )
            assertEquals(listOf(server.url("/ep3.m3u8").toString()), episodes[2].lines.map { it.url })
            // 脱敏校验：toString 不暴露完整地址
            assertTrue("/ep1.m3u8" !in episodes[0].lines.first().toString())
        }
    }

    @Test
    fun `自定义JSON支持单季和多季分集数组且过滤非法协议与缺失集号项`() {
        MockWebServer().use { server ->
            val jsonPayload = """
                {
                  "series": [
                    {
                      "id": "changfeng",
                      "title": "长风渡",
                      "year": 2023,
                      "poster": "/cf.jpg",
                      "actors": "林晓 周远",
                      "summary": "山海之间",
                      "seasons": [
                        {
                          "season": 2,
                          "title": "第二季",
                          "episodes": [
                            {"episode": 1, "title": "重逢", "url": "/s2e1.m3u8"}
                          ]
                        },
                        {
                          "season": 1,
                          "title": "第一季",
                          "episodes": [
                            {"episode": 2, "title": "同行", "lines": [{"id": "a", "label": "极速", "url": "/s1e2-a.m3u8"}, {"id": "b", "label": "备用", "url": "/s1e2-b.m3u8"}]},
                            {"title": "无集号", "url": "/missing-ep.m3u8"},
                            {"episode": 1, "title": "初见", "url": "/s1e1.m3u8"},
                            {"episode": 3, "title": "危险协议", "url": "javascript:alert(1)"}
                          ]
                        }
                      ]
                    },
                    {
                      "id": "flat-drama",
                      "title": "平铺剧",
                      "episodes": [
                        {"episodeNumber": 2, "url": "/flat2.mp4"},
                        {"episodeNumber": 1, "url": "/flat1.mp4"}
                      ]
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setBody(jsonPayload))

            val source = CatalogSource(id = "j1", type = "json", endpoint = server.url("/catalog.json").toString(), name = "JSON库")
            val list = SeriesReader.read(source)

            assertEquals(2, list.size)

            val multiSeason = list[0]
            assertEquals("长风渡", multiSeason.title)
            assertEquals(listOf(1, 2), multiSeason.seasons.map { it.seasonNumber })
            val s1 = multiSeason.seasons[0]
            assertEquals(listOf(1, 2), s1.episodes.map { it.episodeNumber })
            assertEquals("初见", s1.episodes[0].title)
            assertEquals(server.url("/s1e1.m3u8").toString(), s1.episodes[0].primaryUrl)
            assertEquals(2, s1.episodes[1].lines.size)
            assertEquals("极速", s1.episodes[1].lines[0].label)

            val s2 = multiSeason.seasons[1]
            assertEquals(1, s2.episodes.size)
            assertEquals(server.url("/s2e1.m3u8").toString(), s2.episodes[0].primaryUrl)

            val flat = list[1]
            assertEquals(listOf(1, 2), flat.seasons.single().episodes.map { it.episodeNumber })
            assertEquals(server.url("/flat1.mp4").toString(), flat.seasons.single().episodes[0].primaryUrl)
        }
    }

    @Test
    fun `同一混合片库下电影与电视剧严格分离且拒绝携带凭据的线路地址`() {
        MockWebServer().use { server ->
            val sep = "$" + "$" + "$"
            val mixedCms = """
                {
                  "list": [
                    {
                      "vod_id": 1,
                      "vod_name": "独行月球",
                      "type_name": "喜剧片",
                      "vod_play_url": "高清$/moon.m3u8"
                    },
                    {
                      "vod_id": 2,
                      "vod_name": "长安十二时辰",
                      "type_name": "连续剧",
                      "vod_play_from": "主线${sep}凭据线",
                      "vod_play_url": "第01集$/ca1.m3u8#第02集$/ca2.m3u8${sep}第01集${'$'}https://user:secret@demo.invalid/leak.m3u8#第01集$/ca1.m3u8"
                    }
                  ]
                }
            """.trimIndent()
            server.enqueue(MockResponse().setBody(mixedCms))
            server.enqueue(MockResponse().setBody(mixedCms))

            val source = CatalogSource("mix", "cms", server.url("/cms").toString(), "混合库")
            val movies = MovieReader.read(source)
            val series = SeriesReader.read(source)

            assertEquals(listOf("独行月球"), movies.map { it.title })
            assertEquals(listOf("长安十二时辰"), series.map { it.title })
            val ep1Lines = series.single().seasons.single().episodes.first().lines
            // 含凭据线路被过滤，重复 URL 去重，仅保留 1 条安全线路
            assertEquals(listOf(server.url("/ca1.m3u8").toString()), ep1Lines.map { it.url })
        }
    }
}
