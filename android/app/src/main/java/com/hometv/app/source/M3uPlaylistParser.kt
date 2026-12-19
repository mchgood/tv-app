package com.hometv.app.source

import java.util.Locale

/**
 * 标准 M3U / M3U8 直播播放源解析器：
 * - 解析 `#EXTM3U`、`#EXTINF`（`tvg-id`、`tvg-name`、`tvg-logo`、`group-title`）
 * - 支持 `#EXTVLCOPT:http-user-agent=...`、`#EXTVLCOPT:http-referrer=...` 与 `URL|User-Agent=...&Referer=...` 管道请求头
 * - 合并同名同分组频道多线路并去重，单条坏源隔离不崩溃
 */
class M3uPlaylistParser : LiveSourceParser {

    override val format: LiveSourceFormat = LiveSourceFormat.M3U

    override fun supports(content: String, formatHint: LiveSourceFormat): Boolean {
        if (formatHint == LiveSourceFormat.M3U) return true
        if (formatHint != LiveSourceFormat.AUTO) return false
        val stripped = stripBom(content).trimStart()
        return stripped.startsWith("#EXTM3U", ignoreCase = true) ||
            stripped.contains("#EXTINF:", ignoreCase = true)
    }

    override fun parse(content: String, baseUrl: String?): LiveSourceParseResult {
        val cleaned = stripBom(content)
        if (cleaned.isBlank()) {
            return LiveSourceParseResult(
                format = LiveSourceFormat.M3U,
                channels = emptyList(),
                skippedCount = 0,
                issues = listOf(
                    SourceParseIssue(
                        lineNumber = null,
                        reasonCode = "EMPTY_CONTENT",
                        message = "M3U 播放源内容为空",
                    ),
                ),
            )
        }

        val accumulator = ChannelAccumulator(baseUrl)
        val issues = mutableListOf<SourceParseIssue>()
        var skippedCount = 0

        var pendingMeta: ExtInfMeta? = null
        var pendingMetaLine: Int? = null
        val pendingHeaders = LinkedHashMap<String, String>()

        val lines = cleaned.lineSequence().toList()
        lines.forEachIndexed { index, rawLine ->
            val lineNumber = index + 1
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachIndexed

            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> Unit

                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    if (pendingMeta != null) {
                        skippedCount++
                        issues += SourceParseIssue(
                            lineNumber = pendingMetaLine,
                            reasonCode = "MISSING_STREAM_URL",
                            message = "第 ${pendingMetaLine} 行频道条目缺少播放地址，已跳过",
                        )
                    }
                    pendingMeta = parseExtInf(line)
                    pendingMetaLine = lineNumber
                    pendingHeaders.clear()
                }

                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    parseVlcOpt(line)?.let { (k, v) ->
                        pendingHeaders[k] = v
                    }
                }

                line.startsWith("#KODIPROP:", ignoreCase = true) -> {
                    parseKodiPropHeaders(line).forEach { (k, v) ->
                        pendingHeaders[k] = v
                    }
                }

                line.startsWith("#") -> Unit

