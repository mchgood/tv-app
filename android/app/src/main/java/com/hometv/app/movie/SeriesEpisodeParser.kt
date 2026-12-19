package com.hometv.app.movie

import okhttp3.HttpUrl

/**
 * 电视剧分集解析结果中的季/集引用。
 */
data class ParsedEpisodeRef(
    val seasonNumber: Int?,
    val episodeNumber: Int,
    val subtitle: String = "",
)

/**
 * 电视剧季/集解析工具：
 * 严格提取明确集号并按季号、集号升序整理多线路，拒绝把无集号片段误认为同一集或自动编号。
 */
object SeriesEpisodeParser {
    private val seasonEpisodeCnRegex = Regex(
        """^\s*第\s*0*(\d{1,3})\s*季\s*[-_·\s]*第\s*0*(\d{1,4})\s*[集话期回](?:\s*[-_·:\s]\s*(.*))?\s*$""",
    )
    private val episodeCnRegex = Regex(
        """^\s*第\s*0*(\d{1,4})\s*[集话期回](?:\s*[-_·:\s]\s*(.*))?\s*$""",
    )
    private val seasonEpisodeEnRegex = Regex(
        """^\s*[Ss]0*(\d{1,3})\s*[Ee][Pp]?0*(\d{1,4})(?:\s*[-_·:\s]\s*(.*))?\s*$""",
    )
    private val episodeEnRegex = Regex(
        """^\s*[Ee][Pp]?0*(\d{1,4})(?:\s*[-_·:\s]\s*(.*))?\s*$""",
    )
    private val pureNumberRegex = Regex("""^\s*0*(\d{1,4})\s*$""")
    private val numberWithSubtitleRegex = Regex("""^\s*0*(\d{1,4})\s*[-_·\s]\s*(.+?)\s*$""")
    private val titleSeasonNumberRegex = Regex("""第\s*0*(\d{1,3})\s*季""")

    /**
     * 从单个分集标签解析季号与集号；无法识别明确集号时返回 null，绝不臆测编号。
     */
    fun parseEpisodeRef(rawLabel: String): ParsedEpisodeRef? {
        val label = rawLabel.trim()
        if (label.isEmpty()) return null

        seasonEpisodeCnRegex.matchEntire(label)?.let { m ->
            val season = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..999 } ?: return null
            val ep = m.groupValues[2].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
            return ParsedEpisodeRef(season, ep, m.groupValues[3].trim())
        }

        episodeCnRegex.matchEntire(label)?.let { m ->
            val ep = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
            return ParsedEpisodeRef(null, ep, m.groupValues[2].trim())
        }

