package com.hometv.app.config

import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.model.RemoteConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * 远端配置拉取失败分类（仅包含脱敏错误类别）。
 */
enum class ConfigFailureReason {
    NETWORK_ERROR,
    HTTP_ERROR,
    INVALID_JSON,
    INVALID_CONFIG,
}

sealed interface FetchResult {
    data class Success(
        val config: RemoteConfig,
        val rawJson: String,
        val etag: String?,
    ) : FetchResult

    data object NotModified : FetchResult

    data class Failure(
        val reason: ConfigFailureReason,
        val safeCode: String,
    ) : FetchResult
}

/**
 * 远端配置拉取边界接口，便于测试注入与票据 05 复用。
 */
interface RemoteConfigFetcher {
    suspend fun fetch(url: String, etag: String? = null): FetchResult
}

/**
 * 基于 OkHttp + kotlinx.serialization 的公开静态 JSON 配置拉取实现。
 * 管理 API 未启动时仅依赖公开静态配置即可独立运行。
 */
class OkHttpRemoteConfigFetcher(
    private val httpClient: OkHttpClient,
    private val json: Json = DefaultConfigJson,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RemoteConfigFetcher {

    override suspend fun fetch(url: String, etag: String?): FetchResult = withContext(ioDispatcher) {
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
        if (!etag.isNullOrBlank()) {
            requestBuilder.header("If-None-Match", etag)
        }

        val response = try {
            httpClient.newCall(requestBuilder.build()).execute()
        } catch (_: IOException) {
            return@withContext FetchResult.Failure(
                reason = ConfigFailureReason.NETWORK_ERROR,
                safeCode = "NETWORK_IO_ERROR",
            )
        } catch (_: IllegalArgumentException) {
            return@withContext FetchResult.Failure(
                reason = ConfigFailureReason.INVALID_CONFIG,
                safeCode = "INVALID_ENDPOINT",
            )
        }

        response.use { resp ->
            if (resp.code == 304) {
                return@withContext FetchResult.NotModified
            }
            if (!resp.isSuccessful) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.HTTP_ERROR,
                    safeCode = "HTTP_${resp.code}",
                )
            }
            val rawJson = try {
                resp.body?.string().orEmpty()
            } catch (_: IOException) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.NETWORK_ERROR,
                    safeCode = "BODY_READ_ERROR",
                )
            }
            if (rawJson.isBlank()) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.INVALID_JSON,
                    safeCode = "EMPTY_BODY",
                )
            }
            val parsed = try {
                json.decodeFromString(RemoteConfig.serializer(), rawJson)
            } catch (_: SerializationException) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.INVALID_JSON,
                    safeCode = "JSON_PARSE_ERROR",
                )
            } catch (_: IllegalArgumentException) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.INVALID_JSON,
                    safeCode = "JSON_DECODE_ERROR",
                )
            }

            val validationError = validateBasicConfig(parsed)
            if (validationError != null) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.INVALID_CONFIG,
                    safeCode = validationError,
                )
            }

            val resolved = parsed.resolveRelativeResources(url)
            FetchResult.Success(
                config = resolved,
                rawJson = rawJson,
                etag = resp.header("ETag"),
            )
        }
    }

    private fun validateBasicConfig(config: RemoteConfig): String? {
        if (config.schemaVersion != RemoteConfig.SUPPORTED_SCHEMA_VERSION) {
            return "UNSUPPORTED_SCHEMA_VERSION"
        }
        if (config.channels.isEmpty()) {
            return "EMPTY_CHANNELS"
        }
        val channelIds = HashSet<String>(config.channels.size)
        for (channel in config.channels) {
            if (channel.id.isBlank() || channel.name.isBlank() || channel.group.isBlank()) {
                return "INVALID_CHANNEL_FIELDS"
            }
            if (!channelIds.add(channel.id)) {
                return "DUPLICATE_CHANNEL_ID"
            }
            if (channel.lines.isEmpty()) {
                return "EMPTY_CHANNEL_LINES"
            }
            val lineIds = HashSet<String>(channel.lines.size)
            for (line in channel.lines) {
                if (line.id.isBlank() || line.url.isBlank() || line.priority < 0) {
                    return "INVALID_LINE_FIELDS"
                }
                if (!lineIds.add(line.id)) {
                    return "DUPLICATE_LINE_ID"
                }
            }
        }
        if (config.defaultChannelId.isBlank() || config.defaultChannelId !in channelIds) {
            return "INVALID_DEFAULT_CHANNEL"
        }
        val p = config.playback
        if (p.firstFrameMs !in PlaybackPolicy.MIN_FIRST_FRAME_MS..PlaybackPolicy.MAX_FIRST_FRAME_MS ||
            p.stallMs !in PlaybackPolicy.MIN_STALL_MS..PlaybackPolicy.MAX_STALL_MS ||
            p.retryMs !in PlaybackPolicy.MIN_RETRY_MS..PlaybackPolicy.MAX_RETRY_MS
        ) {
            return "INVALID_PLAYBACK_POLICY"
        }
        return null
    }

    companion object {
        val DefaultConfigJson: Json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = false
        }
    }
}
