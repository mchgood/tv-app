package com.hometv.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class Programme(
    val channelId: String,
    val title: String,
    val start: Long,
    val end: Long,
    val replayUrl: String? = null,
) {
    fun canReplay(now: Long) = end <= now && replayUrl != null &&
        Regex("https?://[a-z0-9.-]+(:[0-9]{1,5})?/[a-zA-Z0-9._~/-]+").matches(replayUrl)

    override fun toString() = "Programme(channelId=$channelId, start=$start)"
}

// 可选节目单独立解析，单条格式异常不影响频道配置和换台。
class ProgrammeGuide(raw: JsonElement?, private val rules: FamilyRules = FamilyRules()) {
    private val rows = (raw as? JsonArray).orEmpty().mapNotNull {
        runCatching { codec.decodeFromJsonElement<Programme>(it) }.getOrNull()
    }.filter {
        it.title.isNotBlank() && it.start >= 0 && it.start < it.end && it.end <= 253402300799L
    }.sortedBy { it.start }.groupBy { it.channelId }

    fun today(id: String, now: Long): List<Programme> {
        if (id in rules.blockedChannels) return emptyList()
        val day = java.util.Calendar.getInstance().apply {
            timeInMillis = now * 1000
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
        }
        val start = day.timeInMillis / 1000
        day.add(java.util.Calendar.DATE, 1)
        return rows[id].orEmpty().filter { it.start < day.timeInMillis / 1000 && it.end > start }
    }

    fun info(id: String, now: Long): ProgramGuideInfo? {
        if (id in rules.blockedChannels) return null
        val entries = rows[id] ?: return null
        val current = entries.firstOrNull { now >= it.start && now < it.end }
        val next = entries.firstOrNull { it.start > now }
        if (current == null && next == null) return null
        return ProgramGuideInfo(
            currentProgram = current?.title,
            currentStartTime = current?.let { time(it.start) },
            currentEndTime = current?.let { time(it.end) },
            progressPercent = current?.let { ((now - it.start) * 100 / (it.end - it.start)).toInt() },
            nextProgram = next?.title,
            nextStartTime = next?.let { time(it.start) },
        )
    }

    companion object {
        private val codec = Json { ignoreUnknownKeys = true }
        fun time(seconds: Long) = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(seconds * 1000))
    }
}
