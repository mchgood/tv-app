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
}
