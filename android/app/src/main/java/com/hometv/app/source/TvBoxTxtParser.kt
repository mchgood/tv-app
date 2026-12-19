package com.hometv.app.source

/**
 * TVBox 常见 TXT 直播播放源解析器：
 * - 支持 `分组名称,#genre#` 分组声明
 * - 支持 `频道名,地址1#地址2` 多线路与 `URL|User-Agent=...&Referer=...` 管道请求头
 * - 合并同分组同名频道多线路并去重，坏行与单条坏源均隔离不崩溃
 */
class TvBoxTxtParser : LiveSourceParser {

    override val format: LiveSourceFormat = LiveSourceFormat.TVBOX_TXT

    override fun supports(content: String, formatHint: LiveSourceFormat): Boolean {
        if (formatHint == LiveSourceFormat.TVBOX_TXT) return true
        if (formatHint != LiveSourceFormat.AUTO) return false
        val stripped = stripBom(content)
        val firstNonBlank = stripped.trimStart()
        if (firstNonBlank.startsWith("{") || firstNonBlank.startsWith("[")) return false
        if (firstNonBlank.startsWith("#EXTM3U", ignoreCase = true) ||
            stripped.contains("#EXTINF:", ignoreCase = true)
        ) {
            return false
        }
        if (stripped.contains(",#genre#", ignoreCase = true)) return true

        return stripped.lineSequence().any { raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) return@any false
            val comma = line.indexOf(',')
            if (comma <= 0 || comma >= line.length - 1) return@any false
            val firstCandidate = line.substring(comma + 1).substringBefore('#').trim()
            val parsed = StreamProtocolDetector.parseUrlWithPipeHeaders(firstCandidate)
            StreamProtocolDetector.isPlayable(parsed.url)
        }
    }

    override fun parse(content: String, baseUrl: String?): LiveSourceParseResult {
        val cleaned = stripBom(content)
        if (cleaned.isBlank()) {
            return LiveSourceParseResult(
                format = LiveSourceFormat.TVBOX_TXT,
                channels = emptyList(),
                skippedCount = 0,
                issues = listOf(
                    SourceParseIssue(
                        lineNumber = null,
                        reasonCode = "EMPTY_CONTENT",
                        message = "TXT 播放源内容为空",
                    ),
                ),
            )
        }

        val accumulator = ChannelAccumulator(baseUrl)
        val issues = mutableListOf<SourceParseIssue>()
        var skippedCount = 0
        var currentGroup = DEFAULT_CHANNEL_GROUP

        cleaned.lineSequence().forEachIndexed { index, rawLine ->
            val lineNumber = index + 1
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("//") || line.startsWith("#")) {
                return@forEachIndexed
            }

            val commaIndex = line.indexOf(',')
            if (commaIndex < 0) {
                skippedCount++
                issues += SourceParseIssue(
                    lineNumber = lineNumber,
                    reasonCode = "MALFORMED_TXT_LINE",
                    message = "第 $lineNumber 行缺少逗号分隔符，已跳过",
                )
                return@forEachIndexed
            }

            val left = line.substring(0, commaIndex).trim()
            val right = line.substring(commaIndex + 1).trim()

            if (right.equals("#genre#", ignoreCase = true)) {
                currentGroup = left.ifEmpty { DEFAULT_CHANNEL_GROUP }
                return@forEachIndexed
            }

            if (left.isEmpty()) {
                skippedCount++
                issues += SourceParseIssue(
                    lineNumber = lineNumber,
                    reasonCode = "MISSING_CHANNEL_NAME",
                    message = "第 $lineNumber 行缺少频道名称，已跳过",
                )
                return@forEachIndexed
            }

            if (right.isEmpty()) {
                skippedCount++
                issues += SourceParseIssue(
                    lineNumber = lineNumber,
                    reasonCode = "MISSING_STREAM_URL",
                    message = "第 $lineNumber 行缺少播放地址，已跳过",
                )
                return@forEachIndexed
            }

            val candidates = right.split('#')
            candidates.forEach { rawCandidate ->
                val candidate = rawCandidate.trim()
                if (candidate.isEmpty()) return@forEach
                val parsed = StreamProtocolDetector.parseUrlWithPipeHeaders(candidate)
                if (!StreamProtocolDetector.isPlayable(parsed.url)) {
                    skippedCount++
                    issues += SourceParseIssue(
                        lineNumber = lineNumber,
                        reasonCode = "UNSUPPORTED_STREAM_URL",
                        message = "第 $lineNumber 行包含无效或不受支持的播放线路，已隔离",
                    )
                } else {
                    accumulator.addLine(
                        name = left,
                        group = currentGroup,
                        rawUrl = parsed.url,
                        headers = parsed.headers,
                    )
                }
            }
        }

        return LiveSourceParseResult(
            format = LiveSourceFormat.TVBOX_TXT,
            channels = accumulator.build(),
            skippedCount = skippedCount,
            issues = issues,
        )
    }

    private fun stripBom(text: String): String =
        if (text.startsWith('\uFEFF')) text.substring(1) else text
}
