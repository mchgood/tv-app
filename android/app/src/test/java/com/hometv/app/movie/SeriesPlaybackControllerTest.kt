package com.hometv.app.movie

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 电视剧连播控制器与外部回调接缝测试（票据 #19，并为 #22 / #23 预留接口）。
 */
class SeriesPlaybackControllerTest {

    private fun sampleSeries(twoSeasons: Boolean = false): Series {
        val s1 = SeriesSeason(
            seasonNumber = 1,
            title = "第一季",
            episodes = listOf(
                SeriesEpisode(
                    seasonNumber = 1,
                    episodeNumber = 1,
                    title = "初见",
                    lines = listOf(
                        EpisodeLine("s1e1-1", "src1", "主线", "https://demo.invalid/s1e1-a.m3u8"),
                        EpisodeLine("s1e1-2", "src1", "备线", "https://demo.invalid/s1e1-b.m3u8"),
                    ),
                ),
                SeriesEpisode(
                    seasonNumber = 1,
                    episodeNumber = 2,
                    title = "入宫",
                    lines = listOf(
                        EpisodeLine("s1e2-1", "src1", "主线", "https://demo.invalid/s1e2-a.m3u8"),
                        EpisodeLine("s1e2-2", "src1", "备线", "https://demo.invalid/s1e2-b.m3u8"),
                    ),
                ),
                SeriesEpisode(
                    seasonNumber = 1,
                    episodeNumber = 3,
                    title = "风起",
                    lines = listOf(
                        EpisodeLine("s1e3-1", "src1", "主线", "https://demo.invalid/s1e3-a.m3u8"),
                    ),
                ),
            ),
        )
        val seasons = if (twoSeasons) {
            listOf(
                s1,
                SeriesSeason(
                    seasonNumber = 2,
                    title = "第二季",
                    episodes = listOf(
                        SeriesEpisode(
                            seasonNumber = 2,
                            episodeNumber = 1,
                            title = "归来",
                            lines = listOf(
                                EpisodeLine("s2e1-1", "src1", "主线", "https://demo.invalid/s2e1.m3u8"),
                            ),
                        ),
                    ),
                ),
            )
        } else {
            listOf(s1)
        }
        return Series(
            id = "src1:zhenhuan",
            title = "甄嬛传",
            year = 2011,
            seasons = seasons,
            sourceId = "src1",
        )
    }

    @Test
    fun `直接从第2集起播并在播完后自动连播第3集，第3集末集结束不跳无关作品`() {
        val controller = SeriesPlaybackController(
            series = sampleSeries(),
            initialSeasonNumber = 1,
            initialEpisodeNumber = 2,
        )
        val changedEpisodes = mutableListOf<Int>()
        var completedCount = 0
        controller.addObserver(object : VodPlaybackObserver {
            override fun onEpisodeChanged(snapshot: SeriesPlaybackSnapshot) {
                changedEpisodes.add(snapshot.episodeNumber)
            }

            override fun onSeriesCompleted(snapshot: SeriesPlaybackSnapshot) {
                completedCount++
            }
        })

        // 初始在第 2 集
        assertEquals(2, controller.currentSnapshot.episodeNumber)
        assertEquals("https://demo.invalid/s1e2-a.m3u8", controller.currentSnapshot.activeLine.url)
        assertTrue(controller.currentSnapshot.hasPreviousEpisode)
        assertTrue(controller.currentSnapshot.hasNextEpisode)

        // 第 2 集播完 -> 自动连播第 3 集并提示“即将播放 第3集”
        val outcome1 = controller.onPlaybackEnded()
        assertTrue(outcome1 is PlaybackEndOutcome.PlayNext)
        val playNext = outcome1 as PlaybackEndOutcome.PlayNext
        assertEquals(3, playNext.snapshot.episodeNumber)
        assertEquals("https://demo.invalid/s1e3-a.m3u8", playNext.snapshot.activeLine.url)
        assertEquals("即将播放 第3集", playNext.notice)
        assertEquals(VodPlaybackPhase.AUTO_NEXT, playNext.snapshot.phase)
        assertEquals(listOf(3), changedEpisodes)

        // 第 3 集（最后一集）播完 -> 留在末集并触发结束回调，不跳到其他剧或回第 1 集
        val outcome2 = controller.onPlaybackEnded()
        assertTrue(outcome2 is PlaybackEndOutcome.SeriesFinished)
        val finished = outcome2 as PlaybackEndOutcome.SeriesFinished
        assertEquals(3, finished.snapshot.episodeNumber)
        assertEquals(VodPlaybackPhase.SERIES_COMPLETED, finished.snapshot.phase)
        assertTrue(finished.notice.contains("最后一集"))
        assertEquals(1, completedCount)
        assertFalse(controller.currentSnapshot.hasNextEpisode)
    }

    @Test
    fun `支持上一集下一集切换、线路切换保留进度与外部观察者进度回调`() {
        val controller = SeriesPlaybackController(
            series = sampleSeries(twoSeasons = true),
            initialSeasonNumber = 1,
            initialEpisodeNumber = 1,
        )
        val recordedProgress = mutableListOf<Pair<Int, Long>>()
        controller.addObserver(object : VodPlaybackObserver {
            override fun onProgressUpdated(snapshot: SeriesPlaybackSnapshot) {
                recordedProgress.add(snapshot.episodeNumber to snapshot.positionMs)
            }
        })

        // 首集无法再切上一集
        assertNull(controller.previousEpisode())

        // 播放进度更新与同集换线（供 #22 / #23 挂载）
        controller.onPlaying()
        controller.onProgress(positionMs = 45_000L, durationMs = 2_700_000L)
        assertEquals(listOf(1 to 45_000L), recordedProgress)

        val switchedLine = controller.selectLine(1)
        assertNotNull(switchedLine)
        assertEquals(1, switchedLine!!.episodeNumber)
        assertEquals("https://demo.invalid/s1e1-b.m3u8", switchedLine.activeLine.url)
        assertEquals(45_000L, switchedLine.positionMs)

        // 手动切到第 1 季第 3 集后再播完 -> 同剧第 2 季第 1 集
        assertNotNull(controller.selectEpisode(1, 3))
        val crossSeason = controller.onPlaybackEnded()
        assertTrue(crossSeason is PlaybackEndOutcome.PlayNext)
        val nextSeasonSnap = (crossSeason as PlaybackEndOutcome.PlayNext).snapshot
        assertEquals(2, nextSeasonSnap.seasonNumber)
        assertEquals(1, nextSeasonSnap.episodeNumber)
        assertEquals("即将播放 第2季 第1集", crossSeason.notice)

        // 从第 2 季第 1 集切回上一集 -> 第 1 季第 3 集
        val prev = controller.previousEpisode()
        assertNotNull(prev)
        assertEquals(1, prev!!.seasonNumber)
        assertEquals(3, prev.episodeNumber)
    }
}
