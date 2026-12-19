package com.hometv.app.movie

import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 点播播放阶段，供播放器界面、观看历史续播（#22）与点播换源（#23）统一观察。
 */
enum class VodPlaybackPhase {
    IDLE,
    LOADING,
    PLAYING,
    PAUSED,
    AUTO_NEXT,
    SERIES_COMPLETED,
    ERROR,
}

/**
 * 电视剧当前播放快照（只读）。
 * 携带作品标识、季号、集号、当前播放线路与进度，便于后续续播与换源严格校验内容身份。
 */
data class SeriesPlaybackSnapshot(
    val seriesId: String,
    val seriesTitle: String,
    val seasonNumber: Int,
    val seasonTitle: String,
    val episodeNumber: Int,
    val episodeTitle: String,
    val episodeIndexInSeason: Int,
    val totalEpisodesInSeason: Int,
    val hasMultipleSeasons: Boolean,
    val hasPreviousEpisode: Boolean,
    val hasNextEpisode: Boolean,
    val activeLineIndex: Int,
    val activeLine: EpisodeLine,
    val availableLines: List<EpisodeLine>,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val phase: VodPlaybackPhase = VodPlaybackPhase.IDLE,
    val noticeMessage: String? = null,
) {
    /** 客厅大字抬头展示文本。 */
    val headerTitle: String
        get() = buildString {
            append(seriesTitle)
            append(" · ")
            if (hasMultipleSeasons) {
                append("第 ")
                append(seasonNumber)
                append(" 季 ")
            }
            append("第 ")
            append(episodeNumber)
            append(" 集")
            if (episodeTitle.isNotBlank() &&
                episodeTitle != "第${episodeNumber}集" &&
                episodeTitle != "第 $episodeNumber 集"
            ) {
                append(" ")
                append(episodeTitle)
            }
        }
}

/**
 * 外部点播播放状态监听接口，供 #22（观看历史续播）与 #23（点播换源）直接挂载。
 */
interface VodPlaybackObserver {
    fun onEpisodeChanged(snapshot: SeriesPlaybackSnapshot) {}
    fun onPlaybackPhaseChanged(snapshot: SeriesPlaybackSnapshot) {}
    fun onProgressUpdated(snapshot: SeriesPlaybackSnapshot) {}
    fun onSeriesCompleted(snapshot: SeriesPlaybackSnapshot) {}
    fun onPlaybackError(snapshot: SeriesPlaybackSnapshot, message: String) {}
}

/**
 * 全局点播播放监听注册中心，允许外部模块（如观看历史记录器）解耦订阅播放状态。
 */
object VodPlaybackObserverRegistry {
    private val observers = CopyOnWriteArrayList<VodPlaybackObserver>()

    fun register(observer: VodPlaybackObserver) {
        if (!observers.contains(observer)) {
            observers.add(observer)
        }
    }

    fun unregister(observer: VodPlaybackObserver) {
        observers.remove(observer)
    }

    internal fun currentObservers(): List<VodPlaybackObserver> = observers.toList()
}

/**
 * 单集播放结束（STATE_ENDED）的连播决策结果。
 */
sealed class PlaybackEndOutcome {
    data class PlayNext(
        val snapshot: SeriesPlaybackSnapshot,
        val notice: String,
    ) : PlaybackEndOutcome()

    data class SeriesFinished(
        val snapshot: SeriesPlaybackSnapshot,
        val notice: String,
    ) : PlaybackEndOutcome()
}

/**
 * 电视剧连播状态控制器：
 * 管理选季选集、自动连播下一集、末集停止边界、同集换线保进度及状态回调。
 */
