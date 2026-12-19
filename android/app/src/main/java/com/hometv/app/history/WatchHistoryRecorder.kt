package com.hometv.app.history

import com.hometv.app.movie.Movie
import com.hometv.app.movie.Series
import com.hometv.app.movie.SeriesPlaybackSnapshot
import com.hometv.app.movie.VodPlaybackObserver
import com.hometv.app.movie.VodPlaybackPhase
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * 本机点播观看进度记录器：
 * - 实现 [VodPlaybackObserver]，直接挂载到 [com.hometv.app.movie.VodPlaybackObserverRegistry]；
 * - 电影与电视剧播放过程中按节流间隔保存进度，在切集、暂停、播完与退出（flush）时立即落盘；
 * - 所有写入均留在当前设备本机，绝不上传服务端，异常静默吸收以免干扰播放。
 */
class WatchHistoryRecorder(
    private val watchHistoryStore: WatchHistoryStore,
    private val seriesMetadataProvider: (String) -> Series? = { null },
    private val writeScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val minProgressSaveIntervalMs: Long = DEFAULT_SAVE_INTERVAL_MS,
) : VodPlaybackObserver {

    private val lastSavedAtByWorkId = ConcurrentHashMap<String, Long>()

    override fun onEpisodeChanged(snapshot: SeriesPlaybackSnapshot) {
        persistSeriesSnapshot(snapshot, force = true, blocking = false)
    }

    override fun onPlaybackPhaseChanged(snapshot: SeriesPlaybackSnapshot) {
        when (snapshot.phase) {
            VodPlaybackPhase.PLAYING,
            VodPlaybackPhase.PAUSED,
            VodPlaybackPhase.AUTO_NEXT,
            VodPlaybackPhase.SERIES_COMPLETED,
            -> persistSeriesSnapshot(snapshot, force = true, blocking = false)
            else -> Unit
        }
    }

    override fun onProgressUpdated(snapshot: SeriesPlaybackSnapshot) {
        persistSeriesSnapshot(snapshot, force = false, blocking = false)
    }

    override fun onSeriesCompleted(snapshot: SeriesPlaybackSnapshot) {
        persistSeriesSnapshot(snapshot, force = true, blocking = false)
    }

    /**
     * 退出播放或主动暂停时强制同步落盘，防止 Activity 销毁取消协程导致进度丢失。
     */
    fun flushSeriesSnapshot(snapshot: SeriesPlaybackSnapshot) {
        persistSeriesSnapshot(snapshot, force = true, blocking = true)
    }

    /**
     * 记录电影播放进度（定期调用时按 [minProgressSaveIntervalMs] 节流，暂停/退出时强制落盘）。
     */
    fun recordMovieProgress(
        movie: Movie,
        workId: String = VodWorkId.forMovie(movie),
        positionMs: Long,
        durationMs: Long,
        force: Boolean = false,
        blocking: Boolean = false,
    ) {
        val now = clockMs()
        if (!force && !shouldPersistProgress(workId, now)) return
        lastSavedAtByWorkId[workId] = now
        val record = WatchHistoryRecord.forMovie(
            movie = movie,
            workId = workId,
            positionMs = positionMs,
            durationMs = durationMs,
            watchedAtMs = now,
        )
        persistRecord(record, blocking = blocking)
    }

    private fun persistSeriesSnapshot(
        snapshot: SeriesPlaybackSnapshot,
        force: Boolean,
        blocking: Boolean,
    ) {
        val now = clockMs()
        if (!force && !shouldPersistProgress(snapshot.seriesId, now)) return
        lastSavedAtByWorkId[snapshot.seriesId] = now
        val series = seriesMetadataProvider(snapshot.seriesId)
        val record = if (series != null) {
            WatchHistoryRecord.forSeries(
                series = series,
                seasonNumber = snapshot.seasonNumber,
                episodeNumber = snapshot.episodeNumber,
                episodeTitle = snapshot.episodeTitle,
                positionMs = snapshot.positionMs,
                durationMs = snapshot.durationMs,
                watchedAtMs = now,
            )
        } else {
            WatchHistoryRecord(
                workId = snapshot.seriesId,
                mediaType = VodMediaType.SERIES,
                title = snapshot.seriesTitle,
                seasonNumber = snapshot.seasonNumber,
                episodeNumber = snapshot.episodeNumber,
                episodeTitle = snapshot.episodeTitle,
                positionMs = snapshot.positionMs.coerceAtLeast(0L),
                durationMs = snapshot.durationMs.coerceAtLeast(0L),
                watchedAtMs = now,
            )
        }
        persistRecord(record, blocking = blocking)
    }

    private fun shouldPersistProgress(workId: String, nowMs: Long): Boolean {
        val lastAt = lastSavedAtByWorkId[workId] ?: return true
        return nowMs - lastAt >= minProgressSaveIntervalMs
    }

    private fun persistRecord(record: WatchHistoryRecord, blocking: Boolean) {
        if (blocking) {
            runCatching {
                runBlocking {
                    watchHistoryStore.upsert(record)
                }
            }
        } else {
            writeScope.launch {
                runCatching {
                    watchHistoryStore.upsert(record)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_SAVE_INTERVAL_MS: Long = 5_000L
    }
}
