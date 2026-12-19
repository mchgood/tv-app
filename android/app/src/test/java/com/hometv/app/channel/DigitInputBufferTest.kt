package com.hometv.app.channel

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
 * 数字键频道号输入缓冲器接缝测试（850ms 自动提交、超时重置、最大位数立即确认、确定键立即确认与清除）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DigitInputBufferTest {

    @Test
    fun `输入数字后实时回显，850ms 无新按键自动确认并清空缓冲`() = runTest(StandardTestDispatcher()) {
        val confirmed = mutableListOf<String>()
        val buffer = DigitInputBuffer(
            scope = backgroundScope,
            onConfirm = { confirmed += it },
        )

        buffer.appendDigit(1)
        assertEquals("1", buffer.input.value)
        assertTrue(buffer.hasInput())

        advanceTimeBy(500)
        runCurrent()
        assertTrue(confirmed.isEmpty())

        // 500ms 时继续输入第二个数字，应重置 850ms 计时器
        buffer.appendDigit(5)
        assertEquals("15", buffer.input.value)

        advanceTimeBy(849)
        runCurrent()
        assertTrue(confirmed.isEmpty())
        assertEquals("15", buffer.input.value)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("15"), confirmed)
        assertEquals("", buffer.input.value)
        assertFalse(buffer.hasInput())
    }

    @Test
    fun `达到最大位数时立即确认并清空回显，不额外等待`() = runTest(StandardTestDispatcher()) {
        val confirmed = mutableListOf<String>()
        val buffer = DigitInputBuffer(
            scope = backgroundScope,
            maxDigits = 3,
            onConfirm = { confirmed += it },
        )

        buffer.appendDigit(1)
        buffer.appendDigit(0)
        assertEquals("10", buffer.input.value)
        assertTrue(confirmed.isEmpty())

        buffer.appendDigit(2)
        assertEquals(listOf("102"), confirmed)
        assertEquals("", buffer.input.value)

        // 后续时间推进不会重复触发确认
        advanceTimeBy(2000)
        runCurrent()
        assertEquals(listOf("102"), confirmed)
    }

    @Test
    fun `按确定键立即确认当前缓冲，按清除取消未提交输入`() = runTest(StandardTestDispatcher()) {
        val confirmed = mutableListOf<String>()
        val buffer = DigitInputBuffer(
            scope = backgroundScope,
            onConfirm = { confirmed += it },
        )

        // 空缓冲时 confirmNow 返回 false
        assertFalse(buffer.confirmNow())

        buffer.appendDigit(2)
        assertTrue(buffer.confirmNow())
        assertEquals(listOf("2"), confirmed)
        assertEquals("", buffer.input.value)

        // 再次推进时间不重复提交
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(listOf("2"), confirmed)

        // 清除操作取消延迟提交
        buffer.appendDigit(9)
        buffer.clear()
        assertEquals("", buffer.input.value)
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(listOf("2"), confirmed)
    }

    @Test
    fun `忽略超出 0 到 9 范围的非法数字输入`() = runTest(StandardTestDispatcher()) {
        val confirmed = mutableListOf<String>()
        val buffer = DigitInputBuffer(
            scope = backgroundScope,
            onConfirm = { confirmed += it },
        )

        buffer.appendDigit(-1)
        buffer.appendDigit(10)
        assertEquals("", buffer.input.value)
        advanceTimeBy(1000)
        runCurrent()
        assertTrue(confirmed.isEmpty())
    }
}