        seasonEpisodeEnRegex.matchEntire(label)?.let { m ->
            val season = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..999 } ?: return null
            val ep = m.groupValues[2].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
            return ParsedEpisodeRef(season, ep, m.groupValues[3].trim())
        }

        episodeEnRegex.matchEntire(label)?.let { m ->
            val ep = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
            return ParsedEpisodeRef(null, ep, m.groupValues[2].trim())
        }

        pureNumberRegex.matchEntire(label)?.let { m ->
            val ep = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
            return ParsedEpisodeRef(null, ep, "")
        }

        numberWithSubtitleRegex.matchEntire(label)?.let { m ->
            val ep = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..9999 } ?: return null
            return ParsedEpisodeRef(null, ep, m.groupValues[2].trim())
        }

        return null
    }

    /**
     * 从作品标题或显式季字段推断默认季号（缺省为第 1 季）。
     */
    fun inferDefaultSeason(title: String, explicitSeason: Int? = null): Int {
        if (explicitSeason != null && explicitSeason in 1..999) return explicitSeason
        titleSeasonNumberRegex.find(title)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?.takeIf { it in 1..999 }
            ?.let { return it }
        return 1
    }

    /**
     * 解析苹果 CMS 的 `vod_play_url` 与 `vod_play_from` 字段，聚合出按季、集有序的 [SeriesSeason] 列表。
     * 无集号片段、非法协议地址或含凭据的地址一律忽略，不跨集误合并。
     */
    fun parseCmsPlayUrls(
        playUrlRaw: String,
        playFromRaw: String = "",
        defaultSeasonNumber: Int = 1,
        sourceId: String = "",
        urlResolver: (String) -> String?,
    ): List<SeriesSeason> {
        if (playUrlRaw.isBlank()) return emptyList()
        val lineGroups = playUrlRaw.split("$$$")
        val lineNames = playFromRaw.split("$$$").map { it.trim() }

        // (seasonNumber, episodeNumber) -> (subtitle, lines)
        val bucket = linkedMapOf<Pair<Int, Int>, MutableEpisodeBuilder>()

        lineGroups.forEachIndexed { groupIdx, groupRaw ->
            val trimmedGroup = groupRaw.trim()
            if (trimmedGroup.isEmpty()) return@forEachIndexed
            val lineLabel = lineNames.getOrNull(groupIdx).orEmpty().ifBlank { "线路${groupIdx + 1}" }
            val segments = trimmedGroup.split("#")
            segments.forEach { segment ->
                val dollarIndex = segment.indexOf('$')
                if (dollarIndex <= 0) return@forEach // 缺少标签或缺少分隔符，视为无集号
                val rawLabel = segment.substring(0, dollarIndex).trim()
                val rawUrl = segment.substring(dollarIndex + 1).trim()
                val parsedRef = parseEpisodeRef(rawLabel) ?: return@forEach
                val resolvedUrl = urlResolver(rawUrl) ?: return@forEach
                val seasonNum = parsedRef.seasonNumber ?: defaultSeasonNumber
                val key = seasonNum to parsedRef.episodeNumber
                val builder = bucket.getOrPut(key) {
                    MutableEpisodeBuilder(
                        seasonNumber = seasonNum,
                        episodeNumber = parsedRef.episodeNumber,
                    )
                }
                if (builder.subtitle.isBlank() && parsedRef.subtitle.isNotBlank()) {
                    builder.subtitle = parsedRef.subtitle.take(80)
                }
                if (builder.lines.none { it.url == resolvedUrl }) {
                    builder.lines.add(
                        EpisodeLine(
                            lineId = "${sourceId.ifBlank { "cms" }}-s${seasonNum}e${parsedRef.episodeNumber}-l${builder.lines.size + 1}",
                            sourceId = sourceId,
                            label = lineLabel.take(40),
                            url = resolvedUrl,
                        ),
                    )
                }
            }
        }

        bucket.values.forEach { episode -> episode.lines.sortBy { VodAggregation.directFirst(it.url) } }
        return buildSortedSeasons(bucket.values)
    }

    /**
     * 安全解析并校验 HTTP(S) 资源地址，过滤非 HTTP 协议与携带用户名/密码凭据的地址。
     */
    fun resolveSafeHttpUrl(base: HttpUrl, raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val resolved = base.resolve(trimmed) ?: return null
        if (resolved.scheme != "http" && resolved.scheme != "https") return null
        if (resolved.username.isNotEmpty() || resolved.password.isNotEmpty()) return null
        return resolved.toString()
    }

    internal fun buildSortedSeasons(
        builders: Collection<MutableEpisodeBuilder>,
        seasonTitles: Map<Int, String> = emptyMap(),
    ): List<SeriesSeason> {
        if (builders.isEmpty()) return emptyList()
        return builders
            .filter { it.lines.isNotEmpty() }
            .groupBy { it.seasonNumber }
            .entries
            .sortedBy { it.key }
            .mapNotNull { (seasonNum, seasonBuilders) ->
                val episodes = seasonBuilders
                    .sortedBy { it.episodeNumber }
                    .map { b ->
                        SeriesEpisode(
                            seasonNumber = b.seasonNumber,
                            episodeNumber = b.episodeNumber,
                            title = b.subtitle,
                            lines = b.lines.toList(),
                        )
                    }
                if (episodes.isEmpty()) return@mapNotNull null
                SeriesSeason(
                    seasonNumber = seasonNum,
                    title = seasonTitles[seasonNum].orEmpty().ifBlank { "第 $seasonNum 季" },
                    episodes = episodes,
                )
            }
    }

    internal class MutableEpisodeBuilder(
        val seasonNumber: Int,
        val episodeNumber: Int,
        var subtitle: String = "",
        val lines: MutableList<EpisodeLine> = mutableListOf(),
    )
}
