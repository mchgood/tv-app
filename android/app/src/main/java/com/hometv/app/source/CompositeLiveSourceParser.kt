package com.hometv.app.source

/**
 * 播放源综合解析调度器：
 * 按显式 [LiveSourceFormat] 或内容特征自动路由到 JSON / M3U(M3U8) / TVBox TXT 解析器。
 */
class CompositeLiveSourceParser(
    private val parsers: List<LiveSourceParser> = listOf(
        JsonChannelSourceParser(),
        M3uPlaylistParser(),
        TvBoxTxtParser(),
    ),
) : LiveSourceParser {

    override val format: LiveSourceFormat = LiveSourceFormat.AUTO

    override fun supports(content: String, formatHint: LiveSourceFormat): Boolean {
        if (content.isBlank()) return false
        return parsers.any { it.supports(content, formatHint) }
    }

    override fun parse(content: String, baseUrl: String?): LiveSourceParseResult =
        parse(content = content, formatHint = LiveSourceFormat.AUTO, baseUrl = baseUrl)

    fun parse(
        content: String,
        formatHint: LiveSourceFormat = LiveSourceFormat.AUTO,
        baseUrl: String? = null,
    ): LiveSourceParseResult {
        if (content.isBlank()) {
            return LiveSourceParseResult(
                format = formatHint,
                channels = emptyList(),
                skippedCount = 0,
                issues = listOf(
                    SourceParseIssue(
                        lineNumber = null,
                        reasonCode = "EMPTY_CONTENT",
                        message = "播放源内容为空",
                    ),
                ),
            )
        }

        val matchedParser = if (formatHint != LiveSourceFormat.AUTO) {
            parsers.firstOrNull { it.format == formatHint }
        } else {
            parsers.firstOrNull { it.supports(content, LiveSourceFormat.AUTO) }
        }

        if (matchedParser == null) {
            return LiveSourceParseResult(
                format = formatHint,
                channels = emptyList(),
                skippedCount = 0,
                issues = listOf(
                    SourceParseIssue(
                        lineNumber = null,
                        reasonCode = "UNKNOWN_SOURCE_FORMAT",
                        message = "未能识别播放源格式，仅支持 M3U、M3U8、TVBox TXT 与 JSON",
                    ),
                ),
            )
        }

        return matchedParser.parse(content, baseUrl)
    }
}
