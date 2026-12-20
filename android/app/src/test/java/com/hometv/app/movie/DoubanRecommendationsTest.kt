package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import com.hometv.app.model.FamilyRules
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class DoubanRecommendationsTest {
    private val body = """{"subject_collection_items":[
        {"title":"山海","type":"movie","year":"2023","card_subtitle":"2023 / 中国大陆 / 科幻 剧情 / 导演 / 演员",
        "cover":{"url":"https://img.example.invalid/poster"},"rating":{"value":7.2}},
        {"title":"风","type":"movie","year":"2024","rating":{"value":8.5}},
        {"title":"风","type":"movie","year":"2024"},
        {"title":"山海","type":"tv","year":"2020","pic":{"normal":"https://img.doubanio.com/poster"}},
        {"title":"无年份","type":"tv"},null]}"""

    @Test fun 按豆瓣顺序展示且不产生虚假播放地址() {
        val rows = DoubanRecommendations.parse(body, CatalogMediaType.MOVIE)
        assertEquals(listOf("山海","风"), CatalogFilterEngine.apply(rows, CatalogFilterState()).map { it.title })
        assertEquals("风", CatalogFilterEngine.apply(rows, CatalogFilterState(sortOrder = CatalogSortOrder.POPULARITY)).first().title)
        assertTrue(rows.all { it.url.isBlank() && it.lines.isEmpty() })
        assertNull(rows.first().poster)
        assertEquals(listOf("科幻","剧情"), rows.first().categories)
        assertEquals(2020, DoubanRecommendations.parse(body, CatalogMediaType.SERIES).single().year)
    }

    @Test fun 只查所选片名且不播放翻拍或受限内容() {
        val card = DoubanRecommendations.parse(body, CatalogMediaType.MOVIE).first()
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"list":[
                {"vod_name":"山海","vod_year":"2018","type_name":"剧情片","vod_play_url":"正片$/old.m3u8"},
                {"vod_name":"山海","vod_year":"2023","type_name":"恐怖片","vod_play_url":"正片$/blocked.m3u8"},
                {"vod_name":"山海","vod_year":"2023","type_name":"剧情片","vod_play_url":"正片$/ok.m3u8"}]}"""))
            val result = RecommendationMatches(card, FamilyRules(blockedCategories=listOf("恐怖片")))
                .query(CatalogSource("a","cms",server.url("/cms").toString()))
            assertEquals("山海", server.takeRequest().requestUrl?.queryParameter("wd"))
            assertTrue(result.movies.single().url.endsWith("/ok.m3u8"))
        }
    }
}
