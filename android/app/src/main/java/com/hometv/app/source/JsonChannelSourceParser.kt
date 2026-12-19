package com.hometv.app.source

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * JSON 直播播放源解析器：
 * - 兼容标准 HomeTV 远端配置 JSON（`{"schemaVersion": 1, "channels": [...]}`）
 * - 兼容常见电视 JSON 频道数组或对象包装（顶层 `[...]` 或 `channels`/`lives`/`list`）
 * - 支持 `lines`、`urls`、`url` 及 `headers`/`header` 与管道请求头合并
 * - 单条坏条目/非法线路严格隔离，不崩溃、不暴露完整地址或凭据
 */
class JsonChannelSourceParser(
    private val json: Json = DEFAULT_JSON,
) : LiveSourceParser {

    override val format: LiveSourceFormat = LiveSourceFormat.JSON

    override fun supports(content: String, formatHint: LiveSourceFormat): Boolean {
        if (formatHint == LiveSourceFormat.JSON) return true
        if (formatHint != LiveSourceFormat.AUTO) return false
        val trimmed = stripBom(content).trimStart()
        return trimmed.startsWith("{") || trimmed.startsWith("[")
    }

    override fun parse(content: String, baseUrl: String?): LiveSourceParseResult {
        val cleaned = stripBom(content).trim()
        if (cleaned.isEmpty()) {
            return LiveSourceParseResult(
                format = LiveSourceFormat.JSON,
                channels = emptyList(),
                skippedCount = 0,
                issues = listOf(
                    SourceParseIssue(
                        lineNumber = null,
                        reasonCode = "EMPTY_CONTENT",
                        message = "JSON 播放源内容为空",
                    ),
                ),
            )
        }

        val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
            ?: return LiveSourceParseResult(
                format = LiveSourceFormat.JSON,
                channels = emptyList(),
                skippedCount = 0,
                issues = listOf(
                    SourceParseIssue(
                        lineNumber = null,
                        reasonCode = "INVALID_JSON",
                        message = "JSON 语法无效，无法解析频道列表",
                    ),
                ),
            )

        val rawItems = extractChannelArray(root)
            ?: return LiveSourceParseResult(
                format = LiveSourceFormat.JSON,
                channels = emptyList(),
                skippedCount = 0,
                issues = listOf(
                    SourceParseIssue(
                        lineNumber = null,
                        reasonCode = "MISSING_CHANNEL_ARRAY",
                        message = "JSON 缺少有效的频道数组节点",
                    ),
                ),
            )

        val accumulator = ChannelAccumulator(baseUrl)
        val issues = mutableListOf<SourceParseIssue>()
        var skippedCount = 0

        rawItems.forEachIndexed { index, element ->
            val itemOrder = index + 1
            val obj = element as? JsonObject
            if (obj == null) {
                skippedCount++
                issues += SourceParseIssue(
                    lineNumber = itemOrder,
                    reasonCode = "INVALID_CHANNEL_ENTRY",
                    message = "第 $itemOrder 条频道项不是 JSON 对象，已隔离",
                )
                return@forEachIndexed
            }

            val name = obj.firstString("name", "title", "channelName")
            if (name.isNullOrBlank()) {
                skippedCount++
                issues += SourceParseIssue(
                    lineNumber = itemOrder,
                    reasonCode = "MISSING_CHANNEL_NAME",
                    message = "第 $itemOrder 条频道缺少名称字段，已隔离",
                )
                return@forEachIndexed
            }

            val group = obj.firstString("group", "category", "groupTitle", "group-title")
            val logo = obj.firstString("logo", "tvgLogo", "tvg-logo", "icon")
            val preferredId = obj.firstString("id", "tvgId", "tvg-id")
            val preferredNumber = obj.firstInt("number", "no", "channelNumber")
            val channelHeaders = extractHeaders(obj["headers"] ?: obj["header"])

            val lineSpecs = extractLineSpecs(
                obj = obj,
                channelHeaders = channelHeaders,
                itemOrder = itemOrder,
                issues = issues,
            )

            if (lineSpecs.isEmpty()) {
                skippedCount++
                issues += SourceParseIssue(
                    lineNumber = itemOrder,
                    reasonCode = "MISSING_STREAM_URL",
                    message = "第 $itemOrder 条频道缺少可用播放线路，已隔离",
                )
                return@forEachIndexed
            }

            lineSpecs.forEach { spec ->
                val parsed = StreamProtocolDetector.parseUrlWithPipeHeaders(spec.rawUrl)
                val mergedHeaders = StreamProtocolDetector.mergeHeaders(
                    base = spec.headers,
                    override = parsed.headers,
                )
                if (!StreamProtocolDetector.isPlayable(parsed.url)) {
                    skippedCount++
                    issues += SourceParseIssue(
                        lineNumber = itemOrder,
                        reasonCode = "UNSUPPORTED_STREAM_URL",
                        message = "第 $itemOrder 条频道包含不受支持或无效的播放线路，已隔离",
                    )
                } else {
                    accumulator.addLine(
                        name = name,
                        group = group,
                        rawUrl = parsed.url,
                        headers = mergedHeaders,
                        preferredChannelId = preferredId,
                        preferredLineId = spec.lineId,
                        preferredNumber = preferredNumber,
                        preferredPriority = spec.priority,
                        rawLogo = logo,
                    )
                }
            }
        }

        return LiveSourceParseResult(
            format = LiveSourceFormat.JSON,
            channels = accumulator.build(),
            skippedCount = skippedCount,
            issues = issues,
        )
    }

    private data class RawLineSpec(
        val lineId: String?,
        val rawUrl: String,
        val priority: Int?,
        val headers: Map<String, String>,
    )

    private fun extractChannelArray(root: JsonElement): JsonArray? = when (root) {
        is JsonArray -> root
        is JsonObject -> {
            (root["channels"] as? JsonArray)
                ?: (root["lives"] as? JsonArray)
                ?: (root["list"] as? JsonArray)
                ?: (root["data"] as? JsonArray)
        }
        else -> null
    }

    private fun extractLineSpecs(
        obj: JsonObject,
        channelHeaders: Map<String, String>,
        itemOrder: Int,
        issues: MutableList<SourceParseIssue>,
    ): List<RawLineSpec> {
        val result = mutableListOf<RawLineSpec>()

        val linesElement = obj["lines"]
        if (linesElement != null) {
            if (linesElement is JsonArray) {
                linesElement.forEach { lineEl ->
                    when (lineEl) {
                        is JsonObject -> {
                            val rawUrl = lineEl.firstString("url", "src", "playUrl")
                            if (!rawUrl.isNullOrBlank()) {
                                val lineHeaders = StreamProtocolDetector.mergeHeaders(
                                    base = channelHeaders,
                                    override = extractHeaders(lineEl["headers"] ?: lineEl["header"]),
                                )
                                result += RawLineSpec(
                                    lineId = lineEl.firstString("id"),
                                    rawUrl = rawUrl,
                                    priority = lineEl.firstInt("priority"),
                                    headers = lineHeaders,
                                )
                            } else {
                                issues += SourceParseIssue(
                                    lineNumber = itemOrder,
                                    reasonCode = "MISSING_LINE_URL",
                                    message = "第 $itemOrder 条频道的某条线路缺少地址，已跳过",
                                )
                            }
                        }
                        is JsonPrimitive -> {
                            val rawUrl = lineEl.contentOrNull?.trim().orEmpty()
                            if (rawUrl.isNotEmpty()) {
                                result += RawLineSpec(
                                    lineId = null,
                                    rawUrl = rawUrl,
                                    priority = null,
                                    headers = channelHeaders,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            } else {
                issues += SourceParseIssue(
                    lineNumber = itemOrder,
                    reasonCode = "INVALID_LINES_FIELD",
                    message = "第 $itemOrder 条频道的 lines 字段格式无效，已忽略",
                )
            }
        }

        val urlsElement = obj["urls"]
        if (urlsElement is JsonArray) {
            urlsElement.forEach { urlEl ->
                val rawUrl = (urlEl as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (rawUrl.isNotEmpty()) {
                    result += RawLineSpec(
                        lineId = null,
                        rawUrl = rawUrl,
                        priority = null,
                        headers = channelHeaders,
                    )
                }
            }
        }

        val singleUrl = obj.firstString("url", "src", "playUrl")
        if (!singleUrl.isNullOrBlank()) {
            result += RawLineSpec(
                lineId = null,
                rawUrl = singleUrl,
                priority = obj.firstInt("priority"),
                headers = channelHeaders,
            )
        }

        return result
    }

    private fun extractHeaders(element: JsonElement?): Map<String, String> {
        val obj = element as? JsonObject ?: return emptyMap()
        val raw = LinkedHashMap<String, String>()
        obj.forEach { (k, v) ->
            val value = (v as? JsonPrimitive)?.contentOrNull
            if (value != null) {
                raw[k] = value
            }
        }
        return StreamProtocolDetector.sanitizeHeaders(raw)
    }

    private fun JsonObject.firstString(vararg keys: String): String? {
        for (key in keys) {
            val value = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    private fun JsonObject.firstInt(vararg keys: String): Int? {
        for (key in keys) {
            val value = (this[key] as? JsonPrimitive)?.intOrNull
            if (value != null) return value
        }
        return null
    }

    private fun stripBom(text: String): String =
        if (text.startsWith('\uFEFF')) text.substring(1) else text

    companion object {
        private val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
    }
}
