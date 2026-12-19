package com.hometv.app.playback

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine

/**
 * 同一频道多条播放线路的候选排序器：
 * 1. 若存在本机上次播放成功的线路且该线路未处于近期失败降级期，则排最前；
 * 2. 其余未降级线路按配置 priority 升序排列；
 * 3. 近期失败的线路临时降级到末尾（按 priority 升序）；若全部线路均处于近期失败，仍保留完整列表参与重试。
 */
class LineOrderResolver(
    private val lineHistoryStore: LineHistoryStore,
) {
    suspend fun resolve(
        channel: Channel,
        nowMs: Long = lineHistoryStore.currentTimeMs(),
    ): List<PlaybackLine> {
        if (channel.lines.isEmpty()) return emptyList()

        val lastSuccessLineId = lineHistoryStore.getLastSuccessLineId(channel.id)
        val sortedByPriority = channel.lines.sortedBy { it.priority }

        val healthy = mutableListOf<PlaybackLine>()
        val demoted = mutableListOf<PlaybackLine>()
        for (line in sortedByPriority) {
            if (lineHistoryStore.isRecentlyFailed(channel.id, line.id, nowMs)) {
                demoted += line
            } else {
                healthy += line
            }
        }

        if (healthy.isEmpty()) {
            return demoted
        }

        val preferredIndex = lastSuccessLineId?.let { id ->
            healthy.indexOfFirst { it.id == id }
        } ?: -1

        if (preferredIndex > 0) {
            val preferred = healthy.removeAt(preferredIndex)
            healthy.add(0, preferred)
        }

        return healthy + demoted
    }
}
