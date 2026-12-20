package com.hometv.app.config

import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.model.RemoteConfig
import com.hometv.app.source.CompositeLiveSourceParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
        val safeMessage: String? = null,
    ) : FetchResult
}

/**
 * 远端配置拉取边界接口，便于测试注入与票据 05 复用。
 */
interface RemoteConfigFetcher {
    suspend fun fetch(url: String, etag: String? = null): FetchResult
}

/**
 * 基于 OkHttp + kotlinx.serialization + [CompositeLiveSourceParser] 的远端配置拉取实现。
 * - 若远端返回含 `schemaVersion` 的标准 HomeTV JSON，则严格按协议模型反序列化与校验；
 * - 否则自动兼容 M3U / M3U8、TVBox TXT 与简易电视 JSON 频道列表，并统一校验与解析相对路径；
 * - 管理 API 未启动时仅依赖公开静态地址即可独立运行。
 */
class OkHttpRemoteConfigFetcher(
    private val httpClient: OkHttpClient,
    private val json: Json = DefaultConfigJson,
    private val validator: RemoteConfigValidator = RemoteConfigValidator(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val sourceParser: CompositeLiveSourceParser = CompositeLiveSourceParser(),
) : RemoteConfigFetcher {

    override suspend fun fetch(url: String, etag: String?): FetchResult = withContext(ioDispatcher) {
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header(
                "Accept",
                "application/json, application/vnd.apple.mpegurl, audio/x-mpegurl, text/plain;q=0.9, */*;q=0.8",
            )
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
            val rawBody = try {
                resp.body?.string().orEmpty()
            } catch (_: IOException) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.NETWORK_ERROR,
                    safeCode = "BODY_READ_ERROR",
                )
            }
            if (rawBody.isBlank()) {
                return@withContext FetchResult.Failure(
                    reason = ConfigFailureReason.INVALID_JSON,
                    safeCode = "EMPTY_BODY",
                )
            }

            val parsedConfig = when (val decodeResult = parseConfigOrLiveSource(rawBody, url)) {
                is DecodeResult.Valid -> decodeResult.config
                is DecodeResult.Invalid -> return@withContext decodeResult.failure
            }

            when (val validation = validator.validate(parsedConfig)) {
                is ConfigValidationResult.Invalid -> {
                    return@withContext FetchResult.Failure(
                        reason = ConfigFailureReason.INVALID_CONFIG,
                        safeCode = validation.code,
                        safeMessage = validation.message,
                    )
                }

                ConfigValidationResult.Valid -> Unit
            }

            val resolved = parsedConfig.resolveRelativeAssets(url)
            FetchResult.Success(
                config = resolved,
                rawJson = rawBody,
                etag = resp.header("ETag"),
            )
        }
    }

    private sealed interface DecodeResult {
        data class Valid(val config: RemoteConfig) : DecodeResult
        data class Invalid(val failure: FetchResult.Failure) : DecodeResult
    }

    private fun parseConfigOrLiveSource(rawBody: String, baseUrl: String): DecodeResult {
        val cleaned = rawBody.removePrefix("\uFEFF").trim()
        if (isStandardHomeTvConfigJson(cleaned)) {
            val parsed = try {
                json.decodeFromString(RemoteConfig.serializer(), cleaned)
            } catch (_: SerializationException) {
                return DecodeResult.Invalid(
                    FetchResult.Failure(
                        reason = ConfigFailureReason.INVALID_JSON,
                        safeCode = "JSON_PARSE_ERROR",
                    ),
                )
            } catch (_: IllegalArgumentException) {
                return DecodeResult.Invalid(
                    FetchResult.Failure(
                        reason = ConfigFailureReason.INVALID_JSON,
                        safeCode = "JSON_DECODE_ERROR",
                    ),
                )
            }
            return DecodeResult.Valid(parsed)
        }

        val parseResult = sourceParser.parse(content = cleaned, baseUrl = baseUrl)
        if (parseResult.channels.isEmpty()) {
            val primaryIssue = parseResult.issues.firstOrNull()
            val safeCode = primaryIssue?.reasonCode ?: "UNSUPPORTED_OR_EMPTY_SOURCE"
            val failureReason = if (safeCode == "INVALID_JSON") {
                ConfigFailureReason.INVALID_JSON
            } else {
                ConfigFailureReason.INVALID_CONFIG
            }
            return DecodeResult.Invalid(
                FetchResult.Failure(
                    reason = failureReason,
                    safeCode = safeCode,
                    safeMessage = primaryIssue?.message,
                ),
            )
        }

        val assembled = RemoteConfig(
            schemaVersion = RemoteConfig.SUPPORTED_SCHEMA_VERSION,
            defaultChannelId = parseResult.channels.first().id,
            channels = parseResult.channels,
            playback = PlaybackPolicy(),
        )
        return DecodeResult.Valid(assembled)
    }

    private fun isStandardHomeTvConfigJson(cleaned: String): Boolean {
        if (!cleaned.startsWith("{")) return false
        val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() ?: return false
        return root is JsonObject && root.containsKey(SCHEMA_VERSION_KEY)
    }

    companion object {
        private const val SCHEMA_VERSION_KEY = "schemaVersion"

        val DefaultConfigJson: Json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = false
        }
    }
}
