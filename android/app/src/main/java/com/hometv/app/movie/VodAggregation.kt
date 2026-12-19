package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import com.hometv.app.model.FamilyRules
import com.hometv.app.model.allowsVod
import com.hometv.app.search.VodIdentityMerger
import okhttp3.HttpUrl.Companion.toHttpUrl

internal object VodAggregation {
    // 部分 CMS 把网页播放器排在视频流之前，优先尝试可直接交给 Media3 的地址。
    fun directFirst(url: String): Int {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return if (path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".mpd")) 0 else 1
    }

    private fun key(title: String, year: Int?): Pair<String, Int>? {
        val name = VodIdentityMerger.normalizeTitle(title)
        return if (name.isEmpty() || year == null || year !in 1880..2100) null else name to year
    }

    // 保留首张卡片的位置，避免后到的片库改变遥控器焦点。
    private fun <T> append(wall: MutableList<T>, rows: List<T>, identify: (T) -> Pair<String, Int>?,
                           combine: (T, T) -> T) {
        val positions = mutableMapOf<Pair<String, Int>, Int>()
        wall.forEachIndexed { index, item -> identify(item)?.let { positions[it] = index } }
        for (row in rows) {
            val id = identify(row)
            val index = id?.let { positions[it] }
            if (index == null) {
                if (id != null) positions[id] = wall.size
                wall.add(row)
            } else wall[index] = combine(wall[index], row)
        }
    }

    fun movies(wall: MutableList<Movie>, rows: List<Movie>) =
        append(wall, rows, { key(it.title, it.year) }) { first, other ->
            first.copy(lines = (first.lines + other.lines).distinctBy { it.url })
        }

    fun series(wall: MutableList<Series>, rows: List<Series>) =
        append(wall, rows, { key(it.title, it.year) }) { first, other ->
            val seasons = (first.seasons + other.seasons).groupBy { it.seasonNumber }.toSortedMap()
            first.copy(seasons = seasons.values.map { group ->
                val episodes = group.flatMap { it.episodes }.groupBy { it.episodeNumber }.toSortedMap()
                group.first().copy(episodes = episodes.values.map { matches ->
                    matches.first().copy(lines = matches.flatMap { it.lines }.distinctBy { it.url })
                })
            })
        }

    // 首页各库更新不同步，播放时按片名补查当前作品，不扫描整个片库。
    fun lookup(source: CatalogSource, target: VodContentIdentity, family: FamilyRules): List<VodCandidateLine> {
        if (source.type != "cms" || key(target.title, target.year) == null) return emptyList()
        val base = source.endpoint.toHttpUrl()
        val url = base.newBuilder().setQueryParameter("ac", "detail").setQueryParameter("wd", target.title).build()
        val lines = when (target.mediaKind) {
            VodMediaKind.MOVIE -> MovieReader.searchMovies(source, url)
                .filter { family.allowsVod(it.title, it.categories.joinToString(" ")) }
                .flatMap { it.lines }
            VodMediaKind.SERIES -> SeriesReader.searchSeries(source, url)
                .filter { family.allowsVod(it.title, it.familyCategory) }
                .flatMap { series ->
                    val ep = series.findEpisode(target.seasonNumber ?: return emptyList(),
                        target.episodeNumber ?: return emptyList()) ?: return@flatMap emptyList()
                    val identity = VodContentIdentity(series.title, series.year, VodMediaKind.SERIES,
                        ep.seasonNumber, ep.episodeNumber)
                    ep.lines.map { VodCandidateLine(it.lineId, source.id, source.name, it.label, it.url, identity) }
                }
            else -> emptyList()
        }
        return lines.filter { VodFailoverIdentityGuard.verify(target, it) is VodIdentityCheckResult.Verified }
            .distinctBy { it.url }
    }
}
