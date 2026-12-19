package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class MovieTest {
    @Test fun readsMoviesWithoutExecutingPlugins() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"list":[{"vod_name":"山海","vod_actor":"李明","vod_content":"<p>简介</p>","vod_pic":"/cover.jpg","vod_play_url":"高清$/movie.m3u8","type_name":"动作片"},{"vod_name":"剧","vod_play_url":"1$/a#2$/b"}]}"""))
            val source = CatalogSource("a","cms",server.url("/cms").toString())
            val movie = MovieReader.read(source).single()
            assertEquals("/cms?ac=detail",server.takeRequest().path)
            assertEquals("山海",movie.title)
            assertEquals("李明",movie.actors)
            assertEquals("简介",movie.summary)
            assertEquals(server.url("/movie.m3u8").toString(),movie.url)
            assertEquals(server.url("/cover.jpg").toString(),movie.poster)
            server.enqueue(MockResponse().setBody("""{"movies":[{"title":"坏","url":"javascript:void(0)"},{"title":"星","url":"film.mp4"}]}"""))
            assertEquals("星",MovieReader.read(source.copy(type="json")).single().title)
        }
    }

    @Test fun 解析苹果CMS与自定义JSON中的类型地区年份更新时间与热度并支持电视剧读取() {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "list": [
                        {
                          "vod_name": "山海电影",
                          "vod_actor": "李明",
                          "vod_content": "<p>山海简介</p>",
                          "vod_pic": "/movie.jpg",
                          "vod_play_url": "高清$/movie.m3u8",
                          "type_name": "动作片",
                          "vod_class": "动作,科幻",
                          "vod_area": "中国大陆",
                          "vod_year": "2024",
                          "vod_time": "2025-03-18 14:20:00",
                          "vod_hits": "12345"
                        },
                        {
                          "vod_name": "甄嬛传",
                          "vod_actor": "孙俪",
                          "vod_content": "后宫风云",
                          "vod_pic": "/zhz.jpg",
                          "vod_play_url": "第1集$/ep1.m3u8#第2集$/ep2.m3u8",
                          "type_name": "国产剧",
                          "vod_class": "古装,剧情",
                          "vod_area": "中国大陆",
                          "vod_year": "2011",
                          "vod_time": "2025-02-01 08:00:00",
                          "vod_score": "9.4"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val cmsSource = CatalogSource("cms1", "cms", server.url("/cms").toString())
            val movie = MovieReader.read(cmsSource).single()
            assertEquals("山海电影", movie.title)
            assertEquals(listOf("动作", "科幻"), movie.categories)
            assertEquals("中国大陆", movie.area)
            assertEquals(2024, movie.year)
            assertEquals(1_742_307_600L, movie.updatedAtEpochSec)
            assertEquals(12345.0, movie.popularity, 0.001)
            assertEquals(CatalogMediaType.MOVIE, movie.mediaType)

            // 电视剧模式读取多集作品并提取首集播放地址与元数据
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "list": [
                        {
                          "vod_name": "山海电影",
                          "vod_play_url": "高清$/movie.m3u8",
                          "type_name": "动作片"
                        },
                        {
                          "vod_name": "甄嬛传",
                          "vod_actor": "孙俪",
                          "vod_content": "后宫风云",
                          "vod_pic": "/zhz.jpg",
                          "vod_play_url": "第1集$/ep1.m3u8#第2集$/ep2.m3u8",
                          "type_name": "国产剧",
                          "vod_class": "古装,剧情",
                          "vod_area": "中国大陆",
                          "vod_year": "2011",
                          "vod_time": "2025-02-01 08:00:00",
                          "vod_score": "9.4"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val series = MovieReader.read(cmsSource, CatalogMediaType.SERIES).single()
            assertEquals("甄嬛传", series.title)
            assertEquals(listOf("古装", "剧情"), series.categories)
            assertEquals("中国大陆", series.area)
            assertEquals(2011, series.year)
            assertEquals(9.4, series.popularity, 0.001)
            assertEquals(CatalogMediaType.SERIES, series.mediaType)
            assertEquals(server.url("/ep1.m3u8").toString(), series.url)

            // 自定义 JSON 电影与电视剧
            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "movies": [
                        {
                          "title": "深海回声",
                          "url": "/ocean.mp4",
                          "categories": ["纪录", "海洋"],
                          "area": "日本",
                          "year": 2025,
                          "updatedAt": "2025-03-18T14:20:00Z",
                          "popularity": 8800
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val jsonSource = CatalogSource("json1", "json", server.url("/json").toString())
            val jsonMovie = MovieReader.read(jsonSource).single()
            assertEquals(listOf("纪录", "海洋"), jsonMovie.categories)
            assertEquals("日本", jsonMovie.area)
            assertEquals(2025, jsonMovie.year)
            assertEquals(1_742_307_600L, jsonMovie.updatedAtEpochSec)
            assertEquals(8800.0, jsonMovie.popularity, 0.001)

            server.enqueue(
                MockResponse().setBody(
                    """
                    {
                      "series": [
                        {
                          "title": "繁花岁月",
                          "url": "/ep1.mp4",
                          "category": "年代/剧情",
                          "region": "中国大陆",
                          "year": "2024",
                          "updated_at": 1742000000,
                          "hits": "5万"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val jsonSeries = MovieReader.read(jsonSource, CatalogMediaType.SERIES).single()
            assertEquals("繁花岁月", jsonSeries.title)
            assertEquals(listOf("年代", "剧情"), jsonSeries.categories)
            assertEquals("中国大陆", jsonSeries.area)
            assertEquals(2024, jsonSeries.year)
            assertEquals(1_742_000_000L, jsonSeries.updatedAtEpochSec)
            assertEquals(50_000.0, jsonSeries.popularity, 0.001)
            assertEquals(CatalogMediaType.SERIES, jsonSeries.mediaType)
        }
    }
}
