package com.hometv.app.playback

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.player.PlayerEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DefaultLivePlaybackCoordinator 多线路自动选择与故障恢复接缝测试（票据 06 / 验收场景 A05）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultLivePlaybackCoordinatorTest {

    private val multiLineChannel = Channel(
        id = "cctv1",
        number = 1,
        name = "综合频道",
        group = "央视",
        lines = listOf(
            PlaybackLine(id = "l3", url = "https://demo.invalid/cctv1-3.m3u8", priority = 3),
            PlaybackLine(id = "l1", url = "https://demo.invalid/cctv1-1.m3u8", priority = 1),
            PlaybackLine(id = "l2", url = "https://demo.invalid/cctv1-2.m3u8", priority = 2),
        ),
    )

    private val otherChannel = Channel(
        id = "nature",
        number = 2,
        name = "自然",
        group = "纪录",
        lines = listOf(
            PlaybackLine(id = "n1", url = "https://demo.invalid/nature-1.m3u8", priority = 1),
        ),
    )

    @Test
    fun `首次按配置优先级尝试，备线播放成功后再次切回优先上次成功线路且近期失败线路降级`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(
            failureCooldownMs = 120_000L,
            clock = { currentTime },
        )
        val coordinator: LivePlaybackCoordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        // 首次进入：按 priority 升序先试 l1
        coordinator.playChannel(multiLineChannel, PlaybackPolicy())
        runCurrent()
        assertEquals("l1", player.playedRequests.last().lineId)

        // l1 报错 → 自动切 l2 并成功播放（记住 l2 为上次成功，l1 标记近期失败）
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_502")
        runCurrent()
        assertEquals("l2", player.playedRequests.last().lineId)
        assertEquals(LivePlaybackState.SwitchingLine(multiLineChannel, "l2"), coordinator.playbackState.value)

        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l2"), coordinator.playbackState.value)
        assertEquals("l2", store.getLastSuccessLineId(multiLineChannel.id))
        assertTrue(store.isRecentlyFailed(multiLineChannel.id, "l1", currentTime))

        // 切去其他台再切回 multiLineChannel：应直接优先上次成功的 l2；若 l2 失败应先试健康的 l3，再试近期失败的 l1
        coordinator.playChannel(otherChannel, PlaybackPolicy())
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()

        coordinator.playChannel(multiLineChannel, PlaybackPolicy())
        runCurrent()
        assertEquals("l2", player.playedRequests.last().lineId)

        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        runCurrent()
        assertEquals("l3", player.playedRequests.last().lineId)

        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        runCurrent()
        assertEquals("l1", player.playedRequests.last().lineId)
    }

    @Test
    fun `首帧超时超过默认 5000ms 自动切换下一条线路并将超时线路临时降级`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(failureCooldownMs = 120_000L, clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(multiLineChannel, PlaybackPolicy())
        runCurrent()
        assertEquals("l1", player.playedRequests.last().lineId)

        // 4999ms 内仍在等待 l1 首帧，不应提前切换
        advanceTimeBy(4_999L)
        runCurrent()
        assertEquals(1, player.playedRequests.size)
        assertEquals(LivePlaybackState.Connecting(multiLineChannel, "l1"), coordinator.playbackState.value)

        // 达到 5000ms 仍未出首帧 → 降级 l1 并切换 l2
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)
        assertEquals("l2", player.playedRequests.last().lineId)
        assertEquals(LivePlaybackState.SwitchingLine(multiLineChannel, "l2"), coordinator.playbackState.value)
        assertTrue(store.isRecentlyFailed(multiLineChannel.id, "l1", currentTime))

        // l2 在 1000ms 时渲染首帧 → 进入 Playing 且后续不再被首帧超时打断
        advanceTimeBy(1_000L)
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l2"), coordinator.playbackState.value)

        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l2"), coordinator.playbackState.value)
    }

    @Test
    fun `仅触发 Playing 但超过 firstFrameMs 未触发 FirstFrameRendered 时自动切到下一条线路`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(failureCooldownMs = 120_000L, clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(multiLineChannel, PlaybackPolicy(firstFrameMs = 5_000L))
        runCurrent()
        val req1 = player.playedRequests.last().requestId
        assertEquals("l1", player.playedRequests.last().lineId)

        // 模拟仅音频起播/缓冲就绪但视频解码卡死黑屏：只发出 Playing 而无 FirstFrameRendered
        advanceTimeBy(1_000L)
        player.emit(PlayerEvent.Playing(req1))
        runCurrent()
        assertEquals(LivePlaybackState.Connecting(multiLineChannel, "l1"), coordinator.playbackState.value)
        assertEquals(null, store.getLastSuccessLineId(multiLineChannel.id))

        // 继续推进到 4999ms 仍等待首帧；满 5000ms 未出首帧必须自动切至下一条线路 l2
        advanceTimeBy(3_999L)
        runCurrent()
        assertEquals(1, player.playedRequests.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)
        assertEquals("l2", player.playedRequests.last().lineId)
        assertEquals(LivePlaybackState.SwitchingLine(multiLineChannel, "l2"), coordinator.playbackState.value)
        assertTrue(store.isRecentlyFailed(multiLineChannel.id, "l1", currentTime))

        // l2 真正渲染首帧后才进入 Playing 并记录为上次成功线路
        val req2 = player.playedRequests.last().requestId
        player.emit(PlayerEvent.FirstFrameRendered(req2))
        runCurrent()
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l2"), coordinator.playbackState.value)
        assertEquals("l2", store.getLastSuccessLineId(multiLineChannel.id))

        // 稳定播放后发生短时卡顿，再收到 Playing 仍应正常取消卡顿计时器
        player.emit(PlayerEvent.Buffering(req2))
        runCurrent()
        advanceTimeBy(3_000L)
        player.emit(PlayerEvent.Playing(req2))
        runCurrent()
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l2"), coordinator.playbackState.value)
    }

    @Test
    fun `远端配置动态更新 firstFrameMs 阈值后立即对当前等待首帧生效`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(multiLineChannel, PlaybackPolicy(firstFrameMs = 5_000L))
        runCurrent()
        assertEquals("l1", player.playedRequests.last().lineId)

        // 等待 1000ms 后远端将首帧阈值收紧至 2000ms → 剩余 1000ms 即切换线路
        advanceTimeBy(1_000L)
        coordinator.updatePolicy(PlaybackPolicy(firstFrameMs = 2_000L))
        runCurrent()
        assertEquals(1, player.playedRequests.size)

        advanceTimeBy(999L)
        runCurrent()
        assertEquals(1, player.playedRequests.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)
        assertEquals("l2", player.playedRequests.last().lineId)
    }

    @Test
    fun `播放中短时卡顿恢复不切线，连续卡顿超过默认 8000ms 自动切换下一条线路`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(failureCooldownMs = 120_000L, clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(multiLineChannel, PlaybackPolicy())
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        val req1 = player.playedRequests.last().requestId

        // 发生短时卡顿 7999ms 后恢复 Playing → 不应切线
        player.emit(PlayerEvent.Buffering(req1))
        runCurrent()
        advanceTimeBy(7_999L)
        runCurrent()
        assertEquals(1, player.playedRequests.size)

        player.emit(PlayerEvent.Playing(req1))
        runCurrent()
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, player.playedRequests.size)
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l1"), coordinator.playbackState.value)

        // 再次进入连续卡顿达到 8000ms → 降级 l1 并切换至 l2
        player.emit(PlayerEvent.Buffering(req1))
        runCurrent()
        advanceTimeBy(7_999L)
        runCurrent()
        assertEquals(1, player.playedRequests.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)
        assertEquals("l2", player.playedRequests.last().lineId)
        assertEquals(LivePlaybackState.SwitchingLine(multiLineChannel, "l2"), coordinator.playbackState.value)
        assertTrue(store.isRecentlyFailed(multiLineChannel.id, "l1", currentTime))
    }

    @Test
    fun `单线路播放中连续卡顿超过阈值自动尝试恢复重连，恢复失败再进入 AllLinesFailed`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(otherChannel, PlaybackPolicy(firstFrameMs = 3_000L, stallMs = 4_000L))
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        val initialReqId = player.playedRequests.last().requestId

        // 连续卡顿达到 4000ms → 自动尝试原地恢复重连（发出新 requestId）
        player.emit(PlayerEvent.Buffering(initialReqId))
        runCurrent()
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)
        assertEquals("n1", player.playedRequests.last().lineId)
        assertTrue(player.playedRequests.last().requestId > initialReqId)
        assertEquals(LivePlaybackState.Connecting(otherChannel, "n1"), coordinator.playbackState.value)

        // 重连若成功则回到 Playing
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(LivePlaybackState.Playing(otherChannel, "n1"), coordinator.playbackState.value)

        // 再次卡顿并通过远端策略把 stallMs 缩短至 2000ms，重连仍报错 → 进入 AllLinesFailed
        val req2 = player.playedRequests.last().requestId
        player.emit(PlayerEvent.Buffering(req2))
        runCurrent()
        advanceTimeBy(1_000L)
        coordinator.updatePolicy(PlaybackPolicy(firstFrameMs = 3_000L, stallMs = 2_000L))
        runCurrent()
        assertEquals(2, player.playedRequests.size)

        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(3, player.playedRequests.size)

        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        runCurrent()
        assertTrue(coordinator.playbackState.value is LivePlaybackState.AllLinesFailed)
    }

    @Test
    fun `稳定播放期间即使高优先级线路恢复或远端配置刷新也不主动打断当前稳定线路`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(failureCooldownMs = 30_000L, clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(multiLineChannel, PlaybackPolicy())
        runCurrent()
        // l1 失败 → 切至备线 l2 并稳定播放
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_502")
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l2"), coordinator.playbackState.value)
        assertEquals(2, player.playedRequests.size)

        // 冷却期结束（l1 恢复健康）+ 远端刷新新增更高优先级线路 l0 + 更新策略阈值
        advanceTimeBy(60_000L)
        runCurrent()
        val updatedChannel = multiLineChannel.copy(
            lines = listOf(
                PlaybackLine(id = "l0", url = "https://demo.invalid/cctv1-0.m3u8", priority = 0),
            ) + multiLineChannel.lines,
        )
        coordinator.updatePolicy(PlaybackPolicy(firstFrameMs = 3_000L, stallMs = 6_000L, retryMs = 15_000L))
        coordinator.updateChannelDefinition(updatedChannel)
        runCurrent()

        // 绝不打断正在稳定播放的 l2
        assertEquals(2, player.playedRequests.size)
        assertEquals(LivePlaybackState.Playing(multiLineChannel, "l2"), coordinator.playbackState.value)
    }

    @Test
    fun `全部线路失败停留在当前频道暴露准确文案，后台按 retryMs 低频自动重试并在恢复后自动播放`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(failureCooldownMs = 120_000L, clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(multiLineChannel, PlaybackPolicy())
        runCurrent()
        // 三条线路依次失败
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_1")
        runCurrent()
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_2")
        runCurrent()
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_3")
        runCurrent()

        val failedState = coordinator.playbackState.value as LivePlaybackState.AllLinesFailed
        assertEquals(multiLineChannel.id, failedState.channel.id)
        assertEquals(
            "当前频道暂时无法播放。按确定键重试，按上下键切换频道",
            failedState.message,
        )
        assertEquals(3, player.playedRequests.size)

        // 29999ms 内不会提前重试
        advanceTimeBy(29_999L)
        runCurrent()
        assertEquals(3, player.playedRequests.size)
        assertTrue(coordinator.playbackState.value is LivePlaybackState.AllLinesFailed)

        // 到达 30000ms（默认 retryMs）→ 自动低频重试并在恢复后自动播放
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(4, player.playedRequests.size)
        assertEquals(multiLineChannel.id, player.playedRequests.last().channelId)
        assertTrue(coordinator.playbackState.value is LivePlaybackState.Connecting)

        player.emitPlayingForLatest()
        runCurrent()
        assertEquals(
            LivePlaybackState.Playing(multiLineChannel, player.playedRequests.last().lineId),
            coordinator.playbackState.value,
        )
    }

    @Test
    fun `全失败等待低频重试期间支持确定键立即重试、远端更新 retryMs 立即生效，宿主停止后停止轮询`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        coordinator.playChannel(otherChannel, PlaybackPolicy(retryMs = 30_000L))
        runCurrent()
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_1")
        runCurrent()
        assertTrue(coordinator.playbackState.value is LivePlaybackState.AllLinesFailed)

        // 等待 5000ms 后远端将 retryMs 调整为 10000ms → 剩余 5000ms 触发低频重试
        advanceTimeBy(5_000L)
        coordinator.updatePolicy(PlaybackPolicy(retryMs = 10_000L))
        runCurrent()
        assertEquals(1, player.playedRequests.size)

        advanceTimeBy(4_999L)
        runCurrent()
        assertEquals(1, player.playedRequests.size)

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, player.playedRequests.size)

        // 再次失败后，用户按确定键立即重试（不必等满 10000ms）
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_2")
        runCurrent()
        assertTrue(coordinator.playbackState.value is LivePlaybackState.AllLinesFailed)

        advanceTimeBy(1_000L)
        coordinator.retryCurrentChannel()
        runCurrent()
        assertEquals(3, player.playedRequests.size)

        // 再次失败后宿主进入后台 onHostStop：取消后台低频重试，避免息屏偷跑流量与出声
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_3")
        runCurrent()
        coordinator.onHostStop()
        runCurrent()
        assertEquals(LivePlaybackState.PausedForLifecycle(otherChannel), coordinator.playbackState.value)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(3, player.playedRequests.size)
        assertEquals(LivePlaybackState.PausedForLifecycle(otherChannel), coordinator.playbackState.value)
    }

    @Test
    fun `切换至新频道后，旧频道低频重试与旧线路延迟回调绝对不会抢播或覆盖状态`() = runTest {
        val player = FakeLivePlayer()
        val store = InMemoryLineHistoryStore(clock = { currentTime })
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = store,
            clock = { currentTime },
        )

        // 频道 A 全部线路失败，进入 AllLinesFailed 并启动 10 秒低频重试
        coordinator.playChannel(multiLineChannel, PlaybackPolicy(retryMs = 10_000L))
        runCurrent()
        val staleReqA1 = player.playedRequests.last().requestId
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_1")
        runCurrent()
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_2")
        runCurrent()
        val staleReqA3 = player.playedRequests.last().requestId
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "ERR_3")
        runCurrent()
        assertTrue(coordinator.playbackState.value is LivePlaybackState.AllLinesFailed)

        // 5 秒后用户换台至频道 B 并正常播放
        advanceTimeBy(5_000L)
        coordinator.playChannel(otherChannel, PlaybackPolicy(retryMs = 10_000L))
        runCurrent()
        player.emitPlayingForLatest()
        runCurrent()
        val requestCountAfterB = player.playedRequests.size
        assertEquals(LivePlaybackState.Playing(otherChannel, "n1"), coordinator.playbackState.value)

        // 旧线路迟到抛出首帧、播放、卡顿与错误事件 → 全部忽略
        player.emit(PlayerEvent.FirstFrameRendered(staleReqA1))
        player.emit(PlayerEvent.Playing(staleReqA3))
        player.emit(PlayerEvent.Buffering(staleReqA3))
        player.emit(PlayerEvent.Error(staleReqA3, PlayerErrorType.NETWORK, "LATE_ERR"))
        runCurrent()
        assertEquals(requestCountAfterB, player.playedRequests.size)
        assertEquals(LivePlaybackState.Playing(otherChannel, "n1"), coordinator.playbackState.value)

        // 时间远超旧频道原定低频重试时刻（60 秒）→ 旧频道低频重试绝不触发抢播
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(requestCountAfterB, player.playedRequests.size)
        assertEquals(LivePlaybackState.Playing(otherChannel, "n1"), coordinator.playbackState.value)
    }

    @Test
    fun `异步读取线路历史期间用户快速换台，旧频道历史返回后绝不抢播`() = runTest {
        val player = FakeLivePlayer()
        val delayedGate = CompletableDeferred<String?>()
        val slowStore = object : LineHistoryStore by InMemoryLineHistoryStore(clock = { currentTime }) {
            override suspend fun getLastSuccessLineId(channelId: String): String? {
                return if (channelId == multiLineChannel.id) {
                    delayedGate.await()
                } else {
                    null
                }
            }
        }
        val coordinator = DefaultLivePlaybackCoordinator(
            player = player,
            scope = backgroundScope,
            lineHistoryStore = slowStore,
            clock = { currentTime },
        )

        // 先切频道 A（异步读盘尚未返回），立刻切至频道 B
        coordinator.playChannel(multiLineChannel, PlaybackPolicy())
        runCurrent()
        assertEquals(0, player.playedRequests.size)

        coordinator.playChannel(otherChannel, PlaybackPolicy())
        runCurrent()
        assertEquals(1, player.playedRequests.size)
        assertEquals(otherChannel.id, player.playedRequests.single().channelId)
        player.emitPlayingForLatest()
        runCurrent()

        // 此时频道 A 的异步读盘返回 → 必须被 sessionToken 丢弃，不抢播频道 B
        delayedGate.complete("l2")
        runCurrent()
        assertEquals(1, player.playedRequests.size)
        assertEquals(LivePlaybackState.Playing(otherChannel, "n1"), coordinator.playbackState.value)
    }
}
