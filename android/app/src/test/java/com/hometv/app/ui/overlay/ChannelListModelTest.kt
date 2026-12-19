package com.hometv.app.ui.overlay

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 双栏频道列表纯逻辑状态器 ChannelListModel 接缝测试（票据 03 / A03）。
 */
class ChannelListModelTest {

    @Test
    fun `分类顺序固定为我的收藏、全部频道及远端原始出现顺序，默认焦点落在当前正在播放的频道`() {
        val channels = sampleChannels()
        val model = ChannelListModel()

        val state = model.open(
            channels = channels,
            playingChannelId = "sports",
            favoriteChannelIds = setOf("cctv1"),
        )

        assertEquals(
            listOf("我的收藏", "全部频道", "纪录", "央视", "体育", "卫视"),
            state.categories.map { it.title },
        )
        assertEquals(ChannelListModel.CATEGORY_ALL, state.selectedCategoryId)
        assertEquals(ChannelListColumn.CHANNELS, state.focusedColumn)
        assertEquals(2, state.focusedChannelIndex)
        assertEquals("sports", state.focusedChannel?.id)

        // 右侧频道按远端原始顺序展示补零频道号、当前播放标记与收藏星标
        assertEquals(listOf("01", "02", "15", "09", "108"), state.visibleChannels.map { it.formattedNumber })
        assertEquals(listOf("自然", "综合频道", "体育频道", "东方卫视", "纪录二套"), state.visibleChannels.map { it.channel.name })
        assertEquals(listOf(false, false, true, false, false), state.visibleChannels.map { it.isPlaying })
        assertEquals(listOf(false, true, false, false, false), state.visibleChannels.map { it.isFavorite })
    }

    @Test
    fun `方向键在左右两栏自由切换，上下键首尾钳制无焦点死角`() {
        val model = ChannelListModel()
        model.open(
            channels = sampleChannels(),
            playingChannelId = "nature",
            favoriteChannelIds = emptySet(),
        )

        // 右栏首项按上键停留在首项（不越界）
        var state = model.moveUp()
        assertEquals(ChannelListColumn.CHANNELS, state.focusedColumn)
        assertEquals(0, state.focusedChannelIndex)

        // 右栏按左键回到左栏当前选中分类（全部频道 index=1）
        state = model.moveLeft()
        assertEquals(ChannelListColumn.CATEGORIES, state.focusedColumn)
        assertEquals(1, state.focusedCategoryIndex)
        assertEquals(ChannelListModel.CATEGORY_ALL, state.selectedCategoryId)

        // 左栏按左键不逃逸
        state = model.moveLeft()
        assertEquals(ChannelListColumn.CATEGORIES, state.focusedColumn)
        assertEquals(1, state.focusedCategoryIndex)

        // 左栏按下键切到“纪录”（index=2），右栏按远端顺序仅显示纪录分类频道
        state = model.moveDown()
        assertEquals("纪录", state.categories[state.focusedCategoryIndex].title)
        assertEquals(listOf("nature", "doc2"), state.visibleChannels.map { it.channel.id })

        // 按右键进入右栏，聚焦该分类当前正在播放的频道 nature（index=0）
        state = model.moveRight()
        assertEquals(ChannelListColumn.CHANNELS, state.focusedColumn)
        assertEquals("nature", state.focusedChannel?.id)

        // 右栏按下键到末项 doc2，再按下键停留在末项
        state = model.moveDown()
        assertEquals("doc2", state.focusedChannel?.id)
        state = model.moveDown()
        assertEquals("doc2", state.focusedChannel?.id)

        // 右栏按右键不逃逸
        state = model.moveRight()
        assertEquals(ChannelListColumn.CHANNELS, state.focusedColumn)
        assertEquals("doc2", state.focusedChannel?.id)
    }

