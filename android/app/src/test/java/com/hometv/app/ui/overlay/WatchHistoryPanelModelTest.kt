package com.hometv.app.ui.overlay

import com.hometv.app.history.VodMediaType
import com.hometv.app.history.WatchHistoryRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 观看历史浮层状态器 WatchHistoryPanelModel 接缝测试（票据 #22 / Q13 / Q44）：
 * 验证焦点导航、确定键续播、切换到清空按钮、清空后安全回落空态返回按钮不丢焦点。
 */
class WatchHistoryPanelModelTest {

    @Test
    fun `有历史记录时默认聚焦首条最新记录，支持上下移动续播与切换至清空按钮`() {
        val model = WatchHistoryPanelModel()
        val records = listOf(
            sampleRecord("s1", VodMediaType.SERIES, "甄嬛传", episode = 2, pos = 300_000L),
            sampleRecord("m1", VodMediaType.MOVIE, "深海回声", episode = null, pos = 120_000L),
        )

        var state = model.open(records)
        assertEquals(0, state.focusedIndex)
        assertEquals("s1", state.focusedRecord?.workId)
        assertFalse(state.isClearButtonFocused)
        assertFalse(state.isEmptyActionFocused)

        // 确定键触发首条续播
        assertEquals(WatchHistoryConfirmResult.ResumeRecord(records[0]), model.confirmFocused())

        // 下键移到第二条并钳制
        state = model.moveDown()
        assertEquals("m1", state.focusedRecord?.workId)
        state = model.moveDown()
        assertEquals("m1", state.focusedRecord?.workId)

        // 右键可直达清空按钮，按确定触发清空
        state = model.moveRight()
        assertTrue(state.isClearButtonFocused)
        assertEquals(WatchHistoryConfirmResult.ClearAllHistory, model.confirmFocused())

        // 左键或下键回到历史列表
        state = model.moveLeft()
        assertFalse(state.isClearButtonFocused)
        assertEquals("m1", state.focusedRecord?.workId)

        // 回到首项再按上键也可聚焦到顶部清空按钮
        model.moveUp()
        state = model.moveUp()
        assertTrue(state.isClearButtonFocused)
    }

    @Test
    fun `清空观看历史后自动进入空态并聚焦返回直播按钮，绝不丢失焦点`() {
        val model = WatchHistoryPanelModel()
        val records = listOf(
            sampleRecord("s1", VodMediaType.SERIES, "甄嬛传", episode = 2, pos = 300_000L),
        )
        model.open(records)
        model.moveRight()
        assertTrue(model.state.isClearButtonFocused)

        // 清空历史 -> 列表为空 -> 焦点自动迁移到空态“返回直播”按钮
        val emptyState = model.updateData(emptyList())
        assertTrue(emptyState.items.isEmpty())
        assertNull(emptyState.focusedRecord)
        assertFalse(emptyState.isClearButtonFocused)
        assertTrue(emptyState.isEmptyActionFocused)

        // 空态下方向键不逃逸，确定键返回直播
        assertTrue(model.moveUp().isEmptyActionFocused)
        assertTrue(model.moveDown().isEmptyActionFocused)
        assertTrue(model.moveLeft().isEmptyActionFocused)
        assertTrue(model.moveRight().isEmptyActionFocused)
        assertEquals(WatchHistoryConfirmResult.BackToLive, model.confirmFocused())
    }

    private fun sampleRecord(
        workId: String,
        type: VodMediaType,
        title: String,
        episode: Int?,
        pos: Long,
    ): WatchHistoryRecord = WatchHistoryRecord(
        workId = workId,
        mediaType = type,
        title = title,
        seasonNumber = if (episode != null) 1 else null,
        episodeNumber = episode,
        positionMs = pos,
        durationMs = 2_700_000L,
        watchedAtMs = pos,
    )
}
