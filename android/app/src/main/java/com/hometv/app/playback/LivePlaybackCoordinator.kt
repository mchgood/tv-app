package com.hometv.app.playback

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.player.LivePlayer
import com.hometv.app.player.PlaybackRequest
import com.hometv.app.player.PlayerEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

sealed interface LivePlaybackState {
    data object Idle : LivePlaybackState

    data class Connecting(
        val channel: Channel,
        val lineId: String,
    ) : LivePlaybackState

    data class Playing(
        val channel: Channel,
        val lineId: String,
    ) : LivePlaybackState

    data class SwitchingLine(
        val channel: Channel,
        val lineId: String,
    ) : LivePlaybackState

    data class AllLinesFailed(
        val channel: Channel,
    ) : LivePlaybackState

    data class PausedForLifecycle(
        val channel: Channel,
    ) : LivePlaybackState
}

/**
 * 直播播放协调器（票据 01 冻结外部方法契约，票据 06 在此基础上扩展首帧超时、卡顿恢复、线路健康度与低频重试）。
 */
class LivePlaybackCoordinator(
    private val player: LivePlayer,
    private val scope: CoroutineScope,
) {
    private val requestIdGenerator = AtomicLong(0L)

    private val _playbackState = MutableStateFlow<LivePlaybackState>(LivePlaybackState.Idle)
    val playbackState: StateFlow<LivePlaybackState> = _playbackState.asStateFlow()

    private var currentChannel: Channel? = null
    private var currentPolicy: PlaybackPolicy = PlaybackPolicy()
    private var candidateLines: List<PlaybackLine> = emptyList()
    private var currentLineIndex: Int = 0
    private var activeRequestId: Long = 0L
    private var pausedByLifecycle: Boolean = false
    private var observerJob: Job? = null

    init {
        observerJob = scope.launch {
            player.events.collect { event ->
                handlePlayerEvent(event)
            }
        }
    }

    fun playChannel(channel: Channel, policy: PlaybackPolicy = PlaybackPolicy()) {
        pausedByLifecycle = false
        currentChannel = channel
        currentPolicy = policy
        candidateLines = channel.lines.sortedBy { it.priority }
        currentLineIndex = 0
        if (candidateLines.isEmpty()) {
            activeRequestId = 0L
            player.stop()
            _playbackState.value = LivePlaybackState.AllLinesFailed(channel)
            return
        }
        startLineAt(index = 0, isSwitch = false)
    }

    fun retryCurrentChannel() {
        val channel = currentChannel ?: return
        playChannel(channel, currentPolicy)
    }

    fun onHostStop() {
        val channel = currentChannel ?: return
        pausedByLifecycle = true
        activeRequestId = 0L
        player.stop()
        _playbackState.value = LivePlaybackState.PausedForLifecycle(channel)
    }

    fun onHostStart() {
        val channel = currentChannel ?: return
        if (!pausedByLifecycle) return
        pausedByLifecycle = false
        playChannel(channel, currentPolicy)
    }

    fun release() {
        observerJob?.cancel()
        observerJob = null
        activeRequestId = 0L
        player.release()
        _playbackState.value = LivePlaybackState.Idle
    }

    private fun startLineAt(index: Int, isSwitch: Boolean) {
        val channel = currentChannel ?: return
        val line = candidateLines.getOrNull(index)
        if (line == null) {
            activeRequestId = 0L
            _playbackState.value = LivePlaybackState.AllLinesFailed(channel)
            return
        }
        currentLineIndex = index
        val reqId = requestIdGenerator.incrementAndGet()
        activeRequestId = reqId
        _playbackState.value = if (isSwitch) {
            LivePlaybackState.SwitchingLine(channel, line.id)
        } else {
            LivePlaybackState.Connecting(channel, line.id)
        }
        player.play(
            PlaybackRequest(
                requestId = reqId,
                channelId = channel.id,
                lineId = line.id,
                url = line.url,
                headers = line.headers,
            ),
        )
    }

    private fun handlePlayerEvent(event: PlayerEvent) {
        val channel = currentChannel ?: return
        val activeLine = candidateLines.getOrNull(currentLineIndex) ?: return
        if (pausedByLifecycle) return

        when (event) {
            is PlayerEvent.FirstFrameRendered -> {
                if (event.requestId != activeRequestId) return
                _playbackState.value = LivePlaybackState.Playing(channel, activeLine.id)
            }

            is PlayerEvent.Playing -> {
                if (event.requestId != activeRequestId) return
                _playbackState.value = LivePlaybackState.Playing(channel, activeLine.id)
            }

            is PlayerEvent.Error -> {
                if (event.requestId != activeRequestId) return
                val nextIndex = currentLineIndex + 1
                if (nextIndex < candidateLines.size) {
                    startLineAt(nextIndex, isSwitch = true)
                } else {
                    activeRequestId = 0L
                    _playbackState.value = LivePlaybackState.AllLinesFailed(channel)
                }
            }

            is PlayerEvent.Loading,
            is PlayerEvent.Buffering,
            PlayerEvent.Idle,
            PlayerEvent.Stopped -> Unit
        }
    }
}
