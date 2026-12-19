package com.hometv.app.source

import com.hometv.app.player.ProtocolHint
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * 直播流协议类型。
 */
enum class StreamProtocol {
    HTTP,
    HTTPS,
    HLS,
    HTTP_FLV,
    MPEG_TS,
    RTSP,
    UDP_MULTICAST,
    RTP_MULTICAST,
    UNSUPPORTED,
}

/**
 * URL 与管道请求头拆分结果（脱敏 toString，防止暴露地址与凭据）。
 */
data class ParsedStreamUrl(
    val url: String,
    val headers: Map<String, String>,
) {
    override fun toString(): String = "ParsedStreamUrl(headerKeys=${headers.keys})"
}

/**
 * 流协议识别器与安全校验器：
 * 识别 HTTP/HTTPS/HLS/HTTP-FLV/MPEG-TS/RTSP/UDP/RTP，安全拒绝非法或危险 URL，
 * 并解析 M3U / TVBox TXT 中常见的 `URL|User-Agent=...&Referer=...` 管道请求头。
 */
object StreamProtocolDetector {

    private val hlsMimeTypes = setOf(
        "application/vnd.apple.mpegurl",
        "application/x-mpegurl",
        "audio/mpegurl",
        "audio/x-mpegurl",
    )

    private val mpegTsMimeTypes = setOf(
        "video/mp2t",
        "video/mpeg",
    )

    private val flvMimeTypes = setOf(
        "video/x-flv",
        "flv-application/octet-stream",
    )

    /**
     * 识别直播流协议类型；不合法、含控制字符、无主机或非直播协议均返回 [StreamProtocol.UNSUPPORTED]。
     */
    fun detect(
        url: String,
        mimeType: String? = null,
        protocolHint: ProtocolHint = ProtocolHint.AUTO,
    ): StreamProtocol {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || containsControlCharOrWhitespace(trimmed)) {
            return StreamProtocol.UNSUPPORTED
        }

        val normalizedForUri = normalizeMulticastAtPrefix(trimmed)
        val uri = runCatching { URI(normalizedForUri) }.getOrNull() ?: return StreamProtocol.UNSUPPORTED
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return StreamProtocol.UNSUPPORTED
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: extractAuthorityHost(uri.rawAuthority)
            ?: return StreamProtocol.UNSUPPORTED

        if (host.isBlank()) {
            return StreamProtocol.UNSUPPORTED
        }

