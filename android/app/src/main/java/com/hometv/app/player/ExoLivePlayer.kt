package com.hometv.app.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 基于 AndroidX Media3 ExoPlayer 的主直播播放内核实现（兼容 Android 6.0 / API 23+）。
 * 支持票据 25 的自动/硬解/软解切换（安全回退）、画面比例、倍速、音轨/字幕与实时技术指标读取。
 */
@OptIn(UnstableApi::class)
class ExoLivePlayer(
    context: Context,
    private val mediaSourceFactoryProvider: MediaSourceFactoryProvider,
) : LivePlayer {

    private val appContext = context.applicationContext
    private val _events = MutableStateFlow<PlayerEvent>(PlayerEvent.Idle)
    override val events: StateFlow<PlayerEvent> = _events.asStateFlow()
    private val _eventStream = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 64)
    override val eventStream: Flow<PlayerEvent> = _eventStream.asSharedFlow()

    private var activeRequestId: Long = 0L
    private var lastRequest: PlaybackRequest? = null
    private var attachedPlayerView: PlayerView? = null
    private var exoPlayer: ExoPlayer? = null
    private var bandwidthMeter: DefaultBandwidthMeter? = null

    private var decoderMode: DecoderMode = DecoderMode.AUTO
    private var aspectRatioMode: AspectRatioMode = AspectRatioMode.ORIGINAL
    private var playbackSpeed: Float = PlaybackSpeed.DEFAULT
    private var naturalVideoAspectRatio: Float = 0f

    @Volatile
    private var observedBitrateBps: Long = 0L

    private val bandwidthListener = BandwidthMeter.EventListener { elapsedMs, bytesTransferred, bitrateEstimate ->
        val sampleBps = if (elapsedMs > 0 && bytesTransferred > 0) {
            (bytesTransferred * 8_000L) / elapsedMs
        } else {
            0L
        }
        val effective = when {
            sampleBps > 0L -> sampleBps
            bitrateEstimate > 0L -> bitrateEstimate
            else -> 0L
        }
        if (effective > 0L) {
            observedBitrateBps = effective
        }
    }

    private fun emitEvent(event: PlayerEvent) {
        _events.value = event
        _eventStream.tryEmit(event)
    }

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            val id = activeRequestId
            if (id > 0L) {
                emitEvent(PlayerEvent.FirstFrameRendered(id))
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                naturalVideoAspectRatio =
                    (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                ExoPlayerOptionsHelper.applyAspectRatio(
                    playerView = attachedPlayerView,
                    mode = aspectRatioMode,
                    naturalAspectRatio = naturalVideoAspectRatio,
                )
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val id = activeRequestId
            if (id <= 0L) return
            when (playbackState) {
                Player.STATE_BUFFERING -> emitEvent(PlayerEvent.Buffering(id))
                Player.STATE_READY -> {
                    if (exoPlayer?.playWhenReady == true) {
                        emitEvent(PlayerEvent.Playing(id))
                    }
                }
                Player.STATE_ENDED -> {
                    emitEvent(
                        PlayerEvent.Error(
                            requestId = id,
                            errorType = PlayerErrorType.SOURCE,
                            safeCode = "STREAM_ENDED",
                        ),
                    )
                }
                Player.STATE_IDLE -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val id = activeRequestId
            if (isPlaying && id > 0L) {
                emitEvent(PlayerEvent.Playing(id))
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = activeRequestId
            if (id <= 0L) return
            emitEvent(
                PlayerEvent.Error(
                    requestId = id,
                    errorType = mapErrorType(error.errorCode),
                    safeCode = error.errorCodeName,
                ),
            )
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        val existing = exoPlayer
        if (existing != null) return existing
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val renderersFactory = DecoderMediaCodecSelector.createRenderersFactory(appContext, decoderMode)
        val meter = DefaultBandwidthMeter.Builder(appContext).build().also { created ->
            val handler = Handler(Looper.getMainLooper())
            created.addEventListener(handler, bandwidthListener)
            bandwidthMeter = created
        }
        return ExoPlayer.Builder(appContext, renderersFactory)
            .setBandwidthMeter(meter)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { player ->
                player.addListener(listener)
                ExoPlayerOptionsHelper.applyPlaybackSpeed(player, playbackSpeed)
                exoPlayer = player
                attachedPlayerView?.let { view ->
                    view.player = player
                    ExoPlayerOptionsHelper.applyAspectRatio(view, aspectRatioMode, naturalVideoAspectRatio)
                }
            }
    }

    override fun attachSurface(playerView: PlayerView) {
        attachedPlayerView = playerView
        playerView.player = ensurePlayer()
        ExoPlayerOptionsHelper.applyAspectRatio(playerView, aspectRatioMode, naturalVideoAspectRatio)
    }

    override fun detachSurface() {
        attachedPlayerView?.player = null
        attachedPlayerView = null
    }

    override fun play(request: PlaybackRequest) {
        val player = ensurePlayer()
        activeRequestId = request.requestId
        lastRequest = request
        observedBitrateBps = 0L
        emitEvent(PlayerEvent.Loading(request.requestId))
        prepareRequestOnPlayer(player, request)
    }

    private fun prepareRequestOnPlayer(player: ExoPlayer, request: PlaybackRequest) {
        try {
            val mediaSource = mediaSourceFactoryProvider.createMediaSource(request)
            player.stop()
            player.clearMediaItems()
            player.setMediaSource(mediaSource)
            ExoPlayerOptionsHelper.applyPlaybackSpeed(player, playbackSpeed)
            player.playWhenReady = true
            player.prepare()
        } catch (ex: UnsupportedMediaSourceException) {
            val mappedType = when (ex.reason) {
                MediaSourceFailureReason.MULTICAST_UNAVAILABLE,
                MediaSourceFailureReason.RTSP_INIT_FAILED -> PlayerErrorType.NETWORK
                MediaSourceFailureReason.INVALID_URL,
                MediaSourceFailureReason.UNSUPPORTED_PROTOCOL -> PlayerErrorType.SOURCE
            }
            emitEvent(
                PlayerEvent.Error(
                    requestId = request.requestId,
                    errorType = mappedType,
                    safeCode = ex.safeCode,
                ),
            )
        } catch (_: Throwable) {
            emitEvent(
                PlayerEvent.Error(
                    requestId = request.requestId,
                    errorType = PlayerErrorType.SOURCE,
                    safeCode = "MEDIA_SOURCE_CREATE_FAILED",
                ),
            )
        }
    }

    override fun stop() {
        activeRequestId = 0L
        lastRequest = null
        observedBitrateBps = 0L
        exoPlayer?.let { player ->
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
        }
        emitEvent(PlayerEvent.Stopped)
    }

    override fun release() {
        activeRequestId = 0L
        lastRequest = null
        observedBitrateBps = 0L
        detachSurface()
        releaseInternalPlayer()
        emitEvent(PlayerEvent.Idle)
    }

    override fun getDecoderMode(): DecoderMode = decoderMode

    override fun setDecoderMode(mode: DecoderMode) {
        if (decoderMode == mode) return
        decoderMode = mode
        if (exoPlayer == null) return
        val resumeRequest = lastRequest.takeIf { activeRequestId > 0L }
        try {
            attachedPlayerView?.player = null
            releaseInternalPlayer()
            val rebuilt = ensurePlayer()
            if (resumeRequest != null) {
                prepareRequestOnPlayer(rebuilt, resumeRequest)
            }
        } catch (_: Throwable) {
            // 解码内核重建失败时安全回退至自动模式并保底恢复，绝不崩溃
            decoderMode = DecoderMode.AUTO
            runCatching {
                releaseInternalPlayer()
                val fallback = ensurePlayer()
                if (resumeRequest != null) {
                    prepareRequestOnPlayer(fallback, resumeRequest)
                }
            }
        }
    }

    override fun getAspectRatioMode(): AspectRatioMode = aspectRatioMode

    override fun setAspectRatioMode(mode: AspectRatioMode) {
        aspectRatioMode = mode
        ExoPlayerOptionsHelper.applyAspectRatio(
            playerView = attachedPlayerView,
            mode = mode,
            naturalAspectRatio = naturalVideoAspectRatio,
        )
    }

    override fun getPlaybackSpeed(): Float = playbackSpeed

    override fun setPlaybackSpeed(speed: Float) {
        playbackSpeed = ExoPlayerOptionsHelper.applyPlaybackSpeed(exoPlayer, speed)
    }

    override fun getAudioTracks(): List<TrackOption> {
        val player = exoPlayer ?: return emptyList()
        return try {
            ExoPlayerOptionsHelper.readAudioTracks(player.currentTracks)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override fun selectAudioTrack(optionId: String): Boolean =
        ExoPlayerOptionsHelper.selectAudioTrack(exoPlayer, optionId)

    override fun getSubtitleTracks(): List<TrackOption> {
        val player = exoPlayer ?: return emptyList()
        return try {
            ExoPlayerOptionsHelper.readSubtitleTracks(player.currentTracks)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override fun selectSubtitleTrack(optionId: String): Boolean =
        ExoPlayerOptionsHelper.selectSubtitleTrack(exoPlayer, optionId)

    override fun getPlaybackMetrics(): PlaybackMetrics =
        ExoPlayerOptionsHelper.extractMetrics(exoPlayer, observedBitrateBps)

    override fun resetOptionsToDefault() {
        setDecoderMode(DecoderMode.AUTO)
        setAspectRatioMode(AspectRatioMode.ORIGINAL)
        setPlaybackSpeed(PlaybackSpeed.DEFAULT)
        ExoPlayerOptionsHelper.resetTrackOverrides(exoPlayer)
    }

    private fun releaseInternalPlayer() {
        bandwidthMeter?.removeEventListener(bandwidthListener)
        bandwidthMeter = null
        exoPlayer?.let { player ->
            player.removeListener(listener)
            player.release()
        }
        exoPlayer = null
    }

    private fun mapErrorType(errorCode: Int): PlayerErrorType = when (errorCode) {
        in PlaybackException.ERROR_CODE_IO_UNSPECIFIED..PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
            PlayerErrorType.NETWORK
        in PlaybackException.ERROR_CODE_DECODER_INIT_FAILED..PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            PlayerErrorType.DECODER
        in PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED..PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
            PlayerErrorType.SOURCE
        PlaybackException.ERROR_CODE_TIMEOUT ->
            PlayerErrorType.TIMEOUT
        else -> PlayerErrorType.UNKNOWN
    }
}
