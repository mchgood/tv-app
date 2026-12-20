package com.hometv.app.ui

import com.hometv.app.model.Channel
import com.hometv.app.model.ProgramGuideInfo
import com.hometv.app.model.RemoteConfig
import com.hometv.app.playback.LivePlaybackState

/**
 * 浮层枚举（冻结供票据 03 主菜单/频道列表、04 收藏、09 设置及故障层共享）。
 */
enum class OverlayLayer {
    NONE,
    MAIN_MENU,
    CHANNEL_LIST,
    FAVORITES,
    SETTINGS,
    PLAYER_OPTIONS,
    ERROR,
}

/**
 * 故障提示浮层状态（区分首装断网配置失败与频道全线路播放失败）。
 */
sealed interface ErrorOverlayState {
    data class FirstInstallConfigFailed(
        val safeCode: String,
        val nextRetryAtMs: Long? = null,
    ) : ErrorOverlayState

    data class ChannelPlaybackFailed(
        val channel: Channel,
        val message: String = LivePlaybackState.AllLinesFailed.DEFAULT_FAILURE_MESSAGE,
    ) : ErrorOverlayState
}

/**
 * 电视端直播主界面不可变 UI 状态快照。
 */
data class LiveUiState(
    val isLoadingConfig: Boolean = true,
    val isBufferingPlayback: Boolean = false,
    val config: RemoteConfig? = null,
    val currentChannel: Channel? = null,
    val currentLineId: String? = null,
    val playbackState: LivePlaybackState = LivePlaybackState.Idle,
    val activeOverlay: OverlayLayer = OverlayLayer.NONE,
    val errorOverlay: ErrorOverlayState? = null,
    val toastMessage: String? = null,
    val digitInput: String = "",
    val infoBarVisible: Boolean = false,
    val currentProgramGuide: ProgramGuideInfo? = null,
    val favoriteChannelIds: Set<String> = emptySet(),
    val elderMode: Boolean = false,
    val favoritesOnly: Boolean = false,
    val effectiveSwitchableChannels: List<Channel> = emptyList(),
)
