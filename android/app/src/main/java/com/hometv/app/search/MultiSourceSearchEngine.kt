package com.hometv.app.search

import com.hometv.app.model.familyCategories
import com.hometv.app.model.allowsVod
import com.hometv.app.model.CatalogSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 单个片库在一次多源检索中的执行状态（脱敏，不包含完整请求地址或凭据）。
 */
enum class SourceOutcome {
    SUCCESS,
    TIMEOUT,
    FAILED,
}

data class SourceSearchStatus(
    val sourceId: String,
    val sourceName: String,
    val outcome: SourceOutcome,
    val matchedCount: Int = 0,
)

/**
 * 多源并发影视搜索结果汇总。
 */
data class MultiSourceSearchResult(
    val keyword: String,
    val results: List<MergedVodResult>,
    val sourceStatuses: List<SourceSearchStatus>,
) {
    val degradedSources: List<String> = sourceStatuses
        .filter { it.outcome != SourceOutcome.SUCCESS }
        .map { it.sourceName.ifBlank { it.sourceId } }

    val isPartialFailure: Boolean =
        degradedSources.isNotEmpty() && sourceStatuses.any { it.outcome == SourceOutcome.SUCCESS }

    val allSourcesFailed: Boolean =
        sourceStatuses.isNotEmpty() && sourceStatuses.all { it.outcome != SourceOutcome.SUCCESS }
}

/**
 * 多源影视并发搜索引擎（票据 #21 / Q12 / Q17 / Q45 / A07 / A08）：
 * - 并发检索所有已启用片库（支持苹果 CMS `?ac=detail&wd=` 与自定义 JSON 接口）；
 * - 远端搜索返回空时自动回退拉取列表并在本机使用 [PinyinMatcher] 执行拼音首字母/中英数字过滤；
 * - 通过 `supervisorScope` + 单源超时（并主动取消底层 OkHttp Call）隔离单片库故障与超时；
 * - 通过 [VodIdentityMerger] 按严格身份边界合并作品并保留全部来源线路；
 * - 严格拒绝非 HTTP(S) 与含凭据地址，不执行任何远程插件，并支持家庭禁用词过滤。
 */
