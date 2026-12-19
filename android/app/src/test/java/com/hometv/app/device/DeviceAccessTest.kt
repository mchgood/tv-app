package com.hometv.app.device

import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Config(sdk = [23])
class DeviceAccessTest {
    @Test fun offlineDeadlineAndDisable() = runTest {
        MockWebServer().use { server ->
            var now = 1000L
            val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("test", 0)
            fun device() = DeviceAccess(prefs, OkHttpClient(), server.url("/")) { now }
            fun success(end: Long) = MockResponse().setBody(
                """{"deviceId":"tv","expiresAt":$end,"config":{"schemaVersion":1,"revision":1,"defaultChannelId":"a","channels":[{"id":"a","number":1,"name":"测试","group":"直播","lines":[{"id":"l","url":"https://demo.invalid/a.m3u8"}]}]}}"""
            )
            server.enqueue(success(5000))
            server.enqueue(success(5000))
            val first = device()
            first.refresh()
            val register = server.takeRequest()
            assertEquals("/v1/devices", register.path)
            val config = server.takeRequest()
            assertEquals("/v1/config", config.path)
            assertEquals(register.getHeader("Authorization"), config.getHeader("Authorization"))
            assertFalse(register.body.readUtf8().contains(config.getHeader("Authorization")!!.removePrefix("Bearer ")))
            val restarted = device()
            val states = mutableListOf<Boolean>()
            val observer = launch { restarted.configs().collect { states.add(it != null) } }
            runCurrent()
            now = 4999
            server.enqueue(MockResponse().setResponseCode(503))
            restarted.refresh()
            assertEquals(1, restarted.currentConfig()!!.revision)
            now = 5000
            assertNull(restarted.currentConfig())
            kotlinx.coroutines.delay(4001)
            assertEquals(listOf(true, false), states)
            server.enqueue(success(8000))
            restarted.refresh()
            assertNotNull(restarted.currentConfig())
            runCurrent()
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"code":"DEVICE_DISABLED"}"""))
            assertTrue(restarted.refresh()!!.contains("禁用"))
            assertNull(device().currentConfig())
            runCurrent()
            assertEquals(listOf(true, false, true, false), states)
            observer.cancel()
        }
    }
}
