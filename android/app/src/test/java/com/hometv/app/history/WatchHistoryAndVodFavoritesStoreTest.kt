package com.hometv.app.history

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.hometv.app.movie.EpisodeLine
import com.hometv.app.movie.Movie
import com.hometv.app.movie.Series
import com.hometv.app.movie.SeriesEpisode
import com.hometv.app.movie.SeriesSeason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 本机观看历史与影视收藏持久化接缝测试（票据 #22 / Q11 / Q44 / A11）：
 * 覆盖去重置顶、跨冷启动重建保留、不同设备目录完全隔离、脱敏输出及本地缓存与历史分离清理。
 */
class WatchHistoryAndVodFavoritesStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `观看历史按作品去重并置顶最新记录，跨重启持久化且不同设备目录互不影响`() = runBlocking {
        val deviceAFile = File(tempFolder.newFolder("tv_a"), "watch_history.preferences_pb")
        val deviceBFile = File(tempFolder.newFolder("tv_b"), "watch_history.preferences_pb")

        val series = sampleSeries()
        val movie = sampleMovie()

        // 设备 A 写入电影与剧集观看记录，随后更新电影观看进度应置顶且不重复堆积
        val jobA1 = SupervisorJob()
        val storeA1 = DataStoreWatchHistoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA1)) { deviceAFile },
        )
        storeA1.upsert(
            WatchHistoryRecord.forMovie(
                movie = movie,
                positionMs = 65_000L,
                durationMs = 5_400_000L,
                watchedAtMs = 1_000L,
            ),
        )
        storeA1.upsert(
            WatchHistoryRecord.forSeries(
                series = series,
                seasonNumber = 1,
                episodeNumber = 2,
                episodeTitle = "入宫",
                positionMs = 742_000L,
                durationMs = 2_700_000L,
                watchedAtMs = 2_000L,
            ),
        )
        // 再次观看同一部电影：按 workId 去重并置顶
        storeA1.upsert(
            WatchHistoryRecord.forMovie(
                movie = movie,
                positionMs = 180_000L,
                durationMs = 5_400_000L,
                watchedAtMs = 3_000L,
            ),
        )

        val recordsA1 = storeA1.getRecords()
        assertEquals(2, recordsA1.size)
        assertEquals("星海远航", recordsA1[0].title)
        assertEquals(180_000L, recordsA1[0].positionMs)
        assertEquals("甄嬛传", recordsA1[1].title)
        assertEquals(1, recordsA1[1].seasonNumber)
        assertEquals(2, recordsA1[1].episodeNumber)
        assertEquals(742_000L, recordsA1[1].positionMs)
        // 日志脱敏校验：toString 不得泄露播放地址
        assertFalse(recordsA1[0].toString().contains("secret-token"))
        assertFalse(recordsA1[1].toString().contains("ep2.m3u8"))
        jobA1.cancelAndJoin()

        // 模拟设备 A 冷启动重建 DataStore -> 完整保留作品、集号、进度和剧集快照
        val jobA2 = SupervisorJob()
        val storeA2 = DataStoreWatchHistoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA2)) { deviceAFile },
        )
        val restoredA = storeA2.getRecords()
        assertEquals(2, restoredA.size)
        val restoredSeriesRecord = storeA2.findByWorkId(series.id)
        assertNotNull(restoredSeriesRecord)
        assertEquals(1, restoredSeriesRecord!!.seasonNumber)
        assertEquals(2, restoredSeriesRecord.episodeNumber)
        assertEquals(742_000L, restoredSeriesRecord.positionMs)
        assertEquals(2_700_000L, restoredSeriesRecord.durationMs)
        assertNotNull(restoredSeriesRecord.seriesSnapshot)
        assertEquals(3, restoredSeriesRecord.seriesSnapshot!!.totalEpisodeCount)

        // 设备 B 独立存储目录：写入另一条记录，设备 A 清空观看历史不得影响设备 B
        val jobB = SupervisorJob()
        val storeB = DataStoreWatchHistoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobB)) { deviceBFile },
        )
        storeB.upsert(
            WatchHistoryRecord.forSeries(
                series = series,
                seasonNumber = 1,
                episodeNumber = 3,
                episodeTitle = "风起",
                positionMs = 120_000L,
                durationMs = 2_700_000L,
                watchedAtMs = 4_000L,
            ),
        )
        storeA2.clearAll()
        assertTrue(storeA2.getRecords().isEmpty())
        assertEquals(1, storeB.getRecords().size)
        assertEquals(3, storeB.getRecords().single().episodeNumber)

        jobA2.cancelAndJoin()
        jobB.cancelAndJoin()
    }

    @Test
    fun `同名不同年份电影生成不同作品标识，避免错误合并进度`() {
        val movie2011 = sampleMovie().copy(title = "重逢", year = 2011)
        val movie2024 = sampleMovie().copy(title = "重逢", year = 2024)
        assertNotEquals(VodWorkId.forMovie(movie2011), VodWorkId.forMovie(movie2024))
    }

    @Test
    fun `本机影视收藏支持收藏与取消收藏，跨重启保留且另一台设备不受影响`() = runBlocking {
        val deviceAFile = File(tempFolder.newFolder("fav_tv_a"), "vod_favorites.preferences_pb")
        val deviceBFile = File(tempFolder.newFolder("fav_tv_b"), "vod_favorites.preferences_pb")

        val movieItem = VodFavoriteItem.fromMovie(sampleMovie(), addedAtMs = 1_000L)
        val seriesItem = VodFavoriteItem.fromSeries(sampleSeries(), addedAtMs = 2_000L)

        // 设备 A 收藏电影和电视剧，再取消收藏电影
        val jobA1 = SupervisorJob()
        val storeA1 = DataStoreVodFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA1)) { deviceAFile },
        )
        assertTrue(storeA1.toggleFavorite(movieItem))
        assertTrue(storeA1.toggleFavorite(seriesItem))
        assertTrue(storeA1.isFavorite(movieItem.workId))
        assertTrue(storeA1.isFavorite(seriesItem.workId))
        assertFalse(movieItem.toString().contains("secret-token"))

        // 取消收藏电影
        assertFalse(storeA1.toggleFavorite(movieItem))
        assertFalse(storeA1.isFavorite(movieItem.workId))
        assertTrue(storeA1.isFavorite(seriesItem.workId))
        jobA1.cancelAndJoin()

        // 设备 A 重启后仍仅保留剧集收藏
        val jobA2 = SupervisorJob()
        val storeA2 = DataStoreVodFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA2)) { deviceAFile },
        )
        val restored = storeA2.getFavorites()
        assertEquals(1, restored.size)
        assertEquals(seriesItem.workId, restored.single().workId)
        assertEquals(VodMediaType.SERIES, restored.single().mediaType)
        assertNotNull(restored.single().seriesSnapshot)
        jobA2.cancelAndJoin()

        // 设备 B 独立存储目录为空，不受设备 A 收藏影响
        val jobB = SupervisorJob()
        val storeB = DataStoreVodFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobB)) { deviceBFile },
        )
        assertTrue(storeB.getFavorites().isEmpty())
        assertNull(storeB.getFavorites().firstOrNull())
        jobB.cancelAndJoin()
    }

    @Test
    fun `清理本机缓存仅删除临时缓存目录内容，不误删收藏与有效配置目录`() {
        val cacheDir = tempFolder.newFolder("app_cache")
        val imageSubDir = File(cacheDir, "image_cache").apply { mkdirs() }
        val cachedThumb = File(imageSubDir, "poster_1.jpg").apply { writeBytes(ByteArray(1024) { 1 }) }
        val tempFile = File(cacheDir, "temp.dat").apply { writeBytes(ByteArray(512) { 2 }) }

        val configDir = tempFolder.newFolder("config_cache")
        val liveConfig = File(configDir, "config_current.json").apply { writeText("{\"ok\":true}") }

        val clearedBytes = LocalCacheCleaner.clearDirectoryContents(cacheDir)

        assertTrue(clearedBytes >= 1536L)
        assertTrue("缓存根目录本身应保留", cacheDir.exists())
        assertFalse("缓存文件应被清空", cachedThumb.exists())
        assertFalse("临时文件应被清空", tempFile.exists())
        assertTrue("已生效直播配置不得被缓存清理误删", liveConfig.exists())
    }

    private fun sampleMovie(): Movie = Movie(
        title = "星海远航",
        poster = "https://demo.invalid/poster.jpg",
        actors = "李明",
        summary = "跨越星海的旅程",
        url = "https://demo.invalid/movie.mp4?token=secret-token",
        year = 2024,
    )

    private fun sampleSeries(): Series = Series(
        id = "src1:zhenhuan",
        title = "甄嬛传",
        year = 2011,
        poster = "https://demo.invalid/zh.jpg",
        actors = "孙俪 陈建斌",
        summary = "后宫岁月长卷",
        seasons = listOf(
            SeriesSeason(
                seasonNumber = 1,
                title = "第一季",
                episodes = listOf(
                    SeriesEpisode(1, 1, "选秀", listOf(EpisodeLine("l1", "src1", "主线", "https://demo.invalid/ep1.m3u8"))),
                    SeriesEpisode(1, 2, "入宫", listOf(EpisodeLine("l2", "src1", "主线", "https://demo.invalid/ep2.m3u8"))),
                    SeriesEpisode(1, 3, "风起", listOf(EpisodeLine("l3", "src1", "主线", "https://demo.invalid/ep3.m3u8"))),
                ),
            ),
        ),
        sourceId = "src1",
    )
}
