package com.hometv.app.movie

import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.Button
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
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Android 6.0 (API 23) 电视剧播放器端到端接缝测试：
 * 覆盖指定集起播、STATE_ENDED 自动连播下一集及提示、末集结束友好收尾、
 * 遥控器暂停/继续/上下集/选集浮层/返回及外部观察者回调（票据 #19）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class SeriesPlayerActivityTest {

    @After
    fun tearDown() {
        MoviePlayerActivity.playerFactoryForTest = null
        MoviePlayerActivity.consumeReturnToLiveRequest()
    }

    private fun sampleSeries(): Series = Series(
        id = "src1:zhenhuan",
        title = "甄嬛传",
        year = 2011,
        actors = "孙俪 陈建斌",
        summary = "后宫长剧",
        seasons = listOf(
            SeriesSeason(
                seasonNumber = 1,
                title = "第一季",
                episodes = listOf(
                    SeriesEpisode(
                        seasonNumber = 1,
                        episodeNumber = 1,
                        title = "选秀",
                        lines = listOf(EpisodeLine("l1", "src1", "主线", "https://demo.invalid/ep1.m3u8")),
                    ),
                    SeriesEpisode(
                        seasonNumber = 1,
                        episodeNumber = 2,
                        title = "入宫",
                        lines = listOf(EpisodeLine("l2", "src1", "主线", "https://demo.invalid/ep2.m3u8")),
                    ),
                    SeriesEpisode(
                        seasonNumber = 1,
                        episodeNumber = 3,
                        title = "风起",
                        lines = listOf(EpisodeLine("l3", "src1", "主线", "https://demo.invalid/ep3.m3u8")),
                    ),
                ),
            ),
        ),
        sourceId = "src1",
    )

    @Test
    fun `直接选第2集起播，播完自动连播第3集并提示，第3集末集结束不跳无关作品并可返回`() {
        val fakePlayer = FakeVodPlayer()
        MoviePlayerActivity.playerFactoryForTest = { fakePlayer.asPlayer() }

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = MoviePlayerActivity.createSeriesIntent(
            context = context,
            series = sampleSeries(),
            seasonNumber = 1,
            episodeNumber = 2,
        )
        val controller = Robolectric.buildActivity(MoviePlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()

        val observedEpisodes = mutableListOf<Int>()
        var seriesCompletedCalled = false
        activity.addPlaybackObserver(object : VodPlaybackObserver {
            override fun onEpisodeChanged(snapshot: SeriesPlaybackSnapshot) {
                observedEpisodes.add(snapshot.episodeNumber)
            }

            override fun onSeriesCompleted(snapshot: SeriesPlaybackSnapshot) {
                seriesCompletedCalled = true
            }
        })

        // 1. 核对直接从第 2 集起播
        assertEquals(listOf("https://demo.invalid/ep2.m3u8"), fakePlayer.loadedUrls)
        assertEquals(2, activity.seriesController!!.currentSnapshot.episodeNumber)
        fakePlayer.emitState(Player.STATE_READY, playing = true)
        loop.idle()

        // 2. 第 2 集播完（STATE_ENDED）-> 自动无缝切到第 3 集并展示“即将播放 第3集”
        fakePlayer.emitState(Player.STATE_ENDED, playing = false)
        loop.idle()

        assertEquals(
            listOf("https://demo.invalid/ep2.m3u8", "https://demo.invalid/ep3.m3u8"),
            fakePlayer.loadedUrls,
        )
        assertEquals(3, activity.seriesController!!.currentSnapshot.episodeNumber)
        assertEquals(listOf(3), observedEpisodes)
        assertNotNull(findVisibleViewWithText(activity, "即将播放 第3集"))
        assertFalse(activity.isFinishing)

        // 3. 第 3 集就绪播放后也播完（最后一集）-> 展示友好结束提示，绝不跳到其他作品
        fakePlayer.emitState(Player.STATE_READY, playing = true)
        loop.idle()
        fakePlayer.emitState(Player.STATE_ENDED, playing = false)
        loop.idle()

        assertEquals(2, fakePlayer.loadedUrls.size) // 未加载其他无关作品
        assertTrue(seriesCompletedCalled)
        assertEquals(VodPlaybackPhase.SERIES_COMPLETED, activity.seriesController!!.currentSnapshot.phase)
        assertNotNull(findVisibleViewWithText(activity, "已播完最后一集"))
        assertFalse(activity.isFinishing)

        // 4. 按返回键退出播放器回到详情选集页
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        loop.idle()
        assertTrue(activity.isFinishing)

        controller.pause().stop().destroy()
    }

    @Test
    fun `播放中支持遥控器暂停继续、上下集切换、调出选集浮层切集与分层返回`() {
        val fakePlayer = FakeVodPlayer()
        MoviePlayerActivity.playerFactoryForTest = { fakePlayer.asPlayer() }

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = MoviePlayerActivity.createSeriesIntent(
            context = context,
            series = sampleSeries(),
            seasonNumber = 1,
            episodeNumber = 2,
        )
        val controller = Robolectric.buildActivity(MoviePlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        fakePlayer.emitState(Player.STATE_READY, playing = true)
        loop.idle()

        // 1. 遥控器媒体键暂停 -> 暂停状态 & 控制栏常显
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        loop.idle()
        assertFalse(fakePlayer.playWhenReady)
        assertEquals(VodPlaybackPhase.PAUSED, activity.seriesController!!.currentSnapshot.phase)
        assertNotNull(findVisibleViewWithText(activity, "继续"))

        assertNotNull(findVisibleViewWithText(activity, "换源"))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
        loop.idle()
        assertNotNull(findVisibleViewWithText(activity, "解码方式"))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        loop.idle()
        assertFalse(activity.isFinishing)
        assertNotNull(findVisibleViewWithText(activity, "继续"))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        loop.idle()
        assertFalse(activity.isFinishing)
        assertFalse(fakePlayer.playWhenReady)
        assertEquals(null, findVisibleViewWithText(activity, "继续"))

        // 2. 再次按暂停/继续键恢复播放
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        loop.idle()
        assertTrue(fakePlayer.playWhenReady)
        assertEquals(VodPlaybackPhase.PLAYING, activity.seriesController!!.currentSnapshot.phase)

        // 3. 遥控器上一集（CHANNEL_UP）切到第 1 集
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP))
        loop.idle()
        assertEquals(1, activity.seriesController!!.currentSnapshot.episodeNumber)
        assertEquals("https://demo.invalid/ep1.m3u8", fakePlayer.loadedUrls.last())

        // 4. 遥控器下键调出播放内选集浮层 -> 选中第 3 集起播
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        loop.idle()
        val ep3Button = findVisibleViewWithText(activity, "第 3 集") as? Button
        assertNotNull("选集浮层应展示第 3 集按钮", ep3Button)
        ep3Button!!.performClick()
        loop.idle()
        assertEquals(3, activity.seriesController!!.currentSnapshot.episodeNumber)
        assertEquals("https://demo.invalid/ep3.m3u8", fakePlayer.loadedUrls.last())

        // 5. 再次调出选集浮层 -> 第一次按返回仅关闭选集浮层，不退出播放；第二次按返回退出播放
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN))
        loop.idle()
        assertNotNull(findVisibleViewWithText(activity, "选集（返回键关闭）"))

        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        loop.idle()
        assertFalse(activity.isFinishing)
        assertEquals(null, findVisibleViewWithText(activity, "选集（返回键关闭）"))

        fakePlayer.emitState(Player.STATE_READY, playing = true)
        // 等待自动隐藏控制栏后，无浮层按确定键可直接暂停
        loop.idleFor(Duration.ofSeconds(6))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()
        assertFalse(fakePlayer.playWhenReady)

        // 暂停时先收起工具栏，再返回退出播放器
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        loop.idle()
        assertFalse(activity.isFinishing)
        assertFalse(fakePlayer.playWhenReady)
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        loop.idle()
        assertTrue(activity.isFinishing)

        controller.pause().stop().destroy()
    }

    @Test
    fun 暂停时控制栏换源与设置切线都保留当前集和进度() {
        val fake = FakeVodPlayer()
        MoviePlayerActivity.playerFactoryForTest = { fake.asPlayer() }
        val show = sampleSeries()
        val second = show.findEpisode(1, 2)!!
        val backup = EpisodeLine("backup", "src2", "备用", "https://demo.invalid/backup.m3u8")
        val series = show.copy(seasons = listOf(SeriesSeason(1, episodes = listOf(
            second.copy(lines = second.lines + backup),
        ))))
        val intent = MoviePlayerActivity.createSeriesIntent(ApplicationProvider.getApplicationContext(), series)
        val controller = Robolectric.buildActivity(MoviePlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        fun press(code: Int) {
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            loop.idle()
        }
        fake.emitState(Player.STATE_READY, playing = true)
        fake.currentPosition = 145_000
        press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        requireNotNull(findVisibleViewWithText(activity, "换源")).performClick()
        loop.idle()
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        dialog.listView.performItemClick(null, 1, 1)
        loop.idle()
        assertEquals(backup.url, fake.loadedUrls.last())
        assertEquals(145_000L, fake.currentPosition)
        assertFalse(fake.playWhenReady)
        press(KeyEvent.KEYCODE_SETTINGS)
        assertNotNull(findVisibleViewWithText(activity, "播放线路"))
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(second.primaryUrl, fake.loadedUrls.last())
        assertEquals(145_000L, fake.currentPosition)
        assertEquals(2, activity.seriesController!!.currentSnapshot.episodeNumber)
        assertFalse(fake.playWhenReady)
        press(KeyEvent.KEYCODE_BACK)
        press(KeyEvent.KEYCODE_BACK)
        assertFalse(activity.isFinishing)
        assertEquals(null, findVisibleViewWithText(activity, "换源"))
        controller.pause().stop().destroy()
    }

    private fun findVisibleViewWithText(activity: MoviePlayerActivity, text: String): View? {
        val matches = arrayListOf<View>()
        activity.window.decorView.findViewsWithText(matches, text, View.FIND_VIEWS_WITH_TEXT)
        return matches.firstOrNull { view ->
            var current: View? = view
            var visible = true
            while (current != null) {
                if (current.visibility != View.VISIBLE) {
                    visible = false
                    break
                }
                current = current.parent as? View
            }
            visible
        }
    }

    /**
     * 轻量受控点播播放器替身（仅用于 Robolectric 驱动 STATE_READY / STATE_ENDED / 暂停恢复）。
     */
    private class FakeVodPlayer {
        val loadedUrls = mutableListOf<String>()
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
                        currentPosition = args[1] as Long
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
