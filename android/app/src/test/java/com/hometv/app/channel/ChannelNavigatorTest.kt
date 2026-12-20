package com.hometv.app.channel

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.RemoteConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 频道顺序导航、频道号直达与初始频道解析接缝测试（票据 02 / A02、A03）。
 */
class ChannelNavigatorTest {

    private val navigator = ChannelNavigator()

    private val channels = listOf(
        channel(id = "nature", number = 1, name = "自然", group = "纪录"),
        channel(id = "cctv1", number = 2, name = "综合频道", group = "央视"),
        channel(id = "sports", number = 15, name = "体育频道", group = "体育"),
    )

    @Test
    fun `按远端配置顺序向前和向后循环切换频道`() {
        assertEquals("cctv1", navigator.next(channels, "nature")?.id)
        assertEquals("sports", navigator.next(channels, "cctv1")?.id)
        // 末台再按下一台循环回到首台
        assertEquals("nature", navigator.next(channels, "sports")?.id)

        // 首台按上一台循环回到末台
        assertEquals("sports", navigator.previous(channels, "nature")?.id)
        assertEquals("cctv1", navigator.previous(channels, "sports")?.id)
        assertEquals("nature", navigator.previous(channels, "cctv1")?.id)
    }

    @Test
    fun `空频道列表或单频道列表的边界行为正确`() {
        assertNull(navigator.next(emptyList(), "nature"))
        assertNull(navigator.previous(emptyList(), "nature"))

        val single = listOf(channels.first())
        assertEquals("nature", navigator.next(single, "nature")?.id)
        assertEquals("nature", navigator.previous(single, "nature")?.id)
    }

    @Test
    fun `当前频道未命中列表时上下换台分别落到末台与首台`() {
        assertEquals("nature", navigator.next(channels, "unknown")?.id)
        assertEquals("sports", navigator.previous(channels, "unknown")?.id)
        assertEquals("nature", navigator.next(channels, null)?.id)
        assertEquals("sports", navigator.previous(channels, null)?.id)
    }

    @Test
    fun `按频道号和数字输入串查找频道并兼容前导零`() {
        assertEquals("nature", navigator.findByNumber(channels, 1)?.id)
        assertEquals("sports", navigator.findByNumber(channels, 15)?.id)
        assertNull(navigator.findByNumber(channels, 99))

        assertEquals("cctv1", navigator.findByDigitInput(channels, "02")?.id)
        assertEquals("sports", navigator.findByDigitInput(channels, "15")?.id)
        assertNull(navigator.findByDigitInput(channels, ""))
        assertNull(navigator.findByDigitInput(channels, "abc"))
        assertNull(navigator.findByDigitInput(channels, "999"))
    }

    @Test
    fun `冷启动优先恢复上次直播频道，不存在或已被删除时回退至默认频道而非列表首台`() {
        val config = RemoteConfig(
            schemaVersion = 1,
            revision = 3,
            defaultChannelId = "cctv1",
            channels = channels,
        )

        // 有记忆且频道仍存在 → 恢复记忆频道
        assertEquals("sports", navigator.resolveInitialChannel(config, "sports")?.id)

        // 无记忆 → 使用维护者指定的默认频道（cctv1），而非列表首台（nature）
        assertEquals("cctv1", navigator.resolveInitialChannel(config, null)?.id)
        assertEquals("cctv1", navigator.resolveInitialChannel(config, "  ")?.id)

        // 记忆频道在新配置中被删除 → 回退至默认频道（cctv1）
        assertEquals("cctv1", navigator.resolveInitialChannel(config, "deleted_channel")?.id)
    }

    private fun channel(
        id: String,
        number: Int,
        name: String,
        group: String,
    ): Channel = Channel(
        id = id,
        number = number,
        name = name,
        group = group,
        lines = listOf(PlaybackLine(id = "${id}_l1", url = "https://demo.invalid/$id.m3u8", priority = 1)),
    )
}
