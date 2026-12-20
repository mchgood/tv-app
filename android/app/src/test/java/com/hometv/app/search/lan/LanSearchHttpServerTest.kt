package com.hometv.app.search.lan

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * 局域网地址探测与轻量本地 HTTP 扫码搜索服务端测试（票据 #26 / Q12 / Q46 / A08）。
 */
class LanSearchHttpServerTest {

    private val client = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .build()

    @Test
    fun `局域网地址探测优先常见私有局域网网卡并过滤回环与链路本地地址`() {
        val chosen = LanAddressResolver.selectBestIpv4(
            listOf(
                LanAddressCandidate("lo", "127.0.0.1", isUp = true, isLoopback = true, isVirtual = false),
                LanAddressCandidate("wlan0", "169.254.12.34", isUp = true, isLoopback = false, isVirtual = false),
                LanAddressCandidate("tun0", "10.8.0.2", isUp = true, isLoopback = false, isVirtual = false),
                LanAddressCandidate("eth0", "192.168.1.88", isUp = true, isLoopback = false, isVirtual = false),
                LanAddressCandidate("docker0", "172.17.0.1", isUp = true, isLoopback = false, isVirtual = false),
            ),
        )
        assertEquals("192.168.1.88", chosen)

        val fallback10 = LanAddressResolver.selectBestIpv4(
            listOf(
                LanAddressCandidate("wlan0", "10.0.0.15", isUp = true, isLoopback = false, isVirtual = false),
                LanAddressCandidate("eth0", "172.16.3.9", isUp = true, isLoopback = false, isVirtual = false),
            ),
        )
        assertEquals("10.0.0.15", fallback10)

        val none = LanAddressResolver.selectBestIpv4(
            listOf(
                LanAddressCandidate("lo", "127.0.0.1", isUp = true, isLoopback = true, isVirtual = false),
                LanAddressCandidate("wlan0", "192.168.1.2", isUp = false, isLoopback = false, isVirtual = false),
                LanAddressCandidate("wlan0", "169.254.1.1", isUp = true, isLoopback = false, isVirtual = false),
            ),
        )
        assertNull(none)
    }

