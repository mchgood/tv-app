package com.hometv.app.playback

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 线路历史与失败冷却存储接缝测试（验证本机持久化上次成功线路 + 内存近期失败临时降级）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LineHistoryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `InMemoryLineHistoryStore 记录上次成功线路并在冷却窗口内追踪近期失败`() = runTest {
        var nowMs = 1_000L
        val store = InMemoryLineHistoryStore(
            failureCooldownMs = 60_000L,
            clock = { nowMs },
        )

        assertNull(store.getLastSuccessLineId("cctv1"))
        assertFalse(store.isRecentlyFailed("cctv1", "l1", nowMs))

        store.recordSuccess("cctv1", "l2")
        assertEquals("l2", store.getLastSuccessLineId("cctv1"))
        assertNull(store.getLastSuccessLineId("nature"))

        // 记录失败后在冷却期内标记为近期失败
        store.recordFailure("cctv1", "l1", nowMs)
        assertTrue(store.isRecentlyFailed("cctv1", "l1", nowMs))
        assertTrue(store.isRecentlyFailed("cctv1", "l1", nowMs + 59_999L))
        // 冷却期过后自动解除降级
        assertFalse(store.isRecentlyFailed("cctv1", "l1", nowMs + 60_000L))

        // 某线路再次播放成功会立即清除其近期失败标记
        nowMs = 10_000L
        store.recordFailure("cctv1", "l2", nowMs)
        assertTrue(store.isRecentlyFailed("cctv1", "l2", nowMs))
        store.recordSuccess("cctv1", "l2")
        assertFalse(store.isRecentlyFailed("cctv1", "l2", nowMs))
    }

    @Test
    fun `DataStoreLineHistoryStore 持久化各频道上次成功线路，跨实例重建后仍可读取，但失败冷却仅驻留内存`() =
        runBlocking {
            val file = File(tempFolder.newFolder("ds"), "line_history.preferences_pb")
            val nowMs = 5_000L

            val job1 = SupervisorJob()
            val scope1 = CoroutineScope(Dispatchers.IO + job1)
            val dataStore1 = PreferenceDataStoreFactory.create(
                scope = scope1,
                produceFile = { file },
            )
            val store1 = DataStoreLineHistoryStore(
                dataStore = dataStore1,
                failureCooldownMs = 60_000L,
                clock = { nowMs },
            )

            store1.recordSuccess("cctv1", "line-backup")
            store1.recordSuccess("nature", "line-hd")
            store1.recordFailure("cctv1", "line-primary", nowMs)

            assertEquals("line-backup", store1.getLastSuccessLineId("cctv1"))
            assertEquals("line-hd", store1.getLastSuccessLineId("nature"))
            assertTrue(store1.isRecentlyFailed("cctv1", "line-primary", nowMs))

            // 模拟应用进程退出并重启：先关闭并等待旧 DataStore 作用域释放文件句柄
            job1.cancelAndJoin()

            val job2 = SupervisorJob()
            val scope2 = CoroutineScope(Dispatchers.IO + job2)
            val dataStore2 = PreferenceDataStoreFactory.create(
                scope = scope2,
                produceFile = { file },
            )
            val store2 = DataStoreLineHistoryStore(
                dataStore = dataStore2,
                failureCooldownMs = 60_000L,
                clock = { nowMs },
            )

            assertEquals("line-backup", store2.getLastSuccessLineId("cctv1"))
            assertEquals("line-hd", store2.getLastSuccessLineId("nature"))
            // 近期失败冷却仅存在于内存，重启后不永久降级
            assertFalse(store2.isRecentlyFailed("cctv1", "line-primary", nowMs))
            job2.cancelAndJoin()
        }
}
