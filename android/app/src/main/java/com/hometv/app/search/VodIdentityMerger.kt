package com.hometv.app.search

/**
 * 点播作品类型（严格区分电影、电视剧与未知类型；未知类型禁止自动跨源合并）。
 */
enum class VodType(val displayName: String) {
    MOVIE("电影"),
    SERIES("电视剧"),
    UNKNOWN("类型未知"),
}

/**
 * 电视剧单集信息。
 */
data class VodEpisode(
    val number: Int?,
    val title: String,
    val url: String,
) {
    override fun toString(): String = "VodEpisode(number=$number, title=$title)"
}

/**
 * 来自某个片库的一条可选播放线路（支持单影片直链或剧集列表）。
 */
data class VodSourceLine(
    val sourceId: String,
    val sourceName: String,
    val lineLabel: String,
    val url: String,
    val episodes: List<VodEpisode> = emptyList(),
) {
    /**
     * 脱敏输出：禁止在日志或异常中暴露播放地址与可能存在的路径参数。
     */
    override fun toString(): String =
        "VodSourceLine(sourceId=$sourceId, sourceName=$sourceName, lineLabel=$lineLabel, episodes=${episodes.size})"
}

/**
 * 单个片库返回并解析后的点播候选条目。
 */
data class VodSearchItem(
    val sourceId: String,
    val sourceName: String,
    val rawId: String? = null,
    val title: String,
    val year: Int? = null,
    val type: VodType = VodType.UNKNOWN,
    val season: Int? = null,
    val episodeCount: Int? = null,
    val poster: String? = null,
    val actors: String = "",
    val summary: String = "",
    val lines: List<VodSourceLine> = emptyList(),
)

/**
 * 多源检索合并后的展示条目。
 * - 若条目通过严格身份校验合并，`identityKey` 为规范化身份键，`lines` 包含全部来源的播放线路；
 * - 若条目缺失关键身份信息（年份/类型/集号），`identityKey` 为 null 并独立展示。
 */
data class MergedVodResult(
    val identityKey: String?,
    val title: String,
    val year: Int?,
    val type: VodType,
    val season: Int?,
    val episodeCount: Int?,
    val poster: String?,
    val actors: String,
    val summary: String,
    val lines: List<VodSourceLine>,
    val sourceNames: List<String>,
    val mergedCount: Int,
) {
    val lineCount: Int get() = lines.size
}

/**
 * 多源影视结果合并引擎（严格遵守 Q45 / A07 与 contracts/README.md 身份边界）：
 * 1. 仅当规范化名称、年份、作品类型（电影/电视剧）、季数（如有）及剧集/集数身份均明确存在且完全一致时才合并；
 * 2. 同名不同年份、不同类型、不同季数、集数冲突、或任一条目缺失年份/类型/集号时，严禁自动合并，必须独立展示；
 * 3. 合并后保留全部来源的可用播放线路，并补全更完整的海报、演员与简介信息。
 */
object VodIdentityMerger {

    private const val MIN_VALID_YEAR = 1880
    private const val MAX_VALID_YEAR = 2100

    fun merge(items: List<VodSearchItem>): List<MergedVodResult> {
        if (items.isEmpty()) return emptyList()

        val orderedResults = ArrayList<MutableGroup>(items.size)
        val mergedIndexByKey = HashMap<String, Int>()

        for (item in items) {
            if (item.title.isBlank() || item.lines.isEmpty()) continue
            val key = computeIdentityKey(item)
            if (key == null) {
                orderedResults.add(MutableGroup.from(item, identityKey = null))
                continue
            }
            val existingIdx = mergedIndexByKey[key]
            if (existingIdx == null) {
                mergedIndexByKey[key] = orderedResults.size
                orderedResults.add(MutableGroup.from(item, identityKey = key))
            } else {
                orderedResults[existingIdx].mergeWith(item)
            }
        }

        return orderedResults.map { it.toMergedResult() }
    }

    /**
     * 规范化作品名称（去书名号、标点、空白，全角转半角，英文小写），用于跨源身份比对。
     */
    fun normalizeTitle(raw: String): String = PinyinMatcher.normalizeForSearch(raw)

    /**
     * 计算可安全跨源合并的严格身份键；任一关键身份字段缺失或存在歧义时返回 null（禁止自动合并）。
     */
    internal fun computeIdentityKey(item: VodSearchItem): String? {
        val normalizedTitle = normalizeTitle(item.title)
        if (normalizedTitle.isEmpty()) return null

        val validYear = item.year?.takeIf { it in MIN_VALID_YEAR..MAX_VALID_YEAR } ?: return null
        if (item.type == VodType.UNKNOWN) return null

        val seasonPart = when {
            item.season == null -> "none"
            item.season > 0 -> item.season.toString()
            else -> return null
        }

        val episodeSignature = buildEpisodeSignature(item) ?: return null
        return "$normalizedTitle|$validYear|${item.type.name}|S:$seasonPart|E:$episodeSignature"
    }

