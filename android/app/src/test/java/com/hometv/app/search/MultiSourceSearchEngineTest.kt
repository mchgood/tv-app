package com.hometv.app.search

import com.hometv.app.model.CatalogSource
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * 多源影视并发搜索引擎接缝测试（MockWebServer，覆盖 Q12 / Q17 / Q45 / A07 / A08）。
 */
class MultiSourceSearchEngineTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `支持 ZHZ 拼音首字母在远端 wd 返回空时兜底拉取列表并命中甄嬛传，同时支持中文英文数字搜索`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/cms") && request.requestUrl?.queryParameter("wd") == "ZHZ" ->
                        MockResponse().setBody("""{"list":[]}""")

                    path.startsWith("/cms") ->
                        MockResponse().setBody(
                            """
                            {
                              "list": [
                                {
                                  "vod_id": "101",
                                  "vod_name": "甄嬛传",
                                  "vod_year": "2011",
                                  "type_name": "国产电视剧",
                                  "vod_actor": "孙俪,陈建斌",
                                  "vod_content": "<p>后宫风云</p>",
                                  "vod_pic": "/posters/zhz.jpg",
                                  "vod_play_from": "高清线${"$$$"}备用线",
                                  "vod_play_url": "第1集$/zhz/1.m3u8#第2集$/zhz/2.m3u8${"$$$"}第1集$/zhz/b1.m3u8#第2集$/zhz/b2.m3u8"
                                },
                                {
                                  "vod_id": "102",
                                  "vod_name": "Star Odyssey 2024",
                                  "vod_year": "2024",
                                  "type_name": "科幻电影",
                                  "vod_play_url": "正片$/star2024.mp4"
                                }
                              ]
                            }
                            """.trimIndent(),
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = MultiSourceSearchEngine(
            okHttpClient = OkHttpClient(),
            perSourceTimeoutMs = 2_000L,
        )
        val source = CatalogSource(id = "cms1", name = "测试片库", type = "cms", endpoint = server.url("/cms").toString())

        // 1. ZHZ 首字母搜索（触发远端 wd=ZHZ 返回空 -> 自动兜底拉取列表并本地首字母命中）
        val zhzResult = engine.search("ZHZ", listOf(source))
        assertEquals(1, zhzResult.results.size)
        val zhz = zhzResult.results.single()
        assertEquals("甄嬛传", zhz.title)
        assertEquals(2011, zhz.year)
        assertEquals(VodType.SERIES, zhz.type)
        assertEquals(2, zhz.lines.size)
        assertEquals(2, zhz.episodeCount)
        assertEquals("后宫风云", zhz.summary)
        assertEquals(server.url("/posters/zhz.jpg").toString(), zhz.poster)

        // 2. 中文搜索
        val cnResult = engine.search("甄嬛传", listOf(source))
        assertEquals(1, cnResult.results.size)
        assertEquals("甄嬛传", cnResult.results.single().title)

        // 3. 英文与数字搜索
        val enResult = engine.search("odyssey", listOf(source))
        assertEquals(1, enResult.results.size)
        assertEquals("Star Odyssey 2024", enResult.results.single().title)

        val numResult = engine.search("2024", listOf(source))
        assertEquals(1, numResult.results.size)
        assertEquals("Star Odyssey 2024", numResult.results.single().title)
    }

    @Test
    fun `多源并发检索隔离单片库超时与异常，保留有效结果并严格遵守合并与分展边界`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/slow") ->
                        MockResponse()
                            .setHeadersDelay(2_000, TimeUnit.MILLISECONDS)
                            .setBody("""{"movies":[{"title":"西游记","year":1986,"type":"series","url":"/slow.mp4"}]}""")

                    path.startsWith("/broken") ->
                        MockResponse().setResponseCode(503)

                    path.startsWith("/cms-a") ->
                        MockResponse().setBody(
                            """
                            {
                              "list": [
                                {
                                  "vod_name": "西游记",
                                  "vod_year": "1986",
                                  "type_name": "电视剧",
                                  "vod_play_from": "A线",
                                  "vod_play_url": "第1集$/a/1986-1.m3u8"
                                },
                                {
                                  "vod_name": "西游记",
                                  "vod_year": "2010",
                                  "type_name": "电视剧",
                                  "vod_play_from": "A新版",
                                  "vod_play_url": "第1集$/a/2010-1.m3u8"
                                },
                                {
                                  "vod_name": "西游记",
                                  "vod_year": "",
                                  "type_name": "电视剧",
                                  "vod_play_url": "正片$/a/unknown-year.m3u8"
                                }
                              ]
                            }
                            """.trimIndent(),
                        )

                    path.startsWith("/json-b") ->
                        MockResponse().setBody(
                            """
                            {
                              "movies": [
                                {
                                  "title": "西游记",
                                  "year": 1986,
                                  "type": "series",
                                  "episodes": [{"number": 1, "title": "第1集", "url": "/b/1986-1.m3u8"}]
                                },
                                {
                                  "title": "西游记",
                                  "year": 1986,
                                  "url": "/b/missing-type.mp4"
                                },
                                {
                                  "title": "西游记",
                                  "year": 1986,
                                  "type": "series",
                                  "url": "javascript:alert(1)"
                                }
                              ]
                            }
                            """.trimIndent(),
                        )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = MultiSourceSearchEngine(
            okHttpClient = OkHttpClient(),
            perSourceTimeoutMs = 350L,
        )
        val sources = listOf(
            CatalogSource("slow", "cms", server.url("/slow").toString(), name = "超时片库"),
            CatalogSource("broken", "json", server.url("/broken").toString(), name = "故障片库"),
            CatalogSource("cms-a", "cms", server.url("/cms-a").toString(), name = "片库A"),
            CatalogSource("json-b", "json", server.url("/json-b").toString(), name = "片库B"),
        )

        val startMs = System.currentTimeMillis()
        val searchResult = engine.search("西游记", sources)
        val elapsedMs = System.currentTimeMillis() - startMs

        // 并发且超时隔离：总耗时应明显短于慢接口 2000ms
        assertTrue("超时隔离应在合理时间内完成，实际耗时 ${elapsedMs}ms", elapsedMs < 1_500L)
        assertTrue(searchResult.isPartialFailure)
        assertFalse(searchResult.allSourcesFailed)
        assertEquals(setOf("超时片库", "故障片库"), searchResult.degradedSources.toSet())

        // 预期展示 4 条独立条目：
        // 1) 1986 电视剧《西游记》合并了片库A与片库B（2 条线路），且已过滤 javascript: 危险地址
        // 2) 2010 电视剧《西游记》（同名不同年不合并）
        // 3) 缺年份《西游记》（缺身份信息不合并）
        // 4) 缺类型《西游记》（缺身份信息不合并）
        assertEquals(4, searchResult.results.size)

        val merged1986 = searchResult.results.first { it.year == 1986 && it.type == VodType.SERIES }
        assertEquals(2, merged1986.lines.size)
        assertEquals(listOf("片库A", "片库B"), merged1986.sourceNames)

        val item2010 = searchResult.results.first { it.year == 2010 }
        assertEquals(1, item2010.lines.size)

        assertTrue(searchResult.results.any { it.year == null })
        assertTrue(searchResult.results.any { it.type == VodType.UNKNOWN })
    }

    @Test
    fun `支持按家庭禁用词过滤搜索结果，防止搜索绕过内容限制`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setBody(
                    """
                    {
                      "movies": [
                        {"title": "山海之间", "year": 2024, "type": "movie", "url": "/ok.mp4"},
                        {"title": "恐怖山海", "year": 2024, "type": "movie", "url": "/blocked.mp4"}
                      ]
                    }
                    """.trimIndent(),
                )
        }
        val engine = MultiSourceSearchEngine(okHttpClient = OkHttpClient())
        val source = CatalogSource("j1", "json", server.url("/json").toString(), name = "片库J")

        val result = engine.search(
            keyword = "山海",
            sources = listOf(source),
            blockedKeywords = listOf("恐怖"),
        )
        assertEquals(1, result.results.size)
        assertEquals("山海之间", result.results.single().title)
    }
}
