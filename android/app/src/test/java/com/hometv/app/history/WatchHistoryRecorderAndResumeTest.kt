package com.hometv.app.history

import android.os.Looper
import android.view.KeyEvent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.AppContainer
import com.hometv.app.HomeTvApplication
import com.hometv.app.config.DefaultConfigEndpointProvider
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.OnlineConfigRepository
import com.hometv.app.movie.EpisodeLine
import com.hometv.app.movie.Movie
import com.hometv.app.movie.MoviePlayerActivity
import com.hometv.app.movie.Series
import com.hometv.app.movie.SeriesEpisode
import com.hometv.app.movie.SeriesPlaybackController
import com.hometv.app.movie.SeriesSeason
import com.hometv.app.movie.VodPlaybackObserverRegistry
import com.hometv.app.player.FakeLivePlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Duration

/**
 * 点播播放进度记录与续播接缝测试（票据 #22 / Q13 / A02）：
 * 验证通过 VodPlaybackObserverRegistry 与 MoviePlayerActivity 记录电影和剧集进度，
 * 并在续播时准确恢复原季、原集与原播放进度。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class WatchHistoryRecorderAndResumeTest {

    @After
    fun tearDown() {
        MoviePlayerActivity.playerFactoryForTest = null
        MoviePlayerActivity.consumeReturnToLiveRequest()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        app.resetAppContainerForTest()
    }

    @Test
    fun `WatchHistoryRecorder 接入 VodPlaybackObserverRegistry，切集暂停与退出时准确保存集数和进度`(): Unit = runBlocking {
        val store = InMemoryWatchHistoryStore()
        var nowMs = 10_000L
        val series = sampleSeries()
        val recorder = WatchHistoryRecorder(
            watchHistoryStore = store,
            seriesMetadataProvider = { id -> if (id == series.id) series else null },
            writeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            clockMs = { nowMs },
            minProgressSaveIntervalMs = 5_000L,
        )
        VodPlaybackObserverRegistry.register(recorder)
        try {
            val controller = SeriesPlaybackController(
                series = series,
                initialSeasonNumber = 1,
                initialEpisodeNumber = 1,
            )
            controller.onPlaying()
            nowMs += 6_000L
            controller.onProgress(positionMs = 125_000L, durationMs = 2_700_000L)

            val saved1 = store.findByWorkId(series.id)
            assertNotNull(saved1)
            assertEquals(1, saved1!!.episodeNumber)
            assertEquals(125_000L, saved1.positionMs)

            // 切到第 2 集并暂停于 420_000ms -> 立即落盘第 2 集与新进度
            nowMs += 1_000L
            controller.selectEpisode(seasonNumber = 1, episodeNumber = 2, startPositionMs = 0L)
            controller.onProgress(positionMs = 420_000L, durationMs = 2_700_000L)
            controller.onPaused()

            val saved2 = store.findByWorkId(series.id)
            assertNotNull(saved2)
            assertEquals(1, saved2!!.seasonNumber)
            assertEquals(2, saved2.episodeNumber)
            assertEquals(420_000L, saved2.positionMs)
            assertEquals(2_700_000L, saved2.durationMs)
            assertNotNull(saved2.seriesSnapshot)
        } finally {
            VodPlaybackObserverRegistry.unregister(recorder)
        }
    }

    @Test
    fun `电视剧播放中途退出保存季集与进度，通过观看历史续播时精准恢复原集与播放位置`(): Unit = runBlocking {
        val historyStore = InMemoryWatchHistoryStore()
        installTestContainer(historyStore)

        val firstPlayer = FakeVodPlayer()
        MoviePlayerActivity.playerFactoryForTest = { firstPlayer.asPlayer() }

        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val series = sampleSeries()
        val startIntent = MoviePlayerActivity.createSeriesIntent(
            context = app,
            series = series,
            seasonNumber = 2,
            episodeNumber = 2,
        )
        val firstController = Robolectric.buildActivity(MoviePlayerActivity::class.java, startIntent).setup()
        val firstActivity = firstController.get()
        val loop1 = shadowOf(firstActivity.mainLooper)
        loop1.idle()

        firstPlayer.emitState(Player.STATE_READY, playing = true)
        firstPlayer.currentPosition = 365_000L
        firstPlayer.duration = 2_700_000L
        loop1.idleFor(Duration.ofSeconds(2))

        // 按返回键中途退出播放器 -> onStop 立刻保存当前季、集与进度
        firstActivity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        loop1.idle()
        firstController.pause().stop().destroy()
        loop1.idle()

        val savedRecord = historyStore.findByWorkId(series.id)
        assertNotNull("退出剧集播放后应保存观看历史", savedRecord)
        assertEquals(VodMediaType.SERIES, savedRecord!!.mediaType)
        assertEquals(2, savedRecord.seasonNumber)
        assertEquals(2, savedRecord.episodeNumber)
        assertEquals(365_000L, savedRecord.positionMs)
        assertEquals(2_700_000L, savedRecord.durationMs)

        // 从观看历史记录生成续播 Intent -> 恢复第 2 季第 2 集并 seek 到 365_000ms
        val resumePlayer = FakeVodPlayer()
        MoviePlayerActivity.playerFactoryForTest = { resumePlayer.asPlayer() }
        val resumeIntent = MoviePlayerActivity.createResumeIntent(app, savedRecord)
        assertNotNull(resumeIntent)

        val resumeController = Robolectric.buildActivity(MoviePlayerActivity::class.java, resumeIntent!!).setup()
        val resumeActivity = resumeController.get()
        val loop2 = shadowOf(resumeActivity.mainLooper)
        loop2.idle()

        assertEquals(2, resumeActivity.seriesController!!.currentSnapshot.seasonNumber)
        assertEquals(2, resumeActivity.seriesController!!.currentSnapshot.episodeNumber)
        assertEquals("https://demo.invalid/s2e2.m3u8", resumePlayer.loadedUrls.single())
        assertEquals(365_000L, resumePlayer.initialMediaItemPositionMs)

        // 播放器进入 STATE_READY 后也确认进度停留在原位置
        resumePlayer.emitState(Player.STATE_READY, playing = true)
        loop2.idle()
        assertTrue(resumePlayer.currentPosition == 365_000L || resumePlayer.seekTargets.contains(365_000L))

        resumeController.pause().stop().destroy()
    }

    @Test
    fun `电影播放中途退出保存进度，从观看历史续播时恢复到上次播放位置`(): Unit = runBlocking {
        val historyStore = InMemoryWatchHistoryStore()
        installTestContainer(historyStore)

        val firstPlayer = FakeVodPlayer()
        MoviePlayerActivity.playerFactoryForTest = { firstPlayer.asPlayer() }

        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val movie = Movie(
            title = "深海回声",
            poster = "https://demo.invalid/ocean.jpg",
            actors = "王海",
            summary = "探索深海",
            url = "https://demo.invalid/ocean.mp4",
            year = 2025,
        )
        val startIntent = MoviePlayerActivity.createMovieIntent(app, movie)
        val firstController = Robolectric.buildActivity(MoviePlayerActivity::class.java, startIntent).setup()
        val firstActivity = firstController.get()
        val loop1 = shadowOf(firstActivity.mainLooper)
        loop1.idle()

        firstPlayer.emitState(Player.STATE_READY, playing = true)
        firstPlayer.currentPosition = 912_000L
        firstPlayer.duration = 5_400_000L
        loop1.idleFor(Duration.ofSeconds(2))

        firstController.pause().stop().destroy()
        loop1.idle()

        val savedRecord = historyStore.findByWorkId(VodWorkId.forMovie(movie))
        assertNotNull("退出电影播放后应保存观看历史", savedRecord)
        assertEquals(VodMediaType.MOVIE, savedRecord!!.mediaType)
        assertEquals("深海回声", savedRecord.title)
        assertEquals(912_000L, savedRecord.positionMs)
        assertEquals(5_400_000L, savedRecord.durationMs)

        // 从观看历史续播该电影 -> 准确传递 URL 并定位到 912_000ms
        val resumePlayer = FakeVodPlayer()
        MoviePlayerActivity.playerFactoryForTest = { resumePlayer.asPlayer() }
        val resumeIntent = MoviePlayerActivity.createResumeIntent(app, savedRecord)
        assertNotNull(resumeIntent)

        val resumeController = Robolectric.buildActivity(MoviePlayerActivity::class.java, resumeIntent!!).setup()
        val resumeActivity = resumeController.get()
        val loop2 = shadowOf(resumeActivity.mainLooper)
        loop2.idle()

        assertEquals("https://demo.invalid/ocean.mp4", resumePlayer.loadedUrls.single())
        assertEquals(912_000L, resumePlayer.initialMediaItemPositionMs)
        resumePlayer.emitState(Player.STATE_READY, playing = true)
        loop2.idle()
        assertTrue(resumePlayer.currentPosition == 912_000L || resumePlayer.seekTargets.contains(912_000L))

        resumeController.pause().stop().destroy()
    }

    private fun installTestContainer(watchHistoryStore: WatchHistoryStore) {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val endpointProvider = DefaultConfigEndpointProvider(overrideUrl = "https://demo.invalid/config.json")
        val okHttp = OkHttpClient()
        val repo = OnlineConfigRepository(
            endpointProvider = endpointProvider,
            fetcher = OkHttpRemoteConfigFetcher(okHttp, ioDispatcher = Dispatchers.Unconfined),
        )
        app.setAppContainerForTest(
            AppContainer(
                okHttpClient = okHttp,
                configEndpointProvider = endpointProvider,
                configRepository = repo,
                livePlayerFactory = { FakeLivePlayer() },
                watchHistoryStore = watchHistoryStore,
            ),
        )
    }

    private fun sampleSeries(): Series = Series(
        id = "src1:changfeng",
        title = "长风渡",
        year = 2023,
        poster = "https://demo.invalid/cf.jpg",
        actors = "林晓 周远",
        summary = "多季连续剧",
        seasons = listOf(
            SeriesSeason(
                seasonNumber = 1,
                title = "第一季",
                episodes = listOf(
                    SeriesEpisode(1, 1, "初见", listOf(EpisodeLine("l1", "src1", "主线", "https://demo.invalid/s1e1.m3u8"))),
                    SeriesEpisode(1, 2, "同行", listOf(EpisodeLine("l2", "src1", "主线", "https://demo.invalid/s1e2.m3u8"))),
                ),
            ),
            SeriesSeason(
                seasonNumber = 2,
                title = "第二季",
                episodes = listOf(
                    SeriesEpisode(2, 1, "风起", listOf(EpisodeLine("l3", "src1", "主线", "https://demo.invalid/s2e1.m3u8"))),
                    SeriesEpisode(2, 2, "重逢", listOf(EpisodeLine("l4", "src1", "主线", "https://demo.invalid/s2e2.m3u8"))),
                ),
            ),
        ),
        sourceId = "src1",
    )

    private class FakeVodPlayer {
        val loadedUrls = mutableListOf<String>()
        val seekTargets = mutableListOf<Long>()
        var initialMediaItemPositionMs: Long = -1L
        var playWhenReady: Boolean = false
        var isPlaying: Boolean = false
        var playbackState: Int = Player.STATE_IDLE
        var currentPosition: Long = 0L
        var duration: Long = 2_700_000L
        private val listeners = mutableListOf<Player.Listener>()

        fun emitState(state: Int, playing: Boolean) {
            playbackState = state
            isPlaying = playing
            listeners.toList().forEach {
                it.onPlaybackStateChanged(state)
                it.onIsPlayingChanged(playing)
            }
        }

        fun asPlayer(): Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "addListener" -> {
                    val l = args?.firstOrNull() as? Player.Listener
                    if (l != null && !listeners.contains(l)) listeners.add(l)
                    Unit
                }
                "removeListener" -> {
                    val l = args?.firstOrNull() as? Player.Listener
                    listeners.remove(l)
                    Unit
                }
                "setMediaItem" -> {
                    val item = args?.firstOrNull() as? MediaItem
                    item?.localConfiguration?.uri?.toString()?.let { loadedUrls.add(it) }
                    if (args != null && args.size >= 2 && args[1] is Long) {
                        val pos = args[1] as Long
                        initialMediaItemPositionMs = pos
                        currentPosition = pos
                    }
                    Unit
                }
                "seekTo" -> {
                    val target = args?.lastOrNull { it is Long } as? Long
                    if (target != null) {
                        seekTargets.add(target)
                        currentPosition = target
                    }
                    Unit
                }
                "prepare" -> {
                    playbackState = Player.STATE_BUFFERING
                    Unit
                }
                "play" -> {
                    playWhenReady = true
                    if (playbackState == Player.STATE_READY) {
                        isPlaying = true
                        listeners.toList().forEach { it.onIsPlayingChanged(true) }
                    }
                    Unit
                }
                "pause" -> {
                    playWhenReady = false
                    isPlaying = false
                    listeners.toList().forEach { it.onIsPlayingChanged(false) }
                    Unit
                }
                "release", "stop" -> {
                    isPlaying = false
                    listeners.clear()
                    Unit
                }
                "getPlayWhenReady" -> playWhenReady
                "isPlaying" -> isPlaying
                "getPlaybackState" -> playbackState
                "getCurrentPosition", "getContentPosition", "getBufferedPosition" -> currentPosition
                "getDuration", "getContentDuration" -> duration
                "getApplicationLooper" -> Looper.getMainLooper()
                "getCurrentTimeline" -> Timeline.EMPTY
                "getCurrentTracks" -> Tracks.EMPTY
                "getTrackSelectionParameters" -> TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT
                "getAvailableCommands" -> Player.Commands.EMPTY
                "isCommandAvailable" -> false
                "getVideoSize" -> VideoSize.UNKNOWN
                "getCurrentCues" -> CueGroup.EMPTY_TIME_ZERO
                "getMediaMetadata", "getPlaylistMetadata" -> MediaMetadata.EMPTY
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getAudioAttributes" -> AudioAttributes.DEFAULT
                "getDeviceInfo" -> DeviceInfo.UNKNOWN
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getPlaybackSuppressionReason" -> Player.PLAYBACK_SUPPRESSION_REASON_NONE
                "equals" -> false
                "hashCode" -> System.identityHashCode(this)
                "toString" -> "FakeVodPlayer"
                else -> defaultReturn(method.returnType)
            }
        } as Player

        private fun defaultReturn(type: Class<*>): Any? = when (type) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            Byte::class.javaPrimitiveType -> 0.toByte()
            Short::class.javaPrimitiveType -> 0.toShort()
            Char::class.javaPrimitiveType -> '\u0000'
            else -> null
        }
    }
}
