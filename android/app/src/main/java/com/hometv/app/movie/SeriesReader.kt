package com.hometv.app.movie

import com.hometv.app.model.familyCategories

import com.hometv.app.model.CatalogSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * 电视剧片库读取器：
 * 兼容苹果 CMS（vod_play_url 多集多线路）与自定义 JSON（series / seasons / episodes 数组），
 * 与 [MovieReader] 清晰分离电影与电视剧，禁止执行远程插件或携带凭据的地址。
 */
object SeriesReader {
    private val client get() = VodNetwork.catalog

    private val htmlTagRegex = Regex("<[^<>]{1,256}>")
    private val seriesTypeHints = listOf(
        "连续剧", "电视剧", "剧集", "国产剧", "港台剧", "日韩剧",
        "欧美剧", "美剧", "韩剧", "日剧", "台剧", "港剧", "泰剧",
        "海外剧", "短剧", "综艺", "动漫",
    )
    private val seriesSubCategoryKeywords = listOf(
        "国产剧", "大陆剧", "港台剧", "香港剧", "台湾剧", "欧美剧", "日韩剧", "韩国剧", "日本剧", "海外剧", "泰国剧",
    )
    private val seriesParentCategoryNames = setOf("连续剧", "电视剧", "剧集")
    private val excludedCategoryKeywords = listOf(
        "伦理", "福利", "成人", "里番", "写真", "情色", "理论", "解说", "预告",
    )
    private val movieOnlyTypeHints = listOf(
        "电影", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片", "纪录片",
    )
    private const val MIN_CMS_SERIES_BEFORE_CATEGORY_LOOKUP = 12
    private const val MAX_CMS_CATEGORY_REQUESTS = 2

    fun read(source: CatalogSource): List<Series> {
        require(source.type in setOf("cms", "json"))
        val cms = source.type == "cms"
        val base = source.endpoint.toHttpUrl()
        val url = if (cms) base.newBuilder().setQueryParameter("ac", "detail").build() else base
        val root = fetchJsonObject(url) ?: return emptyList()
        if (!cms) {
            return parseJsonRoot(root, base, source)
        }
        val collected = LinkedHashMap<Pair<String, Int?>, Series>()
        parseCmsRoot(root, base, source).forEach { item ->
            if (!collected.containsKey(item.title to item.year)) {
                collected[item.title to item.year] = item
            }
        }
        // 若 CMS 多页站点首页剧集不足，按二级电视剧子分类定向补拉
        val initialCount = (root["list"] as? JsonArray)?.size ?: 0
        if (collected.size < MIN_CMS_SERIES_BEFORE_CATEGORY_LOOKUP && hasMoreCmsCatalogPages(root, initialCount)) {
            val categoryIds = runCatching { fetchSeriesCategoryIds(base) }.getOrDefault(emptyList())
            for (typeId in categoryIds.take(MAX_CMS_CATEGORY_REQUESTS)) {
                if (collected.size >= 60) break
                val catUrl = base.newBuilder()
                    .setQueryParameter("ac", "detail")
                    .setQueryParameter("t", typeId)
                    .build()
                val catRoot = runCatching { fetchJsonObject(catUrl) }.getOrNull() ?: continue
                parseCmsRoot(catRoot, base, source).forEach { item ->
                    if (!collected.containsKey(item.title to item.year)) {
                        collected[item.title to item.year] = item
                    }
                }
            }
        }
        return collected.values.take(100)
    }

    internal fun searchSeries(source: CatalogSource, url: HttpUrl): List<Series> =
        fetchJsonObject(url)?.let { parseCmsRoot(it, source.endpoint.toHttpUrl(), source) }.orEmpty()

