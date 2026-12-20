package com.hometv.app.movie

import android.content.Intent
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 票据 25 点播播放器高级播放菜单集成测试（Robolectric API 23）：
 * 覆盖默认收起、菜单键呼出、点播倍速五档切换、画面比例、软硬解切换、恢复默认及返回键分层退出。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class MoviePlayerOptionsTest {

    @Test
    fun `点播页高级菜单默认收起，支持倍速、画面比例、解码切换与恢复默认，返回键先关菜单再退播放`() {
        val intent = Intent(ApplicationProvider.getApplicationContext(), MoviePlayerActivity::class.java)
            .putExtra("url", "https://demo.invalid/movie.m3u8")
        val controller = Robolectric.buildActivity(MoviePlayerActivity::class.java, intent).setup()
        val activity = controller.get()
        val loop = shadowOf(activity.mainLooper)
        loop.idle()

        val optionsRoot = activity.findViewById<View>(R.id.playerOptionsOverlayRoot)
        val playerView = activity.findViewById<PlayerView>(R.id.moviePlayerView)

        // 1. 默认收起
        assertEquals(View.GONE, optionsRoot.visibility)

        // 2. 按菜单键打开点播高级播放菜单
        pressKey(activity, KeyEvent.KEYCODE_MENU)
        assertEquals(View.VISIBLE, optionsRoot.visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.playerOptionsRowLine).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.playerOptionsRowSpeed).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.playerOptionsRowRefreshConfig).visibility)

        // 3. 默认首焦为解码方式 -> 依次切换 硬件解码 / 软件解码
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("硬件解码", activity.findViewById<TextView>(R.id.playerOptionsDecoderValue).text.toString())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("软件解码", activity.findViewById<TextView>(R.id.playerOptionsDecoderValue).text.toString())

        // 4. 下移至画面比例 -> 依次验证 16:9 / 4:3 / 铺满
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("16:9", activity.findViewById<TextView>(R.id.playerOptionsAspectValue).text.toString())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("4:3", activity.findViewById<TextView>(R.id.playerOptionsAspectValue).text.toString())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("铺满", activity.findViewById<TextView>(R.id.playerOptionsAspectValue).text.toString())
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, playerView.resizeMode)

        // 5. 下移至点播倍速 -> 验证 1.0x -> 1.25x -> 1.5x -> 2.0x -> 0.75x
        pressKey(activity, KeyEvent.KEYCODE_DPAD_DOWN)
        val speedValue = activity.findViewById<TextView>(R.id.playerOptionsSpeedValue)
        assertEquals("1.0x", speedValue.text.toString())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("1.25x", speedValue.text.toString())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("1.5x", speedValue.text.toString())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("2.0x", speedValue.text.toString())
        pressKey(activity, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("0.75x", speedValue.text.toString())

        // 6. 恢复默认：解码回自动、比例回原始、倍速回 1.0x
        activity.findViewById<View>(R.id.playerOptionsRowReset).performClick()
        loop.idle()
        assertEquals("自动", activity.findViewById<TextView>(R.id.playerOptionsDecoderValue).text.toString())
        assertEquals("原始", activity.findViewById<TextView>(R.id.playerOptionsAspectValue).text.toString())
        assertEquals("1.0x", speedValue.text.toString())
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)

        // 7. 返回键先关闭菜单，不退出点播页
        pressKey(activity, KeyEvent.KEYCODE_BACK)
        assertEquals(View.GONE, optionsRoot.visibility)
        assertFalse("关闭播放菜单时不应直接退出点播页面", activity.isFinishing)

        // 8. 菜单收起后再次返回退出点播页
        activity.onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.isFinishing)

        controller.pause().stop().destroy()
    }

    private fun pressKey(activity: MoviePlayerActivity, keyCode: Int) {
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        shadowOf(activity.mainLooper).idle()
    }
}
