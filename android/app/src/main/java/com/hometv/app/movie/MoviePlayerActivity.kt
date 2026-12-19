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
            addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    surface.setCustomErrorMessage("影片暂时无法播放，请按返回键重新选择")
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) finish()
                }
            })
            setMediaItem(MediaItem.fromUri(requireNotNull(intent.getStringExtra("url"))), position)
            prepare()
            play()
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
