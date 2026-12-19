package com.hometv.app.ui.overlay

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import com.hometv.app.R
import com.hometv.app.databinding.OverlayPlayerOptionsBinding
import com.hometv.app.player.AspectRatioMode
import com.hometv.app.player.DecoderMode
import com.hometv.app.player.PlaybackMetrics
import com.hometv.app.player.PlaybackSpeed
import com.hometv.app.player.TrackOption

/**
 * 直播频道手动可选线路展示项。
 */
data class LineChoice(
    val id: String,
    val label: String,
)

/**
 * 高级播放菜单界面渲染状态（直播与点播共用）。
 */
data class PlayerOptionsMenuState(
    val visible: Boolean = false,
    val isVod: Boolean = false,
    val lines: List<LineChoice> = emptyList(),
    val activeLineId: String? = null,
    val decoderMode: DecoderMode = DecoderMode.AUTO,
    val aspectRatioMode: AspectRatioMode = AspectRatioMode.ORIGINAL,
    val playbackSpeed: Float = PlaybackSpeed.DEFAULT,
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val metrics: PlaybackMetrics = PlaybackMetrics(),
    val isRefreshingConfig: Boolean = false,
)

/**
 * 高级播放菜单独立浮层控制器（票据 25）：
 * - 默认收起，保持直播与点播画面干净；
 * - 适配普通电视遥控器上下左右、确定与返回键，焦点蓝底高对比无死角；
 * - 直播模式隐藏倍速、展示手动选线与配置刷新；点播模式展示倍速、隐藏选线与配置刷新；
 * - 缺失音轨、字幕或技术指标时展示清晰中文说明或“—”，绝不误导、绝不崩溃。
 */
