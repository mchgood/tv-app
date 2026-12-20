package com.hometv.app.diagnostics

import org.json.JSONObject

/**
 * 诊断上报脱敏清洗器：
 * 严格按白名单拼装 12 个允许字段，并剥离任何播放地址、查询串、认证头与凭据/PIN 片段。
 */
object DiagnosticsSanitizer {

    private val URL_REGEX = Regex(
        """(?i)\b(?:https?|rtsp|rtmp|udp|rtp|mms|file)://[^\s"'<>)\]}]+""",
    )
    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(?:authorization\s*[:=]\s*)?(?:bearer|basic)\s+[A-Za-z0-9._~+/=-]+""",
    )
    private val USERINFO_REGEX = Regex(
        """(?i)\b[^\s:@/"']+?:[^\s@/"']+?@[^\s/"']+""",
    )
    private val SENSITIVE_KV_REGEX = Regex(
        """(?i)(?:[?&]|\b)(?:token|access_token|refresh_token|auth|authorization|key|api_key|apikey|secret|password|passwd|pwd|pin|cookie|session|sig|signature|ticket|credential)\s*[:=]\s*[^\s&"'<>)\]},;]+""",
    )
    private val QUERY_REGEX = Regex(
        """\?[A-Za-z0-9_.-]+=[^\s"'<>)\]}]+""",
    )
    private val CONTROL_REGEX = Regex("""[\u0000-\u001F\u007F]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    fun sanitizeText(raw: String?, maxLength: Int = 64): String? {
        if (raw == null) return null
        var cleaned = CONTROL_REGEX.replace(raw, " ")
        cleaned = URL_REGEX.replace(cleaned, "[REDACTED]")
        cleaned = AUTH_HEADER_REGEX.replace(cleaned, "[REDACTED]")
        cleaned = USERINFO_REGEX.replace(cleaned, "[REDACTED]")
        cleaned = SENSITIVE_KV_REGEX.replace(cleaned, "[REDACTED]")
        cleaned = QUERY_REGEX.replace(cleaned, "[REDACTED]")
        cleaned = WHITESPACE_REGEX.replace(cleaned, " ").trim()
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= maxLength) cleaned else cleaned.substring(0, maxLength)
    }

    fun sanitize(
        raw: RawPlaybackDiagnosticEvent,
        context: DiagnosticContext,
    ): SanitizedDiagnosticPayload {
        val deviceId = sanitizeText(context.deviceId, maxLength = 64)
        val deviceModel = sanitizeText(context.deviceModel, maxLength = 128) ?: "UNKNOWN_DEVICE"
        val androidVersion = sanitizeText(context.androidVersion, maxLength = 64) ?: "UNKNOWN"
        val appVersion = sanitizeText(context.appVersion, maxLength = 64) ?: "UNKNOWN"
        val lineId = sanitizeText(raw.lineId, maxLength = 64)
        val decoderError = sanitizeText(raw.decoderError, maxLength = 128)
        val revision = context.configRevision?.takeIf { it >= 0 }
        val refreshedAtMs = context.configRefreshedAtMs?.takeIf { it >= 0L }
        val firstFrameMs = raw.firstFrameMs?.coerceIn(0L, 3_600_000L)
        val stallCount = raw.stallCount.coerceIn(0, 100_000)
        val occurredAtMs = raw.occurredAtMs.coerceAtLeast(0L)

        return SanitizedDiagnosticPayload(
            deviceId = deviceId,
            deviceModel = deviceModel,
            androidVersion = androidVersion,
            appVersion = appVersion,
            configRevision = revision,
            configRefreshedAtMs = refreshedAtMs,
            failureReason = raw.failureReason.name,
            lineId = lineId,
            decoderError = decoderError,
            firstFrameMs = firstFrameMs,
            stallCount = stallCount,
            occurredAtMs = occurredAtMs,
        )
    }

    fun toJsonString(payload: SanitizedDiagnosticPayload): String {
        val json = JSONObject()
        payload.deviceId?.let { json.put("deviceId", it) }
        json.put("deviceModel", payload.deviceModel)
        json.put("androidVersion", payload.androidVersion)
        json.put("appVersion", payload.appVersion)
        payload.configRevision?.let { json.put("configRevision", it) }
        payload.configRefreshedAtMs?.let { json.put("configRefreshedAtMs", it) }
        json.put("failureReason", payload.failureReason)
        payload.lineId?.let { json.put("lineId", it) }
        payload.decoderError?.let { json.put("decoderError", it) }
        payload.firstFrameMs?.let { json.put("firstFrameMs", it) }
        json.put("stallCount", payload.stallCount)
        json.put("occurredAtMs", payload.occurredAtMs)
        return json.toString()
    }
}
