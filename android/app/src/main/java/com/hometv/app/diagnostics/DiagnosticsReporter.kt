package com.hometv.app.diagnostics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 播放诊断异步上报接口，确保调用方与具体网络实现解耦。
 */
interface PlaybackDiagnosticsReporter {
    fun reportAsync(event: RawPlaybackDiagnosticEvent): Job
}

/**
 * 远程故障诊断上报器：
 * 1. 未获设备端明确授权时绝不发起任何网络请求；
 * 2. 仅通过 [DiagnosticsSanitizer] 发送白名单脱敏字段；
 * 3. 网络不可达、超时或服务端 5xx 时静默吞掉异常，绝不阻塞或打断正常直播。
 */
class DiagnosticsReporter(
    private val consentStore: DiagnosticsConsentStore,
    private val credentialsProvider: () -> DiagnosticsCredentials?,
    private val contextProvider: () -> DiagnosticContext,
    httpClient: OkHttpClient,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PlaybackDiagnosticsReporter {

    private val client: OkHttpClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .cache(null)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    override fun reportAsync(event: RawPlaybackDiagnosticEvent): Job =
        scope.launch(ioDispatcher) {
            reportNow(event)
        }

    /**
     * 同步挂起上报（供单元测试验证请求体与错误静默处理）；绝不向上抛出异常。
     */
    suspend fun reportNow(event: RawPlaybackDiagnosticEvent): Boolean {
        return runCatching {
            if (!consentStore.isConsentEnabled()) return@runCatching false
            val credentials = credentialsProvider() ?: return@runCatching false
            val baseContext = contextProvider()
            val payload = DiagnosticsSanitizer.sanitize(
                raw = event,
                context = baseContext.copy(deviceId = credentials.deviceId),
            )
            val bodyJson = DiagnosticsSanitizer.toJsonString(payload)
            val request = Request.Builder()
                .url(credentials.endpointUrl)
                .header("Authorization", "Bearer ${credentials.bearerToken}")
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).execute().use { response ->
                response.isSuccessful
            }
        }.getOrDefault(false)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
