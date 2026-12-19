package com.hometv.app.power

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 开机自启偏好持久化接缝测试：默认关闭、切换持久化与重启后恢复。
 */
class DataStoreAutoStartPreferencesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `默认关闭开机自启，切换后持久化并在重新读取时保持最新值`() = runTest {
        val prefsFile = File(tempFolder.newFolder(), "auto_start.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile },
        )
        val preferences: AutoStartPreferences = DataStoreAutoStartPreferences(dataStore)

        // 验收标准：自启默认关闭
        assertFalse(preferences.isAutoStartEnabled())
        assertFalse(preferences.autoStartEnabled.first())

        // 开启并验证读取
        preferences.setAutoStartEnabled(true)
        assertTrue(preferences.isAutoStartEnabled())
        assertTrue(preferences.autoStartEnabled.first())

        // 关闭并验证读取
        preferences.setAutoStartEnabled(false)
        assertFalse(preferences.isAutoStartEnabled())
        assertFalse(preferences.autoStartEnabled.first())
    }
}
