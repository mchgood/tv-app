package com.hometv.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.HomeTvApplication
import com.hometv.app.source.CompositeLiveSourceParser
import com.hometv.app.source.StreamProtocol
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 多协议 MediaSource 构造、OkHttp 请求头传递（MockWebServer 实测）与单条坏源隔离测试。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class MediaSourceFactoryProviderTest {

    private lateinit var server: MockWebServer
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var provider: DefaultMediaSourceFactoryProvider

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        okHttpClient = OkHttpClient()
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        provider = DefaultMediaSourceFactoryProvider(app, okHttpClient)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `按协议路由构建 HLS Progressive RTSP 与 UDP RTP 组播 MediaSource`() {
        val hlsSource = provider.createMediaSource(
            PlaybackRequest(1L, "ch1", "l1", "https://demo.invalid/live/ch1.m3u8"),
        )
        assertTrue("HLS 应使用 HlsMediaSource", hlsSource is HlsMediaSource)

        val flvSource = provider.createMediaSource(
            PlaybackRequest(2L, "ch2", "l1", "http://demo.invalid/live/ch2.flv"),
        )
        assertTrue("HTTP-FLV 应使用 ProgressiveMediaSource", flvSource is ProgressiveMediaSource)

        val tsSource = provider.createMediaSource(
            PlaybackRequest(3L, "ch3", "l1", "https://demo.invalid/live/ch3.ts"),
        )
        assertTrue("MPEG-TS 应使用 ProgressiveMediaSource", tsSource is ProgressiveMediaSource)

        val httpSource = provider.createMediaSource(
            PlaybackRequest(4L, "ch4", "l1", "http://demo.invalid/live/stream"),
        )
        assertTrue("HTTP 流应使用 ProgressiveMediaSource", httpSource is ProgressiveMediaSource)

        val httpsSource = provider.createMediaSource(
            PlaybackRequest(41L, "ch4b", "l1", "https://demo.invalid/live/stream"),
        )
        assertTrue("HTTPS 流应使用 ProgressiveMediaSource", httpsSource is ProgressiveMediaSource)

        val hintedHlsSource = provider.createMediaSource(
            PlaybackRequest(
                requestId = 42L,
                channelId = "ch4c",
                lineId = "l1",
                url = "https://demo.invalid/live/no-ext-stream",
                protocolHint = ProtocolHint.HLS,
            ),
        )
        assertTrue("显式 HLS 提示应使用 HlsMediaSource", hintedHlsSource is HlsMediaSource)

        val rtspSource = provider.createMediaSource(
            PlaybackRequest(
                requestId = 5L,
                channelId = "ch5",
                lineId = "l1",
                url = "rtsp://demo.invalid:554/live/ch5",
                headers = mapOf("User-Agent" to "HomeTV-RTSP/1.0"),
            ),
        )
        assertTrue("RTSP 应使用 RtspMediaSource", rtspSource is RtspMediaSource)

        val udpRoute = provider.resolveRoute(
            PlaybackRequest(6L, "ch6", "l1", "udp://@239.1.1.1:5000"),
        )
        assertEquals(StreamProtocol.UDP_MULTICAST, udpRoute.protocol)
        assertEquals("udp://239.1.1.1:5000", udpRoute.normalizedUrl)
        val udpSource = provider.createMediaSource(
            PlaybackRequest(6L, "ch6", "l1", "udp://@239.1.1.1:5000"),
        )
        assertTrue("UDP 组播应使用 ProgressiveMediaSource", udpSource is ProgressiveMediaSource)

        val rtpRoute = provider.resolveRoute(
            PlaybackRequest(7L, "ch7", "l1", "rtp://@239.1.1.2:5002"),
        )
        assertEquals(StreamProtocol.RTP_MULTICAST, rtpRoute.protocol)
        assertEquals("rtp://239.1.1.2:5002", rtpRoute.normalizedUrl)
        val rtpSource = provider.createMediaSource(
            PlaybackRequest(7L, "ch7", "l1", "rtp://@239.1.1.2:5002"),
        )
        assertTrue("RTP 组播应使用 ProgressiveMediaSource", rtpSource is ProgressiveMediaSource)
    }

    @Test
    fun `MockWebServer 实测 HTTP 请求头 User-Agent Referer 与自定义头精确透传`() {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                .setBody("#EXTM3U\n#EXT-X-VERSION:3\n"),
        )

        val streamUrl = server.url("/live/cctv1.m3u8").toString()
        val request = PlaybackRequest(
            requestId = 10L,
            channelId = "cctv1",
            lineId = "l1",
            url = streamUrl,
            headers = mapOf(
                "user-agent" to "HomeTV-TV/1.0 (Android 6.0)",
                "referer" to "https://demo.invalid/player",
                "X-HomeTV-Line" to "primary",
            ),
        )

        val dataSource = provider.createHttpDataSourceFactory(request).createDataSource()
        try {
            val bytesToRead = dataSource.open(DataSpec(Uri.parse(streamUrl)))
            assertTrue("期望读取到响应体", bytesToRead != 0L)
            val buffer = ByteArray(64)
            val read = dataSource.read(buffer, 0, buffer.size)
            assertTrue(read > 0)
            assertTrue(String(buffer, 0, read).startsWith("#EXTM3U"))
        } finally {
            dataSource.close()
        }

        val recorded = server.takeRequest()
        assertEquals("/live/cctv1.m3u8", recorded.path)
        assertEquals("HomeTV-TV/1.0 (Android 6.0)", recorded.getHeader("User-Agent"))
        assertEquals("https://demo.invalid/player", recorded.getHeader("Referer"))
        assertEquals("primary", recorded.getHeader("X-HomeTV-Line"))
    }

    @Test
    fun `多格式解析结果直连 MediaSourceFactoryProvider 并通过 MockWebServer 验证请求头传递`() {
        val m3uUrl = server.url("/live/from-m3u.flv").toString()
        val txtUrl = server.url("/live/from-txt.ts").toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody("FLV-MOCK"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("TS-MOCK"))

        val composite = CompositeLiveSourceParser()
        val m3uResult = composite.parse(
            """
            #EXTM3U
            #EXTINF:-1 group-title="央视",CCTV-1
            #EXTVLCOPT:http-user-agent=M3U-Agent/1.0
            $m3uUrl|Referer=https://demo.invalid/m3u-ref
            """.trimIndent(),
        )
        val txtResult = composite.parse(
            """
            卫视,#genre#
            本地卫视,$txtUrl|User-Agent=TXT-Agent/2.0&Referer=https://demo.invalid/txt-ref
            """.trimIndent(),
        )

        val m3uLine = m3uResult.channels.single().lines.single()
        val m3uReq = PlaybackRequest(11L, "c1", m3uLine.id, m3uLine.url, m3uLine.headers)
        assertTrue(provider.createMediaSource(m3uReq) is ProgressiveMediaSource)
        val ds1 = provider.createHttpDataSourceFactory(m3uReq).createDataSource()
        try {
            ds1.open(DataSpec(Uri.parse(m3uReq.url)))
        } finally {
            ds1.close()
        }
        val req1 = server.takeRequest()
        assertEquals("M3U-Agent/1.0", req1.getHeader("User-Agent"))
        assertEquals("https://demo.invalid/m3u-ref", req1.getHeader("Referer"))

        val txtLine = txtResult.channels.single().lines.single()
        val txtReq = PlaybackRequest(12L, "c2", txtLine.id, txtLine.url, txtLine.headers)
        assertTrue(provider.createMediaSource(txtReq) is ProgressiveMediaSource)
        val ds2 = provider.createHttpDataSourceFactory(txtReq).createDataSource()
        try {
            ds2.open(DataSpec(Uri.parse(txtReq.url)))
        } finally {
            ds2.close()
        }
        val req2 = server.takeRequest()
        assertEquals("TXT-Agent/2.0", req2.getHeader("User-Agent"))
        assertEquals("https://demo.invalid/txt-ref", req2.getHeader("Referer"))
    }

    @Test
    fun `单条坏源抛出脱敏异常且 ExoLivePlayer 隔离错误后不影响后续合法频道`() {
        val secretBadUrl = "file:///etc/secret-credential-path"
        try {
            provider.createMediaSource(
                PlaybackRequest(
                    requestId = 20L,
                    channelId = "bad",
                    lineId = "l1",
                    url = secretBadUrl,
                    headers = mapOf("Authorization" to "SecretToken123"),
                ),
            )
            fail("坏源应抛出 UnsupportedMediaSourceException")
        } catch (ex: UnsupportedMediaSourceException) {
            assertEquals("UNSUPPORTED_STREAM_URL", ex.safeCode)
            assertFalse("异常消息不应泄露地址", ex.message.orEmpty().contains("secret-credential-path"))
            assertFalse("异常消息不应泄露凭据", ex.message.orEmpty().contains("SecretToken123"))
        }

        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val player = ExoLivePlayer(app, provider)
        try {
            player.play(
                PlaybackRequest(
                    requestId = 21L,
                    channelId = "bad",
                    lineId = "l1",
                    url = secretBadUrl,
                ),
            )
            val err = player.events.value as? PlayerEvent.Error
            assertTrue("期望发出 Error 事件，实际：${player.events.value}", err != null)
            assertEquals(21L, err!!.requestId)
            assertEquals(PlayerErrorType.SOURCE, err.errorType)
            assertEquals("UNSUPPORTED_STREAM_URL", err.safeCode)

            // 坏源后立即切换合法频道，仍可正常进入 Loading 状态
            val validUrl = server.url("/live/ok.m3u8").toString()
            player.play(
                PlaybackRequest(
                    requestId = 22L,
                    channelId = "good",
                    lineId = "l1",
                    url = validUrl,
                ),
            )
            val afterGood = player.events.value
            assertFalse(
                "合法频道不应沿用坏源的 UNSUPPORTED_STREAM_URL 错误",
                afterGood is PlayerEvent.Error && afterGood.safeCode == "UNSUPPORTED_STREAM_URL",
            )
        } finally {
            player.release()
        }
    }
}
