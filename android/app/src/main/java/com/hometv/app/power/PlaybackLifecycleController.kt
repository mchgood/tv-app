package com.hometv.app.power

import android.content.Context
import android.os.Build

/**
 * 直播播放电源与前后台生命周期控制器：
 * 统一协调 Activity onStart/onStop 与系统 ACTION_SCREEN_OFF/ACTION_SCREEN_ON，
 * 通过幂等状态机确保：
 * 1. 休眠或进入后台时立即停播并释放音频输出，无后台声音；
 * 2. 唤醒或从后台返回前台时自动重连当前直播频道，且绝不触发重复播放会话（无双重声音）；
 * 3. 在后台熄屏又亮屏但未回到前台时，不会偷偷恢复播放。
 */
class PlaybackLifecycleController(
    private val onSuspendPlayback: () -> Unit,
    private val onResumePlayback: () -> Unit,
    initialScreenOn: Boolean = true,
) {
    private var isHostStarted: Boolean = false
    private var isScreenOn: Boolean = initialScreenOn
    private var isRegistered: Boolean = false

    var isPlaybackSuspended: Boolean = false
        private set

    private val screenStateReceiver = ScreenStateReceiver(
        onScreenOff = { onScreenOff() },
        onScreenOn = { onScreenOn() },
    )

    fun register(context: Context) {
        if (isRegistered) return
        val appContext = context.applicationContext
        val filter = ScreenStateReceiver.createIntentFilter()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(
                screenStateReceiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED,
            )
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(screenStateReceiver, filter)
        }
        isRegistered = true
    }

    fun unregister(context: Context) {
        if (!isRegistered) return
        val appContext = context.applicationContext
        try {
            appContext.unregisterReceiver(screenStateReceiver)
        } catch (_: IllegalArgumentException) {
            // 接收器已被系统清理时安全忽略
        }
        isRegistered = false
    }

    fun onHostStart() {
        isHostStarted = true
        resumeIfReady()
    }

    fun onHostStop() {
        isHostStarted = false
        suspendIfNeeded()
    }

    fun onScreenOff() {
        isScreenOn = false
        suspendIfNeeded()
    }

    fun onScreenOn() {
        isScreenOn = true
        resumeIfReady()
    }

    private fun suspendIfNeeded() {
        if (isPlaybackSuspended) return
        isPlaybackSuspended = true
        onSuspendPlayback()
    }

    private fun resumeIfReady() {
        if (!isHostStarted || !isScreenOn || !isPlaybackSuspended) return
        isPlaybackSuspended = false
        onResumePlayback()
    }
}
