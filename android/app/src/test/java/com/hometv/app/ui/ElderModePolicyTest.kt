package com.hometv.app.ui

import com.hometv.app.model.Channel
import com.hometv.app.model.FeatureFlags
import com.hometv.app.model.PlaybackLine
import com.hometv.app.ui.overlay.ChannelListModel
import com.hometv.app.ui.overlay.MainMenuItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 票据 #27：长辈模式策略模块单元测试（Q14 / Q35 / Q41 / A09）。
 */
class ElderModePolicyTest {

    private val channels = listOf(
        channel("cctv1", 1, "CCTV-1 综合", "央视"),
        channel("cctv5", 5, "CCTV-5 体育", "体育"),
        channel("opera", 11, "CCTV-11 戏曲", "戏曲"),
        channel("zjtv", 20, "浙江卫视", "卫视"),
    )

    @Test
    fun `开启只看收藏且存在有效收藏时，换台范围与默认分类限定在收藏内`() {
        val favorites = setOf("opera", "cctv1")

        val switchable = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = channels,
            favoriteChannelIds = favorites,
            favoritesOnly = true,
        )

        // 保持远端配置中的原始顺序：cctv1 在 opera 前
        assertEquals(listOf("cctv1", "opera"), switchable.map { it.id })
        assertTrue(ElderModePolicy.isFavoritesOnlyActive(channels, favorites, favoritesOnly = true))
        assertEquals(
            ChannelListModel.CATEGORY_FAVORITES,
            ElderModePolicy.resolveInitialChannelListCategory(channels, favorites, favoritesOnly = true),
        )
    }

    @Test
    fun `开启只看收藏但收藏为空或已收藏频道均已失效时，自动回退全部允许频道绝不困在空列表`() {
        val emptyFallback = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = channels,
            favoriteChannelIds = emptySet(),
            favoritesOnly = true,
        )
        assertEquals(channels.map { it.id }, emptyFallback.map { it.id })
        assertFalse(ElderModePolicy.isFavoritesOnlyActive(channels, emptySet(), favoritesOnly = true))
        assertEquals(
            ChannelListModel.CATEGORY_ALL,
            ElderModePolicy.resolveInitialChannelListCategory(channels, emptySet(), favoritesOnly = true),
        )

        val deletedOnlyFavorites = setOf("removed-1", "removed-2")
        val deletedFallback = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = channels,
            favoriteChannelIds = deletedOnlyFavorites,
            favoritesOnly = true,
        )
        assertEquals(channels.map { it.id }, deletedFallback.map { it.id })
        assertFalse(ElderModePolicy.isFavoritesOnlyActive(channels, deletedOnlyFavorites, favoritesOnly = true))
        assertEquals(
            ChannelListModel.CATEGORY_ALL,
            ElderModePolicy.resolveInitialChannelListCategory(channels, deletedOnlyFavorites, favoritesOnly = true),
        )

        // 家人重新添加收藏后，立即恢复仅在收藏内换台
        val reAdded = setOf("zjtv")
        val restored = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = channels,
            favoriteChannelIds = reAdded,
            favoritesOnly = true,
        )
        assertEquals(listOf("zjtv"), restored.map { it.id })
        assertTrue(ElderModePolicy.isFavoritesOnlyActive(channels, reAdded, favoritesOnly = true))
    }

    @Test
    fun `未开启只看收藏时始终使用全部允许频道`() {
        val switchable = ElderModePolicy.resolveSwitchableChannels(
            allowedChannels = channels,
            favoriteChannelIds = setOf("opera"),
            favoritesOnly = false,
        )
        assertEquals(channels.map { it.id }, switchable.map { it.id })
        assertFalse(ElderModePolicy.isFavoritesOnlyActive(channels, setOf("opera"), favoritesOnly = false))
        assertEquals(
            ChannelListModel.CATEGORY_ALL,
            ElderModePolicy.resolveInitialChannelListCategory(channels, setOf("opera"), favoritesOnly = false),
        )
    }

    @Test
    fun `长辈模式字号缩放处于 1_25x 至 1_35x 之间，标准模式保持 1_0x`() {
        val standardScale = ElderModePolicy.textScale(elderMode = false)
        val elderScale = ElderModePolicy.textScale(elderMode = true)

        assertEquals(1.0f, standardScale, 0.001f)
        assertTrue("长辈模式缩放应至少 1.25x，实际=$elderScale", elderScale >= 1.25f)
        assertTrue("长辈模式缩放不应超过 1.35x 避免溢出，实际=$elderScale", elderScale <= 1.35f)
        assertEquals(20f, ElderModePolicy.scaledSizePx(20f, elderMode = false), 0.001f)
        assertEquals(20f * elderScale, ElderModePolicy.scaledSizePx(20f, elderMode = true), 0.001f)
    }

    @Test
    fun `主菜单按分组开关分别隐藏影视与搜索，全部影视关闭时精简观看历史，切回标准模式完整恢复`() {
        val standardItems = ElderModePolicy.visibleMainMenuItems(FeatureFlags())
        assertEquals(MainMenuItem.entries, standardItems)

        // 长辈模式仅隐藏电影和搜索，保留电视剧
        val hideMoviesAndSearch = ElderModePolicy.visibleMainMenuItems(
            FeatureFlags(elder = true, movies = false, series = true, search = false),
        )
        assertEquals(
            listOf(
                MainMenuItem.LIVE_TV,
                MainMenuItem.SERIES,
                MainMenuItem.FAVORITES,
                MainMenuItem.HISTORY,
                MainMenuItem.SETTINGS,
            ),
            hideMoviesAndSearch,
        )

        // 长辈模式关闭全部影视与搜索 -> 极简入口（直播、我的收藏、设置）
        val minimalElder = ElderModePolicy.visibleMainMenuItems(
            FeatureFlags(elder = true, favoritesOnly = true, movies = false, series = false, search = false),
        )
        assertEquals(
            listOf(MainMenuItem.LIVE_TV, MainMenuItem.FAVORITES, MainMenuItem.SETTINGS),
            minimalElder,
        )
    }

    @Test
    fun `长辈模式隐藏高级设置并使用简洁易懂中文故障提示，标准模式保持既有文案`() {
        assertTrue(ElderModePolicy.shouldHideAdvancedSettings(elderMode = true))
        assertFalse(ElderModePolicy.shouldHideAdvancedSettings(elderMode = false))

        val elderError = ElderModePolicy.playbackErrorCopy(elderMode = true)
        assertEquals("这个台暂时看不了", elderError.title)
        assertEquals("这个台暂时看不了，按确定重试，按上下换台", elderError.message)
        assertEquals("按确定重试", elderError.retryLabel)

        val standardError = ElderModePolicy.playbackErrorCopy(elderMode = false)
        assertEquals("当前频道暂时无法播放", standardError.title)
        assertEquals("按确定键重试，按上下键切换频道", standardError.message)
        assertEquals("重新连接", standardError.retryLabel)
    }

    private fun channel(id: String, number: Int, name: String, group: String): Channel =
        Channel(
            id = id,
            number = number,
            name = name,
            group = group,
            lines = listOf(PlaybackLine("l-$id", "https://demo.invalid/$id.m3u8", 1)),
        )
}
