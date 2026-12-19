package com.hometv.app.player

import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 可控播放器测试替身，用于在 JVM 单测中模拟加载、首帧、播放、错误与停播。
 */
class FakeLivePlayer : LivePlayer {

    private val _events = MutableStateFlow<PlayerEvent>(PlayerEvent.Idle)
    override val events: StateFlow<PlayerEvent> = _events.asStateFlow()

    val playedRequests = mutableListOf<PlaybackRequest>()
    var stopCount: Int = 0
        private set
    var releaseCount: Int = 0
        private set
    var attachedView: PlayerView? = null
        private set

    override fun attachSurface(playerView: PlayerView) {
        attachedView = playerView
    }

    override fun detachSurface() {
        attachedView = null
    }

    override fun play(request: PlaybackRequest) {
        playedRequests += request
        _events.value = PlayerEvent.Loading(request.requestId)
    }

    override fun stop() {
        stopCount++
        _events.value = PlayerEvent.Stopped
    }

    override fun release() {
        releaseCount++
        _events.value = PlayerEvent.Idle
    }

    fun emit(event: PlayerEvent) {
        _events.value = event
    }

    fun emitPlayingForLatest() {
        val latest = playedRequests.lastOrNull() ?: return
        _events.value = PlayerEvent.FirstFrameRendered(latest.requestId)
        _events.value = PlayerEvent.Playing(latest.requestId)
    }

    fun emitErrorForLatest(errorType: PlayerErrorType = PlayerErrorType.NETWORK, safeCode: String = "TEST_ERR") {
        val latest = playedRequests.lastOrNull() ?: return
        _events.value = PlayerEvent.Error(latest.requestId, errorType, safeCode)
    }
}
