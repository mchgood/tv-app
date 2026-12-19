package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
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
) : CatalogFilterable

object MovieReader {
    private val client = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false).build()
    private val tags = Regex("<[^<>]{1,256}>")
    private val seriesTypeKeywords = listOf(
        "连续剧", "电视剧", "国产剧", "港台剧", "日韩剧", "欧美剧", "海外剧", "泰剧", "综艺", "动漫", "短剧",
    )

    fun read(source: CatalogSource, mediaType: CatalogMediaType = CatalogMediaType.MOVIE): List<Movie> {
        require(source.type in setOf("cms", "json"))
        val cms = source.type == "cms"
        val base = source.endpoint.toHttpUrl()
        val url = if (cms) base.newBuilder().setQueryParameter("ac", "detail").build() else base
        val body = client.newCall(Request.Builder().url(url).build()).execute().use {
            require(it.isSuccessful)
            val stream = requireNotNull(it.body).source()
            require(!stream.request(2_097_153))
            stream.readUtf8()
        }
        val root = Json.parseToJsonElement(body).jsonObject
        val rows = when {
            cms -> root.getValue("list").jsonArray
            mediaType == CatalogMediaType.SERIES ->
                (root["series"] ?: root["items"])?.jsonArray ?: return emptyList()
            else -> root.getValue("movies").jsonArray
        }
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
                val isSeriesItem = seriesTypeKeywords.any(typeName::contains) || '#' in playUrl
                when (mediaType) {
                    CatalogMediaType.MOVIE -> {
                        if (isSeriesItem) return@mapIndexedNotNull null
                        playUrl.split("$$$").forEachIndexed { groupIdx, group ->
                            if (group.isBlank() || '#' in group) return@forEachIndexed
                            val dollarIdx = group.indexOf('$')
                            val segLabel = if (dollarIdx > 0) group.substring(0, dollarIdx).trim() else ""
                            val rawAddr = if (dollarIdx >= 0) group.substring(dollarIdx + 1).trim() else group.trim()
                            val lineLabel = playFroms.getOrNull(groupIdx).orEmpty().ifBlank { segLabel }
                            addLine(
                                lineId = "${source.id.ifBlank { "cms" }}-m$itemIndex-l${groupIdx + 1}",
                                label = lineLabel,
                                rawUrl = rawAddr,
                            )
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
