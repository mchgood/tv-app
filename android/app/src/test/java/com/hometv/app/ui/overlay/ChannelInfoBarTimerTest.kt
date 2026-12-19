package com.hometv.app.ui.overlay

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
 * 换台信息栏自动隐藏计时器接缝测试（精确 3000ms 自动隐藏、连切重置与手动隐藏）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChannelInfoBarTimerTest {

    @Test
    fun `展示信息栏后在 2999ms 保持可见，满 3000ms 自动隐藏并触发回调`() = runTest(StandardTestDispatcher()) {
        var autoHideCount = 0
        val timer = ChannelInfoBarTimer(
            scope = backgroundScope,
            onAutoHide = { autoHideCount++ },
        )

        assertFalse(timer.isVisible.value)

        timer.show()
        runCurrent()
        assertTrue(timer.isVisible.value)
        assertEquals(0, autoHideCount)

        advanceTimeBy(2_999L)
        runCurrent()
        assertTrue("未满 3000ms 时信息栏应保持可见", timer.isVisible.value)
        assertEquals(0, autoHideCount)

        advanceTimeBy(1L)
        runCurrent()
        assertFalse("满 3000ms 时信息栏应自动隐藏", timer.isVisible.value)
        assertEquals(1, autoHideCount)
    }

    @Test
    fun `连续换台重复触发 show 时重置计时器，仅在最后一次触发后精确 3000ms 隐藏`() = runTest(StandardTestDispatcher()) {
        var autoHideCount = 0
        val timer = ChannelInfoBarTimer(
            scope = backgroundScope,
            onAutoHide = { autoHideCount++ },
        )

        timer.show()
        advanceTimeBy(2_000L)
        runCurrent()
        assertTrue(timer.isVisible.value)

        // 第 2 次换台：重置计时
        timer.show()
        advanceTimeBy(2_000L)
        runCurrent()
        assertTrue("前一次计时器已被取消，此时仅过 2000ms 应仍可见", timer.isVisible.value)
        assertEquals(0, autoHideCount)

        // 第 3 次换台：再次重置计时
        timer.show()
        advanceTimeBy(2_999L)
        runCurrent()
        assertTrue(timer.isVisible.value)
        assertEquals(0, autoHideCount)

        advanceTimeBy(1L)
        runCurrent()
        assertFalse(timer.isVisible.value)
        assertEquals(1, autoHideCount)
    }

    @Test
    fun `手动调用 hide 立即隐藏并取消原定时任务，后续可重新展示`() = runTest(StandardTestDispatcher()) {
        var autoHideCount = 0
        val timer = ChannelInfoBarTimer(
            scope = backgroundScope,
            onAutoHide = { autoHideCount++ },
        )

        timer.show()
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(timer.isVisible.value)

        timer.hide()
        runCurrent()
        assertFalse(timer.isVisible.value)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals("手动隐藏后不应再触发到期自动隐藏回调", 0, autoHideCount)

        // 再次展示应重新计时 3000ms
        timer.show()
        advanceTimeBy(2_999L)
        runCurrent()
        assertTrue(timer.isVisible.value)

        advanceTimeBy(1L)
        runCurrent()
        assertFalse(timer.isVisible.value)
        assertEquals(1, autoHideCount)
    }

    @Test
    fun `调用 cancel 立即停止计时并隐藏信息栏`() = runTest(StandardTestDispatcher()) {
        var autoHideCount = 0
        val timer = ChannelInfoBarTimer(
            scope = backgroundScope,
            onAutoHide = { autoHideCount++ },
        )

        timer.show()
        advanceTimeBy(1_500L)
        runCurrent()
        assertTrue(timer.isVisible.value)

        timer.cancel()
        runCurrent()
        assertFalse(timer.isVisible.value)

        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(0, autoHideCount)
    }
}
