package com.hometv.app.movie

import com.hometv.app.model.CatalogSource
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

data class Movie(val title: String, val poster: String?, val actors: String, val summary: String, val url: String)

object MovieReader {
    private val client = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false).build()
    private val tags = Regex("<[^<>]{1,256}>")

    fun read(source: CatalogSource): List<Movie> {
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
        val rows = Json.parseToJsonElement(body).jsonObject.getValue(if (cms) "list" else "movies").jsonArray
        fun resolve(raw: String) = raw.takeIf { it.isNotBlank() }?.let { base.resolve(it) }
            ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()

        return rows.asSequence().mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            fun field(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val title = field(if (cms) "vod_name" else "title")
            if (title.isBlank()) return@mapNotNull null
            val address = if (cms) {
                val type = field("type_name")
                if (listOf("连续剧", "电视剧", "综艺", "动漫", "短剧").any(type::contains)) return@mapNotNull null
                field("vod_play_url").split("$$$").firstOrNull { it.isNotBlank() && '#' !in it }
                    ?.substringAfter('$').orEmpty()
            } else field("url")
            Movie(
                title.take(120), resolve(field(if (cms) "vod_pic" else "poster")),
                field(if (cms) "vod_actor" else "actors").take(300),
                field(if (cms) "vod_content" else "summary").take(4000).replace(tags, ""),
                resolve(address) ?: return@mapNotNull null,
            )
        }.take(100).toList()
    }
}