    @Test
    fun `我的收藏为空时右栏空态，按右键停留在左栏不产生焦点死角`() {
        val model = ChannelListModel()
        model.open(
            channels = sampleChannels(),
            playingChannelId = "nature",
            favoriteChannelIds = emptySet(),
        )

        model.moveLeft() // 全部频道 (index=1)
        var state = model.moveUp() // 我的收藏 (index=0)
        assertEquals(ChannelListModel.CATEGORY_FAVORITES, state.selectedCategoryId)
        assertTrue(state.visibleChannels.isEmpty())
        assertNull(state.focusedChannel)

        // 左栏顶部再按上键停留在“我的收藏”
        state = model.moveUp()
        assertEquals(0, state.focusedCategoryIndex)

        // 空收藏时按右键或确定键，焦点必须留在左栏不能掉进空列表
        state = model.moveRight()
        assertEquals(ChannelListColumn.CATEGORIES, state.focusedColumn)
        assertEquals(0, state.focusedCategoryIndex)

        // 向下切回“全部频道”后按右键即可正常进入右栏
        state = model.moveDown()
        assertEquals(ChannelListModel.CATEGORY_ALL, state.selectedCategoryId)
        assertEquals(5, state.visibleChannels.size)
        state = model.moveRight()
        assertEquals(ChannelListColumn.CHANNELS, state.focusedColumn)
        assertEquals("nature", state.focusedChannel?.id)
    }

    @Test
    fun `确定键选台时区分当前播放台与新频道，避免重复重载`() {
        val model = ChannelListModel()
        model.open(
            channels = sampleChannels(),
            playingChannelId = "cctv1",
            favoriteChannelIds = emptySet(),
        )

        // 当前焦点即正在播放的 cctv1
        val sameResult = model.confirmFocused()
        assertTrue(sameResult is ChannelListConfirmResult.AlreadyPlaying)
        assertEquals("cctv1", (sameResult as ChannelListConfirmResult.AlreadyPlaying).channel.id)

        // 向下移动到 sports 再按确定 -> SwitchTo
        model.moveDown()
        val switchResult = model.confirmFocused()
        assertTrue(switchResult is ChannelListConfirmResult.SwitchToChannel)
        assertEquals("sports", (switchResult as ChannelListConfirmResult.SwitchToChannel).channel.id)
    }

    @Test
    fun `收藏集合动态清空时，若正停留在我的收藏右栏则焦点自动安全回退到左栏`() {
        val model = ChannelListModel()
        model.open(
            channels = sampleChannels(),
            playingChannelId = "cctv1",
            favoriteChannelIds = setOf("cctv1"),
            initialCategoryId = ChannelListModel.CATEGORY_FAVORITES,
        )
        assertEquals(ChannelListColumn.CHANNELS, model.state.focusedColumn)
        assertEquals("cctv1", model.state.focusedChannel?.id)

        // 模拟取消最后一个收藏（为票据 04 联动预留）
        val updated = model.updateData(
            channels = sampleChannels(),
            playingChannelId = "cctv1",
            favoriteChannelIds = emptySet(),
        )
        assertTrue(updated.visibleChannels.isEmpty())
        assertEquals(ChannelListColumn.CATEGORIES, updated.focusedColumn)
        assertEquals(ChannelListModel.CATEGORY_FAVORITES, updated.selectedCategoryId)
        assertFalse(updated.categories.isEmpty())
    }

    private fun sampleChannels(): List<Channel> = listOf(
        channel(id = "nature", number = 1, name = "自然", group = "纪录"),
        channel(id = "cctv1", number = 2, name = "综合频道", group = "央视"),
        channel(id = "sports", number = 15, name = "体育频道", group = "体育"),
        channel(id = "dragon", number = 9, name = "东方卫视", group = "卫视"),
        channel(id = "doc2", number = 108, name = "纪录二套", group = "纪录"),
    )

    private fun channel(id: String, number: Int, name: String, group: String): Channel = Channel(
        id = id,
        number = number,
        name = name,
        group = group,
        lines = listOf(PlaybackLine(id = "l-$id", url = "https://demo.invalid/$id.m3u8", priority = 1)),
    )
}
