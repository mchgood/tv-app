package com.hometv.app.movie

import android.widget.ImageView
import coil.load
import com.hometv.app.model.CatalogSource
import com.hometv.app.model.FamilyRules
import com.hometv.app.model.allowsVod
import com.hometv.app.search.VodIdentityMerger
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

private const val REFERER = "https://m.douban.com/"
private const val AGENT = "Mozilla/5.0 (Linux; Android 6.0) AppleWebKit/537.36 Chrome/118.0.0.0 Mobile Safari/537.36"

private fun posterUrl(raw: String?): String? = raw?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.host.endsWith(".doubanio.com") && it.username.isEmpty() && it.password.isEmpty()
}?.toString()

internal fun ImageView.loadPoster(url: String?) {
    load(url) {
        if (posterUrl(url) != null) {
            addHeader("Referer", REFERER)
            addHeader("User-Agent", AGENT)
        }
    }
}

/** 展示数据与播放地址分离。推荐卡片不能直接交给播放器或收藏。 */
internal object DoubanRecommendations {
    private val client = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false).build()

    fun read(type: CatalogMediaType): List<Movie> {
        val collection = if (type == CatalogMediaType.MOVIE) "movie_hot_gaia" else "tv_hot"
        val request = Request.Builder()
            .url("${REFERER}rexxar/api/v2/subject_collection/$collection/items?start=0&count=40")
            .header("Referer", REFERER).header("User-Agent", AGENT).build()
        return client.newCall(request).execute().use {
            require(it.isSuccessful)
            val body = requireNotNull(it.body).source()
            require(!body.request(2_097_153))
            parse(body.readUtf8(), type)
        }
    }

    private fun JsonObject.field(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    fun parse(text: String, type: CatalogMediaType): List<Movie> {
        val rows = Json.parseToJsonElement(text).jsonObject["subject_collection_items"] as? JsonArray
            ?: return emptyList()
        val expected = if (type == CatalogMediaType.MOVIE) "movie" else "tv"
        return rows.mapIndexedNotNull { index, element ->
            val row = element as? JsonObject ?: return@mapIndexedNotNull null
            val title = row.field("title")
            if (title.isEmpty() || row.field("type") != expected) return@mapIndexedNotNull null
            val fields = row.field("card_subtitle").split("/").map(String::trim)
            val year = (row.field("year").ifEmpty { fields.first() }).toIntOrNull()
                ?.takeIf { it in 1880..2100 } ?: return@mapIndexedNotNull null
            val image = (row["cover"] as? JsonObject)?.field("url")
                ?: (row["pic"] as? JsonObject)?.field("normal")
            val rating = (row["rating"] as? JsonObject)?.field("value")?.toDoubleOrNull()
                ?.takeIf { it in 0.0..10.0 } ?: 0.0
            Movie(
                title, posterUrl(image), fields.getOrNull(4).orEmpty(),
                row.field("comment").ifEmpty { row.field("info") }.take(2000), url = "",
                categories = fields.getOrNull(2).orEmpty().split(" ").filter(String::isNotBlank),
                area = fields.getOrNull(1).orEmpty(), year = year, mediaType = type,
                popularity = rating, recommendationRank = index,
            )
        }.distinctBy { it.title to it.year }.take(40)
    }
}

/** 只在观众选中推荐后查找。一部翻拍作品不能替代另一部同名作品。 */
internal class RecommendationMatches(private val card: Movie, private val family: FamilyRules) {
    val movies = mutableListOf<Movie>()
    val shows = mutableListOf<Series>()

    private fun matches(title: String, year: Int?) = year != null && year == card.year &&
        VodIdentityMerger.normalizeTitle(title) == VodIdentityMerger.normalizeTitle(card.title)

    fun query(source: CatalogSource): RecommendationMatches {
        val url = source.endpoint.toHttpUrl().newBuilder()
        if (source.type == "cms") url.setQueryParameter("ac", "detail")
        val search = url.setQueryParameter("wd", card.title).build()
        if (card.mediaType == CatalogMediaType.MOVIE) {
            val rows = if (source.type == "cms") MovieReader.searchMovies(source, search)
                else MovieReader.read(source.copy(endpoint = search.toString()))
            movies.addAll(rows.filter { matches(it.title, it.year) && family.allowsVod(it.title, it.categories.joinToString(" ")) })
        } else {
            val rows = if (source.type == "cms") SeriesReader.searchSeries(source, search)
                else SeriesReader.read(source.copy(endpoint = search.toString()))
            shows.addAll(rows.filter { matches(it.title, it.year) && family.allowsVod(it.title, it.familyCategory) })
        }
        return this
    }
}
