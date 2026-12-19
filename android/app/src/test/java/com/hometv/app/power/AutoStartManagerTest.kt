package com.hometv.app.power

import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.hometv.app.HomeTvApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 开机自启管理器接缝测试（Android 6.0 / API 23）：
 * 验证开关持久化、BootCompletedReceiver 组件启停及厂商 ROM 限制兜底。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23], application = HomeTvApplication::class)
class AutoStartManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `开启与关闭开机自启时同步持久化并切换 BootCompletedReceiver 组件启用状态`() = runTest {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val prefsFile = File(tempFolder.newFolder(), "autostart_mgr.preferences_pb")
        val preferences = DataStoreAutoStartPreferences(
            PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { prefsFile }),
        )
        val manager = AutoStartManager(app, preferences)
        val receiverComponent = ComponentName(app, BootCompletedReceiver::class.java)

        // 默认关闭
        assertFalse(manager.isAutoStartEnabled())
        assertFalse(manager.autoStartEnabled.first())

        // 开启自启 → 持久化为 true 且组件启用
        val enableResult = manager.setAutoStartEnabled(true)
        assertTrue(enableResult.enabled)
        assertTrue(enableResult.receiverUpdated)
        assertFalse(enableResult.restrictedBySystem)
        assertTrue(manager.isAutoStartEnabled())
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            app.packageManager.getComponentEnabledSetting(receiverComponent),
        )

        // 关闭自启 → 持久化为 false 且组件禁用
        val disableResult = manager.setAutoStartEnabled(false)
        assertFalse(disableResult.enabled)
        assertTrue(disableResult.receiverUpdated)
        assertFalse(disableResult.restrictedBySystem)
        assertFalse(manager.isAutoStartEnabled())
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            app.packageManager.getComponentEnabledSetting(receiverComponent),
        )
    }

    @Test
    fun `厂商 ROM 禁止修改组件状态抛异常时安全兜底不崩溃，不影响偏好与手动启动`() = runTest {
        val app = ApplicationProvider.getApplicationContext<HomeTvApplication>()
        val prefsFile = File(tempFolder.newFolder(), "autostart_restricted.preferences_pb")
        val preferences = DataStoreAutoStartPreferences(
            PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { prefsFile }),
        )
        val manager = AutoStartManager(
            context = app,
            preferences = preferences,
            componentStateSetter = { _, _, _ ->
                throw SecurityException("Vendor ROM blocks setComponentEnabledSetting")
            },
        )

        val result = manager.setAutoStartEnabled(true)

        assertTrue(result.enabled)
        assertFalse(result.receiverUpdated)
        assertTrue(result.restrictedBySystem)
        assertTrue(manager.isAutoStartEnabled())
    }
}
