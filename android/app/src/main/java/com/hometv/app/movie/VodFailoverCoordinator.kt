package com.hometv.app.movie

import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.search.VodIdentityMerger
import com.hometv.app.search.VodType
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * 点播作品类型（可序列化，用于播放器会话与 Intent 透传）。
 */
@Serializable
enum class VodMediaKind {
    MOVIE,
    SERIES,
    UNKNOWN;

    companion object {
        fun fromCatalogMediaType(type: CatalogMediaType): VodMediaKind = when (type) {
            CatalogMediaType.MOVIE -> MOVIE
            CatalogMediaType.SERIES -> SERIES
        }

        fun fromVodType(type: VodType): VodMediaKind = when (type) {
            VodType.MOVIE -> MOVIE
            VodType.SERIES -> SERIES
            VodType.UNKNOWN -> UNKNOWN
        }
    }
}

/**
 * 点播作品身份元数据：
 * 用于自动换源前严格核验同一规范化作品名、相同年份、相同类型及同季同集（Q45 / A07 红线）。
 */
@Serializable
data class VodContentIdentity(
    val title: String,
    val year: Int? = null,
    val mediaKind: VodMediaKind = VodMediaKind.UNKNOWN,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
) {
    val normalizedTitle: String
        get() = VodIdentityMerger.normalizeTitle(title)
}

/**
 * 点播单条候选播放线路（携带自身声明的作品身份元数据）。
 * 遵循隐私与日志脱敏要求：[toString] 绝不输出播放地址或凭据参数。
 */
@Serializable
data class VodCandidateLine(
    val lineId: String,
    val sourceId: String = "",
    val sourceName: String = "",
    val label: String = "",
    val url: String,
    val identity: VodContentIdentity,
) {
    val displayName: String
        get() = buildString {
            if (sourceName.isNotBlank()) {
                append(sourceName)
                if (label.isNotBlank() && label != sourceName) {
                    append(" · ")
                    append(label)
                }
            } else {
                append(label.ifBlank { "默认线路" })
            }
        }

    override fun toString(): String =
        "VodCandidateLine(lineId=$lineId, sourceId=$sourceId, sourceName=$sourceName, label=$label, identity=$identity)"
}

/**
 * 传递给点播全屏播放器的完整作品身份与候选线路载荷。
 */
@Serializable
data class VodPlaybackPayload(
    val targetIdentity: VodContentIdentity,
    val candidates: List<VodCandidateLine>,
    val initialLineIndex: Int = 0,
    val initialPositionMs: Long = 0L,
)

/**
 * 自动换源身份校验拒绝原因。
 */
enum class VodIdentityRejectReason {
    URL_BLANK,
    TITLE_MISSING,
    TITLE_MISMATCH,
    YEAR_MISSING,
    YEAR_MISMATCH,
    MEDIA_KIND_UNKNOWN,
    MEDIA_KIND_MISMATCH,
    MOVIE_HAS_EPISODE_INFO,
    SEASON_MISSING,
    SEASON_MISMATCH,
    EPISODE_MISSING,
    EPISODE_MISMATCH,
}

/**
 * 身份校验结果。
 */
sealed class VodIdentityCheckResult {
    data object Verified : VodIdentityCheckResult()
    data class Rejected(
        val reason: VodIdentityRejectReason,
        val reasonText: String,
    ) : VodIdentityCheckResult()
}

/**
 * 严格点播同作品/同季/同集身份守卫（Q45 / A07 红线）：
 * 仅当候选线路明确属于同一规范化作品名、相同有效年份、相同明确媒体类型，
 * 且剧集具有明确一致的正整数季号与集号（电影则不携带季/集信息）时，才允许自动切换。
 */
object VodFailoverIdentityGuard {
    private const val MIN_VALID_YEAR = 1880
    private const val MAX_VALID_YEAR = 2100

