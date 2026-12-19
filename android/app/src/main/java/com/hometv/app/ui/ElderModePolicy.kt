package com.hometv.app.ui

import com.hometv.app.model.Channel
import com.hometv.app.model.FeatureFlags
import com.hometv.app.ui.overlay.ChannelListModel
import com.hometv.app.ui.overlay.MainMenuItem

/**
 * 故障提示弹窗文案组（区分标准模式与长辈模式简洁中文提示）。
 */
data class ErrorPromptCopy(
    val title: String,
    val message: String,
    val retryLabel: String,
)

/**
 * 长辈模式独立策略模块（票据 #27 / Q14、Q35、Q41 / A03、A09）：
 *
 * 1. 可换台范围策略：开启“只看收藏”且本机收藏中存在至少 1 个允许频道时，
 *    将上下换台与双栏频道列表默认聚焦限定在收藏内；当收藏为空或已收藏频道均已失效时，
 *    自动回退至全部允许频道，绝不让长辈被困在空列表；家人重新添加收藏后立即自动恢复限定。
 * 2. 视觉字号策略：长辈模式下关键文字按约 1.30x（1.25x–1.35x 区间）等比放大，
 *    保持深灰黑底、白色高对比大字与清晰蓝色焦点，切回标准模式完整还原 1.0x。
 * 3. 精简入口策略：按分组开关分别隐藏电影、电视剧与搜索；长辈模式下若影视全部关闭则同时隐藏观看历史，
 *    并在设置面板隐藏高级/维护操作项，仅保留开机自启与返回直播等极简项。
 * 4. 简洁中文提示策略：长辈模式下使用简短直白的中文故障与遥控操作提示。
 */
object ElderModePolicy {

    const val STANDARD_TEXT_SCALE: Float = 1.0f
    const val ELDER_TEXT_SCALE: Float = 1.30f

    /** 信息栏超大频道号适度缩放上限，避免长辈模式大字挤占频道名称空间。 */
    const val ELDER_CHANNEL_NUMBER_SCALE: Float = 1.25f

    /**
     * 解析当前实际生效的可换台频道列表（保持远端配置顺序）。
     */
    fun resolveSwitchableChannels(
        allowedChannels: List<Channel>,
        favoriteChannelIds: Set<String>,
        favoritesOnly: Boolean,
    ): List<Channel> {
        if (!favoritesOnly || allowedChannels.isEmpty()) {
            return allowedChannels
        }
        val favoriteAllowed = allowedChannels.filter { it.id in favoriteChannelIds }
        return if (favoriteAllowed.isNotEmpty()) {
            favoriteAllowed
        } else {
            // Q41 / A09 核心红线：收藏为空或收藏台全部失效时，自动回退全部允许频道
            allowedChannels
        }
    }

    /**
     * 当前是否实际生效“仅在收藏范围内换台”（已开启只看收藏且至少存在 1 个允许的收藏频道）。
     */
    fun isFavoritesOnlyActive(
        allowedChannels: List<Channel>,
        favoriteChannelIds: Set<String>,
        favoritesOnly: Boolean,
    ): Boolean = favoritesOnly && allowedChannels.any { it.id in favoriteChannelIds }

    /**
     * 解析打开双栏频道列表时的默认选中分类：
     * - 仅看收藏实际生效时默认聚焦“我的收藏”；
     * - 收藏为空、已收藏台均不可用或未开启只看收藏时自动回退“全部频道”。
     */
    fun resolveInitialChannelListCategory(
        allowedChannels: List<Channel>,
        favoriteChannelIds: Set<String>,
        favoritesOnly: Boolean,
    ): String = if (isFavoritesOnlyActive(allowedChannels, favoriteChannelIds, favoritesOnly)) {
        ChannelListModel.CATEGORY_FAVORITES
    } else {
        ChannelListModel.CATEGORY_ALL
    }

    /**
     * 返回当前模式下的关键文字字号缩放系数。
     */
    fun textScale(elderMode: Boolean): Float =
        if (elderMode) ELDER_TEXT_SCALE else STANDARD_TEXT_SCALE

    /**
     * 按当前模式计算目标文字像素字号（px）。
     */
    fun scaledSizePx(basePx: Float, elderMode: Boolean): Float =
        basePx * textScale(elderMode)

    /**
     * 按当前模式计算信息栏超大频道号像素字号（px），兼顾三米辨识度与横向空间不溢出。
     */
    fun scaledChannelNumberSizePx(basePx: Float, elderMode: Boolean): Float =
        basePx * if (elderMode) ELDER_CHANNEL_NUMBER_SCALE else STANDARD_TEXT_SCALE