    /**
     * 构建剧集/集数身份签名：
     * - 电影固定返回 "movie"（若携带非空剧集列表则视为异常，禁止合并）；
     * - 电视剧若存在缺集号或重复集号，返回 null（严禁跨源合并以防换源串集）；
     * - 电视剧将明确集数与集号集合纳入签名，保证换源后对应同一集。
     */
    private fun buildEpisodeSignature(item: VodSearchItem): String? {
        val linesWithEpisodes = item.lines.filter { it.episodes.isNotEmpty() }
        if (item.type == VodType.MOVIE) {
            return if (linesWithEpisodes.isEmpty()) "movie" else null
        }

        // 检查每一条含剧集的线路是否存在缺集号或重复集号
        val episodeNumberSets = ArrayList<List<Int>>(linesWithEpisodes.size)
        for (line in linesWithEpisodes) {
            val numbers = ArrayList<Int>(line.episodes.size)
            for (ep in line.episodes) {
                val num = ep.number ?: return null
                if (num <= 0) return null
                numbers.add(num)
            }
            if (numbers.size != numbers.toSet().size) return null
            episodeNumberSets.add(numbers.sorted())
        }

        val canonicalNumbers = if (episodeNumberSets.isEmpty()) {
            null
        } else {
            val first = episodeNumberSets.first()
            if (episodeNumberSets.any { it != first }) return null
            first
        }

        val declaredCount = item.episodeCount?.takeIf { it > 0 }
        if (declaredCount != null && canonicalNumbers != null && declaredCount != canonicalNumbers.size) {
            return null
        }
        val effectiveCount = declaredCount ?: canonicalNumbers?.size

        return when {
            canonicalNumbers != null ->
                "count:${effectiveCount}|nums:${canonicalNumbers.joinToString(",")}"
            effectiveCount != null ->
                "count:$effectiveCount"
            else ->
                "none"
        }
    }

    private class MutableGroup(
        val identityKey: String?,
        var title: String,
        val year: Int?,
        val type: VodType,
        val season: Int?,
        var episodeCount: Int?,
        var poster: String?,
        var actors: String,
        var summary: String,
    ) {
        private val lines = ArrayList<VodSourceLine>()
        private val seenUrls = LinkedHashSet<String>()
        private val sourceNames = LinkedHashSet<String>()
        var mergedCount: Int = 0

        fun mergeWith(item: VodSearchItem) {
            mergedCount++
            if (title.isBlank()) {
                title = cleanDisplayTitle(item.title)
            }
            if (poster.isNullOrBlank() && !item.poster.isNullOrBlank()) {
                poster = item.poster
            }
            if (item.actors.length > actors.length) {
                actors = item.actors
            }
            if (item.summary.length > summary.length) {
                summary = item.summary
            }
            if (episodeCount == null && item.episodeCount != null && item.episodeCount > 0) {
                episodeCount = item.episodeCount
            }
            val displaySource = item.sourceName.ifBlank { item.sourceId }
            if (displaySource.isNotBlank()) {
                sourceNames.add(displaySource)
            }
            for (line in item.lines) {
                if (seenUrls.add(line.url)) {
                    lines.add(line)
                }
            }
        }

        fun toMergedResult(): MergedVodResult = MergedVodResult(
            identityKey = identityKey,
            title = title,
            year = year,
            type = type,
            season = season,
            episodeCount = episodeCount,
            poster = poster,
            actors = actors,
            summary = summary,
            lines = lines.toList(),
            sourceNames = sourceNames.toList(),
            mergedCount = mergedCount,
        )

        companion object {
            fun from(item: VodSearchItem, identityKey: String?): MutableGroup =
                MutableGroup(
                    identityKey = identityKey,
                    title = cleanDisplayTitle(item.title),
                    year = item.year?.takeIf { it in MIN_VALID_YEAR..MAX_VALID_YEAR },
                    type = item.type,
                    season = item.season?.takeIf { it > 0 },
                    episodeCount = item.episodeCount?.takeIf { it > 0 }
                        ?: item.lines.firstOrNull { it.episodes.isNotEmpty() }?.episodes?.size,
                    poster = item.poster,
                    actors = item.actors,
                    summary = item.summary,
                ).apply {
                    mergeWith(item)
                }

            private fun cleanDisplayTitle(raw: String): String =
                raw.trim().removeSurrounding("《", "》").trim().ifEmpty { raw.trim() }
        }
    }
}
