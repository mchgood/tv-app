package com.hometv.app.source

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import java.net.URI
import java.util.Locale

/**
 * 播放源列表格式类型。
 */
enum class LiveSourceFormat {
    AUTO,
    M3U,
    TVBOX_TXT,
    JSON,
}

/**
 * 解析过程中被隔离的坏条目或告警说明（严禁包含完整播放地址或请求头敏感值）。
 */
data class SourceParseIssue(
    val lineNumber: Int? = null,
    val reasonCode: String,
    val message: String,
)

/**
 * 统一播放源解析结果：合法频道与被隔离的坏条目严格分离。
 */
data class LiveSourceParseResult(
    val format: LiveSourceFormat,
    val channels: List<Channel>,
    val skippedCount: Int = 0,
    val issues: List<SourceParseIssue> = emptyList(),
)

/**
 * 直播播放源格式解析器接口。
 */
interface LiveSourceParser {
    val format: LiveSourceFormat

    fun supports(content: String, formatHint: LiveSourceFormat = LiveSourceFormat.AUTO): Boolean

    fun parse(content: String, baseUrl: String? = null): LiveSourceParseResult
}

internal const val DEFAULT_CHANNEL_GROUP = "未分类"

/**
 * 内部频道归并构建器：合并同名同分组频道的多条线路、对完全重复线路去重、解析相对台标地址并分配唯一编号。
 */
internal class ChannelAccumulator(
    baseUrl: String? = null,
) {
    private data class ChannelKey(val groupLower: String, val nameLower: String)

    private data class LineSignature(val url: String, val headers: Map<String, String>)

    private class MutableChannelEntry(
        val id: String,
        val number: Int,
        val name: String,
        val group: String,
        var logo: String?,
    ) {
        val lines = mutableListOf<PlaybackLine>()
        val seenSignatures = HashSet<LineSignature>()
        val usedLineIds = HashSet<String>()
    }

    private val baseUri: URI? = baseUrl?.trim()?.takeIf { it.isNotEmpty() }?.let {
        runCatching { URI(it) }.getOrNull()
    }
    private val entries = LinkedHashMap<ChannelKey, MutableChannelEntry>()
    private val usedChannelIds = HashSet<String>()
    private val usedNumbers = HashSet<Int>()
    private var nextAutoNumber = 1

    fun addLine(
        name: String,
        group: String?,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        preferredChannelId: String? = null,
        preferredLineId: String? = null,
        preferredNumber: Int? = null,
        preferredPriority: Int? = null,
        rawLogo: String? = null,
    ): Boolean {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return false

        val cleanGroup = group?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CHANNEL_GROUP
        val normalizedUrl = StreamProtocolDetector.normalizeMulticastUrl(rawUrl)
        if (!StreamProtocolDetector.isPlayable(normalizedUrl)) return false

        val cleanHeaders = StreamProtocolDetector.sanitizeHeaders(headers)
        val resolvedLogo = resolveLogo(rawLogo)
        val key = ChannelKey(
            groupLower = cleanGroup.lowercase(Locale.ROOT),
            nameLower = cleanName.lowercase(Locale.ROOT),
        )

        val entry = entries.getOrPut(key) {
            val channelId = allocateChannelId(preferredChannelId)
            val number = allocateChannelNumber(preferredNumber)
            MutableChannelEntry(
                id = channelId,
                number = number,
                name = cleanName,
                group = cleanGroup,
                logo = resolvedLogo,
            )
        }

        if (entry.logo == null && resolvedLogo != null) {
            entry.logo = resolvedLogo
        }

        val signature = LineSignature(normalizedUrl, cleanHeaders)
        if (!entry.seenSignatures.add(signature)) {
            return true
        }

        val lineIndex = entry.lines.size + 1
        val lineId = allocateLineId(entry, preferredLineId, lineIndex)
        val priority = preferredPriority?.takeIf { it >= 0 } ?: lineIndex
        entry.lines += PlaybackLine(
            id = lineId,
            url = normalizedUrl,
            priority = priority,
            headers = cleanHeaders,
        )
        return true
    }

    fun build(): List<Channel> = entries.values
        .filter { it.lines.isNotEmpty() }
        .map { entry ->
            Channel(
                id = entry.id,
                number = entry.number,
                name = entry.name,
                group = entry.group,
                logo = entry.logo,
                lines = entry.lines.toList(),
            )
        }

    private fun allocateChannelId(preferredId: String?): String {
        val sanitized = preferredId?.trim()?.takeIf { it.isNotEmpty() }
            ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
            ?.trim('_')
            ?.takeIf { it.isNotEmpty() }

        if (sanitized != null && usedChannelIds.add(sanitized)) {
            return sanitized
        }
        val base = sanitized ?: "ch"
        var suffix = usedChannelIds.size + 1
        while (true) {
            val candidate = "${base}_$suffix"
            if (usedChannelIds.add(candidate)) return candidate
            suffix++
        }
    }

    private fun allocateChannelNumber(preferredNumber: Int?): Int {
        if (preferredNumber != null && preferredNumber > 0 && usedNumbers.add(preferredNumber)) {
            return preferredNumber
        }
        while (!usedNumbers.add(nextAutoNumber)) {
            nextAutoNumber++
        }
        return nextAutoNumber++
    }

    private fun allocateLineId(
        entry: MutableChannelEntry,
        preferredLineId: String?,
        fallbackIndex: Int,
    ): String {
        val candidate = preferredLineId?.trim()?.takeIf { it.isNotEmpty() }
        if (candidate != null && entry.usedLineIds.add(candidate)) {
            return candidate
        }
        var idx = fallbackIndex
        while (true) {
            val auto = "${entry.id}_l$idx"
            if (entry.usedLineIds.add(auto)) return auto
            idx++
        }
    }

    private fun resolveLogo(rawLogo: String?): String? {
        val trimmed = rawLogo?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val uri = baseUri ?: return trimmed
        return runCatching { uri.resolve(trimmed).toString() }.getOrDefault(trimmed)
    }
}