                else -> {
                    val meta = pendingMeta
                    val parsedUrl = StreamProtocolDetector.parseUrlWithPipeHeaders(line)
                    val mergedHeaders = StreamProtocolDetector.mergeHeaders(
                        base = pendingHeaders,
                        override = parsedUrl.headers,
                    )

                    val channelName = meta?.displayName?.takeIf { it.isNotBlank() }
                        ?: meta?.tvgName?.takeIf { it.isNotBlank() }
                    val groupName = meta?.groupTitle?.takeIf { it.isNotBlank() } ?: DEFAULT_CHANNEL_GROUP

                    if (channelName.isNullOrBlank()) {
                        skippedCount++
                        issues += SourceParseIssue(
                            lineNumber = lineNumber,
                            reasonCode = "MISSING_CHANNEL_NAME",
                            message = "第 $lineNumber 行缺少频道名称，已跳过",
                        )
                    } else if (!StreamProtocolDetector.isPlayable(parsedUrl.url)) {
                        skippedCount++
                        issues += SourceParseIssue(
                            lineNumber = lineNumber,
                            reasonCode = "UNSUPPORTED_STREAM_URL",
                            message = "第 $lineNumber 行播放地址协议不受支持或格式无效，已隔离",
                        )
                    } else {
                        accumulator.addLine(
                            name = channelName,
                            group = groupName,
                            rawUrl = parsedUrl.url,
                            headers = mergedHeaders,
                            preferredChannelId = meta?.tvgId,
                            rawLogo = meta?.tvgLogo,
                        )
                    }

                    pendingMeta = null
                    pendingMetaLine = null
                    pendingHeaders.clear()
                }
            }
        }

        if (pendingMeta != null) {
            skippedCount++
            issues += SourceParseIssue(
                lineNumber = pendingMetaLine,
                reasonCode = "MISSING_STREAM_URL",
                message = "第 ${pendingMetaLine} 行频道条目末尾缺少播放地址，已跳过",
            )
        }

        return LiveSourceParseResult(
            format = LiveSourceFormat.M3U,
            channels = accumulator.build(),
            skippedCount = skippedCount,
            issues = issues,
        )
    }

    private data class ExtInfMeta(
        val tvgId: String?,
        val tvgName: String?,
        val tvgLogo: String?,
        val groupTitle: String?,
        val displayName: String,
    )

    private fun parseExtInf(line: String): ExtInfMeta {
        val body = line.substring("#EXTINF:".length)
        val commaIndex = findLastUnquotedComma(body)
        val attrPart = if (commaIndex >= 0) body.substring(0, commaIndex) else body
        val displayName = if (commaIndex >= 0) body.substring(commaIndex + 1).trim() else ""

        val attrs = HashMap<String, String>()
        ATTR_REGEX.findAll(attrPart).forEach { match ->
            val key = match.groupValues[1].lowercase(Locale.ROOT)
            val value = match.groupValues[2].ifEmpty {
                match.groupValues[3].ifEmpty { match.groupValues[4] }
            }.trim()
            if (value.isNotEmpty()) {
                attrs[key] = value
            }
        }

        return ExtInfMeta(
            tvgId = attrs["tvg-id"],
            tvgName = attrs["tvg-name"],
            tvgLogo = attrs["tvg-logo"],
            groupTitle = attrs["group-title"],
            displayName = displayName,
        )
    }

    private fun findLastUnquotedComma(text: String): Int {
        var inDouble = false
        var inSingle = false
        var lastComma = -1
        for (i in text.indices) {
            when (text[i]) {
                '"' -> if (!inSingle) inDouble = !inDouble
                '\'' -> if (!inDouble) inSingle = !inSingle
                ',' -> if (!inDouble && !inSingle) lastComma = i
            }
        }
        return lastComma
    }

    private fun parseVlcOpt(line: String): Pair<String, String>? {
        val content = line.substring("#EXTVLCOPT:".length).trim()
        val eqIndex = content.indexOf('=')
        if (eqIndex <= 0) return null
        val key = content.substring(0, eqIndex).trim().lowercase(Locale.ROOT)
        val value = content.substring(eqIndex + 1).trim()
        if (value.isEmpty()) return null
        val headerName = when (key) {
            "http-user-agent" -> "User-Agent"
            "http-referrer", "http-referer" -> "Referer"
            "http-origin" -> "Origin"
            else -> return null
        }
        val sanitized = StreamProtocolDetector.sanitizeHeaders(mapOf(headerName to value))
        return sanitized.entries.firstOrNull()?.toPair()
    }

    private fun parseKodiPropHeaders(line: String): Map<String, String> {
        val content = line.substring("#KODIPROP:".length).trim()
        val eqIndex = content.indexOf('=')
        if (eqIndex <= 0) return emptyMap()
        val key = content.substring(0, eqIndex).trim().lowercase(Locale.ROOT)
        if (key != "inputstream.adaptive.stream_headers") return emptyMap()
        val rawHeaders = content.substring(eqIndex + 1).trim()
        return StreamProtocolDetector.parseHeaderQueryString(rawHeaders)
    }

    private fun stripBom(text: String): String =
        if (text.startsWith('\uFEFF')) text.substring(1) else text

    companion object {
        private val ATTR_REGEX = Regex(
            """([A-Za-z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""",
        )
    }
}