class MultiSourceSearchEngine(
    okHttpClient: OkHttpClient,
    private val perSourceTimeoutMs: Long = DEFAULT_PER_SOURCE_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxItemsPerSource: Int = DEFAULT_MAX_ITEMS_PER_SOURCE,
) {
    private val client: OkHttpClient = okHttpClient.newBuilder()
        .callTimeout(perSourceTimeoutMs.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun search(
        keyword: String,
        sources: List<CatalogSource>,
        blockedKeywords: List<String> = emptyList(),
        blockedCategories: List<String> = emptyList(),
    ): MultiSourceSearchResult {
        val trimmedKeyword = keyword.trim()
        if (trimmedKeyword.isEmpty() || sources.isEmpty()) {
            return MultiSourceSearchResult(
                keyword = trimmedKeyword,
                results = emptyList(),
                sourceStatuses = emptyList(),
            )
        }

        val normalizedBlockedWords = blockedKeywords
            .map { PinyinMatcher.normalizeForSearch(it) }
            .filter { it.isNotEmpty() }
        val normalizedBlockedCategories = blockedCategories
            .map { PinyinMatcher.normalizeForSearch(it) }
            .filter { it.isNotEmpty() }

        return supervisorScope {
            val deferred = sources.map { source ->
                async(ioDispatcher) {
                    querySingleSource(
                        source = source,
                        keyword = trimmedKeyword,
                        blockedWords = normalizedBlockedWords,
                        blockedCategories = normalizedBlockedCategories,
                    )
                }
            }
            val outcomes = deferred.awaitAll()
            val allItems = outcomes.flatMap { it.items }
            val merged = VodIdentityMerger.merge(allItems)
            MultiSourceSearchResult(
                keyword = trimmedKeyword,
                results = merged,
                sourceStatuses = outcomes.map { it.status },
            )
        }
    }

    private suspend fun querySingleSource(
        source: CatalogSource,
        keyword: String,
        blockedWords: List<String>,
        blockedCategories: List<String>,
    ): SingleSourceOutcome {
        val displayName = source.name.ifBlank { source.id }
        if (source.type !in SUPPORTED_TYPES) {
            return SingleSourceOutcome(
                status = SourceSearchStatus(source.id, displayName, SourceOutcome.FAILED),
                items = emptyList(),
            )
        }
        val baseUrl = source.endpoint.toHttpUrlOrNull()
            ?.takeIf { isSafeHttpUrl(it) }
            ?: return SingleSourceOutcome(
                status = SourceSearchStatus(source.id, displayName, SourceOutcome.FAILED),
                items = emptyList(),
            )

        return try {
            val matchedItems = withTimeout(perSourceTimeoutMs) {
                fetchAndFilterSource(
                    source = source,
                    baseUrl = baseUrl,
                    keyword = keyword,
                    blockedWords = blockedWords,
                    blockedCategories = blockedCategories,
                )
            }
            SingleSourceOutcome(
                status = SourceSearchStatus(source.id, displayName, SourceOutcome.SUCCESS, matchedItems.size),
                items = matchedItems,
            )
        } catch (_: TimeoutCancellationException) {
            SingleSourceOutcome(
                status = SourceSearchStatus(source.id, displayName, SourceOutcome.TIMEOUT),
                items = emptyList(),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            SingleSourceOutcome(
                status = SourceSearchStatus(source.id, displayName, SourceOutcome.FAILED),
                items = emptyList(),
            )
        }
    }

    private suspend fun fetchAndFilterSource(
        source: CatalogSource,
        baseUrl: HttpUrl,
        keyword: String,
        blockedWords: List<String>,
        blockedCategories: List<String>,
    ): List<VodSearchItem> {
        val isCms = source.type == "cms"
        val queryUrl = if (isCms) {
            baseUrl.newBuilder()
                .setQueryParameter("ac", "detail")
                .setQueryParameter("wd", keyword)
                .build()
        } else {
            baseUrl.newBuilder()
                .setQueryParameter("wd", keyword)
                .build()
        }

        val primaryBody = executeGet(queryUrl)
        var parsed = parseCatalogResponse(source, baseUrl, primaryBody, blockedCategories)

        // 若远端 `?wd=` 未返回记录（例如片库不支持拼音首字母 `ZHZ` 查询），自动兜底拉取列表并在本机按标题/首字母过滤
        if (parsed.isEmpty()) {
            val fallbackUrl = if (isCms) {
                baseUrl.newBuilder().setQueryParameter("ac", "detail").build()
            } else {
                baseUrl
            }
            if (fallbackUrl != queryUrl) {
                val fallbackBody = runCatching { executeGet(fallbackUrl) }.getOrNull()
                if (!fallbackBody.isNullOrBlank()) {
                    parsed = parseCatalogResponse(source, baseUrl, fallbackBody, blockedCategories)
                }
            }
        }

        return parsed
            .asSequence()
            .filter { item -> PinyinMatcher.matches(item.title, keyword) }
            .filterNot { item -> isBlockedByKeywords(item, blockedWords) }
            .take(maxItemsPerSource)
            .toList()
    }

    private suspend fun executeGet(url: HttpUrl): String {
        val request = Request.Builder().url(url).get().build()
        val call = client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) {
                            cont.resumeWithException(e)
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            response.use { res ->
                                if (!res.isSuccessful) {
                                    if (cont.isActive) {
                                        cont.resumeWithException(IOException("HTTP ${res.code}"))
                                    }
                                    return
                                }
                                val body = res.body ?: run {
                                    if (cont.isActive) cont.resume("")
                                    return
                                }
                                val buffered = body.source()
                                if (buffered.request(MAX_RESPONSE_BYTES + 1L)) {
                                    if (cont.isActive) {
                                        cont.resumeWithException(IOException("Response exceeds 2 MiB limit"))
                                    }
                                    return
                                }
                                val text = buffered.readUtf8()
                                if (cont.isActive) {
                                    cont.resume(text)
                                }
                            }
                        } catch (t: Throwable) {
                            if (cont.isActive) {
                                cont.resumeWithException(t)
                            }
                        }
                    }
                },
            )
        }
    }

    private fun parseCatalogResponse(
        source: CatalogSource,
        baseUrl: HttpUrl,
        body: String,
        blockedCategories: List<String>,
    ): List<VodSearchItem> {
        if (body.isBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return emptyList()
        return if (source.type == "cms") {
            val rows = root["list"] as? JsonArray ?: return emptyList()
            rows.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                parseCmsItem(source, baseUrl, obj, blockedCategories)
            }
        } else {
            val arrays = listOfNotNull(
                root["movies"] as? JsonArray,
                root["series"] as? JsonArray,
                root["items"] as? JsonArray,
                root["list"] as? JsonArray,
            )
            arrays.flatMap { rows ->
                rows.mapNotNull { el ->
                    val obj = el as? JsonObject ?: return@mapNotNull null
                    parseJsonItem(source, baseUrl, obj, blockedCategories)
                }
            }
        }
    }

    private fun parseCmsItem(
        source: CatalogSource,
        baseUrl: HttpUrl,
        obj: JsonObject,
        blockedCategories: List<String>,
    ): VodSearchItem? {
        val title = obj.str("vod_name").ifBlank { obj.str("title") }.take(120)
        if (title.isBlank()) return null

        val rawCategory = obj.str("type_name").ifBlank { obj.str("vod_class") }
        if (!com.hometv.app.model.FamilyRules(blockedCategories = blockedCategories).allowsVod(title, obj.familyCategories())) return null

        val type = resolveVodType(obj.str("type").ifBlank { obj.str("vod_type") }.ifBlank { rawCategory })
        val year = parseYear(obj.str("vod_year").ifBlank { obj.str("year") })
        val season = parsePositiveInt(obj.str("vod_season").ifBlank { obj.str("season") })
            ?: extractSeasonFromTitle(title)
        val declaredTotal = parsePositiveInt(obj.str("vod_total").ifBlank { obj.str("episode_count") })
        val poster = resolveSafeUrl(baseUrl, obj.str("vod_pic").ifBlank { obj.str("poster") })
        val actors = obj.str("vod_actor").ifBlank { obj.str("actors") }.take(300)
        val summary = obj.str("vod_content").ifBlank { obj.str("summary") }
            .take(4000)
            .replace(HTML_TAG_REGEX, "")
            .trim()
        val sourceName = source.name.ifBlank { source.id }
        val lineNames = obj.str("vod_play_from")
            .split(CMS_GROUP_SEPARATOR)
            .map { it.trim() }
        val playUrlGroups = obj.str("vod_play_url")
            .split(CMS_GROUP_SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val lines = ArrayList<VodSourceLine>()
        playUrlGroups.forEachIndexed { idx, group ->
            val label = lineNames.getOrNull(idx)?.takeIf { it.isNotBlank() } ?: "线路${idx + 1}"
            val parsedLine = parseCmsLineGroup(
                sourceId = source.id,
                sourceName = sourceName,
                lineLabel = label,
                rawGroup = group,
                baseUrl = baseUrl,
                vodType = type,
            )
            if (parsedLine != null) {
                lines.add(parsedLine)
            }
        }
        if (lines.isEmpty()) return null

        return VodSearchItem(
            sourceId = source.id,
            sourceName = sourceName,
            rawId = obj.str("vod_id").ifBlank { obj.str("id") }.takeIf { it.isNotBlank() },
            title = title,
            year = year,
            type = type,
            season = season,
            episodeCount = declaredTotal,
            poster = poster,
            actors = actors,
            summary = summary,
            lines = lines,
        )
    }

    private fun parseCmsLineGroup(
        sourceId: String,
        sourceName: String,
        lineLabel: String,
        rawGroup: String,
        baseUrl: HttpUrl,
        vodType: VodType,
    ): VodSourceLine? {
        val entries = rawGroup.split('#').map { it.trim() }.filter { it.isNotEmpty() }
        if (entries.isEmpty()) return null

        if (entries.size == 1) {
            val entry = entries.first()
            val hasDollar = '$' in entry
            val epLabel = if (hasDollar) entry.substringBefore('$').trim() else ""
            val rawUrl = if (hasDollar) entry.substringAfter('$').trim() else entry
            val resolvedUrl = resolveSafeUrl(baseUrl, rawUrl) ?: return null
            val epNum = if (vodType == VodType.SERIES) extractEpisodeNumber(epLabel) else null
            val episodes = if (epNum != null) {
                listOf(VodEpisode(epNum, epLabel.ifBlank { "第${epNum}集" }, resolvedUrl))
            } else {
                emptyList()
            }
            return VodSourceLine(
                sourceId = sourceId,
                sourceName = sourceName,
                lineLabel = lineLabel.ifBlank { epLabel.ifBlank { "默认线路" } },
                url = resolvedUrl,
                episodes = episodes,
            )
        }

        val episodes = ArrayList<VodEpisode>(entries.size)
        for (entry in entries) {
            val hasDollar = '$' in entry
            val epLabel = if (hasDollar) entry.substringBefore('$').trim() else ""
            val rawUrl = if (hasDollar) entry.substringAfter('$').trim() else entry
            val resolvedUrl = resolveSafeUrl(baseUrl, rawUrl) ?: continue
            val epNum = extractEpisodeNumber(epLabel)
            episodes.add(
                VodEpisode(
                    number = epNum,
                    title = epLabel.ifBlank { epNum?.let { "第${it}集" } ?: "播放" },
                    url = resolvedUrl,
                ),
            )
        }
        if (episodes.isEmpty()) return null
        return VodSourceLine(
            sourceId = sourceId,
            sourceName = sourceName,
            lineLabel = lineLabel,
            url = episodes.first().url,
            episodes = episodes,
        )
    }

    private fun parseJsonItem(
        source: CatalogSource,
        baseUrl: HttpUrl,
        obj: JsonObject,
        blockedCategories: List<String>,
    ): VodSearchItem? {
        val title = obj.str("title").ifBlank { obj.str("name") }.take(120)
        if (title.isBlank()) return null

        val rawCategory = obj.str("category").ifBlank { obj.str("type_name") }
        if (!com.hometv.app.model.FamilyRules(blockedCategories = blockedCategories).allowsVod(title, obj.familyCategories())) return null

        // 仅依据显式 type / type_name 字段判定作品类型，缺省保留 UNKNOWN 以防误合并
        val explicitTypeRaw = obj.str("type").ifBlank { obj.str("type_name") }
        val type = resolveVodType(explicitTypeRaw)
        val year = parseYear(obj.str("year"))
        val season = parsePositiveInt(obj.str("season")) ?: extractSeasonFromTitle(title)
        val declaredCount = parsePositiveInt(
            obj.str("episodeCount").ifBlank { obj.str("episode_count") }.ifBlank { obj.str("episodesTotal") },
        )
        val poster = resolveSafeUrl(baseUrl, obj.str("poster").ifBlank { obj.str("cover") })
        val actors = obj.str("actors").take(300)
        val summary = obj.str("summary").take(4000).replace(HTML_TAG_REGEX, "").trim()
        val sourceName = source.name.ifBlank { source.id }

        val lines = ArrayList<VodSourceLine>()

        // 1. 解析多线路数组 lines
        (obj["lines"] as? JsonArray)?.forEachIndexed { idx, lineEl ->
            val lineObj = lineEl as? JsonObject ?: return@forEachIndexed
            val label = lineObj.str("label").ifBlank { lineObj.str("name") }.ifBlank { "线路${idx + 1}" }
            val lineEpisodes = parseJsonEpisodes(baseUrl, lineObj["episodes"] as? JsonArray)
            val directUrl = resolveSafeUrl(baseUrl, lineObj.str("url")) ?: lineEpisodes.firstOrNull()?.url
            if (directUrl != null) {
                lines.add(VodSourceLine(source.id, sourceName, label, directUrl, lineEpisodes))
            }
        }

        // 2. 解析顶层剧集数组 episodes
        val topEpisodes = parseJsonEpisodes(baseUrl, obj["episodes"] as? JsonArray)
        if (topEpisodes.isNotEmpty() && lines.isEmpty()) {
            lines.add(
                VodSourceLine(
                    sourceId = source.id,
                    sourceName = sourceName,
                    lineLabel = obj.str("lineLabel").ifBlank { "默认线路" },
                    url = topEpisodes.first().url,
                    episodes = topEpisodes,
                ),
            )
        }

        // 3. 解析单线路 url
        if (lines.isEmpty()) {
            val singleUrl = resolveSafeUrl(baseUrl, obj.str("url"))
            if (singleUrl != null) {
                lines.add(
                    VodSourceLine(
                        sourceId = source.id,
                        sourceName = sourceName,
                        lineLabel = obj.str("lineLabel").ifBlank { "默认线路" },
                        url = singleUrl,
                    ),
                )
            }
        }

        if (lines.isEmpty()) return null

        return VodSearchItem(
            sourceId = source.id,
            sourceName = sourceName,
            rawId = obj.str("id").takeIf { it.isNotBlank() },
            title = title,
            year = year,
            type = type,
            season = season,
            episodeCount = declaredCount,
            poster = poster,
            actors = actors,
            summary = summary,
            lines = lines,
        )
    }

    private fun parseJsonEpisodes(baseUrl: HttpUrl, array: JsonArray?): List<VodEpisode> {
        if (array == null) return emptyList()
        val result = ArrayList<VodEpisode>(array.size)
        for (el in array) {
            val epObj = el as? JsonObject ?: continue
            val url = resolveSafeUrl(baseUrl, epObj.str("url")) ?: continue
            val title = epObj.str("title").ifBlank { epObj.str("name") }
            val num = (epObj["number"] as? JsonPrimitive)?.intOrNull
                ?: parsePositiveInt(epObj.str("number"))
                ?: extractEpisodeNumber(title)
            result.add(
                VodEpisode(
                    number = num?.takeIf { it > 0 },
                    title = title.ifBlank { num?.let { "第${it}集" } ?: "播放" },
                    url = url,
                ),
            )
        }
        return result
    }

    private fun resolveSafeUrl(baseUrl: HttpUrl, raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val resolved = baseUrl.resolve(trimmed) ?: return null
        if (!isSafeHttpUrl(resolved)) return null
        return resolved.toString()
    }

    private fun isSafeHttpUrl(url: HttpUrl): Boolean =
        (url.scheme == "http" || url.scheme == "https") &&
            url.username.isEmpty() &&
            url.password.isEmpty()

    private fun isBlockedCategory(rawCategory: String, blockedCategories: List<String>): Boolean {
        if (blockedCategories.isEmpty() || rawCategory.isBlank()) return false
        val normalized = PinyinMatcher.normalizeForSearch(rawCategory)
        return blockedCategories.any { normalized.contains(it) }
    }

    private fun isBlockedByKeywords(item: VodSearchItem, blockedWords: List<String>): Boolean {
        if (blockedWords.isEmpty()) return false
        val normalizedTitle = PinyinMatcher.normalizeForSearch(item.title)
        return blockedWords.any { normalizedTitle.contains(it) }
    }

    private fun resolveVodType(raw: String): VodType {
        val text = raw.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return VodType.UNKNOWN
        if (SERIES_KEYWORDS.any { text.contains(it) }) return VodType.SERIES
        if (MOVIE_KEYWORDS.any { text.contains(it) }) return VodType.MOVIE
        return VodType.UNKNOWN
    }

    private fun parseYear(raw: String): Int? {
        val match = YEAR_REGEX.find(raw) ?: return null
        return match.value.toIntOrNull()?.takeIf { it in 1880..2100 }
    }

    private fun parsePositiveInt(raw: String): Int? =
        raw.trim().toIntOrNull()?.takeIf { it > 0 }

    private fun extractEpisodeNumber(label: String): Int? {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return null
        EPISODE_NUMBER_REGEX.find(trimmed)?.let { match ->
            val digits = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            digits?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        }
        if (PURE_DIGITS_REGEX.matches(trimmed)) {
            return trimmed.toIntOrNull()?.takeIf { it > 0 }
        }
        return null
    }

    private fun extractSeasonFromTitle(title: String): Int? {
        SEASON_ARABIC_REGEX.find(title)?.let { match ->
            val digits = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            digits?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
        }
        val cnChar = SEASON_CHINESE_REGEX.find(title)?.groupValues?.getOrNull(1) ?: return null
        return CHINESE_DIGIT_MAP[cnChar]
    }

    private fun JsonObject.str(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private data class SingleSourceOutcome(
        val status: SourceSearchStatus,
        val items: List<VodSearchItem>,
    )

    companion object {
        const val DEFAULT_PER_SOURCE_TIMEOUT_MS = 6_000L
        const val DEFAULT_MAX_ITEMS_PER_SOURCE = 100
        private const val MAX_RESPONSE_BYTES = 2_097_152L
        private const val CMS_GROUP_SEPARATOR = "\$\$\$"

        private val SUPPORTED_TYPES = setOf("cms", "json")
        private val MOVIE_KEYWORDS = listOf("movie", "film", "电影", "剧情片", "动作片", "科幻片", "喜剧片", "纪录片", "动画片", "战争片", "爱情片", "悬疑片", "恐怖片")
        private val SERIES_KEYWORDS = listOf("series", "tv", "drama", "电视剧", "连续剧", "国产剧", "欧美剧", "日韩剧", "港台剧", "海外剧", "剧集", "短剧", "综艺", "动漫")

        private val json = Json { ignoreUnknownKeys = true }
        private val HTML_TAG_REGEX = Regex("<[^<>]{1,256}>")
        private val YEAR_REGEX = Regex("\\b(1[89]\\d{2}|20\\d{2}|2100)\\b")
        private val EPISODE_NUMBER_REGEX = Regex("(?:第\\s*0*(\\d{1,4})\\s*[集话回期]|(?:EP|E)\\s*0*(\\d{1,4}))", RegexOption.IGNORE_CASE)
        private val PURE_DIGITS_REGEX = Regex("^0*(\\d{1,4})$")
        private val SEASON_ARABIC_REGEX = Regex("(?:第\\s*0*(\\d{1,2})\\s*季|(?:Season|S)\\s*0*(\\d{1,2}))\\b", RegexOption.IGNORE_CASE)
        private val SEASON_CHINESE_REGEX = Regex("第([一二三四五六七八九十])季")
        private val CHINESE_DIGIT_MAP = mapOf(
            "一" to 1,
            "二" to 2,
            "三" to 3,
            "四" to 4,
            "五" to 5,
            "六" to 6,
            "七" to 7,
            "八" to 8,
            "九" to 9,
            "十" to 10,
        )
    }
}