    fun verify(
        target: VodContentIdentity,
        candidate: VodCandidateLine,
    ): VodIdentityCheckResult {
        if (candidate.url.isBlank()) {
            return VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.URL_BLANK,
                "线路地址缺失，不可自动切换",
            )
        }

        val targetTitle = target.normalizedTitle
        val candidateTitle = candidate.identity.normalizedTitle
        if (targetTitle.isEmpty() || candidateTitle.isEmpty()) {
            return VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.TITLE_MISSING,
                "缺少有效作品名，禁止自动切换",
            )
        }
        if (targetTitle != candidateTitle) {
            return VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.TITLE_MISMATCH,
                "作品名称不一致，禁止自动切换",
            )
        }

        val targetYear = target.year?.takeIf { it in MIN_VALID_YEAR..MAX_VALID_YEAR }
        val candidateYear = candidate.identity.year?.takeIf { it in MIN_VALID_YEAR..MAX_VALID_YEAR }
        if (targetYear == null || candidateYear == null) {
            return VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.YEAR_MISSING,
                "缺少明确年份，禁止自动切换",
            )
        }
        if (targetYear != candidateYear) {
            return VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.YEAR_MISMATCH,
                "年份不一致（${candidateYear}年），禁止自动切换",
            )
        }

        if (target.mediaKind == VodMediaKind.UNKNOWN || candidate.identity.mediaKind == VodMediaKind.UNKNOWN) {
            return VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.MEDIA_KIND_UNKNOWN,
                "作品类型不明，禁止自动切换",
            )
        }
        if (target.mediaKind != candidate.identity.mediaKind) {
            return VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.MEDIA_KIND_MISMATCH,
                "作品类型不一致，禁止自动切换",
            )
        }

        return when (target.mediaKind) {
            VodMediaKind.MOVIE -> {
                if (target.seasonNumber != null ||
                    target.episodeNumber != null ||
                    candidate.identity.seasonNumber != null ||
                    candidate.identity.episodeNumber != null
                ) {
                    VodIdentityCheckResult.Rejected(
                        VodIdentityRejectReason.MOVIE_HAS_EPISODE_INFO,
                        "电影与剧集信息混杂，禁止自动切换",
                    )
                } else {
                    VodIdentityCheckResult.Verified
                }
            }

            VodMediaKind.SERIES -> {
                val targetSeason = target.seasonNumber?.takeIf { it > 0 }
                val candidateSeason = candidate.identity.seasonNumber?.takeIf { it > 0 }
                if (targetSeason == null || candidateSeason == null) {
                    return VodIdentityCheckResult.Rejected(
                        VodIdentityRejectReason.SEASON_MISSING,
                        "缺少明确季号，禁止自动切换",
                    )
                }
                if (targetSeason != candidateSeason) {
                    return VodIdentityCheckResult.Rejected(
                        VodIdentityRejectReason.SEASON_MISMATCH,
                        "季号不一致（第${candidateSeason}季），禁止自动切换",
                    )
                }
                val targetEpisode = target.episodeNumber?.takeIf { it > 0 }
                val candidateEpisode = candidate.identity.episodeNumber?.takeIf { it > 0 }
                if (targetEpisode == null || candidateEpisode == null) {
                    return VodIdentityCheckResult.Rejected(
                        VodIdentityRejectReason.EPISODE_MISSING,
                        "缺少明确集号，禁止自动切换",
                    )
                }
                if (targetEpisode != candidateEpisode) {
                    return VodIdentityCheckResult.Rejected(
                        VodIdentityRejectReason.EPISODE_MISMATCH,
                        "集号不一致（第${candidateEpisode}集），禁止自动切换",
                    )
                }
                VodIdentityCheckResult.Verified
            }

            VodMediaKind.UNKNOWN -> VodIdentityCheckResult.Rejected(
                VodIdentityRejectReason.MEDIA_KIND_UNKNOWN,
                "作品类型不明，禁止自动切换",
            )
        }
    }
}

