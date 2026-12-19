package com.hometv.app.diagnostics

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiagnosticsConsentStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `远程故障诊断授权默认关闭，切换后持久化生效`() = runTest {
        val file = File(tempFolder.newFolder(), "diagnostics_consent.preferences_pb")

        val job1 = SupervisorJob()
        val scope1 = CoroutineScope(Dispatchers.IO + job1)
        try {
            val store1 = DataStoreDiagnosticsConsentStore(
                PreferenceDataStoreFactory.create(scope = scope1, produceFile = { file }),
            )
            assertFalse("默认必须未授权", store1.isConsentEnabled())
            assertFalse(store1.consentEnabled.first())

            store1.setConsentEnabled(true)
            assertTrue(store1.isConsentEnabled())
            assertTrue(store1.consentEnabled.first())
        } finally {
            job1.cancelAndJoin()
        }

        // 等待旧实例完全释放文件锁后重建，模拟冷启动仍保持授权状态，再关闭后持久化为关闭
        val job2 = SupervisorJob()
        val scope2 = CoroutineScope(Dispatchers.IO + job2)
        try {
            val store2 = DataStoreDiagnosticsConsentStore(
                PreferenceDataStoreFactory.create(scope = scope2, produceFile = { file }),
            )
            assertTrue("重启后应保留开启状态", store2.isConsentEnabled())

            store2.setConsentEnabled(false)
            assertFalse("关闭后应持久化为未授权", store2.isConsentEnabled())
        } finally {
            job2.cancelAndJoin()
        }
    }
}
