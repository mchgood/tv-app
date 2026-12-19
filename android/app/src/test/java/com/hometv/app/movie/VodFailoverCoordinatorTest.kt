package com.hometv.app.movie

import com.hometv.app.model.PlaybackPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 点播线路切换与进度恢复策略引擎单元测试（票据 #23 / Q17 / Q20 / Q45 / A07）。
 * 覆盖严格同作品同季同集身份守卫、自动换源与进度恢复、进度安全钳制、
 * 稳定播放不主动换源、全部失败兜底与手动选源、会话取消防旧请求抢播。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VodFailoverCoordinatorTest {

    private fun movieIdentity(
        title: String = "流浪地球",
        year: Int? = 2019,
    ) = VodContentIdentity(
        title = title,
        year = year,
        mediaKind = VodMediaKind.MOVIE,
    )

    private fun seriesIdentity(
        title: String = "甄嬛传",
        year: Int? = 2011,
        season: Int? = 1,
        episode: Int? = 2,
    ) = VodContentIdentity(
        title = title,
        year = year,
        mediaKind = VodMediaKind.SERIES,
        seasonNumber = season,
        episodeNumber = episode,
    )

    private fun line(
        id: String,
        label: String,
        url: String,
        identity: VodContentIdentity,
        sourceName: String = "片库",
    ) = VodCandidateLine(
        lineId = id,
        sourceId = "src-$id",
        sourceName = sourceName,
        label = label,
        url = url,
        identity = identity,
    )

    @Test
    fun `身份守卫：电影与剧集仅在规范化片名、年份、类型、季号与集号完全一致时允许自动切换`() {
        val targetMovie = movieIdentity("《流浪地球》", 2019)
        assertEquals(
            VodIdentityCheckResult.Verified,
            VodFailoverIdentityGuard.verify(
                targetMovie,
                line("m1", "备线", "https://demo.invalid/m1.m3u8", movieIdentity("流浪地球", 2019)),
            ),
        )

        // 同名不同年份电影 -> 禁止自动切换
        val diffYearMovie = VodFailoverIdentityGuard.verify(
            targetMovie,
            line("m2", "备线", "https://demo.invalid/m2.m3u8", movieIdentity("流浪地球", 2023)),
        )
        assertTrue(diffYearMovie is VodIdentityCheckResult.Rejected)
        assertEquals(VodIdentityRejectReason.YEAR_MISMATCH, (diffYearMovie as VodIdentityCheckResult.Rejected).reason)

        // 年份不明电影 -> 禁止自动切换
        val missingYearMovie = VodFailoverIdentityGuard.verify(
            targetMovie,
            line("m3", "备线", "https://demo.invalid/m3.m3u8", movieIdentity("流浪地球", null)),
        )
        assertTrue(missingYearMovie is VodIdentityCheckResult.Rejected)
        assertEquals(VodIdentityRejectReason.YEAR_MISSING, (missingYearMovie as VodIdentityCheckResult.Rejected).reason)

        // 电视剧：同作品同年同季同集 -> 允许自动切换
        val targetSeries = seriesIdentity("甄嬛传", 2011, season = 1, episode = 5)
        assertEquals(
            VodIdentityCheckResult.Verified,
            VodFailoverIdentityGuard.verify(
                targetSeries,
                line("s1", "备线", "https://demo.invalid/s1.m3u8", seriesIdentity("《甄嬛传》", 2011, 1, 5)),
            ),
        )

        // 电视剧缺失集号 -> 严禁自动切换
        val missingEp = VodFailoverIdentityGuard.verify(
            targetSeries,
            line("s2", "缺集号", "https://demo.invalid/s2.m3u8", seriesIdentity("甄嬛传", 2011, 1, null)),
        )
        assertTrue(missingEp is VodIdentityCheckResult.Rejected)
        assertEquals(VodIdentityRejectReason.EPISODE_MISSING, (missingEp as VodIdentityCheckResult.Rejected).reason)

        // 电视剧不同集号 -> 严禁自动切换
        val diffEp = VodFailoverIdentityGuard.verify(
            targetSeries,
            line("s3", "第6集", "https://demo.invalid/s3.m3u8", seriesIdentity("甄嬛传", 2011, 1, 6)),
        )
        assertTrue(diffEp is VodIdentityCheckResult.Rejected)
        assertEquals(VodIdentityRejectReason.EPISODE_MISMATCH, (diffEp as VodIdentityCheckResult.Rejected).reason)

        // 电视剧不同季号 -> 严禁自动切换
        val diffSeason = VodFailoverIdentityGuard.verify(
            targetSeries,
            line("s4", "第2季第5集", "https://demo.invalid/s4.m3u8", seriesIdentity("甄嬛传", 2011, 2, 5)),
        )
        assertTrue(diffSeason is VodIdentityCheckResult.Rejected)
        assertEquals(VodIdentityRejectReason.SEASON_MISMATCH, (diffSeason as VodIdentityCheckResult.Rejected).reason)

        // 媒体类型不明或不一致 -> 严禁自动切换
        val wrongType = VodFailoverIdentityGuard.verify(
            targetSeries,
            line("s5", "电影版", "https://demo.invalid/s5.m3u8", movieIdentity("甄嬛传", 2011)),
        )
        assertTrue(wrongType is VodIdentityCheckResult.Rejected)
        assertEquals(VodIdentityRejectReason.MEDIA_KIND_MISMATCH, (wrongType as VodIdentityCheckResult.Rejected).reason)
    }

    @Test
    fun `电影主线播放中途报错自动切备用线并在新线就绪后恢复原进度`() = runTest {
        val loaded = mutableListOf<VodLoadCommand>()
        val coordinator = VodFailoverCoordinator(
            scope = this,
            onLoadLine = { loaded.add(it) },
        )
        val identity = movieIdentity("山海行", 2024)
        val candidates = listOf(
            line("l1", "高清主线", "https://demo.invalid/movie-a.m3u8", identity, "片库A"),
            line("l2", "流畅备线", "https://demo.invalid/movie-b.m3u8", identity, "片库B"),
        )

        val first = coordinator.startSession(identity, candidates)
        assertNotNull(first)
        assertEquals(0, first!!.lineIndex)
        assertEquals(0L, first.resumePositionMs)
        assertEquals(1, loaded.size)

        // 主线起播成功并播放到 02:15 (135_000ms)
        val seek1 = coordinator.onPlaybackReady(first.attemptId, durationMs = 5_400_000L, isSeekable = true, playWhenReady = true)
        assertNull(seek1)
        coordinator.onProgressUpdated(first.attemptId, positionMs = 135_000L, durationMs = 5_400_000L)

        // 中途主线报错 -> 自动切到片库B备线，并携带 savedPositionMs = 135_000L
        val second = coordinator.onPlaybackError(first.attemptId, currentPositionMs = 135_000L)
        assertNotNull(second)
        assertEquals(1, second!!.lineIndex)
        assertEquals("l2", second.line.lineId)
        assertEquals(135_000L, second.resumePositionMs)
        assertTrue(second.isAutoFailover)
        assertEquals(2, loaded.size)

        // 新线就绪 -> 返回应 seek 的原进度 135_000L
        val seek2 = coordinator.onPlaybackReady(second.attemptId, durationMs = 5_400_000L, isSeekable = true, playWhenReady = true)
        assertEquals(135_000L, seek2)

        val state = coordinator.state.value
        assertTrue(state is VodFailoverState.Playing)
        assertEquals("l2", (state as VodFailoverState.Playing).activeLine.lineId)
        assertEquals(135_000L, state.savedPositionMs)
    }

    @Test
    fun `剧集换源严格跳过缺集号、不同集号与不同年份候选，仅切向确认同季同集的备用线且不丢进度`() = runTest {
        val loaded = mutableListOf<VodLoadCommand>()
        val coordinator = VodFailoverCoordinator(
            scope = this,
            policy = PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 30_000L),
            onLoadLine = { loaded.add(it) },
        )
        val target = seriesIdentity("甄嬛传", 2011, season = 1, episode = 2)
        val candidates = listOf(
            line("main", "片库A主线", "https://demo.invalid/zhz-s1e2-a.m3u8", target, "片库A"),
            line("missing-ep", "无集号线路", "https://demo.invalid/zhz-no-ep.m3u8", seriesIdentity("甄嬛传", 2011, 1, null), "片库X"),
            line("wrong-ep", "第3集误配", "https://demo.invalid/zhz-s1e3.m3u8", seriesIdentity("甄嬛传", 2011, 1, 3), "片库Y"),
            line("wrong-year", "2020翻拍", "https://demo.invalid/zhz-2020-s1e2.m3u8", seriesIdentity("甄嬛传", 2020, 1, 2), "片库Z"),
            line("valid-backup", "片库B同集备线", "https://demo.invalid/zhz-s1e2-b.m3u8", seriesIdentity("甄嬛传", 2011, 1, 2), "片库B"),
        )

        val first = coordinator.startSession(target, candidates)!!
        coordinator.onPlaybackReady(first.attemptId, durationMs = 2_700_000L, isSeekable = true, playWhenReady = true)
        coordinator.onProgressUpdated(first.attemptId, positionMs = 420_000L, durationMs = 2_700_000L)

        // 播放中发生持续卡顿超过 8 秒 -> 必须跳过索引 1/2/3 的不合规范线路，直接切到索引 4 的片库B同集备线
        coordinator.onPlaybackBuffering(first.attemptId, currentPositionMs = 420_000L)
        advanceTimeBy(7_999L)
        runCurrent()
        assertEquals(1, loaded.size) // 未到 8 秒不切

        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, loaded.size)
        val switched = loaded.last()
        assertEquals(4, switched.lineIndex)
        assertEquals("valid-backup", switched.line.lineId)
        assertEquals(420_000L, switched.resumePositionMs)

        // 新线就绪前即便收到 0ms 进度，也绝不能覆盖 420_000L 的待恢复进度
        coordinator.onProgressUpdated(switched.attemptId, positionMs = 0L, durationMs = 0L)
        val seekTarget = coordinator.onPlaybackReady(switched.attemptId, durationMs = 2_700_000L, isSeekable = true, playWhenReady = true)
        assertEquals(420_000L, seekTarget)
    }

    @Test
    fun `首帧超时连续切线不丢进度，且不可 seek 或超出时长时安全钳制`() = runTest {
        val loaded = mutableListOf<VodLoadCommand>()
        val coordinator = VodFailoverCoordinator(
            scope = this,
            policy = PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 30_000L),
            onLoadLine = { loaded.add(it) },
        )
        val id = movieIdentity("深海回声", 2025)
        val candidates = listOf(
            line("l1", "线1", "https://demo.invalid/1.m3u8", id),
            line("l2", "线2", "https://demo.invalid/2.m3u8", id),
            line("l3", "线3", "https://demo.invalid/3.m3u8", id),
        )

        val cmd1 = coordinator.startSession(id, candidates, initialPositionMs = 300_000L)!!
        // 线 1 等首帧 5 秒超时 -> 自动切线 2，保留 300_000L
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(2, loaded.size)
        assertEquals("l2", loaded[1].line.lineId)
        assertEquals(300_000L, loaded[1].resumePositionMs)

        // 线 2 也首帧超时 -> 自动切线 3，仍保留 300_000L
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(3, loaded.size)
        assertEquals("l3", loaded[2].line.lineId)
        assertEquals(300_000L, loaded[2].resumePositionMs)

        // 线 3 总长仅 250_000ms（小于 300_000ms）-> 安全钳制到 249_000ms，避免越界直接结束
        val clampedSeek = coordinator.onPlaybackReady(
            attemptId = loaded[2].attemptId,
            durationMs = 250_000L,
            isSeekable = true,
            playWhenReady = true,
        )
        assertEquals(249_000L, clampedSeek)

        // 校验不可 seek 的流安全返回 0L（不抛异常、不强行 seek）
        assertEquals(0L, clampResumePosition(savedPositionMs = 120_000L, durationMs = 500_000L, isSeekable = false))
        assertEquals(0L, clampResumePosition(savedPositionMs = 5_000L, durationMs = 500L, isSeekable = true))
        assertEquals(120_000L, clampResumePosition(savedPositionMs = 120_000L, durationMs = 0L, isSeekable = true))
    }

    @Test
    fun `无合法同身份备线时绝不自动跨源续播，直接进入全部失败态并展示手动选源与重试`() = runTest {
        val loaded = mutableListOf<VodLoadCommand>()
        val coordinator = VodFailoverCoordinator(
            scope = this,
            onLoadLine = { loaded.add(it) },
        )
        val target = seriesIdentity("西游记", 1986, season = 1, episode = 1)
        val candidates = listOf(
            line("main", "1986版主线", "https://demo.invalid/xyj86-e1.m3u8", target, "片库A"),
            line("remake", "2010版同名不同年", "https://demo.invalid/xyj10-e1.m3u8", seriesIdentity("西游记", 2010, 1, 1), "片库B"),
            line("no-ep", "缺集号来源", "https://demo.invalid/xyj-plain.m3u8", seriesIdentity("西游记", 1986, 1, null), "片库C"),
        )

        val cmd1 = coordinator.startSession(target, candidates)!!
        coordinator.onPlaybackReady(cmd1.attemptId, durationMs = 2_400_000L, isSeekable = true, playWhenReady = true)
        coordinator.onProgressUpdated(cmd1.attemptId, positionMs = 60_000L, durationMs = 2_400_000L)

        // 主线报错 -> 绝不能自动切到 2010 版或缺集号来源
        val next = coordinator.onPlaybackError(cmd1.attemptId, currentPositionMs = 60_000L)
        assertNull(next)
        assertEquals(1, loaded.size)

        // 推进较长时间确认不会陷入无限重试循环
        advanceTimeBy(120_000L)
        runCurrent()
        assertEquals(1, loaded.size)

        val failedState = coordinator.state.value as VodFailoverState.AllLinesFailed
        assertTrue(failedState.message.contains("无法播放"))
        assertEquals(60_000L, failedState.savedPositionMs)
        assertEquals(2, failedState.skippedUnverifiedCount)
        assertEquals(3, failedState.manualOptions.size)
        assertTrue(failedState.manualOptions[0].autoEligible)
        assertFalse(failedState.manualOptions[1].autoEligible)
        assertFalse(failedState.manualOptions[2].autoEligible)
        assertNotNull(failedState.manualOptions[1].rejectReasonText)
        assertNotNull(failedState.manualOptions[2].rejectReasonText)

        // 手动选择未核验来源时允许用户主动尝试，但不强行带入原剧集进度
        // 播放器手动选线时会显式传入当前位置，仍须先核验目标季集。
        val manualCmd = coordinator.selectLineManually(2, preservePositionMs = 45_000L)
        assertNotNull(manualCmd)
        assertEquals("no-ep", manualCmd!!.line.lineId)
        assertEquals(0L, manualCmd.resumePositionMs)
        assertTrue(manualCmd.isManualSelection)
        assertFalse(manualCmd.isAutoFailover)

        // 点击重试可从原首选线携带保存进度再次尝试
        val retryCmd = coordinator.retryCurrentSession()
        assertNotNull(retryCmd)
        assertEquals("main", retryCmd!!.line.lineId)
        assertEquals(60_000L, retryCmd.resumePositionMs)
    }

    @Test
    fun `稳定播放与用户暂停期间不主动换源，切集或取消会话后旧请求绝不抢播`() = runTest {
        val loaded = mutableListOf<VodLoadCommand>()
        val coordinator = VodFailoverCoordinator(
            scope = this,
            policy = PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 30_000L),
            onLoadLine = { loaded.add(it) },
        )
        val ep1 = seriesIdentity("繁花", 2023, 1, 1)
        val ep1Lines = listOf(
            line("e1-a", "主线", "https://demo.invalid/fh-e1-a.m3u8", ep1),
            line("e1-b", "备线", "https://demo.invalid/fh-e1-b.m3u8", ep1),
        )

        val cmd1 = coordinator.startSession(ep1, ep1Lines)!!
        coordinator.onPlaybackReady(cmd1.attemptId, durationMs = 2_700_000L, isSeekable = true, playWhenReady = true)
        coordinator.onPlaybackPlaying(cmd1.attemptId)

        // 稳定播放 60 秒不主动切线
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, loaded.size)

        // 缓冲 4 秒后恢复播放 -> 取消卡顿计时，再过 20 秒不切线
        coordinator.onPlaybackBuffering(cmd1.attemptId, currentPositionMs = 60_000L)
        advanceTimeBy(4_000L)
        runCurrent()
        coordinator.onPlaybackPlaying(cmd1.attemptId)
        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(1, loaded.size)

        // 用户暂停期间即使处于缓冲状态也不触发卡顿换源
        coordinator.onPlaybackPaused(cmd1.attemptId, currentPositionMs = 80_000L)
        coordinator.onPlaybackBuffering(cmd1.attemptId, currentPositionMs = 80_000L)
        advanceTimeBy(20_000L)
        runCurrent()
        assertEquals(1, loaded.size)

        // 切到第 2 集开启新会话，旧尝试的错误与超时均被丢弃，绝不抢播
        val ep2 = seriesIdentity("繁花", 2023, 1, 2)
        val ep2Lines = listOf(
            line("e2-a", "第2集主线", "https://demo.invalid/fh-e2-a.m3u8", ep2),
            line("e2-b", "第2集备线", "https://demo.invalid/fh-e2-b.m3u8", ep2),
        )
        val cmd2 = coordinator.startSession(ep2, ep2Lines)!!
        assertEquals(2, loaded.size)
        assertNull(coordinator.onPlaybackError(cmd1.attemptId, currentPositionMs = 80_000L))
        assertEquals(2, loaded.size)

        // 退出播放器取消会话后，即使推进超时时间也不会触发任何加载
        coordinator.cancelSession()
        advanceTimeBy(30_000L)
        runCurrent()
        assertEquals(2, loaded.size)
        assertEquals(VodFailoverState.Idle, coordinator.state.value)
        assertNull(coordinator.onPlaybackError(cmd2.attemptId, currentPositionMs = 10_000L))
    }

    @Test
    fun `候选线路 toString 脱敏，绝不泄露完整播放地址或凭据`() {
        val secretUrl = "https://cdn.example.com/private/movie.m3u8?token=SECRET_TOKEN_999"
        val candidate = line("c1", "加密线路", secretUrl, movieIdentity("测试片", 2024), "主片库")
        val text = candidate.toString()
        assertFalse("toString 绝不能包含播放 URL", text.contains("cdn.example.com"))
        assertFalse("toString 绝不能包含令牌参数", text.contains("SECRET_TOKEN_999"))
    }
}
