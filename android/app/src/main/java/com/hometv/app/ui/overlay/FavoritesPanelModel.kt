package com.hometv.app.ui.overlay

import com.hometv.app.model.Channel

/**
 * 我的收藏面板不可变状态快照。
 */
data class FavoritesPanelState(
    val items: List<ChannelRowItem> = emptyList(),
    val focusedIndex: Int = -1,
    val isEmptyActionFocused: Boolean = false,
) {
    val focusedChannel: Channel?
        get() = items.getOrNull(focusedIndex)?.channel
}

/**
 * 我的收藏面板确定键触发结果。
 */
sealed interface FavoritesConfirmResult {
    data class SwitchToChannel(val channel: Channel) : FavoritesConfirmResult
    data class AlreadyPlaying(val channel: Channel) : FavoritesConfirmResult
    data object OpenAllChannels : FavoritesConfirmResult
    data object NoOp : FavoritesConfirmResult
}

/**
 * 我的收藏面板纯逻辑状态器：
 * - 按远端配置顺序过滤已收藏频道，保持与双栏频道列表“我的收藏”分类及星标 ★ 完全一致；
 * - 有收藏时默认聚焦当前正在播放的收藏频道，上下键首尾钳制；
 * - 动态取消收藏导致列表变空时，焦点自动迁移到空态“查看全部频道”按钮，绝不丢失焦点。
 */
class FavoritesPanelModel {

    private var allChannels: List<Channel> = emptyList()
    private var playingChannelId: String? = null
    private var favoriteChannelIds: Set<String> = emptySet()
    private var focusedIndex: Int = -1

    var state: FavoritesPanelState = FavoritesPanelState()
        private set

    fun open(
        channels: List<Channel>,
        playingChannelId: String?,
        favoriteChannelIds: Set<String>,
    ): FavoritesPanelState {
        this.allChannels = channels
        this.playingChannelId = playingChannelId
        this.favoriteChannelIds = favoriteChannelIds

        val favorites = resolveFavorites()
        focusedIndex = resolveDefaultIndex(favorites, playingChannelId)
        return rebuildState(favorites)
    }

    fun updateData(
        channels: List<Channel>,
        playingChannelId: String?,
        favoriteChannelIds: Set<String>,
    ): FavoritesPanelState {
        val previousFocusedId = state.focusedChannel?.id
        this.allChannels = channels
        this.playingChannelId = playingChannelId
        this.favoriteChannelIds = favoriteChannelIds

        val favorites = resolveFavorites()
        focusedIndex = if (favorites.isEmpty()) {
            -1
        } else {
            val retained = previousFocusedId?.let { id ->
                favorites.indexOfFirst { it.id == id }
            } ?: -1
            when {
                retained >= 0 -> retained
                focusedIndex in favorites.indices -> focusedIndex
                else -> favorites.lastIndex
            }
        }
        return rebuildState(favorites)
    }

    fun moveUp(): FavoritesPanelState {
        val favorites = resolveFavorites()
        if (favorites.isEmpty()) {
            focusedIndex = -1
            return rebuildState(favorites)
        }
        focusedIndex = (focusedIndex - 1).coerceAtLeast(0)
        return rebuildState(favorites)
    }

    fun moveDown(): FavoritesPanelState {
        val favorites = resolveFavorites()
        if (favorites.isEmpty()) {
            focusedIndex = -1
            return rebuildState(favorites)
        }
        focusedIndex = (focusedIndex + 1).coerceAtMost(favorites.lastIndex)
        return rebuildState(favorites)
    }

    fun selectChannelAt(index: Int): FavoritesConfirmResult {
        val favorites = resolveFavorites()
        val target = favorites.getOrNull(index) ?: return FavoritesConfirmResult.NoOp
        focusedIndex = index
        rebuildState(favorites)
        return buildChannelConfirmResult(target)
    }

    fun confirmFocused(): FavoritesConfirmResult {
        if (state.isEmptyActionFocused) {
            return FavoritesConfirmResult.OpenAllChannels
        }
        val target = state.focusedChannel ?: return FavoritesConfirmResult.NoOp
        return buildChannelConfirmResult(target)
    }

    private fun buildChannelConfirmResult(target: Channel): FavoritesConfirmResult =
        if (target.id == playingChannelId) {
            FavoritesConfirmResult.AlreadyPlaying(target)
        } else {
            FavoritesConfirmResult.SwitchToChannel(target)
        }

    private fun resolveFavorites(): List<Channel> =
        allChannels.filter { it.id in favoriteChannelIds }

    private fun resolveDefaultIndex(
        favorites: List<Channel>,
        playingId: String?,
    ): Int {
        if (favorites.isEmpty()) return -1
        if (playingId != null) {
            val playingIndex = favorites.indexOfFirst { it.id == playingId }
            if (playingIndex >= 0) return playingIndex
        }
        return 0
    }

    private fun rebuildState(favorites: List<Channel>): FavoritesPanelState {
        val isEmpty = favorites.isEmpty()
        val clampedIndex = if (isEmpty) -1 else focusedIndex.coerceIn(0, favorites.lastIndex)
        focusedIndex = clampedIndex
        val rows = favorites.mapIndexed { index, channel ->
            ChannelRowItem(
                channel = channel,
                formattedNumber = ChannelListModel.formatChannelNumber(channel.number),
                isPlaying = channel.id == playingChannelId,
                isFavorite = true,
                isFocused = index == clampedIndex,
            )
        }
        state = FavoritesPanelState(
            items = rows,
            focusedIndex = clampedIndex,
            isEmptyActionFocused = isEmpty,
        )
        return state
    }
}
