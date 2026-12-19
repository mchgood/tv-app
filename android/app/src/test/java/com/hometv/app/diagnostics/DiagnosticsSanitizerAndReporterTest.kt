package com.hometv.app.diagnostics

import com.hometv.app.device.DeviceAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class DiagnosticsSanitizerAndReporterTest {

    private val allowedKeys = setOf(
        "deviceId",
        "deviceModel",
        "androidVersion",
        "appVersion",
        "configRevision",
        "configRefreshedAtMs",
        "failureReason",
        "lineId",
        "decoderError",
        "firstFrameMs",
        "stallCount",
        "occurredAtMs",
    )

    @Test
    fun `未授权时不发出任何网络请求`() = runTest {
        MockWebServer().use { server ->
            val consentStore = InMemoryDiagnosticsConsentStore(initialEnabled = false)
            val reporter = DiagnosticsReporter(
                consentStore = consentStore,
                credentialsProvider = {
                    DiagnosticsCredentials(
                        endpointUrl = server.url("/v1/diagnostics"),
                        deviceId = "anon-device-001",
                        bearerToken = "test-bearer-token-value-12345678901234567890",
                    )
                },
                contextProvider = { sampleContext() },
                httpClient = OkHttpClient(),
                scope = this,
                ioDispatcher = Dispatchers.IO,
            )

            val reported = reporter.reportNow(
                RawPlaybackDiagnosticEvent(
                    failureReason = DiagnosticFailureReason.FIRST_FRAME_TIMEOUT,
                    lineId = "cctv1-1",
                    firstFrameMs = 5000L,
                    stallCount = 0,
                    occurredAtMs = 1700000010000L,
                ),
            )

            assertFalse(reported)
            assertEquals("未授权时必须 0 请求", 0, server.requestCount)
        }
    }

    @Test
    fun `授权后仅上报白名单字段并对错误文本中的播放地址与凭据彻底脱敏`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"accepted":true}"""))
            val consentStore = InMemoryDiagnosticsConsentStore(initialEnabled = true)
            val bearer = "secret-device-token-value-12345678901234567"
            val reporter = DiagnosticsReporter(
                consentStore = consentStore,
                credentialsProvider = {
                    DiagnosticsCredentials(
                        endpointUrl = server.url("/v1/diagnostics"),
                        deviceId = "anon-device-002",
                        bearerToken = bearer,
                    )
                },
                contextProvider = {
                    DiagnosticContext(
                        deviceModel = "MiTV-MSSP2 https://internal.local/device?pin=4321",
                        androidVersion = "6.0.1",
                        appVersion = "0.1.0-p2",
                        configRevision = 9,
                        configRefreshedAtMs = 1700000000000L,
                    )
                },
                httpClient = OkHttpClient(),
                scope = this,
                ioDispatcher = Dispatchers.IO,
            )

            val reported = reporter.reportNow(
                RawPlaybackDiagnosticEvent(
                    failureReason = DiagnosticFailureReason.DECODER_ERROR,
                    lineId = "line-a rtsp://user:pass@10.0.0.8/live?token=abc",
                    decoderError = "ERROR_CODE_DECODER_INIT_FAILED " +
                        "https://secret.example.org/stream.m3u8?access_token=topsecret " +
                        "udp://239.0.0.1:5000 Authorization: Bearer leak999 password=mypwd",
                    firstFrameMs = 1234L,
                    stallCount = 2,
                    occurredAtMs = 1700000099000L,
                ),
            )

            assertTrue(reported)
            assertEquals(1, server.requestCount)
            val recorded = server.takeRequest(2, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("POST", recorded!!.method)
            assertEquals("/v1/diagnostics", recorded.path)
            assertEquals("Bearer $bearer", recorded.getHeader("Authorization"))

            val rawBody = recorded.body.readUtf8()
            val json = JSONObject(rawBody)
            val actualKeys = buildSet {
                val keys = json.keys()
                while (keys.hasNext()) add(keys.next())
            }
            assertTrue("上报字段必须全部位于白名单内: $actualKeys", allowedKeys.containsAll(actualKeys))
            assertEquals("anon-device-002", json.getString("deviceId"))
            assertEquals("DECODER_ERROR", json.getString("failureReason"))
            assertEquals(9, json.getInt("configRevision"))
            assertEquals(1700000000000L, json.getLong("configRefreshedAtMs"))
            assertEquals(1234L, json.getLong("firstFrameMs"))
            assertEquals(2, json.getInt("stallCount"))
            assertEquals(1700000099000L, json.getLong("occurredAtMs"))
            assertTrue(json.getString("decoderError").contains("ERROR_CODE_DECODER_INIT_FAILED"))

            for (forbidden in listOf(
                "https://",
                "http://",
                "rtsp://",
                "udp://",
                "secret.example.org",
                "internal.local",
                "topsecret",
                "leak999",
                "mypwd",
                "4321",
                "user:pass",
                "token=abc",
                bearer,
                "watchHistory",
                "searchHistory",
                "channelName",
            )) {
                assertFalse("请求体不得包含敏感内容 $forbidden: $rawBody", rawBody.contains(forbidden))
            }
        }
    }

    @Test
    fun `诊断服务 500 或断连超时时静默失败不抛异常`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            val endpoint = server.url("/v1/diagnostics")

            val reporter = DiagnosticsReporter(
                consentStore = InMemoryDiagnosticsConsentStore(initialEnabled = true),
                credentialsProvider = {
                    DiagnosticsCredentials(
                        endpointUrl = endpoint,
                        deviceId = "anon-device-003",
                        bearerToken = "test-token-123456789012345678901234567890123",
                    )
                },
                contextProvider = { sampleContext() },
                httpClient = OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(1, TimeUnit.SECONDS)
                    .build(),
                scope = this,
                ioDispatcher = Dispatchers.IO,
            )

            val event = RawPlaybackDiagnosticEvent(
                failureReason = DiagnosticFailureReason.ALL_LINES_FAILED,
                lineId = "cctv1-1",
                occurredAtMs = 1700000020000L,
            )

            assertFalse("500 响应应静默返回 false", reporter.reportNow(event))
            assertFalse("网络断连应静默返回 false", reporter.reportNow(event))
            server.shutdown()
            assertFalse("服务不可达应静默返回 false", reporter.reportNow(event))
        }
    }

    @Test
    fun `DeviceAccess 仅在成功登记后提供诊断凭据与匿名编号`() {
        MockWebServer().use { server ->
            val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("diag_device_test", 0)
            prefs.edit().clear().commit()
            val access = DeviceAccess(prefs, OkHttpClient(), server.url("/"))

            assertNull("未登记前不应提供诊断凭据", access.diagnosticsCredentials())

            val configJson =
                """{"deviceId":"dev-uuid-12345678","expiresAt":9999999999999,"config":{"schemaVersion":1,"revision":1,"defaultChannelId":"a","channels":[{"id":"a","number":1,"name":"测试","group":"直播","lines":[{"id":"l1","url":"https://demo.invalid/a.m3u8"}]}]}}"""
            server.enqueue(MockResponse().setBody(configJson))
            server.enqueue(MockResponse().setBody(configJson))
            assertNull(access.refresh())

            val creds = access.diagnosticsCredentials()
            assertNotNull(creds)
            assertEquals("dev-uuid-12345678", creds!!.deviceId)
            assertEquals("/v1/diagnostics", creds.endpointUrl.encodedPath)
            assertTrue(creds.bearerToken.isNotBlank())
        }
    }

    private fun sampleContext(): DiagnosticContext = DiagnosticContext(
        deviceModel = "MiTV-Test",
        androidVersion = "6.0",
        appVersion = "0.1.0-p2",
        configRevision = 4,
        configRefreshedAtMs = 1700000000000L,
    )
}
