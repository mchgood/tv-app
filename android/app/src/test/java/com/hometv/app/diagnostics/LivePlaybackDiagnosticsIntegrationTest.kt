package com.hometv.app.diagnostics

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.playback.DefaultLivePlaybackCoordinator
import com.hometv.app.playback.InMemoryLineHistoryStore
import com.hometv.app.playback.LivePlaybackState
import com.hometv.app.player.FakeLivePlayer
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.player.PlayerEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
@OptIn(ExperimentalCoroutinesApi::class)
class LivePlaybackDiagnosticsIntegrationTest {

    private fun sampleChannel(): Channel = Channel(
        id = "cctv1",
        number = 1,
        name = "CCTV-1",
        group = "央视",
        lines = listOf(
            PlaybackLine(id = "l1", url = "https://secret.invalid/live/1.m3u8?token=secret1", priority = 1),
            PlaybackLine(id = "l2", url = "https://secret.invalid/live/2.m3u8?token=secret2", priority = 2),
        ),
    )

    @Test
    fun `默认未授权时首帧超时自动切线且零诊断请求`() = runTest {
        val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            MockWebServer().use { server ->
                val jobs = CopyOnWriteArrayList<Job>()
                val consentStore = InMemoryDiagnosticsConsentStore(initialEnabled = false)
                val reporter = DiagnosticsReporter(
                    consentStore = consentStore,
                    credentialsProvider = {
                        DiagnosticsCredentials(
                            endpointUrl = server.url("/v1/diagnostics"),
                            deviceId = "anon-tv-1",
                            bearerToken = "bearer-token-1234567890123456789012345678901",
                        )
                    },
                    contextProvider = {
                        DiagnosticContext(
                            deviceModel = "MiTV-3S",
                            androidVersion = "6.0.1",
                            appVersion = "0.1.0-p2",
                            configRevision = 7,
                            configRefreshedAtMs = 1700000000000L,
                        )
                    },
                    httpClient = OkHttpClient(),
                    scope = reportScope,
                    ioDispatcher = Dispatchers.IO,
                )

                val fakePlayer = FakeLivePlayer()
                var nowMs = 10_000L
                val coordinator = DefaultLivePlaybackCoordinator(
                    player = fakePlayer,
                    scope = this,
                    lineHistoryStore = InMemoryLineHistoryStore { nowMs },
                    clock = { nowMs },
                    onDiagnosticEvent = { event -> jobs += reporter.reportAsync(event) },
                )

                coordinator.playChannel(
                    sampleChannel(),
                    PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 30_000L),
                )
                runCurrent()

                // 首帧超时 -> 自动切换到 l2
                nowMs += 5_000L
                advanceTimeBy(5_000L)
                runCurrent()

                assertEquals("l2", fakePlayer.playedRequests.last().lineId)
                fakePlayer.emitPlayingForLatest()
                runCurrent()
                assertEquals(LivePlaybackState.Playing(sampleChannel(), "l2"), coordinator.playbackState.value)

                coordinator.release()
                jobs.forEach { it.join() }
                assertEquals("未授权时绝不能发出任何诊断请求", 0, server.requestCount)
            }
        } finally {
            reportScope.cancel()
        }
    }

    @Test
    fun `授权后首帧超时与解码异常均上报合规字段，且诊断服务故障不影响直播播放`() = runTest {
        val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            MockWebServer().use { server ->
                // 第 1 次上报正常 202，第 2 次上报服务端 500，第 3 次上报直接断连
                server.enqueue(MockResponse().setResponseCode(202).setBody("""{"accepted":true}"""))
                server.enqueue(MockResponse().setResponseCode(500).setBody("boom"))
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))

                val jobs = CopyOnWriteArrayList<Job>()
                val consentStore = InMemoryDiagnosticsConsentStore(initialEnabled = true)
                val reporter = DiagnosticsReporter(
                    consentStore = consentStore,
                    credentialsProvider = {
                        DiagnosticsCredentials(
                            endpointUrl = server.url("/v1/diagnostics"),
                            deviceId = "anon-tv-2",
                            bearerToken = "bearer-token-9999999999999999999999999999999",
                        )
                    },
                    contextProvider = {
                        DiagnosticContext(
                            deviceModel = "MiTV-3S",
                            androidVersion = "6.0.1",
                            appVersion = "0.1.0-p2",
                            configRevision = 7,
                            configRefreshedAtMs = 1700000000000L,
                        )
                    },
                    httpClient = OkHttpClient.Builder()
                        .connectTimeout(1, TimeUnit.SECONDS)
                        .readTimeout(1, TimeUnit.SECONDS)
                        .build(),
                    scope = reportScope,
                    ioDispatcher = Dispatchers.IO,
                )

                val fakePlayer = FakeLivePlayer()
                var nowMs = 20_000L
                val coordinator = DefaultLivePlaybackCoordinator(
                    player = fakePlayer,
                    scope = this,
                    lineHistoryStore = InMemoryLineHistoryStore { nowMs },
                    clock = { nowMs },
                    onDiagnosticEvent = { event -> jobs += reporter.reportAsync(event) },
                )

                // 1. 首帧超时切到 l2，正常起播
                coordinator.playChannel(
                    sampleChannel(),
                    PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 30_000L),
                )
                runCurrent()
                nowMs += 5_000L
                advanceTimeBy(5_000L)
                runCurrent()
                fakePlayer.emitPlayingForLatest()
                runCurrent()
                assertEquals(LivePlaybackState.Playing(sampleChannel(), "l2"), coordinator.playbackState.value)

                // 2. 模拟解码异常（含敏感 URL/token），即使此时诊断服务返回 500 + 断连也不得阻塞或崩溃
                fakePlayer.emitErrorForLatest(
                    errorType = PlayerErrorType.DECODER,
                    safeCode = "ERROR_CODE_DECODER_INIT_FAILED https://secret.invalid/live/2.m3u8?token=secret2",
                )
                runCurrent()

                // 即使诊断服务 500 + 断连，重新切台仍可正常直播
                coordinator.playChannel(sampleChannel())
                runCurrent()
                fakePlayer.emitPlayingForLatest()
                runCurrent()
                assertTrue(coordinator.playbackState.value is LivePlaybackState.Playing)

                coordinator.release()
                jobs.forEach { it.join() }

                // 收集全部已送达请求（并发异步到达顺序以 failureReason 区分，解码异常后还可能伴随全线路失败事件）
                assertTrue(jobs.size >= 2)
                val bodies = buildList {
                    repeat(jobs.size) {
                        val req = server.takeRequest(2, TimeUnit.SECONDS)
                        assertNotNull(req)
                        add(req!!.body.readUtf8())
                    }
                }
                val byReason = bodies.associateBy { JSONObject(it).getString("failureReason") }

                val firstBody = requireNotNull(byReason["FIRST_FRAME_TIMEOUT"])
                val firstJson = JSONObject(firstBody)
                assertEquals("anon-tv-2", firstJson.getString("deviceId"))
                assertEquals("l1", firstJson.getString("lineId"))
                assertEquals(5000L, firstJson.getLong("firstFrameMs"))
                assertEquals(7, firstJson.getInt("configRevision"))
                assertEquals(1700000000000L, firstJson.getLong("configRefreshedAtMs"))
                assertFalse(firstBody.contains("secret.invalid"))
                assertFalse(firstBody.contains("secret1"))

                val secondBody = requireNotNull(byReason["DECODER_ERROR"])
                val secondJson = JSONObject(secondBody)
                assertTrue(secondJson.getString("decoderError").contains("ERROR_CODE_DECODER_INIT_FAILED"))
                assertFalse(secondBody.contains("secret.invalid"))
                assertFalse(secondBody.contains("secret2"))
            }
        } finally {
            reportScope.cancel()
        }
    }

    @Test
    fun `授权后持续卡顿换线与全线路失败均上报对应失败原因与卡顿次数`() = runTest {
        val reportScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            MockWebServer().use { server ->
                repeat(3) {
                    server.enqueue(MockResponse().setResponseCode(202).setBody("""{"accepted":true}"""))
                }
                val jobs = CopyOnWriteArrayList<Job>()
                val reporter = DiagnosticsReporter(
                    consentStore = InMemoryDiagnosticsConsentStore(initialEnabled = true),
                    credentialsProvider = {
                        DiagnosticsCredentials(
                            endpointUrl = server.url("/v1/diagnostics"),
                            deviceId = "anon-tv-3",
                            bearerToken = "bearer-token-3333333333333333333333333333333",
                        )
                    },
                    contextProvider = {
                        DiagnosticContext(
                            deviceModel = "MiTV-4A",
                            androidVersion = "6.0.1",
                            appVersion = "0.1.0-p2",
                            configRevision = 8,
                            configRefreshedAtMs = 1700000000000L,
                        )
                    },
                    httpClient = OkHttpClient(),
                    scope = reportScope,
                    ioDispatcher = Dispatchers.IO,
                )

                val fakePlayer = FakeLivePlayer()
                var nowMs = 30_000L
                val coordinator = DefaultLivePlaybackCoordinator(
                    player = fakePlayer,
                    scope = this,
                    lineHistoryStore = InMemoryLineHistoryStore { nowMs },
                    clock = { nowMs },
                    onDiagnosticEvent = { event -> jobs += reporter.reportAsync(event) },
                )

                coordinator.playChannel(
                    sampleChannel(),
                    PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 30_000L),
                )
                runCurrent()

                // l1 在 1200ms 正常出首帧，随后持续卡顿超过 8000ms 触发 STALL_SWITCH 换到 l2
                nowMs += 1_200L
                fakePlayer.emitPlayingForLatest()
                runCurrent()
                fakePlayer.emit(PlayerEvent.Buffering(fakePlayer.playedRequests.last().requestId))
                runCurrent()
                nowMs += 8_000L
                advanceTimeBy(8_000L)
                runCurrent()

                // l2 也超时导致全线路失败
                assertEquals("l2", fakePlayer.playedRequests.last().lineId)
                nowMs += 5_000L
                advanceTimeBy(5_000L)
                runCurrent()
                assertTrue(coordinator.playbackState.value is LivePlaybackState.AllLinesFailed)

                coordinator.release()
                jobs.forEach { it.join() }

                val byReason = buildList {
                    repeat(3) {
                        add(JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()))
                    }
                }.associateBy { it.getString("failureReason") }

                val stallJson = requireNotNull(byReason["STALL_SWITCH"])
                assertEquals("l1", stallJson.getString("lineId"))
                assertEquals(1200L, stallJson.getLong("firstFrameMs"))
                assertEquals(1, stallJson.getInt("stallCount"))

                val timeoutJson = requireNotNull(byReason["FIRST_FRAME_TIMEOUT"])
                assertEquals("l2", timeoutJson.getString("lineId"))

                val allFailedJson = requireNotNull(byReason["ALL_LINES_FAILED"])
                assertEquals("l2", allFailedJson.getString("lineId"))
                assertEquals(1, allFailedJson.getInt("stallCount"))
            }
        } finally {
            reportScope.cancel()
        }
    }
}
