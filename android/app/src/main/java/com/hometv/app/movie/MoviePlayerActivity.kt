package com.hometv.app.movie

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.content.res.AppCompatResources
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.ui.PlayerView
import com.hometv.app.HomeTvApplication
import com.hometv.app.R
import com.hometv.app.player.*
import com.hometv.app.ui.overlay.PlayerOptionsMenuController
import com.hometv.app.ui.overlay.PlayerOptionsMenuState
import com.hometv.app.ui.overlay.LineChoice
import com.hometv.app.history.VodMediaType
import com.hometv.app.history.VodWorkId
import com.hometv.app.history.WatchHistoryRecord
import com.hometv.app.history.WatchHistoryRecorder
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 点播全屏播放器：
 * - 电影模式：保持 #18 轻量播放语义，仅传入 "url" 即可起播，播完返回；
 * - 电视剧模式：挂载 [SeriesPlaybackController]，支持选集起播、播完自动连播下一集、
 *   末集友好收尾、遥控器暂停/继续/上下集/选集浮层/返回选集/退出到直播，
 *   并向外部暴露播放状态与进度回调接口，供后续 #22（观看历史续播）与 #23（点播换源）挂载。
 */
@OptIn(UnstableApi::class)
class MoviePlayerActivity : ComponentActivity() {

    private lateinit var surface: PlayerView
    private var player: Player? = null
    private var position: Long = 0L
    private var activeMovieMetadata: Movie? = null
    private var activeMovieWorkId: String? = null
    private var watchHistoryRecorder: WatchHistoryRecorder? = null

    private var _seriesController: SeriesPlaybackController? = null
    val seriesController: SeriesPlaybackController?
        get() = _seriesController

    private val isSeriesMode: Boolean
        get() = _seriesController != null

    // 电视剧模式自绘遥控覆盖层组件
    private var headerBar: LinearLayout? = null
    private var headerTitleView: TextView? = null
    private var headerStatusView: TextView? = null
    private var noticeBannerView: TextView? = null
    private var controlsBar: LinearLayout? = null
    private var btnPlayPause: Button? = null
    private var btnPrevEpisode: Button? = null
    private var btnNextEpisode: Button? = null
    private var btnOpenEpisodes: Button? = null
    private var btnExitToLive: Button? = null
    private var episodeDrawerOverlay: FrameLayout? = null
    private var completionOverlay: FrameLayout? = null
    private var completionTitleView: TextView? = null
    private var completionSubtitleView: TextView? = null
    private var completionReturnButton: Button? = null

    private var hideControlsJob: Job? = null
    private var hideNoticeJob: Job? = null
    private var hideSeekOverlayJob: Job? = null
    private var progressReportJob: Job? = null
    private var userPaused: Boolean = false
    private var lastSeekAtMs: Long = 0L

    // 电影与电视剧共用的底部遥控进度条与快进/快退提示浮层
    private var seekOverlay: LinearLayout? = null
    private var seekActionView: TextView? = null
    private var seekTimeView: TextView? = null
    private var seekProgressBar: ProgressBar? = null
    private var seekHintView: TextView? = null
    private var seriesControlTimeView: TextView? = null
    private var seriesControlProgressBar: ProgressBar? = null

    fun addPlaybackObserver(observer: VodPlaybackObserver) {
        _seriesController?.addObserver(observer)
    }

    fun removePlaybackObserver(observer: VodPlaybackObserver) {
        _seriesController?.removeObserver(observer)
    }

    private lateinit var options: PlayerOptionsMenuController
    private var decoder = DecoderMode.AUTO
    private var aspect = AspectRatioMode.ORIGINAL
    private var speed = 1f
    private var bandwidth = 0L
    private var naturalRatio = 0f
    private var optionsJob: Job? = null

    private fun elderMode(): Boolean {
        val container = (application as? HomeTvApplication)?.appContainer ?: return false
        container.deviceAccess?.currentConfig()?.let { return it.features.elder }
        val state = container.configRepository.configState.value
        return (state as? com.hometv.app.config.ConfigState.Ready)?.config?.features?.elder == true
    }

    private fun buildPlayer(): Player {
        playerFactoryForTest?.let { return it(this) }
        val meter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(this).build()
        val kernel = ExoPlayer.Builder(this, DecoderMediaCodecSelector.createRenderersFactory(this, decoder))
            .setMediaSourceFactory(DefaultMediaSourceFactory(OkHttpDataSource.Factory(VodNetwork.playback)))
            .setBandwidthMeter(meter).build()
        meter.addEventListener(android.os.Handler(mainLooper)) { elapsed, bytes, _ ->
            if (player === kernel && elapsed > 0) bandwidth = bytes * 8000L / elapsed
        }
        ExoPlayerOptionsHelper.applyPlaybackSpeed(kernel, speed)
        return kernel
    }

    private fun changeDecoder(mode: DecoderMode) {
        if (decoder == mode) return
        position = savedPosition()
        cancelContent()
        surface.player = null
        player?.release()
        decoder = mode
        player = try { buildPlayer() } catch (_: RuntimeException) {
            decoder = DecoderMode.AUTO
            buildPlayer()
        }
        surface.player = player
        startContent()
    }

    private fun showOptions() {
        if (elderMode()) return
        val kernel = player as? ExoPlayer
        val lines = routing.manualLineOptions()
        options.render(PlayerOptionsMenuState(
            visible = true, isVod = true,
            lines = if (lines.size > 1) lines.map { LineChoice(it.index.toString(), it.line.displayName) } else emptyList(),
            activeLineId = routing.currentLineIndex.toString(), decoderMode = decoder,
            aspectRatioMode = aspect, playbackSpeed = speed,
            audioTracks = kernel?.let { ExoPlayerOptionsHelper.readAudioTracks(it.currentTracks) }.orEmpty(),
            subtitleTracks = kernel?.let { ExoPlayerOptionsHelper.readSubtitleTracks(it.currentTracks) }.orEmpty(),
            metrics = ExoPlayerOptionsHelper.extractMetrics(kernel, bandwidth),
        ))
    }

    private fun closeOptions() {
        optionsJob?.cancel()
        options.render(PlayerOptionsMenuState())
        if (isSeriesMode && !isEpisodeDrawerVisible() && !isCompletionVisible()) showControls(!userPaused) else surface.requestFocus()
    }

