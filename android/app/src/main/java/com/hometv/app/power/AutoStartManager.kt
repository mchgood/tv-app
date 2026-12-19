package com.hometv.app.power

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.flow.Flow

/**
 * 开机自启开关更新结果。
 *
 * @property enabled 当前期望的开机自启开关状态（已持久化）。
 * @property receiverUpdated 系统 PackageManager 是否成功更新了 BootCompletedReceiver 启用状态。
 * @property restrictedBySystem 是否受厂商系统/ROM 限制导致组件启用状态修改失败（不影响手动打开应用）。
 */
data class AutoStartUpdateResult(
    val enabled: Boolean,
    val receiverUpdated: Boolean,
    val restrictedBySystem: Boolean,
)

/**
 * 开机自启管理器：
 * 负责持久化设备级“开机自启”开关，并同步启用/禁用 BootCompletedReceiver。
 * 遇到部分电视厂商 ROM 限制或异常时安全兜底，不影响正常直播与手动启动。
 */
class AutoStartManager(
    context: Context,
    private val preferences: AutoStartPreferences,
    private val componentStateSetter: (ComponentName, Int, Int) -> Unit = { component, newState, flags ->
        context.applicationContext.packageManager.setComponentEnabledSetting(component, newState, flags)
    },
) {
    private val appContext: Context = context.applicationContext
    private val bootReceiverComponent: ComponentName =
        ComponentName(appContext, BootCompletedReceiver::class.java)

    val autoStartEnabled: Flow<Boolean> = preferences.autoStartEnabled

    suspend fun isAutoStartEnabled(): Boolean = preferences.isAutoStartEnabled()

    suspend fun setAutoStartEnabled(enabled: Boolean): AutoStartUpdateResult {
        preferences.setAutoStartEnabled(enabled)
        val newState = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        val receiverUpdated = try {
            componentStateSetter(
                bootReceiverComponent,
                newState,
                PackageManager.DONT_KILL_APP,
            )
            true
        } catch (_: Throwable) {
            // 部分电视厂商系统限制应用动态修改自启接收器组件，安全降级，不影响手动启动
            false
        }
        return AutoStartUpdateResult(
            enabled = enabled,
            receiverUpdated = receiverUpdated,
            restrictedBySystem = !receiverUpdated,
        )
    }

    suspend fun toggleAutoStart(): AutoStartUpdateResult {
        val next = !isAutoStartEnabled()
        return setAutoStartEnabled(next)
    }
}
