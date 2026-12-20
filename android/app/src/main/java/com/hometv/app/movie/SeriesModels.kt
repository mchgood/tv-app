package com.hometv.app.movie

import kotlinx.serialization.Serializable

/**
 * 电视剧单集的一条播放线路。
 * 遵循隐私与脱敏要求：[toString] 不输出完整播放地址。
 */
@Serializable
data class EpisodeLine(
    val lineId: String,
    val sourceId: String = "",
    val label: String = "",
    val url: String,
) {
    override fun toString(): String =
        "EpisodeLine(lineId=$lineId, sourceId=$sourceId, label=$label)"
}

/**
 * 电视剧分集模型：严格要求携带正整数集号，每集可包含多条播放线路（供后续 #23 点播换源挂载）。
 */
@Serializable
data class SeriesEpisode(
    val seasonNumber: Int,
    val episodeNumber: Int,
    val title: String = "",
    val lines: List<EpisodeLine>,
) {
    init {
        require(seasonNumber >= 1) { "季号必须为正整数: $seasonNumber" }
        require(episodeNumber >= 1) { "集号必须为正整数: $episodeNumber" }
        require(lines.isNotEmpty()) { "分集至少需要一条可用播放线路" }
    }

    /** 首选播放线路地址。 */
    val primaryUrl: String
        get() = lines.first().url

    /** 面向客厅大字界面的清晰集号文案。 */
    val shortLabel: String
        get() = "第 $episodeNumber 集"

    /** 带副标题的完整集号文案。 */
    val fullLabel: String
        get() = if (title.isBlank() || title == shortLabel || title == "第${episodeNumber}集") {
            "第 $episodeNumber 集"
        } else {
            "第 $episodeNumber 集 · $title"
        }
}

/**
 * 电视剧单季模型，内部分集按集号严格升序排列。
 */
@Serializable
data class SeriesSeason(
    val seasonNumber: Int,
    val title: String = "第 $seasonNumber 季",
    val episodes: List<SeriesEpisode>,
) {
    init {
        require(seasonNumber >= 1) { "季号必须为正整数: $seasonNumber" }
        require(episodes.isNotEmpty()) { "季内至少需要一集" }
    }

    val displayTitle: String
        get() = title.ifBlank { "第 $seasonNumber 季" }

    fun findEpisode(episodeNumber: Int): SeriesEpisode? =
        episodes.firstOrNull { it.episodeNumber == episodeNumber }
}

/**
 * 电视剧作品模型：区分于电影 [Movie]，按季与分集组织内容。
 */
@Serializable
data class Series(
    val id: String,
    val title: String,
    val year: Int? = null,
    val poster: String? = null,
    val actors: String = "",
    val summary: String = "",
    val seasons: List<SeriesSeason>,
    val sourceId: String = "",
    val familyCategory: String = "",
) {
    init {
        require(title.isNotBlank()) { "剧名不能为空" }
        require(seasons.isNotEmpty()) { "电视剧至少包含一季有效分集" }
    }

    val totalEpisodeCount: Int
        get() = seasons.sumOf { it.episodes.size }

    fun defaultSeason(): SeriesSeason = seasons.first()

    fun findSeason(seasonNumber: Int): SeriesSeason? =
        seasons.firstOrNull { it.seasonNumber == seasonNumber }

    fun findEpisode(seasonNumber: Int, episodeNumber: Int): SeriesEpisode? =
        findSeason(seasonNumber)?.findEpisode(episodeNumber)

    /** 返回全剧按（季号、集号）升序排列的分集平铺列表。 */
    fun allEpisodes(): List<SeriesEpisode> =
        seasons.sortedBy { it.seasonNumber }.flatMap { season ->
            season.episodes.sortedBy { it.episodeNumber }
        }
}
