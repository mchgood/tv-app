package com.hometv.app.diagnostics

import okhttp3.HttpUrl

/**
 * 允许上报的播放故障原因枚举（严格短码，不携带频道名或地址）。
 */
enum class DiagnosticFailureReason {
    FIRST_FRAME_TIMEOUT,
    STALL_SWITCH,
    DECODER_ERROR,
    ALL_LINES_FAILED,
    NETWORK_ERROR,
    SOURCE_ERROR,
    PLAYBACK_ERROR,
}

/**
 * 播放协调器产生的原始诊断事件（不含播放地址、请求头、频道名称、观看历史或搜索记录）。
 */
data class RawPlaybackDiagnosticEvent(
    val failureReason: DiagnosticFailureReason,
    val lineId: String?,
    val decoderError: String? = null,
    val firstFrameMs: Long? = null,
    val stallCount: Int = 0,
    val occurredAtMs: Long,
)

/**
 * 诊断上下文信息（仅设备基础信息与远端配置版本/刷新时间）。
 */
data class DiagnosticContext(
    val deviceId: String? = null,
    val deviceModel: String,
    val androidVersion: String,
    val appVersion: String,
    val configRevision: Int? = null,
    val configRefreshedAtMs: Long? = null,
)

/**
 * 已登记设备的诊断上报凭据与同源目标地址。
 */
data class DiagnosticsCredentials(
    val endpointUrl: HttpUrl,
    val deviceId: String,
    val bearerToken: String,
) {
    override fun toString(): String = "DiagnosticsCredentials(deviceId=${deviceId.takeLast(8)})"
}

/**
 * 经过白名单与脱敏清洗后的最终上报载荷（严格限定 12 个允许字段）。
 */
data class SanitizedDiagnosticPayload(
    val deviceId: String?,
    val deviceModel: String,
    val androidVersion: String,
    val appVersion: String,
    val configRevision: Int?,
    val configRefreshedAtMs: Long?,
    val failureReason: String,
    val lineId: String?,
    val decoderError: String?,
    val firstFrameMs: Long?,
    val stallCount: Int,
    val occurredAtMs: Long,
)
