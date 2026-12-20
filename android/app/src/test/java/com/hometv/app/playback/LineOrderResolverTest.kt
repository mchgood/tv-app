package com.hometv.app.playback

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多线路候选排序器接缝测试：
 * ① 本机上次成功线路且未处降级期排最前；
 * ② 其余线路按配置 priority 升序；
 * ③ 近期失败线路临时降级到末尾（全部失败时仍全量参与重试）。
 */
class LineOrderResolverTest {

    private val channel = Channel(
        id = "cctv1",
        number = 1,
        name = "综合频道",
        group = "央视",
        lines = listOf(
            PlaybackLine(id = "l3", url = "https://demo.invalid/3.m3u8", priority = 3),
            PlaybackLine(id = "l1", url = "https://demo.invalid/1.m3u8", priority = 1),
            PlaybackLine(id = "l2", url = "https://demo.invalid/2.m3u8", priority = 2),
        ),
    )

    @Test
    fun `无历史记录且无近期失败时按配置 priority 升序排列`() = runTest {
        val store = InMemoryLineHistoryStore(clock = { 1_000L })
        val resolver = LineOrderResolver(store)

        val ordered = resolver.resolve(channel, nowMs = 1_000L)

        assertEquals(listOf("l1", "l2", "l3"), ordered.map { it.id })
    }

    @Test
    fun `存在本机上次成功线路且未处于降级期时排在最前，其余按 priority 升序`() = runTest {
        val store = InMemoryLineHistoryStore(clock = { 1_000L })
        store.recordSuccess(channel.id, "l3")
        val resolver = LineOrderResolver(store)

        val ordered = resolver.resolve(channel, nowMs = 1_000L)

        assertEquals(listOf("l3", "l1", "l2"), ordered.map { it.id })
    }

    @Test
    fun `近期失败线路临时降级到末尾，即使它是上次成功线路或最高优先级线路`() = runTest {
        val store = InMemoryLineHistoryStore(failureCooldownMs = 60_000L, clock = { 1_000L })
        store.recordSuccess(channel.id, "l2")
        // 上次成功线路 l2 刚刚失败
        store.recordFailure(channel.id, "l2", nowMs = 1_000L)
        val resolver = LineOrderResolver(store)

        val orderedDuringCooldown = resolver.resolve(channel, nowMs = 10_000L)
        assertEquals(listOf("l1", "l3", "l2"), orderedDuringCooldown.map { it.id })

        // 冷却期结束后 l2 恢复为上次成功线路优先
        val orderedAfterCooldown = resolver.resolve(channel, nowMs = 62_000L)
        assertEquals(listOf("l2", "l1", "l3"), orderedAfterCooldown.map { it.id })
    }

    @Test
    fun `全部线路均处于近期失败时仍保留所有线路按 priority 升序参与重试`() = runTest {
        val store = InMemoryLineHistoryStore(failureCooldownMs = 60_000L, clock = { 1_000L })
        store.recordSuccess(channel.id, "l3")
        store.recordFailure(channel.id, "l1", nowMs = 1_000L)
        store.recordFailure(channel.id, "l2", nowMs = 1_100L)
        store.recordFailure(channel.id, "l3", nowMs = 1_200L)
        val resolver = LineOrderResolver(store)

        val ordered = resolver.resolve(channel, nowMs = 5_000L)

        assertEquals(listOf("l1", "l2", "l3"), ordered.map { it.id })
    }

    @Test
    fun `历史成功线路已不在当前配置中或频道无线路时安全兜底`() = runTest {
        val store = InMemoryLineHistoryStore(clock = { 1_000L })
        store.recordSuccess(channel.id, "removed-line")
        val resolver = LineOrderResolver(store)

        assertEquals(listOf("l1", "l2", "l3"), resolver.resolve(channel, nowMs = 1_000L).map { it.id })

        val emptyChannel = channel.copy(id = "empty", lines = emptyList())
        assertTrue(resolver.resolve(emptyChannel, nowMs = 1_000L).isEmpty())
    }
}
