package com.hometv.app.power

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.HomeTvApplication
import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.playback.LivePlaybackCoordinator
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.player.FakeLivePlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 休眠唤醒与前后台播放生命周期控制接缝测试（Android 6.0 / API 23）：
 * 验证休眠/后台立即停播无后台声音，唤醒/返回前台自动重连且绝无双重声音。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class PlaybackLifecycleControllerTest {

    private val sampleChannel = Channel(
        id = "cctv1",
        number = 1,
        name = "综合频道",
        group = "央视",
        lines = listOf(
            PlaybackLine(id = "l1", url = "https://demo.invalid/cctv1.m3u8", priority = 1),
        ),
    )

    @Test
    fun `首次前台启动不会重复起播；后台切换停播后返回前台精确重连一次`() = runTest(UnconfinedTestDispatcher()) {
        val player = FakeLivePlayer()
        val coordinator = LivePlaybackCoordinator(player, backgroundScope)
        val controller = PlaybackLifecycleController(
            onSuspendPlayback = { coordinator.onHostStop() },
            onResumePlayback = { coordinator.onHostStart() },
        )

        coordinator.playChannel(sampleChannel, PlaybackPolicy())
        player.emitPlayingForLatest()
        controller.onHostStart()

        // 首次启动不重复起播
        assertEquals(1, player.playedRequests.size)
        assertEquals(0, player.stopCount)

        // 进入后台：立即停播
        controller.onHostStop()
        assertEquals(1, player.stopCount)
        assertTrue(controller.isPlaybackSuspended)
        assertEquals(LivePlaybackState.PausedForLifecycle(sampleChannel), coordinator.playbackState.value)

        // 返回前台：仅重连一次
        controller.onHostStart()
        assertEquals(2, player.playedRequests.size)
        assertEquals("cctv1", player.playedRequests.last().channelId)
        assertFalse(controller.isPlaybackSuspended)

        // 重复 onHostStart 幂等，不造成双重声音
        controller.onHostStart()
        assertEquals(2, player.playedRequests.size)
    }

    @Test
    fun `休眠同时触发 SCREEN_OFF 与 onStop 仅停播一次，唤醒同时触发 SCREEN_ON 与 onStart 仅重连一次（无双重声音）`() =
        runTest(UnconfinedTestDispatcher()) {
            val player = FakeLivePlayer()
            val coordinator = LivePlaybackCoordinator(player, backgroundScope)
            val controller = PlaybackLifecycleController(
                onSuspendPlayback = { coordinator.onHostStop() },
                onResumePlayback = { coordinator.onHostStart() },
            )

            coordinator.playChannel(sampleChannel, PlaybackPolicy())
            player.emitPlayingForLatest()
            controller.onHostStart()

            // 场景 A：先息屏再 onStop，先亮屏再 onStart
            controller.onScreenOff()
            assertEquals(1, player.stopCount)
            controller.onHostStop()
            assertEquals("连续息屏与 onStop 应幂等停播", 1, player.stopCount)

            // 屏幕先亮但 Activity 尚未回到前台 → 不应恢复（防后台出声）
            controller.onScreenOn()
            assertEquals("Activity 未在前台时亮屏不应恢复播放", 1, player.playedRequests.size)

            // Activity 回到前台 → 精确重连一次
            controller.onHostStart()
            assertEquals(2, player.playedRequests.size)
            player.emitPlayingForLatest()

            // 场景 B：先 onStop 再息屏，先 onStart 再亮屏
            controller.onHostStop()
            controller.onScreenOff()
            assertEquals(2, player.stopCount)

            controller.onHostStart()
            assertEquals("屏幕尚未点亮时不应恢复播放", 2, player.playedRequests.size)

            controller.onScreenOn()
            assertEquals("两者均就绪后仅重连一次，无双重声音", 3, player.playedRequests.size)

            // 额外重复唤醒广播不会再次起播
            controller.onScreenOn()
            controller.onHostStart()
            assertEquals(3, player.playedRequests.size)
        }

    @Test
    fun `老电视仅发 SCREEN_OFF 与 SCREEN_ON 而不触发 onStop 时，仍立即停播并在亮屏后精确重连一次`() =
        runTest(UnconfinedTestDispatcher()) {
            val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
            val player = FakeLivePlayer()
            val coordinator = LivePlaybackCoordinator(player, backgroundScope)
            val controller = PlaybackLifecycleController(
                onSuspendPlayback = { coordinator.onHostStop() },
                onResumePlayback = { coordinator.onHostStart() },
            )

            controller.register(app)
            coordinator.playChannel(sampleChannel, PlaybackPolicy())
            player.emitPlayingForLatest()
            controller.onHostStart()

            // 模拟系统发出息屏广播
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(app.mainLooper).idle()
            assertEquals(1, player.stopCount)
            assertEquals(LivePlaybackState.PausedForLifecycle(sampleChannel), coordinator.playbackState.value)

            // 模拟系统发出亮屏广播
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            shadowOf(app.mainLooper).idle()
            assertEquals(2, player.playedRequests.size)
            assertEquals("cctv1", player.playedRequests.last().channelId)

            // 注销后不再响应广播，且重复注销不抛异常
            controller.unregister(app)
            controller.unregister(app)

            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(app.mainLooper).idle()
            assertEquals(1, player.stopCount)
        }
}
