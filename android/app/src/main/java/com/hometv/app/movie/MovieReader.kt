package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/**
 * 点播作品模型（默认参数向后兼容 #18 仅含基础字段的调用方，同时实现筛选排序与多线路换源扩展）。
 */
data class Movie(
    override val title: String,
    val poster: String?,
    val actors: String,
    val summary: String,
    val url: String,
    override val categories: List<String> = emptyList(),
    override val area: String = "",
    override val year: Int? = null,
    override val updatedAtEpochSec: Long = 0L,
    override val popularity: Double = 0.0,
    override val mediaType: CatalogMediaType = CatalogMediaType.MOVIE,
    val sourceId: String = "",
    val sourceName: String = "",
    val lines: List<VodCandidateLine> = emptyList(),
    override val recommendationRank: Int? = null,
) : CatalogFilterable

object MovieReader {
    private val client get() = VodNetwork.catalog
    private val tags = Regex("<[^<>]{1,256}>")
    private val seriesTypeKeywords = listOf(
        "连续剧", "电视剧", "国产剧", "港台剧", "日韩剧", "欧美剧", "海外剧", "泰剧", "综艺", "动漫", "短剧",
    )
    private val movieSubCategoryKeywords = listOf(
        "动作片", "喜剧片", "科幻片", "爱情片", "剧情片", "战争片",
        "恐怖片", "犯罪片", "悬疑片", "奇幻片", "冒险片", "灾难片", "动画电影", "纪录片", "记录片",
    )
    private val movieParentCategoryNames = setOf("电影", "电影片")
    private val excludedCategoryKeywords = listOf(
        "伦理", "福利", "成人", "里番", "写真", "情色", "理论", "解说", "预告", "综艺", "动漫", "短剧",
    )
    private const val MIN_CMS_MOVIES_BEFORE_CATEGORY_LOOKUP = 12
    private const val MAX_CMS_CATEGORY_REQUESTS = 3

    fun read(source: CatalogSource, mediaType: CatalogMediaType = CatalogMediaType.MOVIE): List<Movie> {
        require(source.type in setOf("cms", "json"))
        val cms = source.type == "cms"
        val base = source.endpoint.toHttpUrl()
        val url = if (cms) base.newBuilder().setQueryParameter("ac", "detail").build() else base
        val root = fetchJsonObject(url)
        val initialRows = when {
            cms -> root.getValue("list").jsonArray
            mediaType == CatalogMediaType.SERIES ->
                (root["series"] ?: root["items"])?.jsonArray ?: return emptyList()
            else -> root.getValue("movies").jsonArray
        }
        val collected = LinkedHashMap<Pair<String, Int?>, Movie>()
        parseRows(initialRows, cms, base, source, mediaType).forEach { movie ->
            if (!collected.containsKey(movie.title to movie.year)) {
                collected[movie.title to movie.year] = movie
            }
        }
        // 苹果 CMS 采集站第 1 页混合更新常以剧集/短剧/综艺为主；仅当远端存在多页或满页数据时按二级电影子分类定向补拉
        if (cms && mediaType == CatalogMediaType.MOVIE &&
            collected.size < MIN_CMS_MOVIES_BEFORE_CATEGORY_LOOKUP &&
            hasMoreCmsCatalogPages(root, initialRows.size)
        ) {
            val categoryIds = runCatching { fetchMovieCategoryIds(base) }.getOrDefault(emptyList())
            for (typeId in categoryIds.take(MAX_CMS_CATEGORY_REQUESTS)) {
                if (collected.size >= 60) break
                val catUrl = base.newBuilder()
                    .setQueryParameter("ac", "detail")
                    .setQueryParameter("t", typeId)
                    .build()
                val catRows = runCatching {
                    fetchJsonObject(catUrl)["list"]?.jsonArray
                }.getOrNull() ?: continue
                parseRows(catRows, cms = true, base = base, source = source, mediaType = mediaType).forEach { movie ->
                    if (!collected.containsKey(movie.title to movie.year)) {
                        collected[movie.title to movie.year] = movie
                    }
                }
            }
        }
        return collected.values.take(100)
    }

