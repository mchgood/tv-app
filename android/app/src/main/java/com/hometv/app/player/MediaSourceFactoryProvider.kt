package com.hometv.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import okhttp3.OkHttpClient

/**
 * 按播放请求构造 Media3 MediaSource 的扩展点（供票据 07 扩展 HLS/FLV/TS/RTSP/UDP-RTP 与请求头）。
 */
interface MediaSourceFactoryProvider {
    fun createMediaSource(request: PlaybackRequest): MediaSource
}

@OptIn(UnstableApi::class)
class DefaultMediaSourceFactoryProvider(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
) : MediaSourceFactoryProvider {

    override fun createMediaSource(request: PlaybackRequest): MediaSource {
        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
        if (request.headers.isNotEmpty()) {
            dataSourceFactory.setDefaultRequestProperties(request.headers)
        }
        val mediaItem = MediaItem.fromUri(Uri.parse(request.url))
        return DefaultMediaSourceFactory(context)
            .setDataSourceFactory(dataSourceFactory)
            .createMediaSource(mediaItem)
    }
}