private const val RESUME_TAIL_GUARD_MS = 1_000L

/**
 * 进度恢复安全钳制纯函数：
 * - 若原进度无效或新线路不支持 seek，返回 0L（从头安全播放）；
 * - 若已知新线路总时长且原进度超出或过于接近末尾，安全钳制至距末尾 1 秒处（短片段则归零），
 *   避免一 seek 即触发 STATE_ENDED 误判播完。
 */
fun clampResumePosition(
    savedPositionMs: Long,
    durationMs: Long,
    isSeekable: Boolean,
): Long {
    if (savedPositionMs <= 0L || !isSeekable) return 0L
    if (durationMs <= 0L) return savedPositionMs
    if (savedPositionMs >= durationMs) {
        return (durationMs - RESUME_TAIL_GUARD_MS).coerceAtLeast(0L)
    }
    return savedPositionMs
}

/**
 * 触发点播自动换源的故障类型。
 */
enum class VodFailoverTrigger {
    FIRST_FRAME_TIMEOUT,
    STALL_TIMEOUT,
    PLAYER_ERROR,
}

/**
 * 手动选源面板中单条候选线路的可视化状态项。
 */
data class VodManualLineOption(
    val index: Int,
    val line: VodCandidateLine,
    val isCurrent: Boolean,
    val autoEligible: Boolean,
    val failedInSession: Boolean,
    val rejectReasonText: String? = null,
)

/**
 * 协调器下发给播放器的单次线路加载指令。
 */
data class VodLoadCommand(
    val sessionId: Long,
    val attemptId: Long,
    val lineIndex: Int,
    val line: VodCandidateLine,
    val resumePositionMs: Long,
    val isAutoFailover: Boolean,
    val isManualSelection: Boolean,
)

/**
 * 点播播放与换源状态机。
 */
sealed interface VodFailoverState {
    data object Idle : VodFailoverState

    data class Loading(
        val sessionId: Long,
        val attemptId: Long,
        val activeLineIndex: Int,
        val activeLine: VodCandidateLine,
        val resumePositionMs: Long,
        val isSwitching: Boolean,
        val noticeMessage: String? = null,
    ) : VodFailoverState

    data class Playing(
        val sessionId: Long,
        val attemptId: Long,
        val activeLineIndex: Int,
        val activeLine: VodCandidateLine,
        val savedPositionMs: Long,
        val noticeMessage: String? = null,
    ) : VodFailoverState

    data class AllLinesFailed(
        val sessionId: Long,
        val targetIdentity: VodContentIdentity,
        val savedPositionMs: Long,
        val message: String = VodFailoverCoordinator.ALL_LINES_FAILED_MESSAGE,
        val manualOptions: List<VodManualLineOption>,
        val skippedUnverifiedCount: Int,
    ) : VodFailoverState
}

/**
 * 独立点播换源与进度恢复策略引擎（票据 #23 / Q17 / Q20 / Q45 / A07）：
 * - 严格校验同作品、同年、同类型、同季同集身份，不合法或缺失信息的候选线路绝不自动切换；
 * - 首帧超时（默认 5 秒）、持续卡顿超时（默认 8 秒）或播放器报错时，记录当前播放进度并按序切换下一条已核验线路；
 * - 新线路就绪后安全钳制并恢复原进度；稳定播放或用户暂停期间绝不主动切换；
 * - 全部可自动切换线路均失败后，终止自动循环并进入 [VodFailoverState.AllLinesFailed]，交由观众手动选源、重试或返回；
 * - 切集或退出调用 [startSession] / [cancelSession] 立即作废前序会话与定时器，杜绝旧请求抢播。
 */
