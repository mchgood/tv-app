package com.hometv.app.movie

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

class MoviePlayerActivity : ComponentActivity() {
    private lateinit var surface: PlayerView
    private var player: ExoPlayer? = null
    private var position = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        surface = PlayerView(this)
        setContentView(surface)
        surface.requestFocus()
    }

    override fun onStart() {
        super.onStart()
        player = ExoPlayer.Builder(this).build().apply {
            surface.player = this
            surface.setCustomErrorMessage(null)
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    surface.setCustomErrorMessage("影片暂时无法播放，请按返回键重新选择")
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) finish()
                }
            })
            try {
                setMediaItem(MediaItem.fromUri(requireNotNull(intent.getStringExtra("url"))), position)
                prepare()
                play()
            } catch (_: IllegalStateException) {
                // 未打包的媒体协议可能在创建播放源时同步失败。
                surface.setCustomErrorMessage("无法播放此格式，请按返回键重新选择")
            }
        }
    }

    override fun onStop() {
        position = player?.currentPosition ?: 0L
        surface.player = null
        player?.release()
        player = null
        super.onStop()
    }
}
