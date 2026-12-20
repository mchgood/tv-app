package com.hometv.app.ui.overlay

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.ProgramGuideInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * 换台信息栏展示状态模型与格式化纯逻辑接缝测试。
 */
class ChannelInfoBarStateTest {

    private val shanghaiZone: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    @Test
    fun `补零频道号按至少两位格式化并与双栏频道列表、我的收藏完全一致`() {
        assertEquals("01", ChannelInfoBarState.formatChannelNumber(1))
        assertEquals("15", ChannelInfoBarState.formatChannelNumber(15))
        assertEquals("108", ChannelInfoBarState.formatChannelNumber(108))
        assertEquals("1024", ChannelInfoBarState.formatChannelNumber(1024))
        assertEquals("00", ChannelInfoBarState.formatChannelNumber(0))
        assertEquals("--", ChannelInfoBarState.formatChannelNumber(-3))

        // 验证三处（信息栏、双栏频道列表、我的收藏）使用同一补零规则
        val channel = Channel(
            id = "ch9",
            number = 9,
            name = "CCTV-9 纪录",
            group = "纪录",
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/ch9.m3u8")),
        )
        val infoState = ChannelInfoBarState.from(channel, visible = true, currentTimeMillis = 0L, timeZone = shanghaiZone)
        val listState = ChannelListModel().open(listOf(channel), playingChannelId = "ch9", favoriteChannelIds = setOf("ch9"))
        val favState = FavoritesPanelModel().open(listOf(channel), playingChannelId = "ch9", favoriteChannelIds = setOf("ch9"))

        assertEquals("09", infoState.channelNumberText)
        assertEquals(infoState.channelNumberText, listState.visibleChannels.single().formattedNumber)
        assertEquals(infoState.channelNumberText, favState.items.single().formattedNumber)
    }

    @Test
    fun `实时当前时间按 HH_mm 格式化并尊重指定时区`() {
        val morning = timestamp(2026, Calendar.DECEMBER, 19, 8, 5, shanghaiZone)
        val night = timestamp(2026, Calendar.DECEMBER, 19, 21, 40, shanghaiZone)

        assertEquals("08:05", ChannelInfoBarState.formatClockTime(morning, shanghaiZone))
        assertEquals("21:40", ChannelInfoBarState.formatClockTime(night, shanghaiZone))
    }

    @Test
    fun `缺台标或加载失败时生成清晰简洁的频道缩写占位`() {
        assertEquals("CCTV-9", ChannelInfoBarState.buildLogoFallbackText("CCTV-9 纪录"))
        assertEquals("CCTV1", ChannelInfoBarState.buildLogoFallbackText("CCTV1 综合"))
        assertEquals("自然", ChannelInfoBarState.buildLogoFallbackText("自然"))
        assertEquals("东方卫视", ChannelInfoBarState.buildLogoFallbackText("东方卫视"))
        assertEquals("中央电视", ChannelInfoBarState.buildLogoFallbackText("中央电视台综合频道"))
        assertEquals("TV", ChannelInfoBarState.buildLogoFallbackText("   "))
    }

    @Test
    fun `完整节目单与台标时生成全部展示字段并钳制进度条范围`() {
        val channel = Channel(
            id = "cctv9",
            number = 9,
            name = "CCTV-9 纪录",
            group = "纪录",
            logo = "  https://demo.invalid/logos/cctv9.png  ",
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/cctv9.m3u8")),
        )
        val guide = ProgramGuideInfo(
            currentProgram = "航拍世界 · 湖畔之境",
            currentStartTime = "20:00",
            currentEndTime = "21:00",
            progressPercent = 128,
            nextProgram = "蔚蓝星球",
            nextStartTime = "21:00",
        )
        val now = timestamp(2026, Calendar.DECEMBER, 19, 20, 35, shanghaiZone)

        val state = ChannelInfoBarState.from(
            channel = channel,
            visible = true,
            currentTimeMillis = now,
            programGuide = guide,
            timeZone = shanghaiZone,
        )

        assertTrue(state.isVisible)
        assertEquals("09", state.channelNumberText)
        assertEquals("CCTV-9 纪录", state.channelName)
        assertEquals("纪录", state.channelGroup)
        assertEquals("https://demo.invalid/logos/cctv9.png", state.logoUrl)
        assertEquals("CCTV-9", state.logoFallbackText)
        assertEquals("20:35", state.currentTimeText)
        assertTrue(state.hasCurrentProgram)
        assertEquals("航拍世界 · 湖畔之境", state.currentProgram)
        assertEquals("20:00 - 21:00", state.currentProgramTimeRange)
        assertTrue(state.hasProgress)
        assertEquals(100, state.progressPercent)
        assertTrue(state.hasNextProgram)
        assertEquals("蔚蓝星球", state.nextProgram)
        assertEquals("21:00", state.nextStartTime)
    }

    @Test
    fun `缺台标与缺节目单时仅保留已有信息，不生成空白节目或进度占位`() {
        val channel = Channel(
            id = "nature",
            number = 1,
            name = "自然",
            group = "  ",
            logo = "   ",
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/nature.m3u8")),
        )
        val now = timestamp(2026, Calendar.DECEMBER, 19, 9, 8, shanghaiZone)

        val state = ChannelInfoBarState.from(
            channel = channel,
            visible = true,
            currentTimeMillis = now,
            programGuide = ProgramGuideInfo(
                currentProgram = "   ",
                progressPercent = 40,
                nextProgram = "",
                nextStartTime = "10:00",
            ),
            timeZone = shanghaiZone,
        )

        assertTrue(state.isVisible)
        assertEquals("01", state.channelNumberText)
        assertEquals("自然", state.channelName)
        assertNull(state.channelGroup)
        assertNull(state.logoUrl)
        assertEquals("自然", state.logoFallbackText)
        assertEquals("09:08", state.currentTimeText)
        assertFalse("空当前节目不应占展示位", state.hasCurrentProgram)
        assertNull(state.currentProgram)
        assertNull(state.currentProgramTimeRange)
        assertFalse("无当前节目时不应展示孤立进度条", state.hasProgress)
        assertNull(state.progressPercent)
        assertFalse("空下一节目不应占展示位", state.hasNextProgram)
        assertNull(state.nextProgram)
        assertNull(state.nextStartTime)
    }

    @Test
    fun `不可见或当前频道为空时返回隐藏状态`() {
        val channel = Channel(
            id = "nature",
            number = 1,
            name = "自然",
            group = "纪录",
            lines = listOf(PlaybackLine("l1", "https://demo.invalid/nature.m3u8")),
        )
        val now = timestamp(2026, Calendar.DECEMBER, 19, 9, 8, shanghaiZone)

        assertFalse(
            ChannelInfoBarState.from(
                channel = channel,
                visible = false,
                currentTimeMillis = now,
                timeZone = shanghaiZone,
            ).isVisible,
        )
        assertFalse(
            ChannelInfoBarState.from(
                channel = null,
                visible = true,
                currentTimeMillis = now,
                timeZone = shanghaiZone,
            ).isVisible,
        )
    }

    private fun timestamp(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: TimeZone,
    ): Long = Calendar.getInstance(zone).apply {
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month)
        set(Calendar.DAY_OF_MONTH, day)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
