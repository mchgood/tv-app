package com.hometv.app.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.UdpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import com.hometv.app.source.StreamProtocol
import com.hometv.app.source.StreamProtocolDetector
import okhttp3.OkHttpClient

/**
 * 媒体源构建失败原因（严格脱敏，不包含完整 URL 或请求头凭据）。
 */
enum class MediaSourceFailureReason {
    INVALID_URL,
    UNSUPPORTED_PROTOCOL,
    MULTICAST_UNAVAILABLE,
    RTSP_INIT_FAILED,
}

/**
 * 媒体源受限/不可用异常：确保错误码与中文说明安全可上报且不泄露地址或凭据。
 */
class UnsupportedMediaSourceException(
    val reason: MediaSourceFailureReason,
    val safeCode: String,
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * 协议路由决策类型。
 */
enum class MediaSourceKind {
    HLS,
    PROGRESSIVE_HTTP,
    RTSP,
    UDP_MULTICAST,
    RTP_MULTICAST,
}

/**
 * 协议识别与媒体源路由决策快照（脱敏 toString）。
 */
data class MediaSourceRoute(
    val protocol: StreamProtocol,
    val kind: MediaSourceKind,
    val normalizedUrl: String,
    val sanitizedHeaders: Map<String, String>,
) {
    override fun toString(): String =
        "MediaSourceRoute(protocol=$protocol, kind=$kind, headerKeys=${sanitizedHeaders.keys})"
}

/**
 * 按播放请求构造 Media3 MediaSource 的扩展点（票据 07 完整实现多协议与请求头路由）。
 */
interface MediaSourceFactoryProvider {
    fun createMediaSource(request: PlaybackRequest): MediaSource
}

@OptIn(UnstableApi::class)
class DefaultMediaSourceFactoryProvider(
    @Suppress("unused") private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val defaultUserAgent: String = DEFAULT_USER_AGENT,
) : MediaSourceFactoryProvider {

    /**
     * 解析并校验播放请求对应的协议与目标 MediaSource 路由；非法或不受支持的地址立即抛出脱敏异常。
     */
    fun resolveRoute(request: PlaybackRequest): MediaSourceRoute {
        val parsedPipe = StreamProtocolDetector.parseUrlWithPipeHeaders(request.url)
        val mergedHeaders = StreamProtocolDetector.mergeHeaders(
            base = parsedPipe.headers,
            override = request.headers,
        )
        val normalizedUrl = StreamProtocolDetector.normalizeMulticastUrl(parsedPipe.url)
        val protocol = StreamProtocolDetector.detect(
            url = normalizedUrl,
            protocolHint = request.protocolHint,
        )

        if (protocol == StreamProtocol.UNSUPPORTED) {
            throw UnsupportedMediaSourceException(
                reason = MediaSourceFailureReason.INVALID_URL,
                safeCode = "UNSUPPORTED_STREAM_URL",
                message = "播放线路协议不受支持或地址无效，已隔离该条线路",
            )
        }

        val kind = when (protocol) {
            StreamProtocol.HLS -> MediaSourceKind.HLS
            StreamProtocol.HTTP,
            StreamProtocol.HTTPS,
            StreamProtocol.HTTP_FLV,
            StreamProtocol.MPEG_TS -> MediaSourceKind.PROGRESSIVE_HTTP
            StreamProtocol.RTSP -> MediaSourceKind.RTSP
            StreamProtocol.UDP_MULTICAST -> MediaSourceKind.UDP_MULTICAST
            StreamProtocol.RTP_MULTICAST -> MediaSourceKind.RTP_MULTICAST
            StreamProtocol.UNSUPPORTED -> throw IllegalStateException("不可达分支")
        }

        return MediaSourceRoute(
            protocol = protocol,
            kind = kind,
            normalizedUrl = normalizedUrl,
            sanitizedHeaders = mergedHeaders,
        )
    }

    /**
     * 构造按线路配置注入 User-Agent、Referer 及自定义头的 OkHttpDataSource.Factory。
     */
    fun createHttpDataSourceFactory(request: PlaybackRequest): DataSource.Factory {
        val route = resolveRoute(request)
        return buildOkHttpDataSourceFactory(route.sanitizedHeaders)
    }

    override fun createMediaSource(request: PlaybackRequest): MediaSource {
        val route = resolveRoute(request)
        val uri = Uri.parse(route.normalizedUrl)

        return when (route.kind) {
            MediaSourceKind.HLS -> {
                val dataSourceFactory = buildOkHttpDataSourceFactory(route.sanitizedHeaders)
                val mediaItem = MediaItem.Builder()
                    .setUri(uri)
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
                HlsMediaSource.Factory(dataSourceFactory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(mediaItem)
            }

            MediaSourceKind.PROGRESSIVE_HTTP -> {
                val dataSourceFactory = buildOkHttpDataSourceFactory(route.sanitizedHeaders)
                val extractorsFactory = DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(false)
                val mediaItem = MediaItem.fromUri(uri)
                ProgressiveMediaSource.Factory(dataSourceFactory, extractorsFactory)
                    .createMediaSource(mediaItem)
            }

            MediaSourceKind.RTSP -> {
                try {
                    val userAgent = route.sanitizedHeaders["User-Agent"] ?: defaultUserAgent
                    val rtspFactory = RtspMediaSource.Factory()
                        .setUserAgent(userAgent)
                        .setTimeoutMs(RTSP_TIMEOUT_MS)
                    rtspFactory.createMediaSource(MediaItem.fromUri(uri))
                } catch (ex: Throwable) {
                    throw UnsupportedMediaSourceException(
                        reason = MediaSourceFailureReason.RTSP_INIT_FAILED,
                        safeCode = "RTSP_SOURCE_INIT_FAILED",
                        message = "RTSP 播放源初始化受限，请检查家庭内网 RTSP 服务连通性",
                        cause = ex,
                    )
                }
            }

            MediaSourceKind.UDP_MULTICAST -> {
                val udpFactory = SafeUdpMulticastDataSource.Factory(
                    maxPacketSize = UdpDataSource.DEFAULT_MAX_PACKET_SIZE,
                    socketTimeoutMillis = MULTICAST_SOCKET_TIMEOUT_MS,
                )
                val extractorsFactory = DefaultExtractorsFactory()
                ProgressiveMediaSource.Factory(udpFactory, extractorsFactory)
                    .createMediaSource(MediaItem.fromUri(uri))
            }

            MediaSourceKind.RTP_MULTICAST -> {
                val rtpFactory = RtpMulticastDataSource.Factory(
                    maxPacketSize = UdpDataSource.DEFAULT_MAX_PACKET_SIZE,
                    socketTimeoutMillis = MULTICAST_SOCKET_TIMEOUT_MS,
                )
                val extractorsFactory = DefaultExtractorsFactory()
                ProgressiveMediaSource.Factory(rtpFactory, extractorsFactory)
                    .createMediaSource(MediaItem.fromUri(uri))
            }
        }
    }

    private fun buildOkHttpDataSourceFactory(headers: Map<String, String>): OkHttpDataSource.Factory {
        val factory = OkHttpDataSource.Factory(okHttpClient)
        val userAgent = headers["User-Agent"] ?: defaultUserAgent
        factory.setUserAgent(userAgent)

        val remainingHeaders = LinkedHashMap<String, String>()
        headers.forEach { (key, value) ->
            if (!key.equals("User-Agent", ignoreCase = true)) {
                remainingHeaders[key] = value
            }
        }
        if (remainingHeaders.isNotEmpty()) {
            factory.setDefaultRequestProperties(remainingHeaders)
        }
        return factory
    }

    companion object {
        const val DEFAULT_USER_AGENT = "HomeTV/1.0 (AndroidTV)"
        const val RTSP_TIMEOUT_MS = 8_000L
        const val MULTICAST_SOCKET_TIMEOUT_MS = 8_000
    }
}
