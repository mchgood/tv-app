package com.hometv.app.channel

import com.hometv.app.model.Channel
import com.hometv.app.model.RemoteConfig
import com.hometv.app.ui.ElderModePolicy

/**
 * 直播频道顺序导航器：
 * - 按远端配置顺序处理上一台/下一台循环换台；
 * - 支持在“只看收藏”生效时限定在收藏内循环，收藏为空或已失效时自动回退全部允许频道；
 * - 支持按频道号与数字输入直达；
 * - 统一冷启动初始频道决策：优先上次直播频道，已被删除或无记忆时回退至维护者指定的默认频道。
 */
class ChannelNavigator {

    fun previous(channels: List<Channel>, currentChannelId: String?): Channel? {
        if (channels.isEmpty()) return null
        val index = channels.indexOfFirst { it.id == currentChannelId }
        if (index < 0) return channels.last()
        return channels[(index - 1 + channels.size) % channels.size]
    }

    fun next(channels: List<Channel>, currentChannelId: String?): Channel? {
        if (channels.isEmpty()) return null
        val index = channels.indexOfFirst { it.id == currentChannelId }
        if (index < 0) return channels.first()
        return channels[(index + 1) % channels.size]
    }

    fun previousInEffectiveRange(
        allowedChannels: List<Channel>,
        favoriteChannelIds: Set<String>,
        favoritesOnly: Boolean,
        currentChannelId: String?,
    ): Channel? {
        val effective = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = allowedChannels,
            favoriteChannelIds = favoriteChannelIds,
            favoritesOnly = favoritesOnly,
        )
        return previous(effective, currentChannelId)
    }

    fun nextInEffectiveRange(
        allowedChannels: List<Channel>,
        favoriteChannelIds: Set<String>,
        favoritesOnly: Boolean,
        currentChannelId: String?,
    ): Channel? {
        val effective = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = allowedChannels,
            favoriteChannelIds = favoriteChannelIds,
            favoritesOnly = favoritesOnly,
        )
        return next(effective, currentChannelId)
    }

    fun findByNumber(channels: List<Channel>, channelNumber: Int): Channel? =
        channels.firstOrNull { it.number == channelNumber }

    fun findByDigitInput(channels: List<Channel>, rawDigits: String): Channel? {
        val parsed = rawDigits.trim().toIntOrNull() ?: return null
        return findByNumber(channels, parsed)
    }

    fun resolveInitialChannel(config: RemoteConfig, lastLiveChannelId: String?): Channel? {
        val candidateId = lastLiveChannelId?.trim().orEmpty()
        if (candidateId.isNotEmpty()) {
            val remembered = config.channels.firstOrNull { it.id == candidateId }
            if (remembered != null) {
                return remembered
            }
        }
        return config.findDefaultChannel()
    }
}
