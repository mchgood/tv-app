package com.hometv.app.player

import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * 协议提示（供票据 07 多协议扩展复用）。
 */
enum class ProtocolHint {
    AUTO,
    HLS,
    HTTP_FLV,
    MPEG_TS,
    RTSP,
    UDP_RTP,
    PROGRESSIVE,
}

/**
 * 播放请求对象：严格脱敏 toString()，防止播放地址与请求头凭据泄露至日志或诊断报告。
 */
data class PlaybackRequest(
    val requestId: Long,
    val channelId: String,
    val lineId: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val protocolHint: ProtocolHint = ProtocolHint.AUTO,
) {
    override fun toString(): String =
        "PlaybackRequest(requestId=$requestId, channelId=$channelId, lineId=$lineId, protocolHint=$protocolHint, headerKeys=${headers.keys})"
}

enum class PlayerErrorType {
    NETWORK,
    DECODER,
    SOURCE,
    TIMEOUT,
    UNKNOWN,
}

sealed interface PlayerEvent {
    data object Idle : PlayerEvent
    data class Loading(val requestId: Long) : PlayerEvent
    data class Buffering(val requestId: Long) : PlayerEvent
    data class FirstFrameRendered(val requestId: Long) : PlayerEvent
    data class Playing(val requestId: Long) : PlayerEvent
    data class Error(
        val requestId: Long,
        val errorType: PlayerErrorType,
        val safeCode: String,
    ) : PlayerEvent

    data object Stopped : PlayerEvent
}

/**
 * 可替换直播播放内核接口（票据 01 冻结契约）。
 * 默认由 Media3 ExoPlayer 实现；未来若老旧电视真机需切换 VLC，仅需新增实现类。
 */
interface LivePlayer {
    val events: StateFlow<PlayerEvent>

    /**
     * 无损播放器事件流，避免同帧连续发出的瞬时事件（如 FirstFrameRendered 后紧跟 Playing）
     * 被 StateFlow 合并丢弃；未覆写时默认回退至 [events]。
     */
    val eventStream: Flow<PlayerEvent>
        get() = events

    fun attachSurface(playerView: PlayerView)

    fun detachSurface()

    fun play(request: PlaybackRequest)

    fun stop()

    fun release()

    // --- 票据 25：高级播放配置与实时技术信息（均提供默认实现以保持向后兼容） ---

    fun getDecoderMode(): DecoderMode = DecoderMode.AUTO

    fun setDecoderMode(mode: DecoderMode) = Unit

    fun getAspectRatioMode(): AspectRatioMode = AspectRatioMode.ORIGINAL

    fun setAspectRatioMode(mode: AspectRatioMode) = Unit

    fun getPlaybackSpeed(): Float = PlaybackSpeed.DEFAULT

    fun setPlaybackSpeed(speed: Float) = Unit

    fun getAudioTracks(): List<TrackOption> = emptyList()

    fun selectAudioTrack(optionId: String): Boolean = false

    fun getSubtitleTracks(): List<TrackOption> = emptyList()

    fun selectSubtitleTrack(optionId: String): Boolean = false

    fun getPlaybackMetrics(): PlaybackMetrics = PlaybackMetrics()

    fun resetOptionsToDefault() {
        setDecoderMode(DecoderMode.AUTO)
        setAspectRatioMode(AspectRatioMode.ORIGINAL)
        setPlaybackSpeed(PlaybackSpeed.DEFAULT)
    }

    fun getOptionsSnapshot(): PlayerOptionsSnapshot = PlayerOptionsSnapshot(
        decoderMode = getDecoderMode(),
        aspectRatioMode = getAspectRatioMode(),
        playbackSpeed = getPlaybackSpeed(),
        audioTracks = getAudioTracks(),
        subtitleTracks = getSubtitleTracks(),
        metrics = getPlaybackMetrics(),
    )
}
