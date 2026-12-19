package com.hometv.app.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 基于 AndroidX Media3 ExoPlayer 的主直播播放内核实现（兼容 Android 6.0 / API 23+）。
 */
@OptIn(UnstableApi::class)
class ExoLivePlayer(
    context: Context,
    private val mediaSourceFactoryProvider: MediaSourceFactoryProvider,
) : LivePlayer {

    private val appContext = context.applicationContext
    private val _events = MutableStateFlow<PlayerEvent>(PlayerEvent.Idle)
    override val events: StateFlow<PlayerEvent> = _events.asStateFlow()

    private var activeRequestId: Long = 0L
    private var attachedPlayerView: PlayerView? = null
    private var exoPlayer: ExoPlayer? = null

    private val listener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            val id = activeRequestId
            if (id > 0L) {
                _events.value = PlayerEvent.FirstFrameRendered(id)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val id = activeRequestId
            if (id <= 0L) return
            when (playbackState) {
                Player.STATE_BUFFERING -> _events.value = PlayerEvent.Buffering(id)
                Player.STATE_READY -> {
                    if (exoPlayer?.playWhenReady == true) {
                        _events.value = PlayerEvent.Playing(id)
                    }
                }
                Player.STATE_ENDED -> {
                    _events.value = PlayerEvent.Error(
                        requestId = id,
                        errorType = PlayerErrorType.SOURCE,
                        safeCode = "STREAM_ENDED",
                    )
                }
                Player.STATE_IDLE -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val id = activeRequestId
            if (isPlaying && id > 0L) {
                _events.value = PlayerEvent.Playing(id)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val id = activeRequestId
            if (id <= 0L) return
            _events.value = PlayerEvent.Error(
                requestId = id,
                errorType = mapErrorType(error.errorCode),
                safeCode = error.errorCodeName,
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
        return ExoPlayer.Builder(appContext)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { player ->
                player.addListener(listener)
                exoPlayer = player
                attachedPlayerView?.player = player
            }
    }

    override fun attachSurface(playerView: PlayerView) {
        attachedPlayerView = playerView
        playerView.player = ensurePlayer()
    }

    override fun detachSurface() {
        attachedPlayerView?.player = null
        attachedPlayerView = null
    }

    override fun play(request: PlaybackRequest) {
        val player = ensurePlayer()
        activeRequestId = request.requestId
        _events.value = PlayerEvent.Loading(request.requestId)
        try {
            val mediaSource = mediaSourceFactoryProvider.createMediaSource(request)
            player.stop()
            player.clearMediaItems()
            player.setMediaSource(mediaSource)
            player.playWhenReady = true
            player.prepare()
        } catch (ex: UnsupportedMediaSourceException) {
            val mappedType = when (ex.reason) {
                MediaSourceFailureReason.MULTICAST_UNAVAILABLE,
                MediaSourceFailureReason.RTSP_INIT_FAILED -> PlayerErrorType.NETWORK
                MediaSourceFailureReason.INVALID_URL,
                MediaSourceFailureReason.UNSUPPORTED_PROTOCOL -> PlayerErrorType.SOURCE
            }
            _events.value = PlayerEvent.Error(
                requestId = request.requestId,
                errorType = mappedType,
                safeCode = ex.safeCode,
            )
        } catch (_: Throwable) {
            _events.value = PlayerEvent.Error(
                requestId = request.requestId,
                errorType = PlayerErrorType.SOURCE,
                safeCode = "MEDIA_SOURCE_CREATE_FAILED",
            )
        }
    }

    override fun stop() {
        activeRequestId = 0L
        exoPlayer?.let { player ->
            player.playWhenReady = false
            player.stop()
            player.clearMediaItems()
        }
        _events.value = PlayerEvent.Stopped
    }

    override fun release() {
        activeRequestId = 0L
        detachSurface()
        exoPlayer?.let { player ->
            player.removeListener(listener)
            player.release()
        }
        exoPlayer = null
        _events.value = PlayerEvent.Idle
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
