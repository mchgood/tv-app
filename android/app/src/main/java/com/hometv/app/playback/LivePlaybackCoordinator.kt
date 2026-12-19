package com.hometv.app.playback

import com.hometv.app.diagnostics.DiagnosticFailureReason
import com.hometv.app.diagnostics.RawPlaybackDiagnosticEvent
import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.player.LivePlayer
import com.hometv.app.player.PlaybackRequest
import com.hometv.app.player.PlayerErrorType
import com.hometv.app.player.PlayerEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

sealed interface LivePlaybackState {
    data object Idle : LivePlaybackState

    data class Connecting(
        val channel: Channel,
        val lineId: String,
    ) : LivePlaybackState

    data class Playing(
        val channel: Channel,
        val lineId: String,
    ) : LivePlaybackState

    data class SwitchingLine(
        val channel: Channel,
        val lineId: String,
    ) : LivePlaybackState

    data class AllLinesFailed(
        val channel: Channel,
        val message: String = DEFAULT_FAILURE_MESSAGE,
    ) : LivePlaybackState {
        companion object {
            const val DEFAULT_FAILURE_MESSAGE =
                "当前频道暂时无法播放。按确定键重试，按上下键切换频道"
        }
    }

    data class PausedForLifecycle(
        val channel: Channel,
    ) : LivePlaybackState
}

/**
 * 直播播放协调器接口契约：
 * 统一管理多线路自动选线、首帧超时切换、卡顿恢复/换线、全失败低频重试与跨频道防抢播。
 */
interface LivePlaybackCoordinator {
    val playbackState: StateFlow<LivePlaybackState>

    fun playChannel(channel: Channel, policy: PlaybackPolicy = PlaybackPolicy())

    fun retryCurrentChannel()

    /**
     * 手动切换当前频道至指定播放线路，保留其余线路作为后续容错备选；
     * 若当前无活动频道或目标线路不存在则返回 false。
     */
    fun selectLine(lineId: String): Boolean = false

    fun updatePolicy(policy: PlaybackPolicy)

    fun updateChannelDefinition(channel: Channel)

    /**
     * 仅在生命周期暂停态（PausedForLifecycle）同步替换待唤醒的目标频道（例如暂停前频道已被新配置删除，改回退至默认频道）。
     * 绝不在休眠/后台期间提前起播。
     */
    fun updatePausedChannel(channel: Channel)

    fun clearChannel() = onHostStop()

    fun onHostStop()

    fun onHostStart()

    fun release()
}

/**
 * 兼容既有调用方（`LivePlaybackCoordinator(player, scope)`）的工厂函数。
 */
fun LivePlaybackCoordinator(
    player: LivePlayer,
    scope: CoroutineScope,
    lineHistoryStore: LineHistoryStore = InMemoryLineHistoryStore(),
    lineOrderResolver: LineOrderResolver = LineOrderResolver(lineHistoryStore),
    clock: () -> Long = { lineHistoryStore.currentTimeMs() },
    onDiagnosticEvent: ((RawPlaybackDiagnosticEvent) -> Unit)? = null,
): LivePlaybackCoordinator = DefaultLivePlaybackCoordinator(
    player = player,
    scope = scope,
    lineHistoryStore = lineHistoryStore,
    lineOrderResolver = lineOrderResolver,
    clock = clock,
    onDiagnosticEvent = onDiagnosticEvent,
)

/**
 * 默认直播播放协调器实现（票据 06）。
 */