    internal fun searchMovies(source: CatalogSource, url: okhttp3.HttpUrl): List<Movie> {
        val rows = fetchJsonObject(url)["list"] as? JsonArray ?: return emptyList()
        return parseRows(rows, true, source.endpoint.toHttpUrl(), source, CatalogMediaType.MOVIE)
    }

    private fun hasMoreCmsCatalogPages(root: JsonObject, currentSize: Int): Boolean {
        val pageCount = (root["pagecount"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 1
        val total = (root["total"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: currentSize
        return pageCount > 1 || total > currentSize || currentSize >= 15
    }

    private fun fetchJsonObject(url: okhttp3.HttpUrl): JsonObject {
        val body = client.newCall(Request.Builder().url(url).build()).execute().use {
            require(it.isSuccessful)
            val stream = requireNotNull(it.body).source()
            require(!stream.request(2_097_153))
            stream.readUtf8()
        }
        return Json.parseToJsonElement(body).jsonObject
    }

    private fun fetchMovieCategoryIds(base: okhttp3.HttpUrl): List<String> {
        val listUrl = base.newBuilder().setQueryParameter("ac", "list").build()
        val classes = fetchJsonObject(listUrl)["class"] as? JsonArray ?: return emptyList()
        val subIds = mutableListOf<String>()
        val parentIds = mutableListOf<String>()
        for (el in classes) {
            val obj = el as? JsonObject ?: continue
            val id = (obj["type_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val name = (obj["type_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (id.isEmpty() || name.isEmpty()) continue
            if (excludedCategoryKeywords.any(name::contains)) continue
            when {
                movieSubCategoryKeywords.any(name::contains) -> subIds.add(id)
                name in movieParentCategoryNames -> parentIds.add(id)
            }
        }
        return if (subIds.isNotEmpty()) subIds else parentIds
    }

    private fun parseRows(
        rows: JsonArray,
        cms: Boolean,
        base: okhttp3.HttpUrl,
        source: CatalogSource,
        mediaType: CatalogMediaType,
    ): List<Movie> {
        fun resolve(raw: String) = raw.takeIf { it.isNotBlank() }?.let { base.resolve(it) }
            ?.takeIf { it.scheme in setOf("http", "https") && it.username.isEmpty() && it.password.isEmpty() }
            ?.toString()

        val sourceDisplayName = source.name.ifBlank { source.id }

        return rows.asSequence().mapIndexedNotNull { itemIndex, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            fun field(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val title = field(if (cms) "vod_name" else "title").take(120)
            if (title.isBlank()) return@mapIndexedNotNull null

            val metadata = if (cms) {
                CatalogMetadataParser.parseCms(obj)
            } else {
                CatalogMetadataParser.parseJson(obj)
            }
            val itemIdentity = VodContentIdentity(
                title = title,
                year = metadata.year,
                mediaKind = VodMediaKind.fromCatalogMediaType(mediaType),
            )

            val collectedLines = mutableListOf<VodCandidateLine>()
            val seenUrls = LinkedHashSet<String>()
            fun addLine(lineId: String, label: String, rawUrl: String) {
                val resolved = resolve(rawUrl) ?: return
                if (!seenUrls.add(resolved)) return
                collectedLines.add(
                    VodCandidateLine(
                        lineId = lineId.take(64),
                        sourceId = source.id,
                        sourceName = sourceDisplayName,
                        label = label.ifBlank { "线路${collectedLines.size + 1}" }.take(40),
                        url = resolved,
                        identity = itemIdentity,
                    ),
                )
            }

            if (cms) {
                val typeName = field("type_name")
                val playUrl = field("vod_play_url")
                val playFroms = field("vod_play_from").split("$$$").map { it.trim() }
                val isExplicitMovieType = (movieSubCategoryKeywords.any(typeName::contains) || typeName in movieParentCategoryNames) &&
                    !seriesTypeKeywords.any(typeName::contains)
                val isSeriesItem = seriesTypeKeywords.any(typeName::contains) || (!isExplicitMovieType && '#' in playUrl)
                when (mediaType) {
                    CatalogMediaType.MOVIE -> {
                        if (isSeriesItem) return@mapIndexedNotNull null
                        playUrl.split("$$$").forEachIndexed { groupIdx, group ->
                            if (group.isBlank()) return@forEachIndexed
                            val segments = if ('#' in group) group.split('#') else listOf(group)
                            segments.forEachIndexed { segIdx, segment ->
                                if (segment.isBlank()) return@forEachIndexed
                                val dollarIdx = segment.indexOf('$')
                                val segLabel = if (dollarIdx > 0) segment.substring(0, dollarIdx).trim() else ""
                                val rawAddr = if (dollarIdx >= 0) segment.substring(dollarIdx + 1).trim() else segment.trim()
                                val fromName = playFroms.getOrNull(groupIdx).orEmpty()
                                val lineLabel = when {
                                    fromName.isNotBlank() && segLabel.isNotBlank() && segments.size > 1 -> "$fromName · $segLabel"
                                    fromName.isNotBlank() -> fromName
                                    else -> segLabel
                                }
                                addLine(
                                    lineId = "${source.id.ifBlank { "cms" }}-m$itemIndex-l${groupIdx + 1}-${segIdx + 1}",
                                    label = lineLabel,
                                    rawUrl = rawAddr,
                                )
                            }
                        }
                    }
                    CatalogMediaType.SERIES -> {
                        if (!isSeriesItem) return@mapIndexedNotNull null
                        playUrl.split("$$$").forEachIndexed { groupIdx, group ->
                            val firstSeg = group.split('#').firstOrNull { it.isNotBlank() } ?: return@forEachIndexed
                            val rawAddr = firstSeg.substringAfter('$').trim()
                            val lineLabel = playFroms.getOrNull(groupIdx).orEmpty()
                            addLine(
                                lineId = "${source.id.ifBlank { "cms" }}-s$itemIndex-l${groupIdx + 1}",
                                label = lineLabel,
                                rawUrl = rawAddr,
                            )
                        }
                    }
                }
            } else {
                val primaryRaw = field("url").ifBlank {
                    val episodes = obj["episodes"] as? JsonArray
                    val firstEp = episodes?.firstOrNull() as? JsonObject
                    (firstEp?.get("url") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                }
                if (primaryRaw.isNotBlank()) {
                    addLine(
                        lineId = "${source.id.ifBlank { "json" }}-$itemIndex-l1",
                        label = field("lineLabel").ifBlank { "默认线路" },
                        rawUrl = primaryRaw,
                    )
                }
                (obj["lines"] as? JsonArray)?.forEachIndexed { lineIdx, lineEl ->
                    val lineObj = lineEl as? JsonObject ?: return@forEachIndexed
                    val lineUrl = (lineObj["url"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    val lineLabel = (lineObj["label"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    val lineId = (lineObj["id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                        .ifBlank { "${source.id.ifBlank { "json" }}-$itemIndex-l${collectedLines.size + 1}" }
                    addLine(lineId = lineId, label = lineLabel.ifBlank { "线路${lineIdx + 1}" }, rawUrl = lineUrl)
                }
                (obj["urls"] as? JsonArray)?.forEachIndexed { lineIdx, urlEl ->
                    val lineUrl = (urlEl as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                    addLine(
                        lineId = "${source.id.ifBlank { "json" }}-$itemIndex-u${lineIdx + 1}",
                        label = "线路${collectedLines.size + 1}",
                        rawUrl = lineUrl,
                    )
                }
            }

            if (cms) collectedLines.sortBy { VodAggregation.directFirst(it.url) }
            val primaryLine = collectedLines.firstOrNull() ?: return@mapIndexedNotNull null
            Movie(
                title = title,
                poster = resolve(field(if (cms) "vod_pic" else "poster")),
                actors = field(if (cms) "vod_actor" else "actors").take(300),
                summary = field(if (cms) "vod_content" else "summary").take(4000).replace(tags, ""),
                url = primaryLine.url,
                categories = metadata.categories,
                area = metadata.area,
                year = metadata.year,
                updatedAtEpochSec = metadata.updatedAtEpochSec,
                popularity = metadata.popularity,
                mediaType = mediaType,
                sourceId = source.id,
                sourceName = sourceDisplayName,
                lines = collectedLines.toList(),
            )
        }.take(100).toList()
    }
}
