package com.hometv.app.ui.input

import com.hometv.app.ui.OverlayLayer
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 返回键分层关闭与全屏 2000ms 内连续两次按返回键退出策略接缝测试。
 */
class BackPressHandlerTest {

    @Test
    fun `数字输入态按返回键优先取消数字输入，不退出应用也不计入双击退出窗口`() {
        var nowMs = 1_000L
        val handler = BackPressHandler(clockMs = { nowMs })

        val action1 = handler.onBackPressed(activeOverlay = OverlayLayer.NONE, hasDigitInput = true)
        assertEquals(BackPressAction.CancelDigitInput, action1)

        // 紧接着再按一次返回键，应视为全屏首次返回，弹出提示而非直接退出
        nowMs = 1_500L
        val action2 = handler.onBackPressed(activeOverlay = OverlayLayer.NONE, hasDigitInput = false)
        assertEquals(BackPressAction.ShowExitHint(BackPressHandler.DEFAULT_EXIT_HINT_MESSAGE), action2)
    }

    @Test
    fun `任一导航浮层打开时按返回键先关闭当前浮层回到直播`() {
        var nowMs = 5_000L
        val handler = BackPressHandler(clockMs = { nowMs })

        assertEquals(
            BackPressAction.CloseOverlay(OverlayLayer.MAIN_MENU),
            handler.onBackPressed(OverlayLayer.MAIN_MENU),
        )
        assertEquals(
            BackPressAction.CloseOverlay(OverlayLayer.CHANNEL_LIST),
            handler.onBackPressed(OverlayLayer.CHANNEL_LIST),
        )
        assertEquals(
            BackPressAction.CloseOverlay(OverlayLayer.FAVORITES),
            handler.onBackPressed(OverlayLayer.FAVORITES),
        )
        assertEquals(
            BackPressAction.CloseOverlay(OverlayLayer.SETTINGS),
            handler.onBackPressed(OverlayLayer.SETTINGS),
        )

        // 关闭浮层后立刻在全屏按返回，应为首次退出提示
        nowMs += 200L
        assertEquals(
            BackPressAction.ShowExitHint("再按一次返回键退出家视"),
            handler.onBackPressed(OverlayLayer.NONE),
        )
    }

    @Test
    fun `全屏状态 2000ms 内连续两次按返回键退出，超过 2000ms 重新提示`() {
        var nowMs = 10_000L
        val handler = BackPressHandler(clockMs = { nowMs })

        assertEquals(
            BackPressAction.ShowExitHint("再按一次返回键退出家视"),
            handler.onBackPressed(OverlayLayer.NONE),
        )

        // 超过 2000ms（2001ms）后按返回，应重新提示而不是退出
        nowMs += 2_001L
        assertEquals(
            BackPressAction.ShowExitHint("再按一次返回键退出家视"),
            handler.onBackPressed(OverlayLayer.NONE),
        )

        // 在 2000ms 边界内（1999ms）再次按返回，退出应用
        nowMs += 1_999L
        assertEquals(BackPressAction.ExitApp, handler.onBackPressed(OverlayLayer.NONE))
    }

    @Test
    fun `调用 reset 后清空先前返回计时，避免其他操作后误退出`() {
        var nowMs = 20_000L
        val handler = BackPressHandler(clockMs = { nowMs })

        assertEquals(
            BackPressAction.ShowExitHint("再按一次返回键退出家视"),
            handler.onBackPressed(OverlayLayer.NONE),
        )

        handler.reset()
        nowMs += 500L
        assertEquals(
            BackPressAction.ShowExitHint("再按一次返回键退出家视"),
            handler.onBackPressed(OverlayLayer.NONE),
        )
    }
}