class DefaultLivePlaybackCoordinator(
    private val player: LivePlayer,
    private val scope: CoroutineScope,
    private val lineHistoryStore: LineHistoryStore = InMemoryLineHistoryStore(),
    private val lineOrderResolver: LineOrderResolver = LineOrderResolver(lineHistoryStore),
    private val clock: () -> Long = { lineHistoryStore.currentTimeMs() },
    private val onDiagnosticEvent: ((RawPlaybackDiagnosticEvent) -> Unit)? = null,
) : LivePlaybackCoordinator {

    private val requestIdGenerator = AtomicLong(0L)
    private val sessionTokenGenerator = AtomicLong(0L)

    private val _playbackState = MutableStateFlow<LivePlaybackState>(LivePlaybackState.Idle)
    override val playbackState: StateFlow<LivePlaybackState> = _playbackState.asStateFlow()

    private var currentChannel: Channel? = null
    private var currentPolicy: PlaybackPolicy = PlaybackPolicy()
    private var candidateLines: List<PlaybackLine> = emptyList()
    private var currentLineIndex: Int = 0
    private var activeSessionToken: Long = 0L
    private var activeRequestId: Long = 0L
    private var hasRenderedFirstFrame: Boolean = false
    private var firstFrameWaitStartedAtMs: Long? = null
    private var stallStartedAtMs: Long? = null
    private var retryWaitStartedAtMs: Long? = null
    private var inPlaceRecoveryAttemptedForCurrentLine: Boolean = false
    private var pausedByLifecycle: Boolean = false
    private var lastTriedLineId: String? = null
    private var lastFirstFrameMs: Long? = null
    private var lastDecoderError: String? = null
    private var currentLineStallCount: Int = 0
    private var sessionStallCount: Int = 0
    private var observerJob: Job? = null
    private var startSessionJob: Job? = null
    private var firstFrameTimeoutJob: Job? = null
    private var stallTimeoutJob: Job? = null
    private var lowFrequencyRetryJob: Job? = null

    init {
        observerJob = scope.launch {
            player.eventStream.collect { event ->
                handlePlayerEvent(event)
            }
        }
    }

    override fun playChannel(channel: Channel, policy: PlaybackPolicy) {
        pausedByLifecycle = false
        currentChannel = channel
        currentPolicy = policy
        val token = beginNewSession()
        startChannelSession(channel, token)
    }

    override fun retryCurrentChannel() {
        val channel = currentChannel ?: return
        playChannel(channel, currentPolicy)
    }

    override fun selectLine(lineId: String): Boolean {
        val channel = currentChannel ?: return false
        val targetLine = channel.lines.firstOrNull { it.id == lineId } ?: return false
        val currentState = _playbackState.value
        if (!pausedByLifecycle &&
            currentState is LivePlaybackState.Playing &&
            currentState.channel.id == channel.id &&
            currentState.lineId == targetLine.id
        ) {
            return true
        }
        pausedByLifecycle = false
        val token = beginNewSession()
        val remaining = channel.lines
            .filterNot { it.id == targetLine.id }
            .sortedBy { it.priority }
        candidateLines = listOf(targetLine) + remaining
        currentLineIndex = 0
        startLineAt(index = 0, isSwitch = true, token = token)
        return true
    }

    override fun updatePolicy(policy: PlaybackPolicy) {
        currentPolicy = policy
        val firstFrameStart = firstFrameWaitStartedAtMs
        if (!pausedByLifecycle && !hasRenderedFirstFrame && activeRequestId > 0L && firstFrameStart != null) {
            val elapsed = (clock() - firstFrameStart).coerceAtLeast(0L)
            val remaining = (policy.firstFrameMs - elapsed).coerceAtLeast(0L)
            scheduleFirstFrameTimeout(
                token = activeSessionToken,
                requestId = activeRequestId,
                delayMs = remaining,
            )
        }
        val stallStart = stallStartedAtMs
        if (!pausedByLifecycle && hasRenderedFirstFrame && activeRequestId > 0L && stallStart != null) {
            val elapsed = (clock() - stallStart).coerceAtLeast(0L)
            val remaining = (policy.stallMs - elapsed).coerceAtLeast(0L)
            scheduleStallTimeout(
                token = activeSessionToken,
                requestId = activeRequestId,
                delayMs = remaining,
            )
        }
        val retryStart = retryWaitStartedAtMs
        if (!pausedByLifecycle && _playbackState.value is LivePlaybackState.AllLinesFailed && retryStart != null) {
            val elapsed = (clock() - retryStart).coerceAtLeast(0L)
            val remaining = (policy.retryMs - elapsed).coerceAtLeast(0L)
            scheduleLowFrequencyRetry(
                token = activeSessionToken,
                delayMs = remaining,
            )
        }
    }

    override fun updateChannelDefinition(channel: Channel) {
        val existing = currentChannel ?: return
        if (existing.id == channel.id) {
            currentChannel = channel
            if (pausedByLifecycle) {
                _playbackState.value = LivePlaybackState.PausedForLifecycle(channel)
            }
        }
    }

    override fun updatePausedChannel(channel: Channel) {
        if (!pausedByLifecycle) return
        currentChannel = channel
        _playbackState.value = LivePlaybackState.PausedForLifecycle(channel)
    }

    override fun clearChannel() {
        onHostStop()
        currentChannel = null
        _playbackState.value = LivePlaybackState.Idle
    }

    override fun onHostStop() {
        val channel = currentChannel ?: return
        pausedByLifecycle = true
        beginNewSession()
        player.stop()
        _playbackState.value = LivePlaybackState.PausedForLifecycle(channel)
    }

    override fun onHostStart() {
        val channel = currentChannel ?: return
        if (!pausedByLifecycle) return
        pausedByLifecycle = false
        playChannel(channel, currentPolicy)
    }

    override fun release() {
        beginNewSession()
        observerJob?.cancel()
        observerJob = null
        player.release()
        _playbackState.value = LivePlaybackState.Idle
    }

    private fun beginNewSession(): Long {
        val token = sessionTokenGenerator.incrementAndGet()
        activeSessionToken = token
        activeRequestId = 0L
        hasRenderedFirstFrame = false
        inPlaceRecoveryAttemptedForCurrentLine = false
        lastTriedLineId = null
        lastFirstFrameMs = null
        lastDecoderError = null
        currentLineStallCount = 0
        sessionStallCount = 0
        cancelFirstFrameTimer()
        cancelStallTimer()
        cancelLowFrequencyRetryTimer()
        startSessionJob?.cancel()
        startSessionJob = null
        return token
    }

    private fun startChannelSession(channel: Channel, token: Long) {
        if (channel.lines.isEmpty()) {
            enterAllLinesFailed(channel, token)
            return
        }
        startSessionJob = scope.launch {
            val resolved = lineOrderResolver.resolve(channel, clock())
            if (token != activeSessionToken || pausedByLifecycle) return@launch
            candidateLines = resolved
            currentLineIndex = 0
            if (candidateLines.isEmpty()) {
                enterAllLinesFailed(channel, token)
                return@launch
            }
            startLineAt(index = 0, isSwitch = false, token = token)
        }
    }

    private fun startLineAt(
        index: Int,
        isSwitch: Boolean,
        token: Long,
        resetRecoveryFlag: Boolean = true,
    ) {
        if (token != activeSessionToken || pausedByLifecycle) return
        val channel = currentChannel ?: return
        val line = candidateLines.getOrNull(index)
        if (line == null) {
            enterAllLinesFailed(channel, token)
            return
        }
        currentLineIndex = index
        val reqId = requestIdGenerator.incrementAndGet()
        activeRequestId = reqId
        hasRenderedFirstFrame = false
        lastTriedLineId = line.id
        lastFirstFrameMs = null
        lastDecoderError = null
        currentLineStallCount = 0
        if (resetRecoveryFlag) {
            inPlaceRecoveryAttemptedForCurrentLine = false
        }
        cancelStallTimer()
        firstFrameWaitStartedAtMs = clock()
        _playbackState.value = if (isSwitch) {
            LivePlaybackState.SwitchingLine(channel, line.id)
        } else {
            LivePlaybackState.Connecting(channel, line.id)
        }
        player.play(
            PlaybackRequest(
                requestId = reqId,
                channelId = channel.id,
                lineId = line.id,
                url = line.url,
                headers = line.headers,
            ),
        )
        scheduleFirstFrameTimeout(
            token = token,
            requestId = reqId,
            delayMs = currentPolicy.firstFrameMs.coerceAtLeast(0L),
        )
    }

    private fun scheduleFirstFrameTimeout(token: Long, requestId: Long, delayMs: Long) {
        firstFrameTimeoutJob?.cancel()
        firstFrameTimeoutJob = scope.launch {
            delay(delayMs)
            if (token != activeSessionToken || requestId != activeRequestId || pausedByLifecycle || hasRenderedFirstFrame) {
                return@launch
            }
            val now = clock()
            val elapsedMs = firstFrameWaitStartedAtMs?.let { (now - it).coerceAtLeast(0L) }
                ?: currentPolicy.firstFrameMs.coerceAtLeast(0L)
            emitDiagnostic(
                RawPlaybackDiagnosticEvent(
                    failureReason = DiagnosticFailureReason.FIRST_FRAME_TIMEOUT,
                    lineId = candidateLines.getOrNull(currentLineIndex)?.id,
                    decoderError = null,
                    firstFrameMs = elapsedMs,
                    stallCount = currentLineStallCount,
                    occurredAtMs = now,
                ),
            )
            failCurrentLineAndAdvance(token)
        }
    }

    private fun cancelFirstFrameTimer() {
        firstFrameTimeoutJob?.cancel()
        firstFrameTimeoutJob = null
        firstFrameWaitStartedAtMs = null
    }

    private fun scheduleStallTimeout(token: Long, requestId: Long, delayMs: Long) {
        stallTimeoutJob?.cancel()
        stallTimeoutJob = scope.launch {
            delay(delayMs)
            if (token != activeSessionToken || requestId != activeRequestId || pausedByLifecycle || !hasRenderedFirstFrame) {
                return@launch
            }
            handleStallTimeout(token)
        }
    }

    private fun cancelStallTimer() {
        stallTimeoutJob?.cancel()
        stallTimeoutJob = null
        stallStartedAtMs = null
    }

    private fun handleStallTimeout(token: Long) {
        cancelStallTimer()
        emitDiagnostic(
            RawPlaybackDiagnosticEvent(
                failureReason = DiagnosticFailureReason.STALL_SWITCH,
                lineId = candidateLines.getOrNull(currentLineIndex)?.id,
                decoderError = null,
                firstFrameMs = lastFirstFrameMs,
                stallCount = currentLineStallCount.coerceAtLeast(1),
                occurredAtMs = clock(),
            ),
        )
        val hasNextLine = currentLineIndex + 1 < candidateLines.size
        if (hasNextLine) {
            failCurrentLineAndAdvance(token)
            return
        }
        if (!inPlaceRecoveryAttemptedForCurrentLine) {
            inPlaceRecoveryAttemptedForCurrentLine = true
            startLineAt(
                index = currentLineIndex,
                isSwitch = false,
                token = token,
                resetRecoveryFlag = false,
            )
        } else {
            failCurrentLineAndAdvance(token)
        }
    }

    private fun failCurrentLineAndAdvance(token: Long) {
        val channel = currentChannel ?: return
        val activeLine = candidateLines.getOrNull(currentLineIndex)
        cancelFirstFrameTimer()
        cancelStallTimer()
        if (activeLine != null) {
            lineHistoryStore.recordFailure(channel.id, activeLine.id, clock())
        }
        val nextIndex = currentLineIndex + 1
        if (nextIndex < candidateLines.size) {
            startLineAt(nextIndex, isSwitch = true, token = token)
        } else {
            enterAllLinesFailed(channel, token)
        }
    }

    private fun enterAllLinesFailed(channel: Channel, token: Long) {
        if (token != activeSessionToken || pausedByLifecycle) return
        val reportedLineId = lastTriedLineId
        val reportedDecoderError = lastDecoderError
        val reportedFirstFrameMs = lastFirstFrameMs
        val reportedStallCount = sessionStallCount
        activeRequestId = 0L
        hasRenderedFirstFrame = false
        inPlaceRecoveryAttemptedForCurrentLine = false
        cancelFirstFrameTimer()
        cancelStallTimer()
        player.stop()
        emitDiagnostic(
            RawPlaybackDiagnosticEvent(
                failureReason = DiagnosticFailureReason.ALL_LINES_FAILED,
                lineId = reportedLineId,
                decoderError = reportedDecoderError,
                firstFrameMs = reportedFirstFrameMs,
                stallCount = reportedStallCount,
                occurredAtMs = clock(),
            ),
        )
        _playbackState.value = LivePlaybackState.AllLinesFailed(channel)
        retryWaitStartedAtMs = clock()
        scheduleLowFrequencyRetry(
            token = token,
            delayMs = currentPolicy.retryMs.coerceAtLeast(0L),
        )
    }

    private fun scheduleLowFrequencyRetry(token: Long, delayMs: Long) {
        lowFrequencyRetryJob?.cancel()
        lowFrequencyRetryJob = scope.launch {
            delay(delayMs)
            if (token != activeSessionToken || pausedByLifecycle) return@launch
            val channel = currentChannel ?: return@launch
            val nextToken = beginNewSession()
            startChannelSession(channel, nextToken)
        }
    }

    private fun cancelLowFrequencyRetryTimer() {
        lowFrequencyRetryJob?.cancel()
        lowFrequencyRetryJob = null
        retryWaitStartedAtMs = null
    }

    private fun handlePlayerEvent(event: PlayerEvent) {
        val channel = currentChannel ?: return
        val activeLine = candidateLines.getOrNull(currentLineIndex) ?: return
        if (pausedByLifecycle) return
        val token = activeSessionToken

        when (event) {
            is PlayerEvent.FirstFrameRendered -> {
                if (event.requestId != activeRequestId) return
                lastFirstFrameMs = firstFrameWaitStartedAtMs?.let { (clock() - it).coerceAtLeast(0L) }
                hasRenderedFirstFrame = true
                inPlaceRecoveryAttemptedForCurrentLine = false
                cancelFirstFrameTimer()
                cancelStallTimer()
                _playbackState.value = LivePlaybackState.Playing(channel, activeLine.id)
                scope.launch {
                    lineHistoryStore.recordSuccess(channel.id, activeLine.id)
                }
            }

            is PlayerEvent.Playing -> {
                if (event.requestId != activeRequestId) return
                // 仅在真正收到首帧出画（FirstFrameRendered）后才视为稳定播放；
                // 未出首帧前收到 Playing 不得取消首帧超时保护，防止仅出声或解码卡死黑屏时 5 秒超时失效。
                if (!hasRenderedFirstFrame) return
                inPlaceRecoveryAttemptedForCurrentLine = false
                cancelStallTimer()
                _playbackState.value = LivePlaybackState.Playing(channel, activeLine.id)
            }

            is PlayerEvent.Buffering -> {
                if (event.requestId != activeRequestId) return
                if (hasRenderedFirstFrame && stallStartedAtMs == null) {
                    currentLineStallCount += 1
                    sessionStallCount += 1
                    stallStartedAtMs = clock()
                    scheduleStallTimeout(
                        token = token,
                        requestId = event.requestId,
                        delayMs = currentPolicy.stallMs.coerceAtLeast(0L),
                    )
                }
            }

            is PlayerEvent.Error -> {
                if (event.requestId != activeRequestId) return
                val reason = when (event.errorType) {
                    PlayerErrorType.DECODER -> DiagnosticFailureReason.DECODER_ERROR
                    PlayerErrorType.TIMEOUT ->
                        if (!hasRenderedFirstFrame) DiagnosticFailureReason.FIRST_FRAME_TIMEOUT
                        else DiagnosticFailureReason.PLAYBACK_ERROR
                    PlayerErrorType.NETWORK -> DiagnosticFailureReason.NETWORK_ERROR
                    PlayerErrorType.SOURCE -> DiagnosticFailureReason.SOURCE_ERROR
                    PlayerErrorType.UNKNOWN -> DiagnosticFailureReason.PLAYBACK_ERROR
                }
                val decoderCode = if (event.errorType == PlayerErrorType.DECODER) event.safeCode else null
                lastDecoderError = decoderCode
                val now = clock()
                val firstFrame = if (hasRenderedFirstFrame) {
                    lastFirstFrameMs
                } else {
                    firstFrameWaitStartedAtMs?.let { (now - it).coerceAtLeast(0L) }
                }
                emitDiagnostic(
                    RawPlaybackDiagnosticEvent(
                        failureReason = reason,
                        lineId = activeLine.id,
                        decoderError = decoderCode,
                        firstFrameMs = firstFrame,
                        stallCount = currentLineStallCount,
                        occurredAtMs = now,
                    ),
                )
                failCurrentLineAndAdvance(token)
            }

            is PlayerEvent.Loading,
            PlayerEvent.Idle,
            PlayerEvent.Stopped -> Unit
        }
    }

    private fun emitDiagnostic(event: RawPlaybackDiagnosticEvent) {
        runCatching {
            onDiagnosticEvent?.invoke(event)
        }
    }
}
