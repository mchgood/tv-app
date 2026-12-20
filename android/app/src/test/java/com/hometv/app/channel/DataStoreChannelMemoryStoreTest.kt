package com.hometv.app.channel

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 频道记忆持久化接缝测试（DataStore Preferences 跨实例冷启动读写）。
 */
class DataStoreChannelMemoryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `保存上次直播频道后重新创建 DataStore 实例可正确恢复`() = runTest {
        val file = File(tempFolder.newFolder("memory_persist"), "channel_memory.preferences_pb")

        // 实例 1：首次无记录，保存频道 cctv1 后切换为 sports
        val job1 = SupervisorJob()
        val store1 = DataStoreChannelMemoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job1)) { file },
        )
        assertNull(store1.getLastLiveChannelId())
        store1.saveLastLiveChannelId("cctv1")
        assertEquals("cctv1", store1.getLastLiveChannelId())
        store1.saveLastLiveChannelId("sports")
        assertEquals("sports", store1.getLastLiveChannelId())
        job1.cancelAndJoin()

        // 实例 2：模拟冷启动重新读取同一磁盘文件
        val job2 = SupervisorJob()
        val store2 = DataStoreChannelMemoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job2)) { file },
        )
        assertEquals("sports", store2.getLastLiveChannelId())
        job2.cancelAndJoin()
    }

    @Test
    fun `忽略空白频道编号并支持清除频道记忆`() = runTest {
        val file = File(tempFolder.newFolder("memory_clear"), "channel_memory.preferences_pb")
        val job = SupervisorJob()
        val store = DataStoreChannelMemoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file },
        )

        store.saveLastLiveChannelId("  nature  ")
        assertEquals("nature", store.getLastLiveChannelId())

        // 空白值不覆盖已有有效记忆
        store.saveLastLiveChannelId("   ")
        assertEquals("nature", store.getLastLiveChannelId())

        store.clear()
        assertNull(store.getLastLiveChannelId())
        job.cancelAndJoin()
    }
}
