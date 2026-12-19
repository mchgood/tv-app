package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import com.hometv.app.model.FamilyRules
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class VodAggregationTest {
    private val target = VodContentIdentity("山海", 2023, VodMediaKind.MOVIE)
    private fun line(id: String) = VodCandidateLine(id, id, url = "https://example.invalid/$id", identity = target)

    @Test fun 同名翻拍保留且视频直链排在网页前() {
        MockWebServer().use { server ->
            val body = """{"list":[
                {"vod_name":"山海","vod_year":"2023","type_name":"动作片","vod_play_url":"正片$/watch$$$ HD$/film.m3u8?v=1"},
                {"vod_name":"山海","vod_year":"2001","type_name":"动作片","vod_play_url":"正片$/old.mp4"}
            ]}"""
            server.enqueue(MockResponse().setBody(body))
            val movies = MovieReader.read(CatalogSource("a", "cms", server.url("/cms").toString()))
            assertEquals(listOf(2023, 2001), movies.map { it.year })
            assertEquals(server.url("/film.m3u8?v=1").toString(), movies.first().url)
        }
    }

    @Test fun 合并同年电影并去重保留未知年份和不同年份() {
        fun movie(id: String, year: Int?) = Movie("山海", null, "", "", line(id).url,
            year = year, lines = listOf(line(id)))
        val wall = mutableListOf(movie("a", 2023))
        VodAggregation.movies(wall, listOf(movie("a", 2023), movie("b", 2023),
            movie("c", 2022), movie("d", null), movie("e", null)))
        assertEquals(4, wall.size)
        assertEquals(listOf("a", "b"), wall.first().lines.map { it.sourceId })
    }

    @Test fun 电视剧按季集对齐且补查不跨集不绕过家庭限制() {
        MockWebServer().use { server ->
            val source = CatalogSource("b", "cms", server.url("/cms").toString(), "片库乙")
            val body = """{"list":[{"vod_name":"山海","vod_year":"2023","type_name":"国产剧","vod_play_url":"第1集$/1#第2集$/2"}]}"""
            repeat(3) { server.enqueue(MockResponse().setBody(body)) }
            val identity = target.copy(mediaKind = VodMediaKind.SERIES, seasonNumber = 1, episodeNumber = 2)
            val extra = VodAggregation.lookup(source, identity, FamilyRules())
            assertEquals(server.url("/2").toString(), extra.single().url)
            assertEquals("山海", server.takeRequest().requestUrl?.queryParameter("wd"))
            assertTrue(VodAggregation.lookup(source, identity, FamilyRules(blockedCategories = listOf("国产剧"))).isEmpty())
            val show = SeriesReader.read(source).single()
            val wall = mutableListOf(show)
            val ep = SeriesEpisode(1, 2, lines = listOf(EpisodeLine("c", url = "https://example.invalid/c")))
            VodAggregation.series(wall, listOf(show.copy(seasons = listOf(SeriesSeason(1, episodes = listOf(ep))))))
            assertEquals(1, wall.single().findEpisode(1, 1)!!.lines.size)
            assertEquals(2, wall.single().findEpisode(1, 2)!!.lines.size)
        }
    }

    @Test fun 播放失败时跨库视频直链优先于当前库网页() = runTest {
        val router = VodFailoverCoordinator(this)
        val first = line("a").copy(url = "https://example.invalid/a.m3u8")
        router.startSession(target, listOf(first, line("web")))
        router.appendVerified(listOf(line("b").copy(url = "https://example.invalid/b.m3u8")))
        router.onPlaybackError(router.currentAttemptId)
        assertEquals(2, router.currentLineIndex)
        router.cancelSession()
    }

    @Test fun 先播原片且失败后可使用迟到线路并保留进度() = runTest {
        val loads = mutableListOf<VodLoadCommand>()
        val router = VodFailoverCoordinator(this) { loads.add(it) }
        router.startSession(target, listOf(line("a")))
        router.appendVerified(listOf(line("a"), line("x").copy(identity = target.copy(year = 2022))))
        assertEquals(1, router.manualLineOptions().size)
        router.onPlaybackError(router.currentAttemptId, 12000)
        router.appendVerified(listOf(line("b")))
        router.appendVerified(listOf(line("c")))
        assertEquals(listOf("a", "b"), loads.map { it.line.lineId })
        assertEquals(12000L, loads.last().resumePositionMs)
        router.onPlaybackError(router.currentAttemptId)
        assertEquals("c", loads.last().line.lineId)
        router.cancelSession()
        router.appendVerified(listOf(line("d")))
        assertEquals(3, loads.size)
    }
}
