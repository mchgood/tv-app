package com.hometv.app.ui.input

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 确定键短按/长按（650ms）分离检测器接缝测试（为票据 03 打开列表与票据 04 长按收藏共享扩展点）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CenterKeyLongPressDetectorTest {

    @Test
    fun `650ms 内抬起仅触发短按，不触发长按`() = runTest(StandardTestDispatcher()) {
        val detector = CenterKeyLongPressDetector(scope = backgroundScope)
        var shortCount = 0
        var longCount = 0

        assertTrue(detector.onKeyDown(repeatCount = 0) { longCount++ })
        advanceTimeBy(300)
        runCurrent()
        assertEquals(0, longCount)

        assertTrue(detector.onKeyUp { shortCount++ })
        assertEquals(1, shortCount)
        assertEquals(0, longCount)

        // 抬起后再经过超过 650ms 也不应触发旧长按任务
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(0, longCount)
    }

    @Test
    fun `按住达到 650ms 触发长按并忽略 repeatCount 和后续抬起短按`() = runTest(StandardTestDispatcher()) {
        val detector = CenterKeyLongPressDetector(scope = backgroundScope)
        var shortCount = 0
        var longCount = 0

        assertTrue(detector.onKeyDown(repeatCount = 0) { longCount++ })
        // 模拟遥控器持续按住产生的 repeat 事件
        advanceTimeBy(200)
        assertTrue(detector.onKeyDown(repeatCount = 1) { longCount++ })
        advanceTimeBy(200)
        assertTrue(detector.onKeyDown(repeatCount = 2) { longCount++ })

        advanceTimeBy(250)
        runCurrent()
        assertEquals(1, longCount)
        assertTrue(detector.isLongPressConsumed())

        // 抬起时被长按消费，绝不触发短按
        assertTrue(detector.onKeyUp { shortCount++ })
        assertEquals(0, shortCount)
        assertFalse(detector.isLongPressConsumed())
    }

    @Test
    fun `中途 cancel 后取消长按定时器，且无配对按下的抬起不触发短按`() = runTest(StandardTestDispatcher()) {
        val detector = CenterKeyLongPressDetector(scope = backgroundScope)
        var shortCount = 0
        var longCount = 0

        detector.onKeyDown(repeatCount = 0) { longCount++ }
        advanceTimeBy(400)
        detector.cancel()

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(0, longCount)

        assertFalse(detector.onKeyUp { shortCount++ })
        assertEquals(0, shortCount)
    }
}