        return when (scheme) {
            "rtsp", "rtsps" -> StreamProtocol.RTSP
            "udp" -> StreamProtocol.UDP_MULTICAST
            "rtp" -> StreamProtocol.RTP_MULTICAST
            "http", "https" -> detectHttpFamily(
                scheme = scheme,
                path = uri.path.orEmpty(),
                mimeType = mimeType,
                protocolHint = protocolHint,
            )
            else -> StreamProtocol.UNSUPPORTED
        }
    }

    /**
     * 判断地址是否为受支持的合法直播协议。
     */
    fun isPlayable(
        url: String,
        mimeType: String? = null,
        protocolHint: ProtocolHint = ProtocolHint.AUTO,
    ): Boolean = detect(url, mimeType, protocolHint) != StreamProtocol.UNSUPPORTED

    /**
     * 将识别出的流协议映射为播放器 [ProtocolHint]。
     */
    fun toProtocolHint(protocol: StreamProtocol): ProtocolHint = when (protocol) {
        StreamProtocol.HLS -> ProtocolHint.HLS
        StreamProtocol.HTTP_FLV -> ProtocolHint.HTTP_FLV
        StreamProtocol.MPEG_TS -> ProtocolHint.MPEG_TS
        StreamProtocol.RTSP -> ProtocolHint.RTSP
        StreamProtocol.UDP_MULTICAST, StreamProtocol.RTP_MULTICAST -> ProtocolHint.UDP_RTP
        StreamProtocol.HTTP, StreamProtocol.HTTPS -> ProtocolHint.PROGRESSIVE
        StreamProtocol.UNSUPPORTED -> ProtocolHint.AUTO
    }

    /**
     * 规范化 UDP/RTP 地址中常见的 `@` 前缀（如 `udp://@239.1.1.1:5000` -> `udp://239.1.1.1:5000`）。
     */
    fun normalizeMulticastUrl(url: String): String = normalizeMulticastAtPrefix(url.trim())

    /**
     * 拆分 `URL|User-Agent=...&Referer=...` 管道请求头并清洗键名与非法值。
     */
    fun parseUrlWithPipeHeaders(rawUrl: String): ParsedStreamUrl {
        val trimmed = rawUrl.trim()
        val pipeIndex = trimmed.indexOf('|')
        if (pipeIndex < 0) {
            return ParsedStreamUrl(url = trimmed, headers = emptyMap())
        }
        val baseUrl = trimmed.substring(0, pipeIndex).trim()
        val headerSegment = trimmed.substring(pipeIndex + 1).trim()
        val headers = parseHeaderQueryString(headerSegment)
        return ParsedStreamUrl(url = baseUrl, headers = headers)
    }

    /**
     * 解析 `&` 分隔的 `Key=Value` 请求头串，并对标准头名做规范化。
     */
    fun parseHeaderQueryString(rawHeaders: String): Map<String, String> {
        if (rawHeaders.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        rawHeaders.split('&').forEach { pair ->
            val trimmedPair = pair.trim()
            if (trimmedPair.isEmpty()) return@forEach
            val eqIndex = trimmedPair.indexOf('=')
            if (eqIndex <= 0) return@forEach
            val rawKey = decodePercentSafe(trimmedPair.substring(0, eqIndex).trim())
            val rawValue = decodePercentSafe(trimmedPair.substring(eqIndex + 1).trim())
            val normalizedKey = normalizeHeaderName(rawKey)
            if (isValidHeaderName(normalizedKey) && isValidHeaderValue(rawValue)) {
                result[normalizedKey] = rawValue
            }
        }
        return result
    }

    /**
     * 清洗并规范化请求头集合，过滤空值与非法控制字符，防止请求头注入。
     */
    fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return emptyMap()
        val sanitized = LinkedHashMap<String, String>(headers.size)
        headers.forEach { (rawKey, rawValue) ->
            val key = normalizeHeaderName(rawKey.trim())
            val value = rawValue.trim()
            if (isValidHeaderName(key) && isValidHeaderValue(value)) {
                sanitized[key] = value
            }
        }
        return sanitized
    }

    /**
     * 合并多组请求头（后者覆盖前者，大小写不敏感按规范键名合并）。
     */
    fun mergeHeaders(
        base: Map<String, String>,
        override: Map<String, String>,
    ): Map<String, String> {
        if (base.isEmpty() && override.isEmpty()) return emptyMap()
        val merged = LinkedHashMap<String, String>()
        merged.putAll(sanitizeHeaders(base))
        merged.putAll(sanitizeHeaders(override))
        return merged
    }

    fun normalizeHeaderName(name: String): String = when (name.lowercase(Locale.ROOT)) {
        "user-agent", "http-user-agent", "ua" -> "User-Agent"
        "referer", "referrer", "http-referrer", "http-referer" -> "Referer"
        "origin" -> "Origin"
        "cookie" -> "Cookie"
        "authorization" -> "Authorization"
        else -> name
    }

    private fun detectHttpFamily(
        scheme: String,
        path: String,
        mimeType: String?,
        protocolHint: ProtocolHint,
    ): StreamProtocol {
        when (protocolHint) {
            ProtocolHint.HLS -> return StreamProtocol.HLS
            ProtocolHint.HTTP_FLV -> return StreamProtocol.HTTP_FLV
            ProtocolHint.MPEG_TS -> return StreamProtocol.MPEG_TS
            ProtocolHint.AUTO,
            ProtocolHint.PROGRESSIVE,
            ProtocolHint.RTSP,
            ProtocolHint.UDP_RTP -> Unit
        }

        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normalizedMime in hlsMimeTypes) return StreamProtocol.HLS
        if (normalizedMime in flvMimeTypes) return StreamProtocol.HTTP_FLV
        if (normalizedMime in mpegTsMimeTypes) return StreamProtocol.MPEG_TS

        val lowerPath = path.lowercase(Locale.ROOT)
        return when {
            lowerPath.endsWith(".m3u8") || lowerPath.endsWith(".m3u") -> StreamProtocol.HLS
            lowerPath.endsWith(".flv") -> StreamProtocol.HTTP_FLV
            lowerPath.endsWith(".ts") || lowerPath.endsWith(".m2ts") || lowerPath.endsWith(".mpegts") ->
                StreamProtocol.MPEG_TS
            scheme == "https" -> StreamProtocol.HTTPS
            else -> StreamProtocol.HTTP
        }
    }

    private fun normalizeMulticastAtPrefix(url: String): String {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("udp://@") -> "udp://" + url.substring("udp://@".length)
            lower.startsWith("rtp://@") -> "rtp://" + url.substring("rtp://@".length)
            else -> url
        }
    }

    private fun extractAuthorityHost(rawAuthority: String?): String? {
        val authority = rawAuthority?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withoutUserInfo = authority.substringAfter('@')
        if (withoutUserInfo.isEmpty()) return null
        return if (withoutUserInfo.startsWith("[")) {
            val endBracket = withoutUserInfo.indexOf(']')
            if (endBracket > 1) withoutUserInfo.substring(0, endBracket + 1) else null
        } else {
            withoutUserInfo.substringBefore(':').takeIf { it.isNotBlank() }
        }
    }

    private fun containsControlCharOrWhitespace(value: String): Boolean =
        value.any { ch -> ch <= ' ' || ch.code == 0x7F }

    private fun isValidHeaderName(name: String): Boolean =
        name.isNotEmpty() && name.all { ch -> ch.code in 0x21..0x7E && ch != ':' }

    private fun isValidHeaderValue(value: String): Boolean =
        value.isNotEmpty() && value.none { ch -> ch == '\r' || ch == '\n' || ch == '\u0000' }

    private fun decodePercentSafe(input: String): String {
        if (!input.contains('%')) return input
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length) {
                val hi = Character.digit(input[i + 1], 16)
                val lo = Character.digit(input[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) + lo)
                    i += 3
                    continue
                }
            }
            val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
            out.write(bytes)
            i++
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }
}
