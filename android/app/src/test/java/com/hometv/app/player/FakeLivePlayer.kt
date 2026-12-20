package com.hometv.app.player

import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 可控播放器测试替身，用于在 JVM 单测与 Robolectric 集成测试中模拟播放事件与高级播放选项。
 */
class FakeLivePlayer : LivePlayer {

    private val _events = MutableStateFlow<PlayerEvent>(PlayerEvent.Idle)
    override val events: StateFlow<PlayerEvent> = _events.asStateFlow()
    private val _eventStream = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 64)
    override val eventStream: Flow<PlayerEvent> = _eventStream.asSharedFlow()

    val playedRequests = mutableListOf<PlaybackRequest>()
    var stopCount: Int = 0
        private set
    var releaseCount: Int = 0
        private set
    var attachedView: PlayerView? = null
        private set

    var currentDecoderMode: DecoderMode = DecoderMode.AUTO
    var currentAspectRatioMode: AspectRatioMode = AspectRatioMode.ORIGINAL
    var currentPlaybackSpeed: Float = PlaybackSpeed.DEFAULT
    var availableAudioTracks: List<TrackOption> = emptyList()
    var availableSubtitleTracks: List<TrackOption> = emptyList()
    var currentMetrics: PlaybackMetrics = PlaybackMetrics()
    var resetOptionsCount: Int = 0
        private set

    override fun attachSurface(playerView: PlayerView) {
        attachedView = playerView
    }

    override fun detachSurface() {
        attachedView = null
    }

    override fun play(request: PlaybackRequest) {
        playedRequests += request
        emit(PlayerEvent.Loading(request.requestId))
    }

    override fun stop() {
        stopCount++
        emit(PlayerEvent.Stopped)
    }

    override fun release() {
        releaseCount++
        emit(PlayerEvent.Idle)
    }

    override fun getDecoderMode(): DecoderMode = currentDecoderMode

    override fun setDecoderMode(mode: DecoderMode) {
        currentDecoderMode = mode
    }

    override fun getAspectRatioMode(): AspectRatioMode = currentAspectRatioMode

    override fun setAspectRatioMode(mode: AspectRatioMode) {
        currentAspectRatioMode = mode
        ExoPlayerOptionsHelper.applyAspectRatio(attachedView, mode)
    }

    override fun getPlaybackSpeed(): Float = currentPlaybackSpeed

    override fun setPlaybackSpeed(speed: Float) {
        currentPlaybackSpeed = PlaybackSpeed.normalize(speed)
    }

    override fun getAudioTracks(): List<TrackOption> = availableAudioTracks

    override fun selectAudioTrack(optionId: String): Boolean {
        if (availableAudioTracks.none { it.id == optionId }) return false
        availableAudioTracks = availableAudioTracks.map { it.copy(selected = it.id == optionId) }
        return true
    }

    override fun getSubtitleTracks(): List<TrackOption> = availableSubtitleTracks

    override fun selectSubtitleTrack(optionId: String): Boolean {
        if (availableSubtitleTracks.none { it.id == optionId }) return false
        availableSubtitleTracks = availableSubtitleTracks.map { it.copy(selected = it.id == optionId) }
        return true
    }

    override fun getPlaybackMetrics(): PlaybackMetrics = currentMetrics

    override fun resetOptionsToDefault() {
        resetOptionsCount++
        super.resetOptionsToDefault()
        if (availableAudioTracks.isNotEmpty()) {
            availableAudioTracks = availableAudioTracks.mapIndexed { idx, track -> track.copy(selected = idx == 0) }
        }
        if (availableSubtitleTracks.isNotEmpty()) {
            availableSubtitleTracks = availableSubtitleTracks.map { track -> track.copy(selected = track.isOff) }
        }
    }

    fun emit(event: PlayerEvent) {
        _events.value = event
        _eventStream.tryEmit(event)
    }

    fun emitPlayingForLatest() {
        val latest = playedRequests.lastOrNull() ?: return
        emit(PlayerEvent.FirstFrameRendered(latest.requestId))
        emit(PlayerEvent.Playing(latest.requestId))
    }

    fun emitErrorForLatest(errorType: PlayerErrorType = PlayerErrorType.NETWORK, safeCode: String = "TEST_ERR") {
        val latest = playedRequests.lastOrNull() ?: return
        emit(PlayerEvent.Error(latest.requestId, errorType, safeCode))
    }
}