    /**
     * 计算左侧主菜单可见项列表（严格按分组开关控制，切回标准模式完整恢复）。
     */
    fun visibleMainMenuItems(features: FeatureFlags?): List<MainMenuItem> {
        val elder = features?.elder == true
        val showMovies = features?.movies != false
        val showSeries = features?.series != false
        val showSearch = features?.search != false
        val hideHistoryForMinimalElder = elder && !showMovies && !showSeries

        val visible = MainMenuItem.entries.filter { item ->
            when (item) {
                MainMenuItem.MOVIES -> showMovies
                MainMenuItem.SERIES -> showSeries
                MainMenuItem.SEARCH -> showSearch
                MainMenuItem.HISTORY -> !hideHistoryForMinimalElder
                MainMenuItem.LIVE_TV,
                MainMenuItem.FAVORITES,
                MainMenuItem.SETTINGS -> true
            }
        }
        return visible.ifEmpty { listOf(MainMenuItem.LIVE_TV) }
    }

    /**
     * 长辈模式下隐藏设置中的高级/维护项（如检查更新），仅保留开机自启等极简项。
     */
    fun shouldHideAdvancedSettings(elderMode: Boolean): Boolean = elderMode

    /**
     * 全线路播放失败弹窗文案。
     */
    fun playbackErrorCopy(elderMode: Boolean): ErrorPromptCopy = if (elderMode) {
        ErrorPromptCopy(
            title = "这个台暂时看不了",
            message = "这个台暂时看不了，按确定重试，按上下换台",
            retryLabel = "按确定重试",
        )
    } else {
        ErrorPromptCopy(
            title = "当前频道暂时无法播放",
            message = "按确定键重试，按上下键切换频道",
            retryLabel = "重新连接",
        )
    }

    /**
     * 首装无缓存配置失败弹窗文案。
     */
    fun firstInstallErrorCopy(elderMode: Boolean): ErrorPromptCopy = if (elderMode) {
        ErrorPromptCopy(
            title = "网络还没连上",
            message = "请检查家里网络，连好会自动播放，也可以按确定重试",
            retryLabel = "按确定重试",
        )
    } else {
        ErrorPromptCopy(
            title = "暂时无法获取频道配置",
            message = "请检查网络连接，应用将自动重试（无需手动填写地址）",
            retryLabel = "立即重试",
        )
    }

    fun loadingConfigMessage(elderMode: Boolean): String =
        if (elderMode) "正在打开电视…" else "正在加载频道配置…"

    fun loadingChannelMessage(channelName: String, elderMode: Boolean): String =
        if (elderMode) "正在打开 $channelName…" else "正在连接 $channelName…"

    fun infoBarHint(elderMode: Boolean, favoritesOnlyActive: Boolean): String = when {
        elderMode && favoritesOnlyActive -> "按上下换常看台　·　按确定选台"
        elderMode -> "按上下换台　·　按确定选台　·　按左键菜单"
        else -> "↑ ↓ 换台　·　确定 频道列表　·　← 主菜单"
    }

    fun channelListFooterHint(elderMode: Boolean, favoritesOnlyActive: Boolean): String = when {
        elderMode && favoritesOnlyActive -> "现在只看常看台 · 按上下选台 · 按确定播放"
        elderMode -> "按上下选台 · 按确定播放"
        else -> "左右切换列表 · 长按确定收藏"
    }

    fun mainMenuFooterHint(elderMode: Boolean, clockText: String): String =
        if (elderMode) "按返回看电视 · $clockText" else "→ 或返回 回到直播 · $clockText"

    fun favoritesFooterHint(elderMode: Boolean): String =
        if (elderMode) "按确定播放 · 按返回看电视" else "确定 选台 · 长按确定 取消收藏 · 返回 关闭"

    fun settingsBackHint(elderMode: Boolean): String =
        if (elderMode) "按返回看电视" else "按返回键回到直播"

    fun settingsAutoStartHint(elderMode: Boolean): String =
        if (elderMode) {
            "开启后打开电视就能直接看，部分电视需手动打开"
        } else {
            "开机自启受部分电视厂商系统限制，关闭或受限时可从桌面手动打开"
        }

    fun channelNotFoundMessage(elderMode: Boolean): String =
        if (elderMode) "没有这个台，按上下换台" else LiveViewModel.CHANNEL_NOT_FOUND_MESSAGE
}
