package com.hometv.app.ui.overlay

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 我的收藏面板纯逻辑状态器 FavoritesPanelModel 接缝测试（票据 04 / A03 / A09）。
 */
class FavoritesPanelModelTest {

    @Test
    fun `按远端频道顺序展示收藏频道并带星标，打开时默认聚焦正在播放的收藏频道`() {
        val model = FavoritesPanelModel()

        val state = model.open(
            channels = sampleChannels(),
            playingChannelId = "sports",
            favoriteChannelIds = linkedSetOf("sports", "nature", "missing_id"),
        )

        // 按远端配置顺序排列并忽略已删除的 missing_id
        assertEquals(listOf("nature", "sports"), state.items.map { it.channel.id })
        assertEquals(listOf("01", "15"), state.items.map { it.formattedNumber })
        assertEquals(listOf(true, true), state.items.map { it.isFavorite })
        assertEquals(listOf(false, true), state.items.map { it.isPlaying })
        assertEquals(1, state.focusedIndex)
        assertEquals("sports", state.focusedChannel?.id)
        assertFalse(state.isEmptyActionFocused)
    }

    @Test
    fun `上下键首尾钳制，确定键区分正在播放台与新频道`() {
        val model = FavoritesPanelModel()
        model.open(
            channels = sampleChannels(),
            playingChannelId = "nature",
            favoriteChannelIds = linkedSetOf("nature", "cctv1", "sports"),
        )

        // 首项按上停留在首项
        var state = model.moveUp()
        assertEquals(0, state.focusedIndex)
        assertEquals("nature", state.focusedChannel?.id)
        val same = model.confirmFocused()
        assertTrue(same is FavoritesConfirmResult.AlreadyPlaying)
        assertEquals("nature", (same as FavoritesConfirmResult.AlreadyPlaying).channel.id)

        // 向下移动到底并钳制
        state = model.moveDown()
        assertEquals("cctv1", state.focusedChannel?.id)
        state = model.moveDown()
        assertEquals("sports", state.focusedChannel?.id)
        state = model.moveDown()
        assertEquals("sports", state.focusedChannel?.id)

        val switchResult = model.confirmFocused()
        assertTrue(switchResult is FavoritesConfirmResult.SwitchToChannel)
        assertEquals("sports", (switchResult as FavoritesConfirmResult.SwitchToChannel).channel.id)
    }

    @Test
    fun `动态取消收藏时焦点安全迁移，清空所有收藏后自动聚焦查看全部频道按钮不丢失焦点`() {
        val model = FavoritesPanelModel()
        model.open(
            channels = sampleChannels(),
            playingChannelId = "nature",
            favoriteChannelIds = linkedSetOf("nature", "sports"),
        )
        // 移到末项 sports
        model.moveDown()
        assertEquals("sports", model.state.focusedChannel?.id)

        // 取消末项 sports -> 焦点安全回退到剩余项 nature
        var updated = model.updateData(
            channels = sampleChannels(),
            playingChannelId = "nature",
            favoriteChannelIds = linkedSetOf("nature"),
        )
        assertEquals(1, updated.items.size)
        assertEquals(0, updated.focusedIndex)
        assertEquals("nature", updated.focusedChannel?.id)
        assertFalse(updated.isEmptyActionFocused)

        // 取消最后一项 nature -> 进入空态，焦点自动落在“查看全部频道”按钮，按确定可进入全部频道
        updated = model.updateData(
            channels = sampleChannels(),
            playingChannelId = "nature",
            favoriteChannelIds = emptySet(),
        )
        assertTrue(updated.items.isEmpty())
        assertNull(updated.focusedChannel)
        assertTrue(updated.isEmptyActionFocused)

        // 空态下上下按键仍停留在空态按钮，按确定触发 OpenAllChannels
        assertTrue(model.moveUp().isEmptyActionFocused)
        assertTrue(model.moveDown().isEmptyActionFocused)
        assertEquals(FavoritesConfirmResult.OpenAllChannels, model.confirmFocused())
    }

    private fun sampleChannels(): List<Channel> = listOf(
        channel(id = "nature", number = 1, name = "自然", group = "纪录"),
        channel(id = "cctv1", number = 2, name = "综合频道", group = "央视"),
        channel(id = "sports", number = 15, name = "体育频道", group = "体育"),
    )

    private fun channel(id: String, number: Int, name: String, group: String): Channel = Channel(
        id = id,
        number = number,
        name = name,
        group = group,
        lines = listOf(PlaybackLine(id = "l-$id", url = "https://demo.invalid/$id.m3u8", priority = 1)),
    )
}
