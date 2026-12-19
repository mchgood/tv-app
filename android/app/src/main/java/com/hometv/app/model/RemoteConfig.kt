package com.hometv.app.model

import kotlinx.serialization.Serializable
import java.net.URI

/**
 * 远端公开配置模型（对齐 contracts/example.json 与 contracts/README.md）。
 * 字段只允许向后兼容扩展，供 P2 及后续阶段共享。
 */
@Serializable
data class RemoteConfig(
    val schemaVersion: Int,
    val revision: Int = 0,
    val defaultChannelId: String,
    val channels: List<Channel>,
    val epg: String? = null,
    val catalogs: List<CatalogSource> = emptyList(),
    val playback: PlaybackPolicy = PlaybackPolicy(),
    val offlineDays: Int = 30,
    val features: FeatureFlags = FeatureFlags(),
    val family: FamilyRules = FamilyRules(),
    val update: UpdateInfo? = null,
    val guide: kotlinx.serialization.json.JsonElement? = null,
) {
    val schedule by lazy { ProgrammeGuide(guide, family) }

    /**
     * 按维护者指定的默认频道编号查找默认频道，不自动回退为列表第一台。
     */
    fun findDefaultChannel(): Channel? = channels.firstOrNull { it.id == defaultChannelId }

    /**
     * 将远端配置中所有相对资源路径（台标、线路地址、节目单、点播接口、升级包地址），
     * 基于配置入口地址解析为绝对地址；绝对协议地址（http/https/rtsp/udp/rtp 等）保持原样不动。
     */
    fun resolveRelativeAssets(baseUrl: String): RemoteConfig {
        val baseUri = runCatching { URI(baseUrl) }.getOrNull() ?: return this
        val resolvedChannels = channels.map { channel ->
            val resolvedLogo = resolveOptionalRelativeUrl(baseUri, channel.logo)
            val resolvedLines = channel.lines.map { line ->
                line.copy(url = resolveRelativeUrl(baseUri, line.url))
            }
            channel.copy(
                logo = resolvedLogo,
                lines = resolvedLines,
            )
        }
        val resolvedEpg = resolveOptionalRelativeUrl(baseUri, epg)
        val resolvedCatalogs = catalogs.map { catalog ->
            catalog.copy(endpoint = resolveRelativeUrl(baseUri, catalog.endpoint))
        }
        val resolvedUpdate = update?.let { info ->
            if (info.apk.isBlank()) {
                info
            } else {
                info.copy(apk = resolveRelativeUrl(baseUri, info.apk))
            }
        }
        return copy(
            channels = resolvedChannels,
            epg = resolvedEpg,
            catalogs = resolvedCatalogs,
            update = resolvedUpdate,
        )
    }

    /**
     * 兼容既有调用方的别名，等价于 [resolveRelativeAssets]。
     */
    fun resolveRelativeResources(configUrl: String): RemoteConfig = resolveRelativeAssets(configUrl)

    companion object {
        const val SUPPORTED_SCHEMA_VERSION = 1

        private val ABSOLUTE_SCHEME_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://.*")

        private fun resolveOptionalRelativeUrl(baseUri: URI, raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            return resolveRelativeUrl(baseUri, trimmed)
        }

        private fun resolveRelativeUrl(baseUri: URI, raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return trimmed
            if (ABSOLUTE_SCHEME_REGEX.matches(trimmed)) return trimmed
            return runCatching { baseUri.resolve(trimmed).toString() }.getOrDefault(trimmed)
        }
    }
}

@Serializable
data class Channel(
    val id: String,
    val number: Int,
    val name: String,
    val group: String,
    val logo: String? = null,
    val lines: List<PlaybackLine>,
)

@Serializable
data class PlaybackLine(
    val id: String,
    val url: String,
    val priority: Int = 0,
    val headers: Map<String, String> = emptyMap(),
) {
    /**
     * 脱敏输出：禁止在日志或异常文本中暴露完整播放地址或请求头凭据。
     */
    override fun toString(): String =
        "PlaybackLine(id=$id, priority=$priority, headerKeys=${headers.keys})"
}

@Serializable
data class PlaybackPolicy(
    val firstFrameMs: Long = DEFAULT_FIRST_FRAME_MS,
    val stallMs: Long = DEFAULT_STALL_MS,
    val retryMs: Long = DEFAULT_RETRY_MS,
) {
    companion object {
        const val DEFAULT_FIRST_FRAME_MS = 5_000L
        const val DEFAULT_STALL_MS = 8_000L
        const val DEFAULT_RETRY_MS = 30_000L

        const val MIN_FIRST_FRAME_MS = 1_000L
        const val MAX_FIRST_FRAME_MS = 60_000L
        const val MIN_STALL_MS = 1_000L
        const val MAX_STALL_MS = 60_000L
        const val MIN_RETRY_MS = 3_000L
        const val MAX_RETRY_MS = 300_000L
    }
}

@Serializable
data class CatalogSource(
    val id: String,
    val type: String,
    val endpoint: String,
    val name: String = "",
)

@Serializable
data class FeatureFlags(
    val elder: Boolean = false,
    val favoritesOnly: Boolean = false,
    val movies: Boolean = true,
    val series: Boolean = true,
    val search: Boolean = true,
)

@Serializable
data class FamilyRules(
    val blockedChannels: List<String> = emptyList(),
    val blockedCategories: List<String> = emptyList(),
    val blockedKeywords: List<String> = emptyList(),
    val pinRequired: Boolean = false,
)

@Serializable
data class UpdateInfo(
    val mode: String = "recommended",
    val versionCode: Int = 0,
    val apk: String = "",
    val sha256: String = "",
    val notes: String = "",
)