class PlayerOptionsMenuController(
    private val container: ViewGroup,
    private val onSelectLine: (String) -> Unit = {},
    private val onSelectDecoderMode: (DecoderMode) -> Unit,
    private val onSelectAspectRatioMode: (AspectRatioMode) -> Unit,
    private val onSelectPlaybackSpeed: (Float) -> Unit = {},
    private val onSelectAudioTrack: (String) -> Unit = {},
    private val onSelectSubtitleTrack: (String) -> Unit = {},
    private val onResetDefaults: () -> Unit,
    private val onRefreshConfig: (() -> Unit)? = null,
    private val onFeedback: (String) -> Unit = {},
    private val onDismiss: () -> Unit,
) {

    private enum class RowKind {
        LINE,
        DECODER,
        ASPECT_RATIO,
        SPEED,
        AUDIO,
        SUBTITLE,
        REFRESH_CONFIG,
        RESET_DEFAULT,
    }

    private data class RowEntry(
        val kind: RowKind,
        val view: View,
    )

    private val binding: OverlayPlayerOptionsBinding =
        OverlayPlayerOptionsBinding.inflate(LayoutInflater.from(container.context), container, true)

    private val allRows: List<RowEntry> = listOf(
        RowEntry(RowKind.LINE, binding.playerOptionsRowLine),
        RowEntry(RowKind.DECODER, binding.playerOptionsRowDecoder),
        RowEntry(RowKind.ASPECT_RATIO, binding.playerOptionsRowAspect),
        RowEntry(RowKind.SPEED, binding.playerOptionsRowSpeed),
        RowEntry(RowKind.AUDIO, binding.playerOptionsRowAudio),
        RowEntry(RowKind.SUBTITLE, binding.playerOptionsRowSubtitle),
        RowEntry(RowKind.REFRESH_CONFIG, binding.playerOptionsRowRefreshConfig),
        RowEntry(RowKind.RESET_DEFAULT, binding.playerOptionsRowReset),
    )

    private var currentState: PlayerOptionsMenuState = PlayerOptionsMenuState()
    private var visible: Boolean = false
    private var focusedIndex: Int = 0

    init {
        binding.playerOptionsOverlayRoot.setOnClickListener { onDismiss() }
        binding.playerOptionsPanel.setOnClickListener { /* 点击面板内部不透传关闭 */ }

        allRows.forEach { entry ->
            entry.view.setOnClickListener {
                val visibleList = visibleRows()
                val idx = visibleList.indexOfFirst { it.kind == entry.kind }
                if (idx >= 0) {
                    updateFocus(idx, requestViewFocus = false)
                }
                activateRow(entry.kind, direction = 1)
            }
            entry.view.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && visible) {
                    val visibleList = visibleRows()
                    val idx = visibleList.indexOfFirst { it.kind == entry.kind }
                    if (idx >= 0 && idx != focusedIndex) {
                        updateFocus(idx, requestViewFocus = false)
                    }
                }
            }
        }
        binding.playerOptionsOverlayRoot.visibility = View.GONE
    }

    fun render(state: PlayerOptionsMenuState) {
        currentState = state
        val context = binding.playerOptionsOverlayRoot.context

        // 行显隐：直播显示线路与刷新配置，点播有多条线路时也可换源
        binding.playerOptionsRowLine.visibility = if (!state.isVod || state.lines.size > 1) View.VISIBLE else View.GONE
        binding.playerOptionsRowSpeed.visibility = if (state.isVod) View.VISIBLE else View.GONE
        binding.playerOptionsRowRefreshConfig.visibility =
            if (!state.isVod && onRefreshConfig != null) View.VISIBLE else View.GONE

        // 1. 播放线路
        binding.playerOptionsLineValue.text = formatLineValue(state.lines, state.activeLineId)
        binding.playerOptionsLineValue.setTextColor(
            ContextCompat.getColor(
                context,
                if (state.lines.size > 1) R.color.accent_active else R.color.text_secondary,
            ),
        )

        // 2. 解码方式 & 3. 画面比例 & 4. 点播倍速
        binding.playerOptionsDecoderValue.text = state.decoderMode.label
        binding.playerOptionsAspectValue.text = state.aspectRatioMode.label
        binding.playerOptionsSpeedValue.text = PlaybackSpeed.format(state.playbackSpeed)

        // 5. 音轨
        binding.playerOptionsAudioValue.text = formatAudioValue(state.audioTracks)
        binding.playerOptionsAudioValue.setTextColor(
            ContextCompat.getColor(
                context,
                if (state.audioTracks.size > 1) R.color.accent_active else R.color.text_secondary,
            ),
        )

        // 6. 字幕
        binding.playerOptionsSubtitleValue.text = formatSubtitleValue(state.subtitleTracks)
        binding.playerOptionsSubtitleValue.setTextColor(
            ContextCompat.getColor(
                context,
                if (state.subtitleTracks.isNotEmpty()) R.color.accent_active else R.color.text_secondary,
            ),
        )

        // 7. 刷新配置状态
        binding.playerOptionsRefreshValue.text = if (state.isRefreshingConfig) {
            context.getString(R.string.player_options_refreshing)
        } else {
            context.getString(R.string.player_options_refresh_action)
        }

        // 8. 播放技术信息
        binding.playerOptionsResolutionValue.text = state.metrics.formattedResolution()
        binding.playerOptionsFpsValue.text = state.metrics.formattedFrameRate()
        binding.playerOptionsBitrateValue.text = state.metrics.formattedBitrate()

        // 展开 / 收起
        if (state.visible) {
            container.visibility = View.VISIBLE
            binding.playerOptionsOverlayRoot.visibility = View.VISIBLE
            if (!visible) {
                visible = true
                updateFocus(0, requestViewFocus = true)
            } else {
                val maxIdx = (visibleRows().size - 1).coerceAtLeast(0)
                updateFocus(focusedIndex.coerceIn(0, maxIdx), requestViewFocus = false)
            }
        } else if (visible || binding.playerOptionsOverlayRoot.visibility == View.VISIBLE) {
            visible = false
            binding.playerOptionsOverlayRoot.visibility = View.GONE
            if (!hasOtherVisibleChild()) {
                container.visibility = View.GONE
            }
        }
    }

    fun isVisible(): Boolean = visible

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!visible) return false
        val keyCode = event.keyCode
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> handleKeyDown(keyCode, event.repeatCount)
            KeyEvent.ACTION_UP -> handleKeyUp(keyCode)
            else -> false
        }
    }

    private fun handleKeyDown(keyCode: Int, repeatCount: Int): Boolean {
        val rows = visibleRows()
        if (rows.isEmpty()) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                if (repeatCount == 0) {
                    onDismiss()
                }
                true
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                updateFocus((focusedIndex - 1).coerceAtLeast(0), requestViewFocus = true)
                true
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                updateFocus((focusedIndex + 1).coerceAtMost(rows.lastIndex), requestViewFocus = true)
                true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (repeatCount == 0) {
                    val row = rows.getOrNull(focusedIndex) ?: return true
                    if (isOptionRow(row.kind)) {
                        activateRow(row.kind, direction = 1)
                    }
                }
                true
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (repeatCount == 0) {
                    val row = rows.getOrNull(focusedIndex) ?: return true
                    if (isOptionRow(row.kind)) {
                        activateRow(row.kind, direction = -1)
                    }
                }
                true
            }

            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                if (repeatCount == 0) {
                    val row = rows.getOrNull(focusedIndex) ?: return true
                    activateRow(row.kind, direction = 1)
                }
                true
            }

            else -> false
        }
    }

    private fun handleKeyUp(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER -> true

        else -> false
    }

    private fun isOptionRow(kind: RowKind): Boolean = when (kind) {
        RowKind.LINE,
        RowKind.DECODER,
        RowKind.ASPECT_RATIO,
        RowKind.SPEED,
        RowKind.AUDIO,
        RowKind.SUBTITLE -> true

        RowKind.REFRESH_CONFIG,
        RowKind.RESET_DEFAULT -> false
    }

    private fun activateRow(kind: RowKind, direction: Int) {
        when (kind) {
            RowKind.LINE -> cycleLine(direction)
            RowKind.DECODER -> {
                val target = if (direction >= 0) {
                    currentState.decoderMode.next()
                } else {
                    currentState.decoderMode.previous()
                }
                onSelectDecoderMode(target)
            }

            RowKind.ASPECT_RATIO -> {
                val target = if (direction >= 0) {
                    currentState.aspectRatioMode.next()
                } else {
                    currentState.aspectRatioMode.previous()
                }
                onSelectAspectRatioMode(target)
            }

            RowKind.SPEED -> {
                if (!currentState.isVod) return
                val target = if (direction >= 0) {
                    PlaybackSpeed.next(currentState.playbackSpeed)
                } else {
                    PlaybackSpeed.previous(currentState.playbackSpeed)
                }
                onSelectPlaybackSpeed(target)
            }

            RowKind.AUDIO -> cycleAudioTrack(direction)
            RowKind.SUBTITLE -> cycleSubtitleTrack(direction)
            RowKind.REFRESH_CONFIG -> {
                if (!currentState.isRefreshingConfig) {
                    onRefreshConfig?.invoke()
                }
            }

            RowKind.RESET_DEFAULT -> {
                onResetDefaults()
                onFeedback("已恢复默认播放设置")
            }
        }
    }

    private fun cycleLine(direction: Int) {
        val lines = currentState.lines
        if (lines.isEmpty()) {
            onFeedback("当前频道暂无可用播放线路")
            return
        }
        if (lines.size == 1) {
            onFeedback("当前频道仅有 1 条播放线路")
            return
        }
        val currentIdx = lines.indexOfFirst { it.id == currentState.activeLineId }.coerceAtLeast(0)
        val nextIdx = (currentIdx + direction + lines.size) % lines.size
        onSelectLine(lines[nextIdx].id)
    }

    private fun cycleAudioTrack(direction: Int) {
        val tracks = currentState.audioTracks
        if (tracks.isEmpty()) {
            onFeedback("当前内容无可选音轨")
            return
        }
        if (tracks.size == 1) {
            onFeedback("当前仅有一条音轨")
            return
        }
        val currentIdx = tracks.indexOfFirst { it.selected }.coerceAtLeast(0)
        val nextIdx = (currentIdx + direction + tracks.size) % tracks.size
        onSelectAudioTrack(tracks[nextIdx].id)
    }

    private fun cycleSubtitleTrack(direction: Int) {
        val tracks = currentState.subtitleTracks
        if (tracks.isEmpty()) {
            onFeedback("当前内容无可用字幕")
            return
        }
        if (tracks.size == 1) {
            onFeedback("当前无其他字幕可切换")
            return
        }
        val currentIdx = tracks.indexOfFirst { it.selected }.coerceAtLeast(0)
        val nextIdx = (currentIdx + direction + tracks.size) % tracks.size
        onSelectSubtitleTrack(tracks[nextIdx].id)
    }

    private fun visibleRows(): List<RowEntry> =
        allRows.filter { it.view.visibility == View.VISIBLE }

    private fun updateFocus(targetIndex: Int, requestViewFocus: Boolean) {
        val rows = visibleRows()
        if (rows.isEmpty()) return
        focusedIndex = targetIndex.coerceIn(0, rows.lastIndex)
        allRows.forEach { entry ->
            entry.view.isSelected = false
        }
        val targetView = rows[focusedIndex].view
        targetView.isSelected = true
        if (requestViewFocus) {
            targetView.requestFocus()
        }
        binding.playerOptionsScrollView.post {
            val top = targetView.top
            val bottom = targetView.bottom
            val scrollY = binding.playerOptionsScrollView.scrollY
            val height = binding.playerOptionsScrollView.height
            if (height > 0) {
                if (top < scrollY) {
                    binding.playerOptionsScrollView.scrollTo(0, top)
                } else if (bottom > scrollY + height) {
                    binding.playerOptionsScrollView.scrollTo(0, bottom - height)
                }
            }
        }
    }

    private fun hasOtherVisibleChild(): Boolean {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child !== binding.playerOptionsOverlayRoot && child.visibility == View.VISIBLE) {
                return true
            }
        }
        return false
    }

    companion object {
        fun formatLineValue(lines: List<LineChoice>, activeLineId: String?): String {
            if (lines.isEmpty()) return "暂无线路"
            if (lines.size == 1) return "${lines[0].label}（仅 1 条）"
            val idx = lines.indexOfFirst { it.id == activeLineId }.coerceAtLeast(0)
            return "${lines[idx].label}（${idx + 1}/${lines.size}）"
        }

        fun formatAudioValue(tracks: List<TrackOption>): String = when {
            tracks.isEmpty() -> "默认（无可选音轨）"
            tracks.size == 1 -> "${tracks[0].label}（仅单轨）"
            else -> tracks.firstOrNull { it.selected }?.label ?: tracks[0].label
        }

        fun formatSubtitleValue(tracks: List<TrackOption>): String = when {
            tracks.isEmpty() -> "无可用字幕"
            else -> tracks.firstOrNull { it.selected }?.label ?: tracks[0].label
        }
    }
}
