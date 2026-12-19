package com.hometv.app.device

import android.content.SharedPreferences
import android.util.Base64
import com.hometv.app.config.ConfigValidationResult
import com.hometv.app.config.OkHttpRemoteConfigFetcher
import com.hometv.app.config.RemoteConfigValidator
import com.hometv.app.diagnostics.DiagnosticsCredentials
import com.hometv.app.model.RemoteConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformLatest
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID

/** 仅供受限服务读取，公开直播始终使用自己的配置仓库。 */
class DeviceAccess(
    private val prefs: SharedPreferences,
    client: OkHttpClient,
    private val origin: HttpUrl,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val http = client.newBuilder().followRedirects(false).cache(null).build()

    private val changes = MutableStateFlow(0L)

    fun deviceLabel(): String? = prefs.getString("deviceId", null)?.takeLast(8)

    /** 提供同源 HTTPS 诊断上报所需的匿名设备编号与凭据，未登记时返回 null。 */
    fun diagnosticsCredentials(): DiagnosticsCredentials? {
        if (!origin.isHttps && origin.host !in setOf("localhost", "127.0.0.1")) return null
        val deviceId = prefs.getString("deviceId", null)?.takeIf { it.isNotBlank() } ?: return null
        val token = prefs.getString("key", null)?.takeIf { it.isNotBlank() } ?: return null
        val endpoint = origin.resolve("/v1/diagnostics") ?: return null
        return DiagnosticsCredentials(
            endpointUrl = endpoint,
            deviceId = deviceId,
            bearerToken = token,
        )
    }

    /** 受限会话以 collectLatest 消费，禁用或到期时取消上一会话。 */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun configs(): Flow<RemoteConfig?> = changes.transformLatest {
        val config = currentConfig()
        emit(config)
        if (config != null) {
            delay((prefs.getLong("expiresAt", 0) - now()).coerceAtLeast(0))
            emit(null)
        }
    }

    private fun decode(raw: String): RemoteConfig? = runCatching {
        OkHttpRemoteConfigFetcher.DefaultConfigJson.decodeFromString(RemoteConfig.serializer(), raw)
            .takeIf { RemoteConfigValidator().validate(it) == ConfigValidationResult.Valid }
    }.getOrNull()

    fun family(): com.hometv.app.model.FamilyRules {
        val saved = prefs.getString("family", null)
            ?: return prefs.getString("config", null)?.let(::decode)?.family ?: com.hometv.app.model.FamilyRules()
        return kotlinx.serialization.json.Json.decodeFromString(com.hometv.app.model.FamilyRules.serializer(), saved)
    }

    fun verifySettings(pin: String): Boolean = runCatching {
        if (!origin.isHttps && origin.host !in setOf("localhost", "127.0.0.1")) return false
        val key = prefs.getString("key", null) ?: return false
        val request = Request.Builder().url(requireNotNull(origin.resolve("/v1/devices/settings")))
            .header("Authorization", "Bearer $key")
            .post(JSONObject().put("currentPin", pin).toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use { it.code == 200 && JSONObject(it.body!!.string()).getBoolean("allowed") }
    }.getOrDefault(false)

    fun currentConfig(): RemoteConfig? {
        val snapshot = prefs.all
        if (now() >= (snapshot["expiresAt"] as? Long ?: 0L)) return null
        return decode(snapshot["config"] as? String ?: return null)
    }

    /** 在后台线程串行刷新。首次请求前落盘，响应丢失后仍能证明是同一次安装。 */
    @Synchronized
    fun refresh(): String? {
        if (!origin.isHttps && origin.host !in setOf("localhost", "127.0.0.1")) return null
        return try {
            if (!prefs.contains("key")) {
                val bytes = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val key = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                if (!prefs.edit().putString("key", key)
                        .putString("installation", UUID.randomUUID().toString()).commit()) return null
            }
            if (!prefs.contains("deviceId")) {
                val body = JSONObject().put("installationId", prefs.getString("installation", null))
                val error = exchange("/v1/devices", body)
                if (error != null) return error
            }
            exchange("/v1/config", null)
        } catch (_: Exception) {
            // 网络故障和无效响应均不得刷新旧期限，也不显示含地址的异常。
            null
        }
    }

    private fun exchange(path: String, body: JSONObject?): String? {
        val request = Request.Builder().url(requireNotNull(origin.resolve(path)))
            .header("Authorization", "Bearer " + prefs.getString("key", null))
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        http.newCall(request.build()).execute().use { response ->
            if (response.code == 401 || response.code == 403) {
                val edit = prefs.edit().putString("family", kotlinx.serialization.json.Json.encodeToString(com.hometv.app.model.FamilyRules.serializer(), family())).remove("config").remove("expiresAt")
                if (response.code == 401) edit.remove("deviceId")
                edit.commit()
                changes.value++
                return when (JSONObject(response.body!!.string()).optString("code")) {
                    "DEVICE_DISABLED" -> "设备已禁用，请联系维护者"
                    "DEVICE_LIMIT" -> "设备数量已达上限，请联系维护者"
                    else -> "设备授权失败，请联系维护者"
                }
            }
            check(response.code == 200)
            val result = JSONObject(response.body!!.string())
            val device = result.getString("deviceId")
            check(device.isNotBlank())
            if (body != null) {
                prefs.edit().putString("deviceId", device).commit()
            } else {
                check(device == prefs.getString("deviceId", null))
                val raw = result.getJSONObject("config").toString()
                val rules = requireNotNull(decode(raw)).family
                prefs.edit().putString("config", raw)
                    .putString("family", kotlinx.serialization.json.Json.encodeToString(com.hometv.app.model.FamilyRules.serializer(), rules))
                    .putLong("expiresAt", result.getLong("expiresAt")).commit()
                changes.value++
            }
            return null
        }
    }
}
