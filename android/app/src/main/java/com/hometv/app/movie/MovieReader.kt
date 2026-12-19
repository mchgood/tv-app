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
 * 点播作品模型（默认参数向后兼容 #18 仅含基础字段的调用方，同时实现筛选排序接口）。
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
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()

        return rows.asSequence().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            fun field(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val title = field(if (cms) "vod_name" else "title")
            if (title.isBlank()) return@mapNotNull null

            val address = if (cms) {
                val typeName = field("type_name")
                val playUrl = field("vod_play_url")
                val isSeriesItem = seriesTypeKeywords.any(typeName::contains) || '#' in playUrl
                when (mediaType) {
                    CatalogMediaType.MOVIE -> {
                        if (isSeriesItem) return@mapNotNull null
                        playUrl.split("$$$").firstOrNull { it.isNotBlank() && '#' !in it }
                            ?.substringAfter('$').orEmpty()
                    }
                    CatalogMediaType.SERIES -> {
                        if (!isSeriesItem) return@mapNotNull null
                        playUrl.split("$$$").firstNotNullOfOrNull { line ->
                            line.split('#').firstOrNull { it.isNotBlank() }?.substringAfter('$')
                        }.orEmpty()
                    }
                }
            } else {
                field("url").ifBlank {
                    val episodes = obj["episodes"] as? JsonArray
                    val firstEp = episodes?.firstOrNull() as? JsonObject
                    (firstEp?.get("url") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                }
            }

            val resolvedUrl = resolve(address) ?: return@mapNotNull null
            val metadata = if (cms) {
                CatalogMetadataParser.parseCms(obj)
            } else {
                CatalogMetadataParser.parseJson(obj)
            }
            Movie(
                title = title.take(120),
                poster = resolve(field(if (cms) "vod_pic" else "poster")),
                actors = field(if (cms) "vod_actor" else "actors").take(300),
                summary = field(if (cms) "vod_content" else "summary").take(4000).replace(tags, ""),
                url = resolvedUrl,
                categories = metadata.categories,
                area = metadata.area,
                year = metadata.year,
                updatedAtEpochSec = metadata.updatedAtEpochSec,
                popularity = metadata.popularity,
                mediaType = mediaType,
            )
        }.take(100).toList()
    }
}
