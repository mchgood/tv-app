package com.hometv.app.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.hometv.app.HomeTvApplication
import com.hometv.app.ui.MainActivity
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * 开机广播接收器：
 * 在 AndroidManifest 中默认 android:enabled="false"，仅当家人在本机设置中显式开启“开机自动启动”后启用。
 * 收到开机完成广播时二次核对持久化开关，仅在开启状态下以 FLAG_ACTIVITY_NEW_TASK 启动 MainActivity 进入直播。
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != ACTION_LOCKED_BOOT_COMPLETED) {
            return
        }

        val enabled = isAutoStartEnabled(context)
        if (!enabled) return

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
            putExtra(EXTRA_LAUNCHED_FROM_BOOT, true)
        }
        try {
            context.startActivity(launchIntent)
        } catch (_: Throwable) {
            // 部分电视厂商系统限制后台直接拉起界面，安全吞掉异常避免开机崩溃，用户仍可从桌面手动打开
        }
    }

    private fun isAutoStartEnabled(context: Context): Boolean {
        val app = context.applicationContext as? HomeTvApplication
        val manager = app?.appContainer?.autoStartManager
            ?: AutoStartManager(
                context = context.applicationContext,
                preferences = DataStoreAutoStartPreferences.create(context.applicationContext),
            )
        return try {
            runBlocking {
                withTimeout(BOOT_PREFS_TIMEOUT_MS) {
                    manager.isAutoStartEnabled()
                }
            }
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        private const val BOOT_PREFS_TIMEOUT_MS: Long = 2_000L
        /**
         * 兼容 minSdk 23（Android 6.0），使用字面量声明 Android 7.0+ 的 LOCKED_BOOT_COMPLETED 广播名。
         */
        const val ACTION_LOCKED_BOOT_COMPLETED: String = "android.intent.action.LOCKED_BOOT_COMPLETED"
        const val EXTRA_LAUNCHED_FROM_BOOT: String = "com.hometv.app.EXTRA_LAUNCHED_FROM_BOOT"
    }
}