class SeriesPlaybackController(
    val series: Series,
    initialSeasonNumber: Int = series.defaultSeason().seasonNumber,
    initialEpisodeNumber: Int = series.defaultSeason().episodes.first().episodeNumber,
    initialLineIndex: Int = 0,
    initialPositionMs: Long = 0L,
) {
    private val localObservers = CopyOnWriteArrayList<VodPlaybackObserver>()
    private val orderedSeasons: List<SeriesSeason> = series.seasons.sortedBy { it.seasonNumber }

    private val enrichedEpisodes = mutableMapOf<Pair<Int, Int>, SeriesEpisode>()
    private var seasonIdx: Int
    private var episodeIdx: Int
    private var lineIdx: Int

    private val _snapshot: MutableStateFlow<SeriesPlaybackSnapshot>
    val snapshot: StateFlow<SeriesPlaybackSnapshot>
    val currentSnapshot: SeriesPlaybackSnapshot
        get() = _snapshot.value

    init {
        val resolvedSeasonIdx = orderedSeasons.indexOfFirst { it.seasonNumber == initialSeasonNumber }
            .takeIf { it >= 0 } ?: 0
        val season = orderedSeasons[resolvedSeasonIdx]
        val resolvedEpIdx = season.episodes.indexOfFirst { it.episodeNumber == initialEpisodeNumber }
            .takeIf { it >= 0 } ?: 0
        val episode = season.episodes[resolvedEpIdx]
        seasonIdx = resolvedSeasonIdx
        episodeIdx = resolvedEpIdx
        lineIdx = initialLineIndex.coerceIn(0, episode.lines.lastIndex)

        _snapshot = MutableStateFlow(
            buildSnapshot(
                positionMs = initialPositionMs.coerceAtLeast(0L),
                durationMs = 0L,
                phase = VodPlaybackPhase.LOADING,
                noticeMessage = null,
            ),
        )
        snapshot = _snapshot.asStateFlow()
    }

    fun addObserver(observer: VodPlaybackObserver) {
        if (!localObservers.contains(observer)) {
            localObservers.add(observer)
        }
    }

    fun removeObserver(observer: VodPlaybackObserver) {
        localObservers.remove(observer)
    }

    fun currentSeason(): SeriesSeason = orderedSeasons[seasonIdx]


    fun currentEpisode(): SeriesEpisode = enrichedEpisodes[seasonIdx to episodeIdx] ?: currentSeason().episodes[episodeIdx]

    internal fun updateCurrentLines(lines: List<EpisodeLine>) {
        enrichedEpisodes[seasonIdx to episodeIdx] = currentEpisode().copy(lines = lines)
        _snapshot.value = currentSnapshot.copy(availableLines = lines)
    }

    fun currentLine(): EpisodeLine = currentEpisode().lines[lineIdx]

    /**
     * 切换到指定季与集号起播。
     */
    fun selectEpisode(
        seasonNumber: Int,
        episodeNumber: Int,
        startPositionMs: Long = 0L,
        lineIndex: Int = 0,
    ): SeriesPlaybackSnapshot? {
        val targetSeasonIdx = orderedSeasons.indexOfFirst { it.seasonNumber == seasonNumber }
        if (targetSeasonIdx < 0) return null
        val targetSeason = orderedSeasons[targetSeasonIdx]
        val targetEpIdx = targetSeason.episodes.indexOfFirst { it.episodeNumber == episodeNumber }
        if (targetEpIdx < 0) return null

        seasonIdx = targetSeasonIdx
        episodeIdx = targetEpIdx
        lineIdx = lineIndex.coerceIn(0, targetSeason.episodes[targetEpIdx].lines.lastIndex)
        val updated = buildSnapshot(
            positionMs = startPositionMs.coerceAtLeast(0L),
            durationMs = 0L,
            phase = VodPlaybackPhase.LOADING,
            noticeMessage = null,
        )
        _snapshot.value = updated
        notifyObservers { it.onEpisodeChanged(updated) }
        notifyObservers { it.onPlaybackPhaseChanged(updated) }
        return updated
    }

    /**
     * 切换到同剧下一集（同季顺序优先，本季末且存在下一季时进入下一季第 1 集）；末集返回 null。
     */
    fun nextEpisode(): SeriesPlaybackSnapshot? {
        val nextTarget = resolveNextPosition() ?: return null
        return moveToPosition(
            targetSeasonIdx = nextTarget.first,
            targetEpisodeIdx = nextTarget.second,
            phase = VodPlaybackPhase.LOADING,
            notice = null,
        )
    }

    /**
     * 切换到同剧上一集；首集返回 null。
     */
    fun previousEpisode(): SeriesPlaybackSnapshot? {
        val prevTarget = resolvePreviousPosition() ?: return null
        return moveToPosition(
            targetSeasonIdx = prevTarget.first,
            targetEpisodeIdx = prevTarget.second,
            phase = VodPlaybackPhase.LOADING,
            notice = null,
        )
    }

    /**
     * 同作品同季同集切换播放线路（供 #23 点播换源挂载），默认保留当前播放进度。
     */
    fun selectLine(
        lineIndex: Int,
        preservePositionMs: Long? = null,
    ): SeriesPlaybackSnapshot? {
        val ep = currentEpisode()
        if (lineIndex !in ep.lines.indices) return null
        lineIdx = lineIndex
        val resumePos = (preservePositionMs ?: currentSnapshot.positionMs).coerceAtLeast(0L)
        val updated = buildSnapshot(
            positionMs = resumePos,
            durationMs = currentSnapshot.durationMs,
            phase = VodPlaybackPhase.LOADING,
            noticeMessage = "已切换线路 · ${ep.lines[lineIndex].label.ifBlank { "线路${lineIndex + 1}" }}",
        )
        _snapshot.value = updated
        notifyObservers { it.onPlaybackPhaseChanged(updated) }
        return updated
    }

    /**
     * 播放器回调 STATE_ENDED 时触发：有下一集则自动无缝切到下一集，末集则停留本剧末集并友好提示。
     */
    fun onPlaybackEnded(): PlaybackEndOutcome {
        val nextTarget = resolveNextPosition()
        if (nextTarget != null) {
            val crossSeason = nextTarget.first != seasonIdx
            val nextSeason = orderedSeasons[nextTarget.first]
            val nextEp = nextSeason.episodes[nextTarget.second]
            val notice = if (crossSeason) {
                "即将播放 第${nextSeason.seasonNumber}季 第${nextEp.episodeNumber}集"
            } else {
                "即将播放 第${nextEp.episodeNumber}集"
            }
            val updated = moveToPosition(
                targetSeasonIdx = nextTarget.first,
                targetEpisodeIdx = nextTarget.second,
                phase = VodPlaybackPhase.AUTO_NEXT,
                notice = notice,
            )
            return PlaybackEndOutcome.PlayNext(updated, notice)
        }

        val notice = SERIES_COMPLETED_MESSAGE
        val finished = currentSnapshot.copy(
            phase = VodPlaybackPhase.SERIES_COMPLETED,
            noticeMessage = notice,
        )
        _snapshot.value = finished
        notifyObservers { it.onPlaybackPhaseChanged(finished) }
        notifyObservers { it.onSeriesCompleted(finished) }
        return PlaybackEndOutcome.SeriesFinished(finished, notice)
    }

    fun onLoading() {
        updatePhase(VodPlaybackPhase.LOADING, notice = null)
    }

    fun onPlaying() {
        updatePhase(VodPlaybackPhase.PLAYING, notice = currentSnapshot.noticeMessage)
    }

    fun onPaused() {
        updatePhase(VodPlaybackPhase.PAUSED, notice = null)
    }

    fun clearNotice() {
        if (currentSnapshot.noticeMessage != null) {
            _snapshot.value = currentSnapshot.copy(noticeMessage = null)
        }
    }

    fun onProgress(positionMs: Long, durationMs: Long) {
        val updated = currentSnapshot.copy(
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
        )
        _snapshot.value = updated
        notifyObservers { it.onProgressUpdated(updated) }
    }

    fun onError(message: String) {
        val updated = currentSnapshot.copy(
            phase = VodPlaybackPhase.ERROR,
            noticeMessage = message,
        )
        _snapshot.value = updated
        notifyObservers { it.onPlaybackPhaseChanged(updated) }
        notifyObservers { it.onPlaybackError(updated, message) }
    }

    private fun updatePhase(phase: VodPlaybackPhase, notice: String?) {
        val updated = currentSnapshot.copy(phase = phase, noticeMessage = notice)
        _snapshot.value = updated
        notifyObservers { it.onPlaybackPhaseChanged(updated) }
    }

    private fun moveToPosition(
        targetSeasonIdx: Int,
        targetEpisodeIdx: Int,
        phase: VodPlaybackPhase,
        notice: String?,
    ): SeriesPlaybackSnapshot {
        seasonIdx = targetSeasonIdx
        episodeIdx = targetEpisodeIdx
        lineIdx = 0
        val updated = buildSnapshot(
            positionMs = 0L,
            durationMs = 0L,
            phase = phase,
            noticeMessage = notice,
        )
        _snapshot.value = updated
        notifyObservers { it.onEpisodeChanged(updated) }
        notifyObservers { it.onPlaybackPhaseChanged(updated) }
        return updated
    }

    private fun resolveNextPosition(): Pair<Int, Int>? {
        val season = orderedSeasons[seasonIdx]
        if (episodeIdx + 1 < season.episodes.size) {
            return seasonIdx to (episodeIdx + 1)
        }
        if (seasonIdx + 1 < orderedSeasons.size) {
            return (seasonIdx + 1) to 0
        }
        return null
    }

    private fun resolvePreviousPosition(): Pair<Int, Int>? {
        if (episodeIdx - 1 >= 0) {
            return seasonIdx to (episodeIdx - 1)
        }
        if (seasonIdx - 1 >= 0) {
            val prevSeason = orderedSeasons[seasonIdx - 1]
            return (seasonIdx - 1) to prevSeason.episodes.lastIndex
        }
        return null
    }

    private fun buildSnapshot(
        positionMs: Long,
        durationMs: Long,
        phase: VodPlaybackPhase,
        noticeMessage: String?,
    ): SeriesPlaybackSnapshot {
        val season = orderedSeasons[seasonIdx]
        val episode = currentEpisode()
        val safeLineIdx = lineIdx.coerceIn(0, episode.lines.lastIndex)
        return SeriesPlaybackSnapshot(
            seriesId = series.id,
            seriesTitle = series.title,
            seasonNumber = season.seasonNumber,
            seasonTitle = season.displayTitle,
            episodeNumber = episode.episodeNumber,
            episodeTitle = episode.title,
            episodeIndexInSeason = episodeIdx,
            totalEpisodesInSeason = season.episodes.size,
            hasMultipleSeasons = orderedSeasons.size > 1,
            hasPreviousEpisode = resolvePreviousPosition() != null,
            hasNextEpisode = resolveNextPosition() != null,
            activeLineIndex = safeLineIdx,
            activeLine = episode.lines[safeLineIdx],
            availableLines = episode.lines,
            positionMs = positionMs,
            durationMs = durationMs,
            phase = phase,
            noticeMessage = noticeMessage,
        )
    }

    private inline fun notifyObservers(action: (VodPlaybackObserver) -> Unit) {
        localObservers.forEach(action)
        VodPlaybackObserverRegistry.currentObservers().forEach(action)
    }

    companion object {
        const val SERIES_COMPLETED_MESSAGE = "已播完最后一集，按返回键回到选集"
    }
}