    private fun installOptions(root: FrameLayout) {
        val panel = FrameLayout(this)
        root.addView(panel)
        options = PlayerOptionsMenuController(
            container = panel,
            onSelectLine = { routing.selectLineManually(it.toInt(), savedPosition()); showOptions() },
            onSelectDecoderMode = { changeDecoder(it); showOptions() },
            onSelectAspectRatioMode = {
                aspect = it
                ExoPlayerOptionsHelper.applyAspectRatio(surface, aspect, naturalRatio)
                showOptions()
            },
            onSelectPlaybackSpeed = { speed = ExoPlayerOptionsHelper.applyPlaybackSpeed(player as? ExoPlayer, it); showOptions() },
            onSelectAudioTrack = { ExoPlayerOptionsHelper.selectAudioTrack(player as? ExoPlayer, it); showOptions() },
            onSelectSubtitleTrack = { ExoPlayerOptionsHelper.selectSubtitleTrack(player as? ExoPlayer, it); showOptions() },
            onResetDefaults = {
                aspect = AspectRatioMode.ORIGINAL
                speed = 1f
                changeDecoder(DecoderMode.AUTO)
                ExoPlayerOptionsHelper.applyAspectRatio(surface, aspect, naturalRatio)
                ExoPlayerOptionsHelper.applyPlaybackSpeed(player as? ExoPlayer, speed)
                ExoPlayerOptionsHelper.resetTrackOverrides(player as? ExoPlayer)
                showOptions()
            },
            onDismiss = { closeOptions() },
        )
        options.render(PlayerOptionsMenuState())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        position = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L).coerceAtLeast(0L)
        initSeriesControllerFromIntent()
        if (!isSeriesMode) {
            initMovieMetadataFromIntent()
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        surface = PlayerView(this).apply {
            id = R.id.moviePlayerView
            // 电影与电视剧统一使用自绘 TV 遥控进度条与快进/快退交互，避免默认触摸控制栏拦截方向键
            useController = false
        }
        root.addView(
            surface,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        if (isSeriesMode) {
            buildSeriesOverlays(root)
        }
        buildSeekOverlay(root)

        installOptions(root)
        setContentView(root)
        if (!isSeriesMode) {
            surface.requestFocus()
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBackAction()
                }
            },
        )
    }

    override fun onStart() {
        super.onStart()
        if (elderMode()) { decoder = DecoderMode.AUTO; aspect = AspectRatioMode.ORIGINAL; speed = 1f }
        val activePlayer = buildPlayer()
        player = activePlayer
        surface.player = activePlayer
        surface.setCustomErrorMessage(null)

        attachWatchHistoryRecorder()
        if (isSeriesMode) showControls(autoHide = !userPaused)
        startContent()
    }

    override fun onStop() {
        if (options.isVisible()) closeOptions()
        hideControlsJob?.cancel()
        hideNoticeJob?.cancel()
        hideSeekOverlayJob?.cancel()
        progressReportJob?.cancel()
        val currentPos = savedPosition()
        cancelContent()
        val currentDuration = player?.duration?.coerceAtLeast(0L) ?: 0L
        position = currentPos
        val controller = _seriesController
        if (controller != null) {
            controller.onProgress(currentPos, currentDuration)
            watchHistoryRecorder?.flushSeriesSnapshot(controller.currentSnapshot)
        } else {
            activeMovieMetadata?.let { movie ->
                watchHistoryRecorder?.recordMovieProgress(
                    movie = movie,
                    workId = activeMovieWorkId ?: VodWorkId.forMovie(movie),
                    positionMs = currentPos,
                    durationMs = currentDuration,
                    force = true,
                    blocking = true,
                )
            }
        }
        detachWatchHistoryRecorder()
        surface.player = null
        player?.release()
        player = null
        super.onStop()
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (options.isVisible()) return options.dispatchKeyEvent(event)
        if ((event.keyCode == KeyEvent.KEYCODE_SETTINGS || event.keyCode == KeyEvent.KEYCODE_MENU) && !elderMode()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                showOptions()
                optionsJob = lifecycleScope.launch {
                    while (isActive) {
                        delay(1000)
                        if (elderMode()) { closeOptions(); break }
                        showOptions()
                    }
                }
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            (event.keyCode == KeyEvent.KEYCODE_INFO || (failed && event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER))) {
            chooseLine()
            return true
        }
        if (!isSeriesMode) {
            return handleMovieKeyEvent(event)
        }
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                handleBackAction()
            }
            return true
        }

        // 选集浮层或末集完成卡片展示时，方向键与确定键交由浮层自身焦点树处理
        if (isEpisodeDrawerVisible() || isCompletionVisible()) {
            return super.dispatchKeyEvent(event)
        }

        // 媒体快进/快退键与全屏左右方向键支持长按连续加速快进/快退
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(VodSeekHelper.stepMsForRepeat(event.repeatCount))
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-VodSeekHelper.stepMsForRepeat(event.repeatCount))
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (!isControlsVisible()) {
                    seekBy(VodSeekHelper.stepMsForRepeat(event.repeatCount))
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (!isControlsVisible()) {
                    seekBy(-VodSeekHelper.stepMsForRepeat(event.repeatCount))
                    return true
                }
            }
        }

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlayPause()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    pausePlayback()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    resumePlayback()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    switchToNextEpisode()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    switchToPreviousEpisode()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    openEpisodeDrawer()
                    return true
                }
            }

            if (!isControlsVisible()) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER -> {
                        togglePlayPause()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        showControls(autoHide = !userPaused)
                        btnPlayPause?.requestFocus()
                        return true
                    }
                }
            } else {
                // 控制栏可见时重置自动隐藏倒计时，并交给控制栏按钮处理左右焦点与确定点击
                if (!userPaused) {
                    scheduleHideControls()
                }
            }
        }

        return super.dispatchKeyEvent(event)
    }

    @SuppressLint("RestrictedApi")
    private fun handleMovieKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(VodSeekHelper.stepMsForRepeat(event.repeatCount))
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-VodSeekHelper.stepMsForRepeat(event.repeatCount))
                    return true
                }
            }
            if (event.repeatCount == 0) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        togglePlayPause()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                        pausePlayback()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        resumePlayback()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val title = activeMovieMetadata?.title?.takeIf { it.isNotBlank() } ?: "正在播放"
                        showSeekOverlay(
                            actionLabel = if (userPaused) "已暂停 · $title" else title,
                            positionMs = savedPosition(),
                            durationMs = currentDurationMs(),
                            autoHide = !userPaused,
                        )
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun handleBackAction() {
        if (options.isVisible()) return closeOptions()
        if (isEpisodeDrawerVisible()) {
            closeEpisodeDrawer()
            return
        }
        if (!isCompletionVisible() && isControlsVisible()) {
            hideControls()
            hideSeekOverlay()
            surface.requestFocus()
            return
        }
        if (seekOverlay?.visibility == View.VISIBLE && !isCompletionVisible()) {
            hideSeekOverlay()
            return
        }
        finish()
    }

    private fun initSeriesControllerFromIntent() {
        val rawSeries = intent.getStringExtra(EXTRA_SERIES_JSON) ?: return
        val series = runCatching { seriesJson.decodeFromString<Series>(rawSeries) }.getOrNull() ?: return
        val seasonNum = intent.getIntExtra(EXTRA_SEASON_NUMBER, series.defaultSeason().seasonNumber)
        val epNum = intent.getIntExtra(
            EXTRA_EPISODE_NUMBER,
            series.findSeason(seasonNum)?.episodes?.firstOrNull()?.episodeNumber
                ?: series.defaultSeason().episodes.first().episodeNumber,
        )
        val startPos = intent.getLongExtra(EXTRA_START_POSITION_MS, 0L).coerceAtLeast(0L)
        position = startPos
        _seriesController = SeriesPlaybackController(
            series = series,
            initialSeasonNumber = seasonNum,
            initialEpisodeNumber = epNum,
            initialPositionMs = startPos,
        )
    }

    private fun initMovieMetadataFromIntent() {
        val url = intent.getStringExtra("url")?.takeIf { it.isNotBlank() } ?: return
        val title = intent.getStringExtra(EXTRA_MOVIE_TITLE)?.takeIf { it.isNotBlank() } ?: return
        val yearExtra = intent.getIntExtra(EXTRA_MOVIE_YEAR, -1)
        val movie = Movie(
            title = title,
            poster = intent.getStringExtra(EXTRA_MOVIE_POSTER),
            actors = intent.getStringExtra(EXTRA_MOVIE_ACTORS).orEmpty(),
            summary = intent.getStringExtra(EXTRA_MOVIE_SUMMARY).orEmpty(),
            url = url,
            lines = intent.getStringExtra("movieLines")?.let { seriesJson.decodeFromString<List<VodCandidateLine>>(it) }.orEmpty(),
            year = yearExtra.takeIf { it in 1900..2100 },
        )
        activeMovieMetadata = movie
        activeMovieWorkId = intent.getStringExtra(EXTRA_MOVIE_WORK_ID)?.takeIf { it.isNotBlank() }
            ?: VodWorkId.forMovie(movie)
    }

    private fun attachWatchHistoryRecorder() {
        val store = (application as? HomeTvApplication)?.appContainer?.watchHistoryStore ?: return
        detachWatchHistoryRecorder()
        val recorder = WatchHistoryRecorder(
            watchHistoryStore = store,
            seriesMetadataProvider = { seriesId ->
                _seriesController?.series?.takeIf { it.id == seriesId }
            },
        )
        watchHistoryRecorder = recorder
        if (isSeriesMode) {
            VodPlaybackObserverRegistry.register(recorder)
        }
    }

    private fun detachWatchHistoryRecorder() {
        watchHistoryRecorder?.let { recorder ->
            VodPlaybackObserverRegistry.unregister(recorder)
        }
        watchHistoryRecorder = null
    }

    private var listener: Player.Listener? = null
    private var failed = false
    private var ready = false
    private var lineDialog: android.app.AlertDialog? = null
    private val routing by lazy { VodFailoverCoordinator(lifecycleScope, onLoadLine = ::loadAttempt) }
    private var lookupJob: Job? = null
    private var failureJob: Job? = null

    private fun savedPosition(): Long = if (ready && !failed) player?.currentPosition?.coerceAtLeast(0L) ?: position else position

    private fun cancelContent() {
        listener?.let { player?.removeListener(it) }
        listener = null
        routing.cancelSession()
        lineDialog?.dismiss()
        lookupJob?.cancel()
        failureJob?.cancel()
        progressReportJob?.cancel()
        ready = false
    }

    private fun chooseLine() {
        val options = routing.manualLineOptions()
        if (options.isEmpty()) return
        hideControlsJob?.cancel()
        val labels = options.map {
            val hint = when {
                it.failedInSession -> "（上次失败）"
                it.isCurrent -> "（当前）"
                else -> ""
            }
            it.line.displayName + hint
        }
        lineDialog = android.app.AlertDialog.Builder(this).setTitle("换源 · 选择播放线路")
            .setSingleChoiceItems(labels.toTypedArray(), routing.currentLineIndex) { dialog, i ->
                routing.selectLineManually(i, savedPosition())
                dialog.dismiss()
            }.setNegativeButton("返回", null).setOnDismissListener {
                if (isControlsVisible() && !userPaused && !isFinishing) scheduleHideControls()
            }.show()
    }

    private fun loadCurrentEpisode(startPositionMs: Long, autoPlay: Boolean) {
        position = startPositionMs
        userPaused = !autoPlay
        hideCompletionOverlay()
        startContent()
    }

    private fun startContent() {
        cancelContent()
        val snapshot = seriesController?.currentSnapshot
        val movie = activeMovieMetadata
        val identity = if (snapshot != null) VodContentIdentity(snapshot.seriesTitle, seriesController?.series?.year,
            VodMediaKind.SERIES, snapshot.seasonNumber, snapshot.episodeNumber)
            else VodContentIdentity(movie?.title.orEmpty(), movie?.year, VodMediaKind.MOVIE)
        val container = (application as? HomeTvApplication)?.appContainer
        val config = container?.deviceAccess?.currentConfig()
            ?: (container?.configRepository?.configState?.value as? com.hometv.app.config.ConfigState.Ready)?.config
        val names = config?.catalogs.orEmpty().associate { it.id to it.name }
        val lines = snapshot?.availableLines?.map {
            VodCandidateLine(it.lineId, it.sourceId, sourceName = names[it.sourceId].orEmpty(), label = it.label, url = it.url, identity = identity)
        } ?: movie?.lines?.takeIf { it.isNotEmpty() } ?: listOf(VodCandidateLine("default",
            url = intent.getStringExtra("url") ?: return finish(), identity = identity))
        val initial = snapshot?.activeLineIndex ?: lines.indexOfFirst { it.url == movie?.url }.coerceAtLeast(0)
        routing.startSession(identity, lines, initial, position)
        lookupBackups(identity, lines)
        failureJob = lifecycleScope.launch {
            routing.state.collect { state ->
                if (state is VodFailoverState.AllLinesFailed) {
                    failed = true
                    position = state.savedPositionMs
                    listener?.let { player?.removeListener(it) }
                    listener = null
                    player?.stop()
                    val message = "当前线路无法播放，按确定选线或返回退出"
                    surface.setCustomErrorMessage(message)
                    seriesController?.onError(message)
                }
            }
        }
        progressReportJob = lifecycleScope.launch {
            while (isActive) {
                delay(1000)
                if (ready && !failed && player?.isPlaying == true) report(false)
            }
        }
    }

    private fun lookupBackups(identity: VodContentIdentity, lines: List<VodCandidateLine>) {
        val container = (application as? HomeTvApplication)?.appContainer ?: return
        val config = container.deviceAccess?.currentConfig()
            ?: (container.configRepository.configState.value as? com.hometv.app.config.ConfigState.Ready)?.config
            ?: return
        val known = lines.map { it.sourceId }.toSet()
        lookupJob = lifecycleScope.launch {
            val limit = kotlinx.coroutines.sync.Semaphore(3)
            config.catalogs.filter { it.type == "cms" && it.id !in known }.forEach { source ->
                launch lookup@{
                    val extra = limit.withPermit {
                        withContext(Dispatchers.IO) {
                            runCatching { VodAggregation.lookup(source, identity, config.family) }.getOrDefault(emptyList())
                        }
                    }
                    if (!isActive) return@lookup
                    routing.appendVerified(extra) { candidates ->
                        activeMovieMetadata = activeMovieMetadata?.copy(lines = candidates)
                        seriesController?.updateCurrentLines(candidates.map {
                            EpisodeLine(it.lineId, it.sourceId, it.label, it.url)
                        })
                    }
                }
            }
        }
    }

    private fun report(force: Boolean) {
        val current = player ?: return
        position = savedPosition()
        val duration = current.duration.coerceAtLeast(0L)
        updateProgressUi(position, duration)
        routing.onProgressUpdated(routing.currentAttemptId, position, duration)
        seriesController?.onProgress(position, duration)
        activeMovieMetadata?.let { movie ->
            watchHistoryRecorder?.recordMovieProgress(movie = movie, workId = activeMovieWorkId ?: VodWorkId.forMovie(movie),
                positionMs = position, durationMs = duration, force = force)
        }
    }

    private fun currentDurationMs(): Long = player?.duration?.coerceAtLeast(0L) ?: 0L

    private fun seekBy(deltaMs: Long) {
        val activePlayer = player ?: return
        if (failed) return
        val nowMs = android.os.SystemClock.elapsedRealtime()
        // 连续快速按左右键时以内存最新 position 累加，防止底层播放器尚未完成上一次 seek 时重复读回旧位置
        val basePos = if (nowMs - lastSeekAtMs < 600L) position else savedPosition()
        val durationMs = currentDurationMs()
        val targetPos = VodSeekHelper.computeTargetPosition(basePos, durationMs, deltaMs)
        lastSeekAtMs = nowMs
        position = targetPos
        activePlayer.seekTo(targetPos)
        routing.onProgressUpdated(routing.currentAttemptId, targetPos, durationMs)
        _seriesController?.onProgress(targetPos, durationMs)
        activeMovieMetadata?.let { movie ->
            watchHistoryRecorder?.recordMovieProgress(
                movie = movie,
                workId = activeMovieWorkId ?: VodWorkId.forMovie(movie),
                positionMs = targetPos,
                durationMs = durationMs,
                force = false,
            )
        }
        updateProgressUi(targetPos, durationMs)
        showSeekOverlay(
            actionLabel = VodSeekHelper.formatSeekLabel(deltaMs),
            positionMs = targetPos,
            durationMs = durationMs,
            autoHide = !userPaused,
        )
    }

    private fun loadAttempt(command: VodLoadCommand) {
        val current = player ?: return
        listener?.let { current.removeListener(it) }
        val id = command.attemptId
        ready = false
        failed = false
        position = command.resumePositionMs
        activeMovieMetadata = activeMovieMetadata?.copy(url = command.line.url)
        val action = if (command.isAutoFailover) "正在换源" else "正在连接"
        surface.setCustomErrorMessage("$action · ${command.line.displayName}")
        seriesController?.let { controller ->
            if (controller.currentSnapshot.activeLineIndex != command.lineIndex) controller.selectLine(command.lineIndex, position)
            renderHeader(controller.currentSnapshot)
            renderControlStates(controller.currentSnapshot)
        }
        val callbacks = object : Player.Listener {
            fun valid() = listener === this && player === current && routing.currentAttemptId == id && !isFinishing
            fun fail() {
                if (!valid()) return
                val at = savedPosition()
                ready = false
                position = at
                surface.post { if (valid()) routing.onPlaybackError(id, at) }
            }
            override fun onRenderedFirstFrame() {
                if (valid()) surface.setCustomErrorMessage(null)
            }
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (!valid() || videoSize.height == 0) return
                naturalRatio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                ExoPlayerOptionsHelper.applyAspectRatio(surface, aspect, naturalRatio)
            }
            override fun onPlayerError(error: PlaybackException) = fail()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!valid()) return
                userPaused = !playWhenReady
                if (userPaused) routing.onPlaybackPaused(id, savedPosition()) else {
                    routing.onPlaybackPlaying(id)
                    if (current.playbackState == Player.STATE_BUFFERING) routing.onPlaybackBuffering(id, savedPosition())
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!valid() || !ready || current.playbackState != Player.STATE_READY) return
                if (isPlaying) {
                    routing.onPlaybackPlaying(id)
                    seriesController?.onPlaying()
                } else if (!current.playWhenReady) {
                    report(true)
                    seriesController?.onPaused()
                }
                renderPlayPauseButton()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (!valid()) return
                when (state) {
                    Player.STATE_BUFFERING -> {
                        routing.onPlaybackBuffering(id, savedPosition())
                        seriesController?.onLoading()
                    }
                    Player.STATE_READY -> {
                        if (current !is ExoPlayer) surface.setCustomErrorMessage(null)
                        val target = routing.onPlaybackReady(id, current.duration, current !is ExoPlayer || current.isCurrentMediaItemSeekable, current.playWhenReady)
                        ready = true
                        if (target != null && target > 0) current.seekTo(target)
                        report(true)
                        if (current.playWhenReady) seriesController?.onPlaying() else seriesController?.onPaused()
                        seriesController?.let { renderHeader(it.currentSnapshot) }
                        renderPlayPauseButton()
                    }
                    Player.STATE_ENDED -> {
                        cancelContent()
                        if (isSeriesMode) handleSeriesPlaybackEnded() else {
                            position = current.duration.takeIf { it > 0 } ?: current.currentPosition
                            finish()
                        }
                    }
                }
            }
        }
        listener = callbacks
        current.addListener(callbacks)
        try {
            current.setMediaItem(MediaItem.fromUri(command.line.url), position)
            if (userPaused) {
                current.pause()
                routing.onPlaybackPaused(id, position)
            } else current.play()
            current.prepare()
        } catch (_: IllegalStateException) { callbacks.fail() }
    }

    private fun handleSeriesPlaybackEnded() {
        val controller = _seriesController ?: return
        when (val outcome = controller.onPlaybackEnded()) {
            is PlaybackEndOutcome.PlayNext -> {
                position = 0L
                showNotice(outcome.notice, autoHideMs = AUTO_NEXT_NOTICE_MS)
                loadCurrentEpisode(startPositionMs = 0L, autoPlay = true)
            }
            is PlaybackEndOutcome.SeriesFinished -> {
                player?.pause()
                userPaused = true
                hideControls()
                closeEpisodeDrawer()
                showCompletionOverlay(outcome.snapshot, outcome.notice)
            }
        }
    }

    private fun togglePlayPause() {
        val activePlayer = player ?: return
        if (activePlayer.isPlaying || (!userPaused && activePlayer.playWhenReady)) {
            pausePlayback()
        } else {
            resumePlayback()
        }
    }

    private fun pausePlayback() {
        val activePlayer = player ?: return
        userPaused = true
        val pos = savedPosition()
        routing.onPlaybackPaused(routing.currentAttemptId, pos)
        val dur = activePlayer.duration.coerceAtLeast(0L)
        position = pos
        activePlayer.pause()
        _seriesController?.onProgress(pos, dur)
        _seriesController?.onPaused()
        renderPlayPauseButton()
        _seriesController?.let { renderHeader(it.currentSnapshot) }
        if (isSeriesMode) {
            showControls(autoHide = false)
        } else {
            val title = activeMovieMetadata?.title?.takeIf { it.isNotBlank() }
            val pauseText = if (title != null) "已暂停 · $title" else "已暂停"
            showSeekOverlay(actionLabel = pauseText, positionMs = pos, durationMs = dur, autoHide = false)
        }
    }

    private fun resumePlayback() {
        val activePlayer = player ?: return
        userPaused = false
        hideCompletionOverlay()
        routing.onPlaybackPlaying(routing.currentAttemptId)
        activePlayer.play()
        _seriesController?.onPlaying()
        renderPlayPauseButton()
        _seriesController?.let { renderHeader(it.currentSnapshot) }
        if (isSeriesMode) {
            showControls(autoHide = true)
        } else {
            val title = activeMovieMetadata?.title?.takeIf { it.isNotBlank() } ?: "继续播放"
            showSeekOverlay(actionLabel = title, positionMs = savedPosition(), durationMs = currentDurationMs(), autoHide = true)
        }
    }

    private fun switchToNextEpisode() {
        val controller = _seriesController ?: return
        val next = controller.nextEpisode()
        if (next == null) {
            showNotice("已是最后一集", autoHideMs = 2_000L)
            return
        }
        position = 0L
        showNotice("正在播放 第${next.episodeNumber}集", autoHideMs = 2_200L)
        loadCurrentEpisode(startPositionMs = 0L, autoPlay = true)
    }

    private fun switchToPreviousEpisode() {
        val controller = _seriesController ?: return
        val prev = controller.previousEpisode()
        if (prev == null) {
            showNotice("已是第一集", autoHideMs = 2_000L)
            return
        }
        position = 0L
        showNotice("正在播放 第${prev.episodeNumber}集", autoHideMs = 2_200L)
        loadCurrentEpisode(startPositionMs = 0L, autoPlay = true)
    }

    private fun buildSeriesOverlays(root: FrameLayout) {
        val controller = _seriesController ?: return

        // 1. 顶部抬头栏
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(22), dp(32), dp(18))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xdd061322.toInt(), 0x00061322),
            )
        }
        val titleTv = TextView(this).apply {
            textSize = 24f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        val statusTv = TextView(this).apply {
            textSize = 15f
            setTextColor(0xffcad5e6.toInt())
        }
        header.addView(titleTv)
        header.addView(statusTv)
        root.addView(
            header,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            ),
        )
        headerBar = header
        headerTitleView = titleTv
        headerStatusView = statusTv

        // 2. 连播/切换提示横幅（独立于控制栏，自动连播时清晰可见）
        val noticeTv = TextView(this).apply {
            textSize = 21f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(24), dp(14), dp(24), dp(14))
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(0xee0b1c33.toInt())
                setStroke(dp(2), 0xff75bcff.toInt())
                cornerRadius = dp(10).toFloat()
            }
        }
        root.addView(
            noticeTv,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            ).apply { topMargin = dp(88) },
        )
        noticeBannerView = noticeTv

        // 3. 底部遥控播放控制栏
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(18), dp(32), dp(24))
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xee040c18.toInt(), 0x00040c18),
            )
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val playPause = createControlButton("暂停") { togglePlayPause() }
        val prevBtn = createControlButton("上一集") { switchToPreviousEpisode() }
        val nextBtn = createControlButton("下一集") { switchToNextEpisode() }
        val episodesBtn = createControlButton("选集") { openEpisodeDrawer() }
        val sourcesBtn = createControlButton("换源") { chooseLine() }
        val exitLiveBtn = createControlButton("退出到直播") { exitDirectlyToLive() }

        listOf(playPause, prevBtn, nextBtn, episodesBtn, sourcesBtn, exitLiveBtn).forEach { btn ->
            btnRow.addView(
                btn,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { rightMargin = dp(14) },
            )
        }

        val progressRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        val ctrlBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            progressDrawable = AppCompatResources.getDrawable(this@MoviePlayerActivity, R.drawable.bg_info_bar_progress)
            isFocusable = false
        }
        val ctrlTime = TextView(this).apply {
            text = "00:00 / 00:00"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(dp(14), 0, 0, 0)
        }
        progressRow.addView(ctrlBar, LinearLayout.LayoutParams(0, dp(8), 1f))
        progressRow.addView(ctrlTime)
        seriesControlProgressBar = ctrlBar
        seriesControlTimeView = ctrlTime

        val keyHint = TextView(this).apply {
            text = "左右 快退快进 · 上键 控制栏 · 下键 选集 · 菜单 播放设置 · 返回 收起"
            textSize = 14f
            setTextColor(0xffcad5e6.toInt())
            setPadding(0, dp(10), 0, 0)
        }
        controls.addView(progressRow)
        controls.addView(btnRow)
        controls.addView(keyHint)
        root.addView(
            controls,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ),
        )
        controlsBar = controls
        btnPlayPause = playPause
        btnPrevEpisode = prevBtn
        btnNextEpisode = nextBtn
        btnOpenEpisodes = episodesBtn
        btnExitToLive = exitLiveBtn

        // 4. 播放内选集浮层（默认隐藏）
        val drawer = FrameLayout(this).apply {
            setBackgroundColor(0xd8040912.toInt())
            visibility = View.GONE
            setPadding(dp(48), dp(36), dp(48), dp(36))
        }
        root.addView(
            drawer,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        episodeDrawerOverlay = drawer

        // 5. 最后一集播完友好收尾浮层（默认隐藏）
        val completion = FrameLayout(this).apply {
            setBackgroundColor(0xdd040912.toInt())
            visibility = View.GONE
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(40), dp(32), dp(40), dp(32))
            background = GradientDrawable().apply {
                setColor(0xff121f32.toInt())
                setStroke(dp(2), 0xff459fff.toInt())
                cornerRadius = dp(14).toFloat()
            }
        }
        val cTitle = TextView(this).apply {
            text = "已播完最后一集"
            textSize = 26f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        val cSub = TextView(this).apply {
            textSize = 17f
            setTextColor(0xffcad5e6.toInt())
            setPadding(0, dp(10), 0, dp(22))
        }
        val cButtons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val backToEpisodes = createControlButton("返回选集") { finish() }
        val replayBtn = createControlButton("重播本集") {
            position = 0L
            loadCurrentEpisode(startPositionMs = 0L, autoPlay = true)
        }
        val exitLiveFromEnd = createControlButton("退出到直播") { exitDirectlyToLive() }
        listOf(backToEpisodes, replayBtn, exitLiveFromEnd).forEach { btn ->
            cButtons.addView(
                btn,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(dp(8), 0, dp(8), 0) },
            )
        }
        card.addView(cTitle)
        card.addView(cSub)
        card.addView(cButtons)
        completion.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        root.addView(
            completion,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        completionOverlay = completion
        completionTitleView = cTitle
        completionSubtitleView = cSub
        completionReturnButton = backToEpisodes

        renderHeader(controller.currentSnapshot)
        renderControlStates(controller.currentSnapshot)
    }

    private fun openEpisodeDrawer() {
        val controller = _seriesController ?: return
        val drawer = episodeDrawerOverlay ?: return
        hideControls()
        drawer.removeAllViews()

        val series = controller.series
        var viewingSeason = controller.currentSeason()

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(24), dp(28), dp(24))
            background = GradientDrawable().apply {
                setColor(0xf5081322.toInt())
                setStroke(dp(2), 0xff459fff.toInt())
                cornerRadius = dp(12).toFloat()
            }
        }
        val title = TextView(this).apply {
            text = "${series.title} · 选集（返回键关闭）"
            textSize = 22f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(12))
        }
        panel.addView(title)

        val gridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun populateSeason(season: SeriesSeason): View? {
            viewingSeason = season
            gridContainer.removeAllViews()
            var currentEpView: View? = null
            val currentSnap = controller.currentSnapshot
            season.episodes.chunked(5).forEach { rowEps ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                rowEps.forEach { ep ->
                    val isCurrent = season.seasonNumber == currentSnap.seasonNumber &&
                        ep.episodeNumber == currentSnap.episodeNumber
                    val labelText = if (isCurrent) "${ep.shortLabel} · 播放中" else ep.shortLabel
                    val btn = createControlButton(labelText) {
                        val changed = controller.selectEpisode(season.seasonNumber, ep.episodeNumber)
                        closeEpisodeDrawer()
                        if (changed != null) {
                            position = 0L
                            showNotice("正在播放 第${changed.episodeNumber}集", autoHideMs = 2_000L)
                            loadCurrentEpisode(startPositionMs = 0L, autoPlay = true)
                        }
                    }
                    if (isCurrent) {
                        btn.setTextColor(0xff75bcff.toInt())
                        currentEpView = btn
                    }
                    row.addView(
                        btn,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            setMargins(dp(6), dp(6), dp(6), dp(6))
                        },
                    )
                }
                repeat(5 - rowEps.size) {
                    row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                }
                gridContainer.addView(row)
            }
            return currentEpView
        }

        if (series.seasons.size > 1) {
            val seasonRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(10))
            }
            series.seasons.forEach { s ->
                val sBtn = createControlButton(s.displayTitle) {
                    populateSeason(s)?.requestFocus()
                }
                seasonRow.addView(
                    sBtn,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { rightMargin = dp(10) },
                )
            }
            panel.addView(seasonRow)
        }

        val initialFocus = populateSeason(viewingSeason)
        val scroll = ScrollView(this).apply {
            isFocusable = false
            addView(gridContainer)
        }
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        drawer.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        drawer.visibility = View.VISIBLE
        (initialFocus ?: gridContainer).requestFocus()
    }

    private fun closeEpisodeDrawer() {
        episodeDrawerOverlay?.visibility = View.GONE
        if (userPaused) {
            showControls(autoHide = false)
            btnPlayPause?.requestFocus()
        }
    }

    private fun showCompletionOverlay(snapshot: SeriesPlaybackSnapshot, notice: String) {
        completionTitleView?.text = "已播完最后一集"
        completionSubtitleView?.text = "《${snapshot.seriesTitle}》${notice}"
        completionOverlay?.visibility = View.VISIBLE
        completionReturnButton?.requestFocus()
    }

    private fun hideCompletionOverlay() {
        completionOverlay?.visibility = View.GONE
    }

    private fun exitDirectlyToLive() {
        returnToLiveRequested.set(true)
        finish()
    }

    private fun buildSeekOverlay(root: FrameLayout) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = false
            isFocusableInTouchMode = false
            visibility = View.GONE
            setPadding(dp(36), dp(22), dp(36), dp(24))
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xee040c18.toInt(), 0xcc040c18.toInt(), 0x00040c18),
            )
        }
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val actionTv = TextView(this).apply {
            textSize = 22f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
        }
        val timeTv = TextView(this).apply {
            textSize = 20f
            setTextColor(0xff75bcff.toInt())
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.END
        }
        topRow.addView(actionTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(timeTv)

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = 0
            progressDrawable = AppCompatResources.getDrawable(this@MoviePlayerActivity, R.drawable.bg_info_bar_progress)
            isFocusable = false
        }
        val hintTv = TextView(this).apply {
            text = if (isSeriesMode) {
                "←/→ 快退快进（长按加速） · 确定 暂停/继续 · 上键 控制栏 · 下键 选集"
            } else {
                "←/→ 快退快进（长按加速） · 确定 暂停/继续 · 菜单 换源与设置 · 返回 收起"
            }
            textSize = 14f
            setTextColor(0xffcad5e6.toInt())
            setPadding(0, dp(10), 0, 0)
        }
        box.addView(topRow)
        box.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)))
        box.addView(hintTv)

        root.addView(
            box,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ),
        )
        seekOverlay = box
        seekActionView = actionTv
        seekTimeView = timeTv
        seekProgressBar = bar
        seekHintView = hintTv
    }

    private fun updateProgressUi(positionMs: Long, durationMs: Long) {
        val formatted = if (durationMs > 0L) {
            "${VodSeekHelper.formatTime(positionMs)} / ${VodSeekHelper.formatTime(durationMs)}"
        } else {
            VodSeekHelper.formatTime(positionMs)
        }
        val permille = VodSeekHelper.progressPermille(positionMs, durationMs)
        seekTimeView?.text = formatted
        seekProgressBar?.progress = permille
        seriesControlTimeView?.text = formatted
        seriesControlProgressBar?.progress = permille
    }

    private fun showSeekOverlay(
        actionLabel: String,
        positionMs: Long,
        durationMs: Long,
        autoHide: Boolean,
    ) {
        val overlay = seekOverlay ?: return
        hideSeekOverlayJob?.cancel()
        // 电视剧模式下独立快进条与完整控制栏互斥展示，避免底部叠压
        if (isSeriesMode && isControlsVisible()) {
            updateProgressUi(positionMs, durationMs)
            showNotice(actionLabel, autoHideMs = 1_600L)
            return
        }
        seekActionView?.text = actionLabel
        updateProgressUi(positionMs, durationMs)
        overlay.visibility = View.VISIBLE
        if (autoHide) {
            hideSeekOverlayJob = lifecycleScope.launch {
                delay(SEEK_OVERLAY_AUTO_HIDE_MS)
                if (!userPaused) {
                    overlay.visibility = View.GONE
                }
            }
        }
    }

    private fun hideSeekOverlay() {
        hideSeekOverlayJob?.cancel()
        seekOverlay?.visibility = View.GONE
    }

    private fun showControls(autoHide: Boolean) {
        hideSeekOverlay()
        headerBar?.visibility = View.VISIBLE
        controlsBar?.visibility = View.VISIBLE
        renderPlayPauseButton()
        updateProgressUi(savedPosition(), currentDurationMs())
        _seriesController?.let {
            renderHeader(it.currentSnapshot)
            renderControlStates(it.currentSnapshot)
        }
        if (autoHide) {
            scheduleHideControls()
        } else {
            hideControlsJob?.cancel()
        }
    }

    private fun hideControls() {
        hideControlsJob?.cancel()
        headerBar?.visibility = View.GONE
        controlsBar?.visibility = View.GONE
    }

    private fun scheduleHideControls() {
        hideControlsJob?.cancel()
        hideControlsJob = lifecycleScope.launch {
            delay(CONTROLS_AUTO_HIDE_MS)
            if (!userPaused && !isEpisodeDrawerVisible() && !isCompletionVisible()) {
                hideControls()
            }
        }
    }

    private fun showNotice(message: String, autoHideMs: Long?) {
        hideNoticeJob?.cancel()
        val banner = noticeBannerView ?: return
        banner.text = message
        banner.visibility = View.VISIBLE
        if (autoHideMs != null && autoHideMs > 0L) {
            hideNoticeJob = lifecycleScope.launch {
                delay(autoHideMs)
                banner.visibility = View.GONE
                _seriesController?.clearNotice()
            }
        }
    }

    private fun renderHeader(snapshot: SeriesPlaybackSnapshot) {
        headerTitleView?.text = snapshot.headerTitle
        val phaseText = when (snapshot.phase) {
            VodPlaybackPhase.PAUSED -> "已暂停"
            VodPlaybackPhase.LOADING -> "正在加载…"
            VodPlaybackPhase.AUTO_NEXT -> snapshot.noticeMessage ?: "即将播放下一集"
            VodPlaybackPhase.SERIES_COMPLETED -> "已播完最后一集"
            VodPlaybackPhase.ERROR -> "播放异常"
            else -> "正在播放 · 共 ${snapshot.totalEpisodesInSeason} 集"
        }
        headerStatusView?.text = phaseText
    }

    private fun renderPlayPauseButton() {
        btnPlayPause?.text = if (userPaused) "继续" else "暂停"
    }

    private fun renderControlStates(snapshot: SeriesPlaybackSnapshot) {
        btnPrevEpisode?.alpha = if (snapshot.hasPreviousEpisode) 1.0f else 0.5f
        btnNextEpisode?.alpha = if (snapshot.hasNextEpisode) 1.0f else 0.5f
    }

    private fun isControlsVisible(): Boolean = controlsBar?.visibility == View.VISIBLE

    private fun isEpisodeDrawerVisible(): Boolean = episodeDrawerOverlay?.visibility == View.VISIBLE

    private fun isCompletionVisible(): Boolean = completionOverlay?.visibility == View.VISIBLE

    private fun createControlButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        textSize = 18f
        isAllCaps = false
        setTextColor(Color.WHITE)
        setBackgroundResource(R.drawable.bg_focus_button)
        isFocusable = true
        isFocusableInTouchMode = true
        minimumHeight = dp(48)
        setPadding(dp(18), dp(10), dp(18), dp(10))
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_SERIES_JSON = "com.hometv.app.EXTRA_SERIES_JSON"
        const val EXTRA_SEASON_NUMBER = "com.hometv.app.EXTRA_SEASON_NUMBER"
        const val EXTRA_EPISODE_NUMBER = "com.hometv.app.EXTRA_EPISODE_NUMBER"
        const val EXTRA_START_POSITION_MS = "com.hometv.app.EXTRA_START_POSITION_MS"
        const val EXTRA_MOVIE_WORK_ID = "com.hometv.app.EXTRA_MOVIE_WORK_ID"
        const val EXTRA_MOVIE_TITLE = "com.hometv.app.EXTRA_MOVIE_TITLE"
        const val EXTRA_MOVIE_YEAR = "com.hometv.app.EXTRA_MOVIE_YEAR"
        const val EXTRA_MOVIE_POSTER = "com.hometv.app.EXTRA_MOVIE_POSTER"
        const val EXTRA_MOVIE_ACTORS = "com.hometv.app.EXTRA_MOVIE_ACTORS"
        const val EXTRA_MOVIE_SUMMARY = "com.hometv.app.EXTRA_MOVIE_SUMMARY"

        private const val AUTO_NEXT_NOTICE_MS = 3_000L
        private const val CONTROLS_AUTO_HIDE_MS = 5_000L
        private const val SEEK_OVERLAY_AUTO_HIDE_MS = 3_000L

        private val seriesJson = Json { ignoreUnknownKeys = true }
        private val returnToLiveRequested = AtomicBoolean(false)

        /** 仅用于 Robolectric 单元测试注入受控播放内核，默认 null 使用真实 ExoPlayer。 */
        internal var playerFactoryForTest: ((Context) -> Player)? = null

        fun createMovieIntent(
            context: Context,
            movie: Movie,
            startPositionMs: Long = 0L,
            workId: String = VodWorkId.forMovie(movie),
        ): Intent = Intent(context, MoviePlayerActivity::class.java)
            .putExtra("url", movie.url)
            .putExtra("movieLines", seriesJson.encodeToString(movie.lines))
            .putExtra(EXTRA_MOVIE_WORK_ID, workId)
            .putExtra(EXTRA_MOVIE_TITLE, movie.title)
            .putExtra(EXTRA_MOVIE_YEAR, movie.year ?: -1)
            .putExtra(EXTRA_MOVIE_POSTER, movie.poster)
            .putExtra(EXTRA_MOVIE_ACTORS, movie.actors)
            .putExtra(EXTRA_MOVIE_SUMMARY, movie.summary)
            .putExtra(EXTRA_START_POSITION_MS, startPositionMs.coerceAtLeast(0L))

        fun createSeriesIntent(
            context: Context,
            series: Series,
            seasonNumber: Int = series.defaultSeason().seasonNumber,
            episodeNumber: Int = series.defaultSeason().episodes.first().episodeNumber,
            startPositionMs: Long = 0L,
        ): Intent = Intent(context, MoviePlayerActivity::class.java)
            .putExtra(EXTRA_SERIES_JSON, seriesJson.encodeToString(series))
            .putExtra(EXTRA_SEASON_NUMBER, seasonNumber)
            .putExtra(EXTRA_EPISODE_NUMBER, episodeNumber)
            .putExtra(EXTRA_START_POSITION_MS, startPositionMs.coerceAtLeast(0L))

        /**
         * 根据观看历史记录构造续播 Intent：
         * - 电视剧恢复原季号、原集号与上次观看进度；
         * - 电影恢复原播放地址、元数据与上次观看进度。
         */
        fun createResumeIntent(
            context: Context,
            record: WatchHistoryRecord,
        ): Intent? {
            val resumePos = record.resolveResumePositionMs()
            return when (record.mediaType) {
                VodMediaType.SERIES -> {
                    val series = record.seriesSnapshot ?: return null
                    val targetSeason = record.seasonNumber
                        ?.takeIf { series.findSeason(it) != null }
                        ?: series.defaultSeason().seasonNumber
                    val seasonObj = series.findSeason(targetSeason) ?: series.defaultSeason()
                    val targetEpisode = record.episodeNumber
                        ?.takeIf { seasonObj.findEpisode(it) != null }
                        ?: seasonObj.episodes.first().episodeNumber
                    createSeriesIntent(
                        context = context,
                        series = series,
                        seasonNumber = targetSeason,
                        episodeNumber = targetEpisode,
                        startPositionMs = resumePos,
                    )
                }
                VodMediaType.MOVIE -> {
                    val playUrl = record.playUrl?.takeIf { it.isNotBlank() } ?: return null
                    val movie = Movie(
                        title = record.title,
                        poster = record.poster,
                        actors = record.actors,
                        summary = record.summary,
                        url = playUrl,
                        year = record.year,
                    )
                    createMovieIntent(
                        context = context,
                        movie = movie,
                        startPositionMs = resumePos,
                        workId = record.workId,
                    )
                }
            }
        }

        internal fun consumeReturnToLiveRequest(): Boolean =
            returnToLiveRequested.getAndSet(false)
    }
}
