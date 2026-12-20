package com.hometv.app.movie

import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import android.view.View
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
 * 电影与电视剧播放器遥控器快进/快退与进度条测试（Android 6.0 / API 23）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class VodSeekAndPlayerTest {

    @After
    fun tearDown() {
        MoviePlayerActivity.playerFactoryForTest = null
        MoviePlayerActivity.consumeReturnToLiveRequest()
    }

    @Test
    fun `纯逻辑步进分级、片尾安全钳制与时间格式化正确`() {
        assertEquals(15_000L, VodSeekHelper.stepMsForRepeat(0))
        assertEquals(30_000L, VodSeekHelper.stepMsForRepeat(4))
        assertEquals(60_000L, VodSeekHelper.stepMsForRepeat(10))

        // 正常快进与快退
        assertEquals(45_000L, VodSeekHelper.computeTargetPosition(30_000L, 600_000L, 15_000L))
        assertEquals(0L, VodSeekHelper.computeTargetPosition(10_000L, 600_000L, -15_000L))
        // 接近片尾保留 1 秒余量，防止单次快进误跳片尾
        assertEquals(599_000L, VodSeekHelper.computeTargetPosition(595_000L, 600_000L, 15_000L))
        // 未知总时长仍支持向前快进且不负值
        assertEquals(15_000L, VodSeekHelper.computeTargetPosition(0L, 0L, 15_000L))

        assertEquals("05:09", VodSeekHelper.formatTime(309_000L))
        assertEquals("1:05:09", VodSeekHelper.formatTime(3_909_000L))
        assertEquals("快进 +15秒", VodSeekHelper.formatSeekLabel(15_000L))
        assertEquals("快退 -1分钟", VodSeekHelper.formatSeekLabel(-60_000L))
    }

    @Test
    fun `电影模式支持遥控器右键快进、左键快退、长按加速与确定键暂停恢复`() {
        val fakePlayer = SeekableFakeVodPlayer(durationMs = 5_400_000L) // 1h30m
        MoviePlayerActivity.playerFactoryForTest = { fakePlayer.asPlayer() }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val movie = Movie(
            title = "星际漫游",
            poster = null,
            actors = "测试演员",
            summary = "简介",
            url = "https://demo.invalid/movie.m3u8",
            year = 2025,
        )
        val controller = Robolectric.buildActivity(
            MoviePlayerActivity::class.java,
            MoviePlayerActivity.createMovieIntent(context, movie),
        ).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()

        fakePlayer.emitState(Player.STATE_READY, playing = true)
        loop.idle()

        // 1. 按右键快进 +15秒
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        loop.idle()
        assertEquals(15_000L, fakePlayer.currentPosition)
        assertNotNull("应显示快进提示", findVisibleViewWithText(activity, "快进 +15秒"))
        assertNotNull("应显示当前与总时长", findVisibleViewWithText(activity, "00:15 / 1:30:00"))

        // 2. 长按右键触发加速步进（repeatCount = 4 -> +30秒）
        activity.dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 4))
        loop.idle()
        assertEquals(45_000L, fakePlayer.currentPosition)
        assertNotNull("长按应显示加速步进", findVisibleViewWithText(activity, "快进 +30秒"))

        // 3. 按左键快退 -15秒
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        loop.idle()
        assertEquals(30_000L, fakePlayer.currentPosition)
        assertNotNull("应显示快退提示", findVisibleViewWithText(activity, "快退 -15秒"))

        // 4. 3 秒后进度浮层自动隐藏
        loop.idleFor(Duration.ofSeconds(4))
        assertEquals(null, findVisibleViewWithText(activity, "快退 -15秒"))

        // 5. 按确定键暂停，再按确定键继续播放
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()
        assertFalse(fakePlayer.playWhenReady)
        assertNotNull("暂停时应显示已暂停提示", findVisibleViewWithText(activity, "已暂停"))

        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        loop.idle()
        assertTrue(fakePlayer.playWhenReady)

        controller.pause().stop().destroy()
    }

    @Test
    fun `电视剧模式无控制栏时按左右键直接快退快进，控制栏展开仍保留按钮导航且媒体快进键可用`() {
        val fakePlayer = SeekableFakeVodPlayer(durationMs = 2_700_000L) // 45m
        MoviePlayerActivity.playerFactoryForTest = { fakePlayer.asPlayer() }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val series = Series(
            id = "src1:s1",
            title = "长安十二时辰",
            year = 2019,
            actors = "雷佳音",
            summary = "悬疑剧",
            seasons = listOf(
                SeriesSeason(
                    seasonNumber = 1,
                    title = "第一季",
                    episodes = listOf(
                        SeriesEpisode(1, 1, "第一集", listOf(EpisodeLine("l1", "src1", "主线", "https://demo.invalid/e1.m3u8"))),
                        SeriesEpisode(1, 2, "第二集", listOf(EpisodeLine("l2", "src1", "主线", "https://demo.invalid/e2.m3u8"))),
                    ),
                ),
            ),
            sourceId = "src1",
        )
        val controller = Robolectric.buildActivity(
            MoviePlayerActivity::class.java,
            MoviePlayerActivity.createSeriesIntent(context, series, 1, 1),
        ).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()
        fakePlayer.emitState(Player.STATE_READY, playing = true)
        loop.idle()

        // 等待初始控制栏自动隐藏（5秒）
        loop.idleFor(Duration.ofSeconds(6))

        // 1. 全屏隐藏控制栏时按右键 -> 直接快进 +15秒，同步更新 controller 进度
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        loop.idle()
        assertEquals(15_000L, fakePlayer.currentPosition)
        assertEquals(15_000L, activity.seriesController!!.currentSnapshot.positionMs)
        assertNotNull("应显示快进提示", findVisibleViewWithText(activity, "快进 +15秒"))

        // 2. 再按右键 -> 30秒
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        loop.idle()
        assertEquals(30_000L, fakePlayer.currentPosition)

        // 3. 按左键 -> 快退回 15秒
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT))
        loop.idle()
        assertEquals(15_000L, fakePlayer.currentPosition)
        assertNotNull("应显示快退提示", findVisibleViewWithText(activity, "快退 -15秒"))

        // 4. 按上键呼出控制栏，媒体快进键依然可以直接快进
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP))
        loop.idle()
        assertNotNull("控制栏应显示下一集按钮", findVisibleViewWithText(activity, "下一集"))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
        loop.idle()
        assertEquals(30_000L, fakePlayer.currentPosition)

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

    private class SeekableFakeVodPlayer(private val durationMs: Long) {
        var playWhenReady: Boolean = false
        var isPlaying: Boolean = false
        var playbackState: Int = Player.STATE_IDLE
        var currentPosition: Long = 0L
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
                    (args?.firstOrNull() as? Player.Listener)?.let { if (!listeners.contains(it)) listeners.add(it) }
                    Unit
                }
                "removeListener" -> {
                    listeners.remove(args?.firstOrNull() as? Player.Listener)
                    Unit
                }
                "setMediaItem" -> {
                    if (args != null && args.size >= 2 && args[1] is Long) {
                        currentPosition = args[1] as Long
                    }
                    Unit
                }
                "seekTo" -> {
                    val pos = args?.lastOrNull { it is Long } as? Long
                    if (pos != null) currentPosition = pos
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
                "getDuration", "getContentDuration" -> durationMs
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
                "toString" -> "SeekableFakeVodPlayer"
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    else -> null
                }
            }
        } as Player
    }
}
