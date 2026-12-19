package com.hometv.app.search

import com.hometv.app.model.CatalogSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 搜索控制器状态协调、历史管理、详情切线与扫码外部关键词接入点接缝测试（票据 #21 / #26 预留）。
 */
class SearchOverlayControllerTest {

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
    fun `软键盘依次输入 Z H Z 搜索甄嬛传，并支持外部扫码推词、历史重搜、清空与详情返回`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/a") -> MockResponse().setBody(
                        """
                        {
                          "list": [
                            {
                              "vod_name": "甄嬛传",
                              "vod_year": "2011",
                              "type_name": "电视剧",
                              "vod_play_from": "A线",
                              "vod_play_url": "第1集$/a/zhz1.m3u8"
                            },
                            {
                              "vod_name": "西游记",
                              "vod_year": "1986",
                              "type_name": "电视剧",
                              "vod_play_from": "A线",
                              "vod_play_url": "第1集$/a/xyj86.m3u8"
                            }
                          ]
                        }
                        """.trimIndent(),
                    )

                    path.startsWith("/b") -> MockResponse().setBody(
                        """
                        {
                          "movies": [
                            {
                              "title": "甄嬛传",
                              "year": 2011,
                              "type": "series",
                              "episodes": [{"number": 1, "title": "第1集", "url": "/b/zhz1.m3u8"}]
                            }
                          ]
                        }
                        """.trimIndent(),
                    )

                    else -> MockResponse().setResponseCode(503)
                }
            }
        }

        val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val historyStore = InMemorySearchHistoryStore()
            val engine = MultiSourceSearchEngine(
                okHttpClient = OkHttpClient(),
                perSourceTimeoutMs = 2_000L,
            )
            val sources = listOf(
                CatalogSource("a", "cms", server.url("/a").toString(), name = "片库A"),
                CatalogSource("b", "json", server.url("/b").toString(), name = "片库B"),
                CatalogSource("c", "json", server.url("/c").toString(), name = "故障片库"),
            )

            val controller = SearchOverlayController(
                scope = controllerScope,
                sources = sources,
                searchEngine = engine,
                historyStore = historyStore,
                debounceMs = 0L,
            )

            // 1. 遥控器依次输入 Z、H、Z 并提交搜索
            controller.appendCharacter("Z")
            controller.appendCharacter("H")
            controller.appendCharacter("Z")
            controller.submitSearch()

            val stateAfterZhz = withTimeout(5_000L) {
                controller.uiState.first {
                    it.keyword == "ZHZ" && it.hasSearched && !it.isSearching && it.history.contains("ZHZ")
                }
            }
            assertEquals("ZHZ", stateAfterZhz.keyword)
            assertFalse(stateAfterZhz.isSearching)
            assertEquals(1, stateAfterZhz.results.size)
            assertEquals("甄嬛传", stateAfterZhz.results.single().title)
            assertEquals(2, stateAfterZhz.results.single().lines.size)
            assertEquals(listOf("故障片库"), stateAfterZhz.degradedSources)
            assertEquals(listOf("ZHZ"), stateAfterZhz.history)

            // 2. 打开详情页并切换线路，再按返回退回搜索结果
            controller.openDetail(0)
            assertNotNull(controller.uiState.value.selectedResult)
            assertEquals(0, controller.uiState.value.selectedLineIndex)
            controller.selectLine(1)
            assertEquals(1, controller.uiState.value.selectedLineIndex)
            assertTrue(controller.closeDetail())
            assertNull(controller.uiState.value.selectedResult)
            assertFalse(controller.closeDetail())

            // 3. 外部扫码推入关键词（#26 预留公开接入点）
            controller.onExternalKeywordSubmitted("西游记")
            val stateAfterScan = withTimeout(5_000L) {
                controller.uiState.first {
                    it.keyword == "西游记" && it.hasSearched && !it.isSearching && it.results.firstOrNull()?.title == "西游记"
                }
            }
            assertEquals("西游记", stateAfterScan.keyword)
            assertEquals(1, stateAfterScan.results.size)
            assertEquals("西游记", stateAfterScan.results.single().title)
            assertEquals(listOf("西游记", "ZHZ"), stateAfterScan.history)

            // 4. 点击历史词重搜 + 清空本机搜索历史
            controller.selectHistoryKeyword("ZHZ")
            val stateAfterReplay = withTimeout(5_000L) {
                controller.uiState.first {
                    it.keyword == "ZHZ" && it.hasSearched && !it.isSearching && it.results.firstOrNull()?.title == "甄嬛传" && it.history.firstOrNull() == "ZHZ"
                }
            }
            assertEquals("ZHZ", stateAfterReplay.keyword)
            assertEquals("甄嬛传", stateAfterReplay.results.single().title)
            assertEquals(listOf("ZHZ", "西游记"), stateAfterReplay.history)

            controller.clearHistory()
            val clearedState = withTimeout(3_000L) {
                controller.uiState.first { it.history.isEmpty() }
            }
            assertTrue(clearedState.history.isEmpty())

            controller.cancel()
        } finally {
            controllerScope.cancel()
        }
    }
}
