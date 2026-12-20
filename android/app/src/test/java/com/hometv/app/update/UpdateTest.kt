package com.hometv.app.update

import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class UpdateTest {
    private val release = Release(2, "新版", "换台优化", "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", 3)

    @Test fun updateOnlyAtSafeBoundary() {
        assertEquals(Prompt.NONE, release.prompt(2, Surface.SETTINGS))
        for (mode in listOf("silent", "recommended", "required")) {
            assertEquals(Prompt.NONE, release.copy(mode = mode).prompt(1, Surface.LIVE))
        }
        assertEquals(Prompt.NONE, release.copy(mode = "silent").prompt(1, Surface.MENU))
        assertEquals(Prompt.OPTIONAL, release.copy(mode = "silent").prompt(1, Surface.SETTINGS))
        assertEquals(Prompt.OPTIONAL, release.prompt(1, Surface.MENU))
        assertEquals(Prompt.REQUIRED, release.copy(mode = "required").prompt(1, Surface.MENU))
    }

    @Test fun installOnlyMatchingPackageWithTrustedSignersAndIntactBytes() {
        val current = Identity("tv", 1, setOf("trusted"))
        val next = current.copy(version = 2)
        fun accepts(candidate: Identity, bytes: String = "abc") =
            release.accepts(bytes.byteInputStream(), current, candidate)
        assertTrue(accepts(next))
        assertFalse(accepts(next, "abd"))
        assertFalse(accepts(next, "ab"))
        assertFalse(accepts(next.copy(name = "other")))
        assertFalse(accepts(next.copy(signers = setOf("other"))))
        assertFalse(accepts(next.copy(signers = emptySet())))
        assertFalse(accepts(next.copy(version = 3)))
        assertFalse(accepts(current))
    }

    @Test fun independentCheckRejectsInsecureOriginsAndHandlesOffline() {
        var status = 503
        val client = okhttp3.OkHttpClient.Builder().addInterceptor {
            val request = it.request()
            assertEquals("https://example.org/v1/updates/latest", request.url.toString())
            okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(status).message("测试")
                .body(kotlinx.serialization.json.Json.encodeToString(Release.serializer(), release).toResponseBody())
                .build()
        }.build()
        val service = UpdateService("https://example.org/config.json", client)
        assertNull(service.latest())
        status = 200
        assertNull(UpdateService("http://example.org/config.json", client).latest())
        assertEquals(release, service.latest())
    }

    @Test fun cancelledDownloadDoesNotWritePackage() = kotlinx.coroutines.runBlocking {
        val file = java.io.File.createTempFile("test", ".apk")
        try {
            val task = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                val current = coroutineContext.job
                val client = okhttp3.OkHttpClient.Builder().addInterceptor {
                    assertEquals("/v1/updates/2.apk", it.request().url.encodedPath)
                    current.cancel()
                    okhttp3.Response.Builder().request(it.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200).message("测试").body("abc".toResponseBody()).build()
                }.build()
                UpdateService("https://example.org/config.json", client).download(release, file)
            }
            task.join()
            assertTrue(task.isCancelled)
            assertEquals(0L, file.length())
        } finally {
            file.delete()
        }
    }
}
