package com.hometv.app.ui.overlay

import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.R
import com.hometv.app.player.AspectRatioMode
import com.hometv.app.player.DecoderMode
import com.hometv.app.player.PlaybackMetrics
import com.hometv.app.player.TrackOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 票据 25 高级播放菜单 UI 控制器测试（Robolectric API 23）：
 * 覆盖默认收起、直播隐藏倍速/展示选线与刷新、点播展示倍速、缺失音轨字幕不误导、恢复默认及遥控器完整导航。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class PlayerOptionsMenuControllerTest {

    private fun createContainer(): FrameLayout {
        val themedContext = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext(),
            R.style.Theme_HomeTV,
        )
        return FrameLayout(themedContext)
    }

    @Test
    fun `高级播放菜单默认收起，直播模式隐藏倍速并支持选线、解码、比例、刷新与恢复默认`() {
        val container = createContainer()
        val selectedLines = mutableListOf<String>()
        val selectedDecoders = mutableListOf<DecoderMode>()
        val selectedRatios = mutableListOf<AspectRatioMode>()
        var refreshCount = 0
        var resetCount = 0
        var dismissCount = 0
        val feedbacks = mutableListOf<String>()

        val controller = PlayerOptionsMenuController(
            container = container,
            onSelectLine = { selectedLines += it },
            onSelectDecoderMode = { selectedDecoders += it },
            onSelectAspectRatioMode = { selectedRatios += it },
            onResetDefaults = { resetCount++ },
            onRefreshConfig = { refreshCount++ },
            onFeedback = { feedbacks += it },
            onDismiss = { dismissCount++ },
        )

        // 默认收起
        assertFalse("初始化时高级播放菜单必须默认收起", controller.isVisible())
        assertEquals(View.GONE, container.findViewById<View>(R.id.playerOptionsOverlayRoot).visibility)

        // 直播模式展开
        controller.render(
            PlayerOptionsMenuState(
                visible = true,
                isVod = false,
                lines = listOf(LineChoice("l1", "线路 1"), LineChoice("l2", "线路 2")),
                activeLineId = "l1",
                decoderMode = DecoderMode.AUTO,
                aspectRatioMode = AspectRatioMode.ORIGINAL,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                metrics = PlaybackMetrics(
                    videoWidth = 1920,
                    videoHeight = 1080,
                    frameRate = 25f,
                    bitrateBps = 4_200_000L,
                ),
            ),
        )

        assertTrue(controller.isVisible())
        assertEquals(View.VISIBLE, container.findViewById<View>(R.id.playerOptionsRowLine).visibility)
        assertEquals(View.GONE, container.findViewById<View>(R.id.playerOptionsRowSpeed).visibility)
        assertEquals(View.VISIBLE, container.findViewById<View>(R.id.playerOptionsRowRefreshConfig).visibility)

        // 验证技术信息展示
        assertEquals("1920 × 1080", container.findViewById<TextView>(R.id.playerOptionsResolutionValue).text.toString())
        assertEquals("25 fps", container.findViewById<TextView>(R.id.playerOptionsFpsValue).text.toString())
        assertEquals("4.2 Mbps", container.findViewById<TextView>(R.id.playerOptionsBitrateValue).text.toString())

        // 验证无音轨、无字幕时文案不误导
        assertEquals("默认（无可选音轨）", container.findViewById<TextView>(R.id.playerOptionsAudioValue).text.toString())
        assertEquals("无可用字幕", container.findViewById<TextView>(R.id.playerOptionsSubtitleValue).text.toString())

        // 当前焦点在“播放线路”，按确定键切至线路 2
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(listOf("l2"), selectedLines)

        // 下移至“解码方式”，按确定键切换至硬件解码
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(listOf(DecoderMode.HARDWARE), selectedDecoders)

        // 下移至“画面比例”，按确定键切换至 16:9
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(listOf(AspectRatioMode.RATIO_16_9), selectedRatios)

        // 下移至“音轨”（无可选音轨），按确定键不崩溃并给出明确提示
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertTrue(feedbacks.last().contains("无可选音轨"))

        // 下移至“字幕”（无可用字幕），按确定键给出明确提示
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertTrue(feedbacks.last().contains("无可用字幕"))

        // 下移至“手动刷新配置”，按确定键触发刷新
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(1, refreshCount)

        // 下移至“恢复默认”，按确定键触发恢复默认
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(1, resetCount)

        // 按返回键关闭
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
        assertEquals(1, dismissCount)
    }

    @Test
    fun `点播模式显示倍速与多音轨多字幕切换，隐藏直播选线与配置刷新`() {
        val container = createContainer()
        val selectedSpeeds = mutableListOf<Float>()
        val selectedAudio = mutableListOf<String>()
        val selectedSubtitles = mutableListOf<String>()

        val controller = PlayerOptionsMenuController(
            container = container,
            onSelectDecoderMode = {},
            onSelectAspectRatioMode = {},
            onSelectPlaybackSpeed = { selectedSpeeds += it },
            onSelectAudioTrack = { selectedAudio += it },
            onSelectSubtitleTrack = { selectedSubtitles += it },
            onResetDefaults = {},
            onRefreshConfig = null,
            onDismiss = {},
        )

        controller.render(
            PlayerOptionsMenuState(
                visible = true,
                isVod = true,
                decoderMode = DecoderMode.AUTO,
                aspectRatioMode = AspectRatioMode.ORIGINAL,
                playbackSpeed = 1.0f,
                audioTracks = listOf(
                    TrackOption("0:0", "普通话", 0, 0, selected = true),
                    TrackOption("0:1", "原声", 0, 1, selected = false),
                ),
                subtitleTracks = listOf(
                    TrackOption(TrackOption.SUBTITLE_OFF_ID, "关闭", selected = true, isOff = true),
                    TrackOption("1:0", "中文字幕", 1, 0, selected = false),
                ),
                metrics = PlaybackMetrics(),
            ),
        )

        assertEquals(View.GONE, container.findViewById<View>(R.id.playerOptionsRowLine).visibility)
        assertEquals(View.VISIBLE, container.findViewById<View>(R.id.playerOptionsRowSpeed).visibility)
        assertEquals(View.GONE, container.findViewById<View>(R.id.playerOptionsRowRefreshConfig).visibility)

        // 缺失指标安全展示为破折号
        assertEquals("—", container.findViewById<TextView>(R.id.playerOptionsResolutionValue).text.toString())
        assertEquals("—", container.findViewById<TextView>(R.id.playerOptionsFpsValue).text.toString())
        assertEquals("—", container.findViewById<TextView>(R.id.playerOptionsBitrateValue).text.toString())

        // 点播默认首焦在“解码方式” -> 下移到“画面比例” -> 下移到“点播倍速” -> 确定切 1.25x
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(listOf(1.25f), selectedSpeeds)

        // 下移至“音轨” -> 切换至原声
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(listOf("0:1"), selectedAudio)

        // 下移至“字幕” -> 切换至中文字幕
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
        assertTrue(controller.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
        assertEquals(listOf("1:0"), selectedSubtitles)
    }
}