class VodFailoverCoordinator(
    private val scope: CoroutineScope,
    private var policy: PlaybackPolicy = PlaybackPolicy(),
    private val onLoadLine: (VodLoadCommand) -> Unit = {},
) {
    private val sessionIdGenerator = AtomicLong(0L)
    private val attemptIdGenerator = AtomicLong(0L)

    private val _state = MutableStateFlow<VodFailoverState>(VodFailoverState.Idle)
    val state: StateFlow<VodFailoverState> = _state.asStateFlow()

    private var activeSessionId: Long = 0L
    private var activeAttemptId: Long = 0L
    private var targetIdentity: VodContentIdentity? = null
    private var candidates: List<VodCandidateLine> = emptyList()
    private var identityChecks: List<VodIdentityCheckResult> = emptyList()
    private var initialLineIndex: Int = 0
    private var activeLineIndex: Int = -1
    private val failedLineIndices = LinkedHashSet<Int>()

    private var savedPositionMs: Long = 0L
    private var pendingResumePositionMs: Long? = null
    private var hasRenderedFirstFrame: Boolean = false
    private var isPaused: Boolean = false
    private var inPlaceRecoveryAttempted: Boolean = false

    private var firstFrameTimeoutJob: Job? = null
    private var stallTimeoutJob: Job? = null

    val currentAttemptId: Long
        get() = activeAttemptId

    val currentLineIndex: Int
        get() = activeLineIndex

    val currentSavedPositionMs: Long
        get() = savedPositionMs

    /**
     * 开启新一轮点播播放会话（新影片起播、手动切集或自动连播下一集时调用）。
     * 会立即作废并取消前序会话的所有定时器，防止旧请求抢播。
     */
    fun startSession(
        targetIdentity: VodContentIdentity,
        candidates: List<VodCandidateLine>,
        initialLineIndex: Int = 0,
        initialPositionMs: Long = 0L,
        policy: PlaybackPolicy = this.policy,
    ): VodLoadCommand? {
        cancelTimers()
        val sessionId = sessionIdGenerator.incrementAndGet()
        activeSessionId = sessionId
        activeAttemptId = 0L
        this.policy = policy
        this.targetIdentity = targetIdentity
        this.candidates = candidates
        this.identityChecks = candidates.map { VodFailoverIdentityGuard.verify(targetIdentity, it) }
        this.failedLineIndices.clear()
        this.savedPositionMs = initialPositionMs.coerceAtLeast(0L)
        this.pendingResumePositionMs = this.savedPositionMs.takeIf { it > 0L }
        this.hasRenderedFirstFrame = false
        this.isPaused = false
        this.inPlaceRecoveryAttempted = false

        if (candidates.isEmpty()) {
            this.initialLineIndex = -1
            this.activeLineIndex = -1
            enterAllLinesFailed(sessionId)
            return null
        }

        val safeStartIndex = initialLineIndex.coerceIn(0, candidates.lastIndex)
        this.initialLineIndex = safeStartIndex
        return launchLineAttempt(
            sessionId = sessionId,
            lineIndex = safeStartIndex,
            resumePositionMs = this.savedPositionMs,
            isAutoFailover = false,
            isManualSelection = false,
            noticeMessage = null,
            resetRecoveryFlag = true,
        )
    }

    /** 只追加通过核验的新地址。首选已失败时从新线路恢复，正常播放时不抢播。 */
    fun appendVerified(lines: List<VodCandidateLine>, beforeLoad: (List<VodCandidateLine>) -> Unit = {}) {
        val target = targetIdentity ?: return
        if (activeSessionId == 0L) return
        val seen = candidates.mapTo(mutableSetOf()) { it.url }
        val extra = lines.filter {
            VodFailoverIdentityGuard.verify(target, it) is VodIdentityCheckResult.Verified && seen.add(it.url)
        }
        if (extra.isEmpty()) return
        val next = candidates.size
        candidates = candidates + extra
        identityChecks = identityChecks + extra.map { VodIdentityCheckResult.Verified }
        beforeLoad(candidates)
        if (_state.value is VodFailoverState.AllLinesFailed && !isPaused) {
            launchLineAttempt(activeSessionId, next, savedPositionMs, true, false,
                "正在切换至 ${extra.first().displayName}", true)
        }
    }

    /**
     * 播放器汇报当前播放进度。
     * 仅在当前有效尝试已就绪且完成初始进度恢复后更新 [savedPositionMs]，
     * 防止换源首帧加载阶段的 0ms 进度冲掉已保存的原进度。
     */
    fun onProgressUpdated(
        attemptId: Long,
        positionMs: Long,
        durationMs: Long = 0L,
    ) {
        if (attemptId != activeAttemptId || activeSessionId == 0L) return
        val safePos = positionMs.coerceAtLeast(0L)
        if (pendingResumePositionMs != null) {
            return
        }
        if (hasRenderedFirstFrame && safePos >= 0L) {
            savedPositionMs = if (durationMs > 0L) safePos.coerceAtMost(durationMs) else safePos
            val current = _state.value
            if (current is VodFailoverState.Playing) {
                _state.value = current.copy(savedPositionMs = savedPositionMs)
            }
        }
    }

    /**
     * 播放器汇报当前线路已就绪（STATE_READY）。
     * 若存在待恢复进度，经 [clampResumePosition] 安全钳制后返回目标 seek 位置（> 0L 时播放器应执行 seekTo）。
     */
    fun onPlaybackReady(
        attemptId: Long,
        durationMs: Long,
        isSeekable: Boolean,
        playWhenReady: Boolean,
    ): Long? {
        if (attemptId != activeAttemptId || activeSessionId == 0L) return null
        val line = candidates.getOrNull(activeLineIndex) ?: return null

        cancelFirstFrameTimer()
        cancelStallTimer()
        hasRenderedFirstFrame = true
        inPlaceRecoveryAttempted = false
        isPaused = !playWhenReady

        val pending = pendingResumePositionMs
        pendingResumePositionMs = null
        val seekTarget = if (pending != null && pending > 0L) {
            clampResumePosition(
                savedPositionMs = pending,
                durationMs = durationMs,
                isSeekable = isSeekable,
            ).takeIf { it > 0L }
        } else {
            null
        }
        if (seekTarget != null) {
            savedPositionMs = seekTarget
        }

        val prevLoading = _state.value as? VodFailoverState.Loading
        val notice = if (prevLoading?.isSwitching == true) {
            if (seekTarget != null) {
                "已切换至 ${line.displayName}，正在恢复进度"
            } else {
                "已切换至 ${line.displayName}"
            }
        } else {
            null
        }
        _state.value = VodFailoverState.Playing(
            sessionId = activeSessionId,
            attemptId = attemptId,
            activeLineIndex = activeLineIndex,
            activeLine = line,
            savedPositionMs = savedPositionMs,
            noticeMessage = notice,
        )
        return seekTarget
    }

    /**
     * 播放器汇报恢复稳定播放：取消卡顿超时，不主动切换线路。
     */
    fun onPlaybackPlaying(attemptId: Long) {
        if (attemptId != activeAttemptId || activeSessionId == 0L) return
        val line = candidates.getOrNull(activeLineIndex) ?: return
        isPaused = false
        cancelStallTimer()
        if (!hasRenderedFirstFrame && firstFrameTimeoutJob == null) {
            scheduleFirstFrameTimeout(activeSessionId, attemptId, policy.firstFrameMs)
        }
        if (hasRenderedFirstFrame) {
            inPlaceRecoveryAttempted = false
            _state.value = VodFailoverState.Playing(
                sessionId = activeSessionId,
                attemptId = attemptId,
                activeLineIndex = activeLineIndex,
                activeLine = line,
                savedPositionMs = savedPositionMs,
                noticeMessage = (_state.value as? VodFailoverState.Playing)?.noticeMessage,
            )
        }
    }

    /**
     * 播放器汇报用户主动暂停：取消卡顿计时并保存进度，暂停期间绝不触发自动换源。
     */
    fun onPlaybackPaused(
        attemptId: Long,
        currentPositionMs: Long = -1L,
    ) {
        if (attemptId != activeAttemptId || activeSessionId == 0L) return
        isPaused = true
        cancelTimers()
        capturePositionIfValid(currentPositionMs)
    }

    /**
     * 播放器汇报缓冲（STATE_BUFFERING）：
     * - 若已出首帧且未暂停，启动连续卡顿计时器（默认 8 秒）；
     * - 尚未出首帧时，沿用首帧超时计时器（默认 5 秒）。
     */
    fun onPlaybackBuffering(
        attemptId: Long,
        currentPositionMs: Long = -1L,
    ) {
        if (attemptId != activeAttemptId || activeSessionId == 0L) return
        capturePositionIfValid(currentPositionMs)
        if (hasRenderedFirstFrame && !isPaused && stallTimeoutJob == null) {
            scheduleStallTimeout(
                sessionId = activeSessionId,
                attemptId = attemptId,
                delayMs = policy.stallMs.coerceAtLeast(0L),
            )
        }
    }

    /**
     * 播放器汇报播放错误：立即保存当前进度并尝试切换到下一条经严格身份核验的备用线路。
     */
    fun onPlaybackError(
        attemptId: Long,
        currentPositionMs: Long = -1L,
    ): VodLoadCommand? {
        if (attemptId != activeAttemptId || activeSessionId == 0L) return null
        capturePositionIfValid(currentPositionMs)
        return handleFailure(
            sessionId = activeSessionId,
            trigger = VodFailoverTrigger.PLAYER_ERROR,
        )
    }

    /**
     * 用户手动选择指定候选线路（播放中切换线路或全部失败后手动选源）：
     * - 经身份核验的同作品同集线路默认保留原进度；
     * - 未通过严格身份核验的来源（如缺集号、不同年份或不同集号）默认从 0 起播，避免误 seek 串进度。
     */
    fun selectLineManually(
        lineIndex: Int,
        preservePositionMs: Long? = null,
    ): VodLoadCommand? {
        if (activeSessionId == 0L || lineIndex !in candidates.indices) return null
        cancelTimers()
        val line = candidates[lineIndex]
        val isVerified = identityChecks.getOrNull(lineIndex) is VodIdentityCheckResult.Verified
        val resumePos = if (isVerified) {
            (preservePositionMs ?: savedPositionMs).coerceAtLeast(0L)
        } else {
            0L
        }
        failedLineIndices.remove(lineIndex)
        return launchLineAttempt(
            sessionId = activeSessionId,
            lineIndex = lineIndex,
            resumePositionMs = resumePos,
            isAutoFailover = false,
            isManualSelection = true,
            noticeMessage = "正在切换至 ${line.displayName}",
            resetRecoveryFlag = true,
        )
    }

    /**
     * 用户在全部失败面板点击「重试」：清空本轮失败标记，保留原进度从首选线路重新发起尝试。
     */
    fun retryCurrentSession(): VodLoadCommand? {
        if (activeSessionId == 0L || candidates.isEmpty()) return null
        cancelTimers()
        failedLineIndices.clear()
        val startIdx = initialLineIndex.coerceIn(0, candidates.lastIndex)
        return launchLineAttempt(
            sessionId = activeSessionId,
            lineIndex = startIdx,
            resumePositionMs = savedPositionMs,
            isAutoFailover = false,
            isManualSelection = true,
            noticeMessage = "正在重新连接 ${candidates[startIdx].displayName}",
            resetRecoveryFlag = true,
        )
    }

    /**
     * 返回当前会话全部候选线路的状态列表（供播放中换线与全部失败手动选源面板使用）。
     */
    fun manualLineOptions(): List<VodManualLineOption> {
        return candidates.mapIndexed { idx, candidate ->
            val check = identityChecks.getOrNull(idx)
            VodManualLineOption(
                index = idx,
                line = candidate,
                isCurrent = idx == activeLineIndex,
                autoEligible = check is VodIdentityCheckResult.Verified,
                failedInSession = idx in failedLineIndices,
                rejectReasonText = (check as? VodIdentityCheckResult.Rejected)?.reasonText,
            )
        }
    }

    /**
     * 取消当前点播换源会话（手动切集、播完或退出播放器时调用），彻底阻止旧异步任务抢播。
     */
    fun cancelSession() {
        cancelTimers()
        sessionIdGenerator.incrementAndGet()
        activeSessionId = 0L
        activeAttemptId = 0L
        pendingResumePositionMs = null
        hasRenderedFirstFrame = false
        isPaused = false
        inPlaceRecoveryAttempted = false
        _state.value = VodFailoverState.Idle
    }

    private fun handleFailure(
        sessionId: Long,
        trigger: VodFailoverTrigger,
    ): VodLoadCommand? {
        if (sessionId != activeSessionId) return null
        cancelTimers()

        val nextVerifiedIndex = findNextVerifiedCandidateIndex(excludeIndex = activeLineIndex)
        if (nextVerifiedIndex != null) {
            if (activeLineIndex >= 0) {
                failedLineIndices.add(activeLineIndex)
            }
            val nextLine = candidates[nextVerifiedIndex]
            val triggerHint = when (trigger) {
                VodFailoverTrigger.FIRST_FRAME_TIMEOUT -> "线路加载超时"
                VodFailoverTrigger.STALL_TIMEOUT -> "当前线路持续卡顿"
                VodFailoverTrigger.PLAYER_ERROR -> "当前线路异常"
            }
            return launchLineAttempt(
                sessionId = sessionId,
                lineIndex = nextVerifiedIndex,
                resumePositionMs = savedPositionMs,
                isAutoFailover = true,
                isManualSelection = false,
                noticeMessage = "$triggerHint，正在切换至 ${nextLine.displayName}",
                resetRecoveryFlag = true,
            )
        }

        // 无下一条通过严格身份核验的备用线路：
        // 仅在持续卡顿且尚未尝试过原地恢复时允许重连 1 次；报错/首帧超时/二次卡顿均直接进入全部失败兜底，不陷入死循环。
        if (trigger == VodFailoverTrigger.STALL_TIMEOUT &&
            !inPlaceRecoveryAttempted &&
            activeLineIndex in candidates.indices
        ) {
            inPlaceRecoveryAttempted = true
            val currentLine = candidates[activeLineIndex]
            return launchLineAttempt(
                sessionId = sessionId,
                lineIndex = activeLineIndex,
                resumePositionMs = savedPositionMs,
                isAutoFailover = true,
                isManualSelection = false,
                noticeMessage = "播放卡顿，正在尝试恢复 ${currentLine.displayName}",
                resetRecoveryFlag = false,
            )
        }

        if (activeLineIndex >= 0) {
            failedLineIndices.add(activeLineIndex)
        }
        enterAllLinesFailed(sessionId)
        return null
    }

    private fun findNextVerifiedCandidateIndex(excludeIndex: Int): Int? {
        if (candidates.isEmpty()) return null
        val startSearch = if (excludeIndex >= 0) excludeIndex + 1 else 0
        // 先按顺序向后查找，再环绕检查起始前的其他已核验备用线路（支持从非第 0 条起播时切回前面的有效线路）
        val searchOrder = (startSearch until candidates.size) + (0 until startSearch.coerceAtMost(candidates.size))
        return searchOrder.sortedBy { VodAggregation.directFirst(candidates[it].url) }.firstOrNull { idx ->
            idx != excludeIndex &&
                idx !in failedLineIndices &&
                identityChecks.getOrNull(idx) is VodIdentityCheckResult.Verified
        }
    }

    private fun launchLineAttempt(
        sessionId: Long,
        lineIndex: Int,
        resumePositionMs: Long,
        isAutoFailover: Boolean,
        isManualSelection: Boolean,
        noticeMessage: String?,
        resetRecoveryFlag: Boolean,
    ): VodLoadCommand {
        val attemptId = attemptIdGenerator.incrementAndGet()
        activeAttemptId = attemptId
        activeLineIndex = lineIndex
        hasRenderedFirstFrame = false
        isPaused = false
        if (resetRecoveryFlag) {
            inPlaceRecoveryAttempted = false
        }
        val safeResume = resumePositionMs.coerceAtLeast(0L)
        pendingResumePositionMs = safeResume.takeIf { it > 0L }

        val line = candidates[lineIndex]
        _state.value = VodFailoverState.Loading(
            sessionId = sessionId,
            attemptId = attemptId,
            activeLineIndex = lineIndex,
            activeLine = line,
            resumePositionMs = safeResume,
            isSwitching = isAutoFailover || isManualSelection,
            noticeMessage = noticeMessage,
        )

        val command = VodLoadCommand(
            sessionId = sessionId,
            attemptId = attemptId,
            lineIndex = lineIndex,
            line = line,
            resumePositionMs = safeResume,
            isAutoFailover = isAutoFailover,
            isManualSelection = isManualSelection,
        )
        if (!isPaused) scheduleFirstFrameTimeout(
            sessionId = sessionId,
            attemptId = attemptId,
            delayMs = policy.firstFrameMs.coerceAtLeast(0L),
        )
        onLoadLine(command)
        return command
    }

    private fun enterAllLinesFailed(sessionId: Long) {
        if (sessionId != activeSessionId) return
        cancelTimers()
        activeAttemptId = 0L
        hasRenderedFirstFrame = false
        val identity = targetIdentity ?: VodContentIdentity(title = "")
        val skippedUnverified = identityChecks.count { it is VodIdentityCheckResult.Rejected }
        _state.value = VodFailoverState.AllLinesFailed(
            sessionId = sessionId,
            targetIdentity = identity,
            savedPositionMs = savedPositionMs,
            message = ALL_LINES_FAILED_MESSAGE,
            manualOptions = manualLineOptions(),
            skippedUnverifiedCount = skippedUnverified,
        )
    }

    private fun capturePositionIfValid(positionMs: Long) {
        if (positionMs > 0L && pendingResumePositionMs == null) {
            savedPositionMs = positionMs
        }
    }

    private fun scheduleFirstFrameTimeout(
        sessionId: Long,
        attemptId: Long,
        delayMs: Long,
    ) {
        firstFrameTimeoutJob?.cancel()
        firstFrameTimeoutJob = scope.launch {
            delay(delayMs)
            if (sessionId != activeSessionId || attemptId != activeAttemptId || hasRenderedFirstFrame) {
                return@launch
            }
            handleFailure(sessionId, VodFailoverTrigger.FIRST_FRAME_TIMEOUT)
        }
    }

    private fun scheduleStallTimeout(
        sessionId: Long,
        attemptId: Long,
        delayMs: Long,
    ) {
        stallTimeoutJob?.cancel()
        stallTimeoutJob = scope.launch {
            delay(delayMs)
            if (sessionId != activeSessionId || attemptId != activeAttemptId || !hasRenderedFirstFrame || isPaused) {
                return@launch
            }
            handleFailure(sessionId, VodFailoverTrigger.STALL_TIMEOUT)
        }
    }

    private fun cancelFirstFrameTimer() {
        firstFrameTimeoutJob?.cancel()
        firstFrameTimeoutJob = null
    }

    private fun cancelStallTimer() {
        stallTimeoutJob?.cancel()
        stallTimeoutJob = null
    }

    private fun cancelTimers() {
        cancelFirstFrameTimer()
        cancelStallTimer()
    }

    companion object {
        const val ALL_LINES_FAILED_MESSAGE = "当前线路暂时无法播放，可手动选择其他来源或重试"
    }
}
