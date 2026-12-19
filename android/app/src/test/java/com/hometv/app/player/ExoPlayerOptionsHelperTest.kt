package com.hometv.app.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 票据 25 Media3 画面比例映射与音轨/字幕轨道解析测试（Robolectric API 23）。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class ExoPlayerOptionsHelperTest {

    @Test
    fun `四种画面比例正确映射至 PlayerView 的 resizeMode 与内容比例`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val playerView = PlayerView(context)

        val original = ExoPlayerOptionsHelper.applyAspectRatio(
            playerView = playerView,
            mode = AspectRatioMode.ORIGINAL,
            naturalAspectRatio = 16f / 9f,
        )
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)
        assertEquals(16f / 9f, original, 0.001f)

        val ratio169 = ExoPlayerOptionsHelper.applyAspectRatio(
            playerView = playerView,
            mode = AspectRatioMode.RATIO_16_9,
            naturalAspectRatio = 4f / 3f,
        )
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)
        assertEquals(16f / 9f, ratio169, 0.001f)

        val ratio43 = ExoPlayerOptionsHelper.applyAspectRatio(
            playerView = playerView,
            mode = AspectRatioMode.RATIO_4_3,
            naturalAspectRatio = 16f / 9f,
        )
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)
        assertEquals(4f / 3f, ratio43, 0.001f)

        ExoPlayerOptionsHelper.applyAspectRatio(
            playerView = playerView,
            mode = AspectRatioMode.FILL,
            naturalAspectRatio = 16f / 9f,
        )
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, playerView.resizeMode)
    }

    @Test
    fun `Media3 Tracks 正确解析多音轨与多字幕（含关闭项），无轨道时返回空不崩溃`() {
        assertTrue(ExoPlayerOptionsHelper.readAudioTracks(Tracks.EMPTY).isEmpty())
        assertTrue(ExoPlayerOptionsHelper.readSubtitleTracks(Tracks.EMPTY).isEmpty())

        val audioGroup = TrackGroup(
            "audio-0",
            Format.Builder()
                .setId("a1")
                .setSampleMimeType("audio/mp4a-latm")
                .setLanguage("zh")
                .setLabel("普通话")
                .build(),
            Format.Builder()
                .setId("a2")
                .setSampleMimeType("audio/mp4a-latm")
                .setLanguage("en")
                .build(),
        )
        val textGroup = TrackGroup(
            "text-0",
            Format.Builder()
                .setId("s1")
                .setSampleMimeType("text/vtt")
                .setLanguage("zh")
                .setLabel("中文字幕")
                .build(),
            Format.Builder()
                .setId("s2")
                .setSampleMimeType("text/vtt")
                .setLanguage("en")
                .setLabel("English")
                .build(),
        )

        val tracks = Tracks(
            listOf(
                Tracks.Group(
                    audioGroup,
                    /* adaptiveSupported = */ false,
                    intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED),
                    booleanArrayOf(true, false),
                ),
                Tracks.Group(
                    textGroup,
                    /* adaptiveSupported = */ false,
                    intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED),
                    booleanArrayOf(false, false),
                ),
            ),
        )

        val audioOptions = ExoPlayerOptionsHelper.readAudioTracks(tracks)
        assertEquals(2, audioOptions.size)
        assertEquals("普通话", audioOptions[0].label)
        assertTrue(audioOptions[0].selected)
        assertFalse(audioOptions[1].selected)

        val subtitleOptions = ExoPlayerOptionsHelper.readSubtitleTracks(tracks)
        assertEquals(3, subtitleOptions.size)
        assertEquals(TrackOption.SUBTITLE_OFF_ID, subtitleOptions[0].id)
        assertEquals("关闭", subtitleOptions[0].label)
        assertTrue("未选中任何字幕轨时关闭项应处于选中状态", subtitleOptions[0].selected)
        assertEquals("中文字幕", subtitleOptions[1].label)
        assertEquals("English", subtitleOptions[2].label)
    }
}
