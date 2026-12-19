package com.hometv.app.playback

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlaybackRequest
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.player.PlayerEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 直播播放协调器接缝测试（可替换播放器抽象 + 会话防抢播 + 生命周期停播重连）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LivePlaybackCoordinatorTest {

    private val channelA = Channel(
        id = "nature",
        number = 1,
        name = "自然",
        group = "纪录",
        lines = listOf(
            PlaybackLine(id = "backup", url = "https://demo.invalid/nature-backup.m3u8", priority = 2),
            PlaybackLine(
                id = "primary",
                url = "https://demo.invalid/nature-primary.m3u8",
                priority = 1,
                headers = mapOf("User-Agent" to "HomeTV/1.0", "Authorization" to "Bearer secret-token"),
            ),
        ),
    )

    private val channelB = Channel(
        id = "news",
        number = 2,
        name = "新闻",
        group = "新闻",
        lines = listOf(
            PlaybackLine(id = "news-1", url = "https://demo.invalid/news.m3u8", priority = 1),
        ),
    )

    @Test
    fun `按优先级升序选择线路起播并在收到首帧与播放事件后进入 Playing`() = runTest(UnconfinedTestDispatcher()) {
        val player = FakeLivePlayer()
        val coordinator = LivePlaybackCoordinator(player, backgroundScope)

        coordinator.playChannel(channelA, PlaybackPolicy())

        assertEquals(1, player.playedRequests.size)
        assertEquals("primary", player.playedRequests.first().lineId)
        assertEquals("https://demo.invalid/nature-primary.m3u8", player.playedRequests.first().url)
        assertEquals("HomeTV/1.0", player.playedRequests.first().headers["User-Agent"])
        assertEquals(LivePlaybackState.Connecting(channelA, "primary"), coordinator.playbackState.value)

        player.emitPlayingForLatest()
        assertEquals(LivePlaybackState.Playing(channelA, "primary"), coordinator.playbackState.value)
    }

    @Test
    fun `主线路报错后自动尝试备用线路，全部失败后进入 AllLinesFailed 且可重试恢复`() = runTest(UnconfinedTestDispatcher()) {
        val player = FakeLivePlayer()
        val coordinator = LivePlaybackCoordinator(player, backgroundScope)

        coordinator.playChannel(channelA, PlaybackPolicy())
        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_404")

        assertEquals(2, player.playedRequests.size)
        assertEquals("backup", player.playedRequests.last().lineId)
        assertEquals(LivePlaybackState.SwitchingLine(channelA, "backup"), coordinator.playbackState.value)

        player.emitErrorForLatest(PlayerErrorType.NETWORK, "HTTP_503")
        assertEquals(LivePlaybackState.AllLinesFailed(channelA), coordinator.playbackState.value)

        coordinator.retryCurrentChannel()
        assertEquals(3, player.playedRequests.size)
        assertEquals("primary", player.playedRequests.last().lineId)
        player.emitPlayingForLatest()
        assertEquals(LivePlaybackState.Playing(channelA, "primary"), coordinator.playbackState.value)
    }

    @Test
    fun `换台后旧请求的迟到事件不会抢回播放状态`() = runTest(UnconfinedTestDispatcher()) {
        val player = FakeLivePlayer()
        val coordinator = LivePlaybackCoordinator(player, backgroundScope)

        coordinator.playChannel(channelA, PlaybackPolicy())
        val staleRequestId = player.playedRequests.first().requestId

        coordinator.playChannel(channelB, PlaybackPolicy())
        val activeRequestId = player.playedRequests.last().requestId
        assertTrue(activeRequestId > staleRequestId)

        // 模拟旧线路延迟发出首帧、播放成功与错误事件
        player.emit(PlayerEvent.FirstFrameRendered(staleRequestId))
        player.emit(PlayerEvent.Playing(staleRequestId))
        assertEquals(LivePlaybackState.Connecting(channelB, "news-1"), coordinator.playbackState.value)

        player.emit(PlayerEvent.Error(staleRequestId, PlayerErrorType.NETWORK, "STALE_ERR"))
        assertEquals(LivePlaybackState.Connecting(channelB, "news-1"), coordinator.playbackState.value)

        player.emit(PlayerEvent.FirstFrameRendered(activeRequestId))
        player.emit(PlayerEvent.Playing(activeRequestId))
        assertEquals(LivePlaybackState.Playing(channelB, "news-1"), coordinator.playbackState.value)
    }

    @Test
    fun `宿主停止时停播防后台出声，恢复时重连当前频道`() = runTest(UnconfinedTestDispatcher()) {
        val player = FakeLivePlayer()
        val coordinator = LivePlaybackCoordinator(player, backgroundScope)

        coordinator.playChannel(channelA, PlaybackPolicy())
        player.emitPlayingForLatest()
        assertEquals(LivePlaybackState.Playing(channelA, "primary"), coordinator.playbackState.value)

        coordinator.onHostStop()
        assertEquals(1, player.stopCount)
        assertEquals(LivePlaybackState.PausedForLifecycle(channelA), coordinator.playbackState.value)

        coordinator.onHostStart()
        assertEquals(2, player.playedRequests.size)
        assertEquals("nature", player.playedRequests.last().channelId)
        player.emitPlayingForLatest()
        assertEquals(LivePlaybackState.Playing(channelA, "primary"), coordinator.playbackState.value)
    }

    @Test
    fun `PlaybackRequest 序列化文本脱敏，不泄露完整地址与请求头凭据`() {
        val request = PlaybackRequest(
            requestId = 7L,
            channelId = "nature",
            lineId = "primary",
            url = "https://demo.invalid/private?token=super-secret",
            headers = mapOf("Authorization" to "Bearer top-secret"),
        )
        val text = request.toString()
        assertFalse(text.contains("super-secret"))
        assertFalse(text.contains("top-secret"))
        assertFalse(text.contains("demo.invalid"))
        assertTrue(text.contains("nature"))
        assertTrue(text.contains("primary"))
    }
}