    @Test
    fun `有效会话 GET 返回手机中文输入页且 POST 支持 JSON 与表单并返回 204`() {
        val nowMs = 1_000_000L
        val manager = PhoneSearchSessionManager(clockMs = { nowMs }, ttlMs = 300_000L)
        val received = CopyOnWriteArrayList<String>()
        val server = LanSearchHttpServer(
            sessionManager = manager,
            onKeywordSubmitted = { received.add(it) },
            bindHost = "127.0.0.1",
            addressProvider = LanAddressProvider { "127.0.0.1" },
        )

        val started = server.start() as LanSearchStartResult.Started
        try {
            assertTrue(started.port > 0)
            assertEquals("http://127.0.0.1:${started.port}/search/${started.session.id}", started.url)

            // 1. GET /search/{session} 返回自适应手机中文页面
            client.newCall(Request.Builder().url(started.url).get().build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertTrue(resp.header("Content-Type").orEmpty().contains("text/html"))
                assertTrue(resp.header("Cache-Control").orEmpty().contains("no-store"))
                val html = resp.body?.string().orEmpty()
                assertTrue("页面应包含中文标题", html.contains("手机扫码搜索"))
                assertTrue("页面应包含发送按钮", html.contains("发送到电视"))
                assertTrue("页面应设置手机视口", html.contains("viewport"))
                assertTrue("页面应提交到当前会话路径", html.contains("/search/${started.session.id}"))
            }

            // 2. POST JSON 提交「甄嬛传」返回 204 并回调电视
            val jsonReq = Request.Builder()
                .url(started.url)
                .post("""{"keyword":"甄嬛传"}""".toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(jsonReq).execute().use { resp ->
                assertEquals(204, resp.code)
                assertEquals("", resp.body?.string().orEmpty())
            }

            // 3. POST 表单提交「西游记」返回 204 并回调电视
            val formReq = Request.Builder()
                .url(started.url)
                .post("keyword=%E8%A5%BF%E6%B8%B8%E8%AE%B0".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()
            client.newCall(formReq).execute().use { resp ->
                assertEquals(204, resp.code)
            }

            assertEquals(listOf("甄嬛传", "西游记"), received)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `超时过期、会话注销及切换新会话后旧会话一律返回 410 且不触发电视回调`() {
        var nowMs = 2_000_000L
        val manager = PhoneSearchSessionManager(clockMs = { nowMs }, ttlMs = 60_000L)
        val received = CopyOnWriteArrayList<String>()
        val server = LanSearchHttpServer(
            sessionManager = manager,
            onKeywordSubmitted = { received.add(it) },
            bindHost = "127.0.0.1",
            addressProvider = LanAddressProvider { "127.0.0.1" },
        )

        val started = server.start() as LanSearchStartResult.Started
        try {
            val firstUrl = started.url

            // 1. 超过有效期后 GET 与 POST 均返回 410，且不触发回调
            nowMs += 60_000L
            client.newCall(Request.Builder().url(firstUrl).get().build()).execute().use { resp ->
                assertEquals(410, resp.code)
                assertTrue(resp.body?.string().orEmpty().contains("已过期"))
            }
            val expiredPost = Request.Builder()
                .url(firstUrl)
                .post("""{"keyword":"甄嬛传"}""".toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(expiredPost).execute().use { resp ->
                assertEquals(410, resp.code)
            }
            assertTrue("过期会话绝不能触发电视回调", received.isEmpty())

            // 2. 开启新会话后，旧会话仍返回 410，新会话正常返回 204
            val secondSession = manager.openSession()
            val secondUrl = "http://127.0.0.1:${started.port}/search/${secondSession.id}"
            client.newCall(expiredPost).execute().use { resp ->
                assertEquals(410, resp.code)
            }
            val validPost = Request.Builder()
                .url(secondUrl)
                .post("""{"keyword":"甄嬛传"}""".toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(validPost).execute().use { resp ->
                assertEquals(204, resp.code)
            }
            assertEquals(listOf("甄嬛传"), received)

            // 3. 主动注销会话后，旧会话立刻返回 410
            manager.closeSession()
            client.newCall(validPost).execute().use { resp ->
                assertEquals(410, resp.code)
            }
            assertEquals(listOf("甄嬛传"), received)
        } finally {
            server.stop()
        }

        // 4. 停止服务后端口释放，无法再连接
        assertNull(manager.activeSession())
        try {
            client.newCall(Request.Builder().url(started.url).get().build()).execute().use {
                fail("服务停止后不应继续响应连接")
            }
        } catch (_: IOException) {
            // 预期连接被拒绝
        }
    }

    @Test
    fun `空关键词返回 400、超大请求体返回 413、未知路径返回 404 且非法方法返回 405`() {
        val manager = PhoneSearchSessionManager(clockMs = { 1_000L }, ttlMs = 300_000L)
        val received = CopyOnWriteArrayList<String>()
        val server = LanSearchHttpServer(
            sessionManager = manager,
            onKeywordSubmitted = { received.add(it) },
            bindHost = "127.0.0.1",
            addressProvider = LanAddressProvider { "127.0.0.1" },
            maxBodyBytes = 256,
        )

        val started = server.start() as LanSearchStartResult.Started
        try {
            val base = "http://127.0.0.1:${started.port}"

            // 空关键词 -> 400
            client.newCall(
                Request.Builder()
                    .url(started.url)
                    .post("""{"keyword":"   "}""".toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build(),
            ).execute().use { assertEquals(400, it.code) }

            // 超过 64 字符关键词 -> 400
            val tooLongKeyword = "剧".repeat(65)
            client.newCall(
                Request.Builder()
                    .url(started.url)
                    .post("""{"keyword":"$tooLongKeyword"}""".toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build(),
            ).execute().use { assertEquals(400, it.code) }

            // 超过 maxBodyBytes 的恶意大包 -> 413
            val giantBody = """{"keyword":"${"a".repeat(512)}"}"""
            client.newCall(
                Request.Builder()
                    .url(started.url)
                    .post(giantBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build(),
            ).execute().use { assertEquals(413, it.code) }

            // 未知路径 -> 404
            client.newCall(Request.Builder().url("$base/").get().build()).execute().use {
                assertEquals(404, it.code)
            }
            client.newCall(Request.Builder().url("$base/search").get().build()).execute().use {
                assertEquals(404, it.code)
            }
            client.newCall(Request.Builder().url("$base/search/a/b").get().build()).execute().use {
                assertEquals(404, it.code)
            }

            // 不允许的方法 -> 405
            client.newCall(
                Request.Builder()
                    .url(started.url)
                    .delete()
                    .build(),
            ).execute().use { assertEquals(405, it.code) }

            assertTrue(received.isEmpty())

            // 防护拒绝后服务依然健康，正常请求仍可返回 204
            client.newCall(
                Request.Builder()
                    .url(started.url)
                    .post("""{"keyword":"庆余年"}""".toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build(),
            ).execute().use { assertEquals(204, it.code) }
            assertEquals(listOf("庆余年"), received)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `无局域网地址或端口绑定失败时安全降级返回中文提示且不崩溃`() {
        val manager = PhoneSearchSessionManager()
        val offlineServer = LanSearchHttpServer(
            sessionManager = manager,
            onKeywordSubmitted = {},
            addressProvider = LanAddressProvider { null },
        )
        val offlineResult = offlineServer.start()
        assertTrue(offlineResult is LanSearchStartResult.LanUnavailable)
        assertTrue((offlineResult as LanSearchStartResult.LanUnavailable).message.contains("局域网不可用"))
        assertFalse(offlineServer.isRunning)
        offlineServer.stop()

        // 占用端口模拟绑定失败
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { occupied ->
            val conflictServer = LanSearchHttpServer(
                sessionManager = manager,
                onKeywordSubmitted = {},
                bindHost = "127.0.0.1",
                port = occupied.localPort,
                addressProvider = LanAddressProvider { "127.0.0.1" },
            )
            val failed = conflictServer.start()
            assertTrue(failed is LanSearchStartResult.BindFailed)
            assertTrue((failed as LanSearchStartResult.BindFailed).message.contains("遥控器"))
            assertFalse(conflictServer.isRunning)
            conflictServer.stop()
        }
    }
}
