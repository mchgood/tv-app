package com.hometv.app.update

import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class UpdateService(configUrl: String, client: OkHttpClient) {
    private val origin = configUrl.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty()
    }
    private val http = client.newBuilder().followRedirects(false).build()

    private fun fetch(path: String, seconds: Long): okhttp3.Response {
        val url = requireNotNull(origin?.resolve("/v1/updates/$path"))
        val call = http.newCall(Request.Builder().url(url).build())
        call.timeout().timeout(seconds, TimeUnit.SECONDS)
        return call.execute()
    }

    fun latest(): Release? = try {
        fetch("latest", 5).use {
            val body = requireNotNull(it.body)
            require(it.code == 200 && !body.source().request(16385))
            Json.decodeFromString<Release>(body.string())
        }
    } catch (_: Exception) {
        null
    }

    suspend fun download(release: Release, file: File) {
        fetch("${release.versionCode}.apk", 180).use {
            require(it.code == 200)
            val input = requireNotNull(it.body).byteStream()
            file.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var count = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buffer)
                    coroutineContext.ensureActive()
                    if (n < 0) break
                    count += n
                    require(count <= release.size)
                    output.write(buffer, 0, n)
                }
                require(count == release.size)
            }
        }
    }
}