    private fun hasMoreCmsCatalogPages(root: JsonObject, currentSize: Int): Boolean {
        val pageCount = (root["pagecount"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1
        val total = (root["total"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: currentSize
        return pageCount > 1 || total > currentSize || currentSize >= 15
    }

    private fun fetchJsonObject(url: HttpUrl): JsonObject? {
        val body = client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            require(response.isSuccessful)
            val stream = requireNotNull(response.body).source()
            require(!stream.request(2_097_153))
            stream.readUtf8()
        }
        return Json.parseToJsonElement(body) as? JsonObject
    }

    private fun fetchSeriesCategoryIds(base: HttpUrl): List<String> {
        val listUrl = base.newBuilder().setQueryParameter("ac", "list").build()
        val classes = fetchJsonObject(listUrl)?.get("class") as? JsonArray ?: return emptyList()
        val subIds = mutableListOf<String>()
        val parentIds = mutableListOf<String>()
        for (el in classes) {
            val obj = el as? JsonObject ?: continue
            val id = (obj["type_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val name = (obj["type_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) continue
            if (excludedCategoryKeywords.any(name::contains)) continue
            when {
                seriesSubCategoryKeywords.any(name::contains) -> subIds.add(id)
                name in seriesParentCategoryNames -> parentIds.add(id)
            }
        }
        return if (subIds.isNotEmpty()) subIds else parentIds
    }

    private fun parseCmsRoot(
        root: JsonObject,
        base: HttpUrl,
        source: CatalogSource,
    ): List<Series> {
        val rows = root["list"] as? JsonArray ?: return emptyList()
        return rows.asSequence().mapIndexedNotNull { index, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            val title = obj.stringField("vod_name").take(120)
            if (title.isBlank()) return@mapIndexedNotNull null

            val typeName = obj.stringField("type_name")
            val playUrlRaw = obj.stringField("vod_play_url")
            val playFromRaw = obj.stringField("vod_play_from")
            val hasMultiEpisodeDelimiter = '#' in playUrlRaw
            val isExplicitSeriesType = seriesTypeHints.any { typeName.contains(it) }
            val isExplicitMovieType = movieOnlyTypeHints.any { typeName.contains(it) } && !isExplicitSeriesType

            // 显式电影类目且无多集结构时归电影，不混入电视剧
            if (isExplicitMovieType && !hasMultiEpisodeDelimiter) {
                return@mapIndexedNotNull null
            }

            val explicitSeason = obj.intField("vod_season") ?: obj.intField("season")
            val defaultSeason = SeriesEpisodeParser.inferDefaultSeason(title, explicitSeason)
            val seasons = SeriesEpisodeParser.parseCmsPlayUrls(
                playUrlRaw = playUrlRaw,
                playFromRaw = playFromRaw,
                defaultSeasonNumber = defaultSeason,
                sourceId = source.id,
                urlResolver = { raw -> SeriesEpisodeParser.resolveSafeHttpUrl(base, raw) },
            )
            if (seasons.isEmpty()) return@mapIndexedNotNull null

            val totalEps = seasons.sumOf { it.episodes.size }
            // 若未声明剧集类目且只有单集，要求有明确多集分隔符或剧集类目标记，避免误吞电影
            if (!isExplicitSeriesType && !hasMultiEpisodeDelimiter && totalEps <= 1) {
                return@mapIndexedNotNull null
            }

            val rawId = obj.stringField("vod_id").ifBlank { "cms-${source.id}-$index-$title" }
            Series(
                familyCategory = obj.familyCategories(),
                id = "${source.id}:$rawId".take(128),
                title = title,
                year = obj.stringField("vod_year").take(4).toIntOrNull()?.takeIf { it in 1900..2100 },
                poster = SeriesEpisodeParser.resolveSafeHttpUrl(base, obj.stringField("vod_pic")),
                actors = obj.stringField("vod_actor").take(300),
                summary = obj.stringField("vod_content").take(4000).replace(htmlTagRegex, "").trim(),
                seasons = seasons,
                sourceId = source.id,
            )
        }.take(100).toList()
    }

    private fun parseJsonRoot(
        root: JsonObject,
        base: HttpUrl,
        source: CatalogSource,
    ): List<Series> {
        val rows = (root["series"] as? JsonArray) ?: return emptyList()
        return rows.asSequence().mapIndexedNotNull { index, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            val title = obj.stringField("title").take(120)
            if (title.isBlank()) return@mapIndexedNotNull null

            val defaultSeason = SeriesEpisodeParser.inferDefaultSeason(title, obj.intField("season"))
            val bucket = linkedMapOf<Pair<Int, Int>, SeriesEpisodeParser.MutableEpisodeBuilder>()
            val seasonTitles = mutableMapOf<Int, String>()

            val seasonsArray = obj["seasons"] as? JsonArray
            if (seasonsArray != null) {
                seasonsArray.forEach { seasonEl ->
                    val seasonObj = seasonEl as? JsonObject ?: return@forEach
                    val seasonNum = seasonObj.intField("season")
                        ?: seasonObj.intField("seasonNumber")
                        ?: seasonObj.intField("number")
                        ?: return@forEach
                    if (seasonNum !in 1..999) return@forEach
                    val sTitle = seasonObj.stringField("title").take(60)
                    if (sTitle.isNotBlank()) seasonTitles[seasonNum] = sTitle
                    val eps = seasonObj["episodes"] as? JsonArray ?: return@forEach
                    collectJsonEpisodes(eps, seasonNum, base, source.id, bucket)
                }
            } else {
                val eps = obj["episodes"] as? JsonArray ?: return@mapIndexedNotNull null
                collectJsonEpisodes(eps, defaultSeason, base, source.id, bucket)
            }

            val seasons = SeriesEpisodeParser.buildSortedSeasons(bucket.values, seasonTitles)
            if (seasons.isEmpty()) return@mapIndexedNotNull null

            val rawId = obj.stringField("id").ifBlank { "json-${source.id}-$index-$title" }
            Series(
                familyCategory = obj.familyCategories(),
                id = "${source.id}:$rawId".take(128),
                title = title,
                year = obj.intField("year")?.takeIf { it in 1900..2100 },
                poster = SeriesEpisodeParser.resolveSafeHttpUrl(base, obj.stringField("poster")),
                actors = obj.stringField("actors").take(300),
                summary = obj.stringField("summary").take(4000).replace(htmlTagRegex, "").trim(),
                seasons = seasons,
                sourceId = source.id,
            )
        }.take(100).toList()
    }

    private fun collectJsonEpisodes(
        episodesArray: JsonArray,
        defaultSeasonNumber: Int,
        base: HttpUrl,
        sourceId: String,
        bucket: MutableMap<Pair<Int, Int>, SeriesEpisodeParser.MutableEpisodeBuilder>,
    ) {
        episodesArray.forEach { epEl ->
            val epObj = epEl as? JsonObject ?: return@forEach
            val epNum = epObj.intField("episode")
                ?: epObj.intField("episodeNumber")
                ?: epObj.intField("number")
                ?: return@forEach // 严禁丢失集号或编造集号
            if (epNum !in 1..9999) return@forEach

            val seasonNum = epObj.intField("season")
                ?: epObj.intField("seasonNumber")
                ?: defaultSeasonNumber
            if (seasonNum !in 1..999) return@forEach

            val collectedLines = mutableListOf<EpisodeLine>()

            // 单线路 url 字段
            val directUrl = SeriesEpisodeParser.resolveSafeHttpUrl(base, epObj.stringField("url"))
            if (directUrl != null) {
                collectedLines.add(
                    EpisodeLine(
                        lineId = "${sourceId.ifBlank { "json" }}-s${seasonNum}e$epNum-l1",
                        sourceId = sourceId,
                        label = epObj.stringField("lineLabel").ifBlank { "默认线路" }.take(40),
                        url = directUrl,
                    ),
                )
            }

            // 多线路 lines 数组
            val linesArray = epObj["lines"] as? JsonArray
            linesArray?.forEachIndexed { lineIdx, lineEl ->
                val lineObj = lineEl as? JsonObject ?: return@forEachIndexed
                val lineUrl = SeriesEpisodeParser.resolveSafeHttpUrl(base, lineObj.stringField("url"))
                    ?: return@forEachIndexed
                if (collectedLines.any { it.url == lineUrl }) return@forEachIndexed
                val lineId = lineObj.stringField("id").ifBlank {
                    "${sourceId.ifBlank { "json" }}-s${seasonNum}e$epNum-l${collectedLines.size + 1}"
                }
                val label = lineObj.stringField("label").ifBlank { "线路${lineIdx + 1}" }.take(40)
                collectedLines.add(
                    EpisodeLine(
                        lineId = lineId.take(64),
                        sourceId = sourceId,
                        label = label,
                        url = lineUrl,
                    ),
                )
            }

            if (collectedLines.isEmpty()) return@forEach

            val key = seasonNum to epNum
            val builder = bucket.getOrPut(key) {
                SeriesEpisodeParser.MutableEpisodeBuilder(seasonNumber = seasonNum, episodeNumber = epNum)
            }
            val epTitle = epObj.stringField("title").take(80)
            if (builder.subtitle.isBlank() && epTitle.isNotBlank()) {
                builder.subtitle = epTitle
            }
            collectedLines.forEach { line ->
                if (builder.lines.none { it.url == line.url }) {
                    builder.lines.add(line)
                }
            }
        }
    }

    private fun JsonObject.stringField(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.intField(key: String): Int? =
        (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }
}
