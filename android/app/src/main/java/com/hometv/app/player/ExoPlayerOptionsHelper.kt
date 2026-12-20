package com.hometv.app.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.Locale

/**
 * Media3 ExoPlayer 共享播放选项工具（供直播内核 ExoLivePlayer 与点播 MoviePlayerActivity 共用）：
 * - 画面比例（原始 / 16:9 / 4:3 / 铺满）映射至 PlayerView.resizeMode 与 AspectRatioFrameLayout；
 * - 音轨与字幕读取与切换（含关闭字幕，缺失轨道安全返回）；
 * - 分辨率、帧率与实时网速快照提取；
 * - 点播倍速与默认参数重置。
 */
@OptIn(UnstableApi::class)
object ExoPlayerOptionsHelper {

    private const val RATIO_16_9 = 16f / 9f
    private const val RATIO_4_3 = 4f / 3f

    /**
     * 将 [AspectRatioMode] 应用到 [PlayerView]，返回实际应用到内容框的目标宽高比（0f 表示铺满或待视频回报）。
     */
    fun applyAspectRatio(
        playerView: PlayerView?,
        mode: AspectRatioMode,
        naturalAspectRatio: Float = 0f,
    ): Float {
        val targetRatio = when (mode) {
            AspectRatioMode.ORIGINAL -> naturalAspectRatio.takeIf { it > 0f } ?: 0f
            AspectRatioMode.RATIO_16_9 -> RATIO_16_9
            AspectRatioMode.RATIO_4_3 -> RATIO_4_3
            AspectRatioMode.FILL -> 0f
        }
        if (playerView == null) return targetRatio

        val resizeMode = when (mode) {
            AspectRatioMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            AspectRatioMode.ORIGINAL,
            AspectRatioMode.RATIO_16_9,
            AspectRatioMode.RATIO_4_3,
            -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        playerView.resizeMode = resizeMode

        val contentFrame = playerView.findViewById<AspectRatioFrameLayout?>(
            androidx.media3.ui.R.id.exo_content_frame,
        )
        if (contentFrame != null && targetRatio > 0f) {
            contentFrame.setAspectRatio(targetRatio)
        }
        return targetRatio
    }

    fun applyPlaybackSpeed(player: ExoPlayer?, speed: Float): Float {
        val normalized = PlaybackSpeed.normalize(speed)
        if (player != null) {
            try {
                player.playbackParameters = PlaybackParameters(normalized)
            } catch (_: Throwable) {
                // 避免底层播放器状态异常导致崩溃
            }
        }
        return normalized
    }

    fun readAudioTracks(tracks: Tracks): List<TrackOption> {
        val result = mutableListOf<TrackOption>()
        var displayIndex = 1
        tracks.groups.forEachIndexed { groupIndex, group ->
            if (group.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
            for (trackIndex in 0 until group.length) {
                if (!group.isTrackSupported(trackIndex)) continue
                val format = group.getTrackFormat(trackIndex)
                result += TrackOption(
                    id = "$groupIndex:$trackIndex",
                    label = buildTrackLabel(format, fallbackPrefix = "音轨", index = displayIndex),
                    groupIndex = groupIndex,
                    trackIndex = trackIndex,
                    selected = group.isTrackSelected(trackIndex),
                )
                displayIndex++
            }
        }
        return result
    }

    fun readSubtitleTracks(tracks: Tracks): List<TrackOption> {
        val textTracks = mutableListOf<TrackOption>()
        var displayIndex = 1
        tracks.groups.forEachIndexed { groupIndex, group ->
            if (group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (trackIndex in 0 until group.length) {
                if (!group.isTrackSupported(trackIndex)) continue
                val format = group.getTrackFormat(trackIndex)
                textTracks += TrackOption(
                    id = "$groupIndex:$trackIndex",
                    label = buildTrackLabel(format, fallbackPrefix = "字幕", index = displayIndex),
                    groupIndex = groupIndex,
                    trackIndex = trackIndex,
                    selected = group.isTrackSelected(trackIndex),
                )
                displayIndex++
            }
        }
        if (textTracks.isEmpty()) return emptyList()
        val anySelected = textTracks.any { it.selected }
        return listOf(
            TrackOption(
                id = TrackOption.SUBTITLE_OFF_ID,
                label = "关闭",
                groupIndex = -1,
                trackIndex = -1,
                selected = !anySelected,
                isOff = true,
            ),
        ) + textTracks
    }

    fun selectAudioTrack(player: ExoPlayer?, optionId: String): Boolean {
        if (player == null) return false
        val tracks = try {
            player.currentTracks
        } catch (_: Throwable) {
            return false
        }
        val option = readAudioTracks(tracks).firstOrNull { it.id == optionId } ?: return false
        val group = tracks.groups.getOrNull(option.groupIndex) ?: return false
        return try {
            val updated = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
                .build()
            player.trackSelectionParameters = updated
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun selectSubtitleTrack(player: ExoPlayer?, optionId: String): Boolean {
        if (player == null) return false
        if (optionId == TrackOption.SUBTITLE_OFF_ID) {
            return try {
                val updated = player.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
                player.trackSelectionParameters = updated
                true
            } catch (_: Throwable) {
                false
            }
        }
        val tracks = try {
            player.currentTracks
        } catch (_: Throwable) {
            return false
        }
        val option = readSubtitleTracks(tracks).firstOrNull { it.id == optionId && !it.isOff } ?: return false
        val group = tracks.groups.getOrNull(option.groupIndex) ?: return false
        return try {
            val updated = player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
                .build()
            player.trackSelectionParameters = updated
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun resetTrackOverrides(player: ExoPlayer?) {
        if (player == null) return
        try {
            val updated = player.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
            player.trackSelectionParameters = updated
        } catch (_: Throwable) {
            // 忽略播放器未初始化状态下的异常
        }
    }

    fun extractMetrics(
        player: ExoPlayer?,
        observedBitrateBps: Long = 0L,
    ): PlaybackMetrics {
        if (player == null) return PlaybackMetrics()
        return try {
            val videoFormat = player.videoFormat
            val audioFormat = player.audioFormat
            val videoSize = player.videoSize

            val width = videoSize.width.takeIf { it > 0 }
                ?: videoFormat?.width?.takeIf { it > 0 }
                ?: 0
            val height = videoSize.height.takeIf { it > 0 }
                ?: videoFormat?.height?.takeIf { it > 0 }
                ?: 0
            val frameRate = videoFormat?.frameRate?.takeIf { it > 0f } ?: 0f

            val formatBitrate = (videoFormat?.bitrate?.takeIf { it > 0 }?.toLong() ?: 0L) +
                (audioFormat?.bitrate?.takeIf { it > 0 }?.toLong() ?: 0L)
            val bitrate = when {
                observedBitrateBps > 0L -> observedBitrateBps
                formatBitrate > 0L -> formatBitrate
                else -> 0L
            }
            PlaybackMetrics(
                videoWidth = width,
                videoHeight = height,
                frameRate = frameRate,
                bitrateBps = bitrate,
            )
        } catch (_: Throwable) {
            PlaybackMetrics()
        }
    }

    private fun buildTrackLabel(
        format: Format,
        fallbackPrefix: String,
        index: Int,
    ): String {
        val rawLabel = format.label?.trim().orEmpty()
        if (rawLabel.isNotEmpty()) return rawLabel
        val language = format.language?.trim().orEmpty()
        if (language.isNotEmpty() && !language.equals("und", ignoreCase = true)) {
            val localized = when (language.lowercase(Locale.ROOT).substringBefore('-')) {
                "zh", "zho", "chi" -> "中文"
                "en", "eng" -> "英文"
                "ja", "jpn" -> "日语"
                "ko", "kor" -> "韩语"
                "yue" -> "粤语"
                else -> Locale.forLanguageTag(language).getDisplayLanguage(Locale.CHINESE)
                    .takeIf { it.isNotBlank() && it != language }
                    ?: language.uppercase(Locale.ROOT)
            }
            return localized
        }
        return "$fallbackPrefix $index"
    }
}
