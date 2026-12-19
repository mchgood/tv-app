package com.hometv.app.search

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 本机搜索历史存储接缝测试（票据 #21 / Q44 / A11）：
 * 验证去重置顶、最大条数限制、冷启动保留、单设备清空互不影响及损坏数据降级。
 */
class SearchHistoryStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `记录搜索词支持去重置顶、忽略空白、限制条数并跨冷启动持久化保留`() = runTest {
        val file = File(tempFolder.newFolder("tv_a"), "search_history.preferences_pb")

        val job1 = SupervisorJob()
        val store1 = DataStoreSearchHistoryStore(
            dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job1)) { file },
            maxItems = 3,
        )
        assertTrue(store1.getHistory().isEmpty())

        store1.record("   ")
        store1.record("ZHZ")
        store1.record("西游记")
        store1.record("2024")
        assertEquals(listOf("2024", "西游记", "ZHZ"), store1.getHistory())

        // 重复搜索旧词：去重并置顶
        store1.record(" ZHZ ")
        assertEquals(listOf("ZHZ", "2024", "西游记"), store1.getHistory())

        // 超出上限：淘汰最旧词
        store1.record("甄嬛传")
        assertEquals(listOf("甄嬛传", "ZHZ", "2024"), store1.history.first())
        job1.cancelAndJoin()

        // 重建实例模拟冷启动
        val job2 = SupervisorJob()
        val store2 = DataStoreSearchHistoryStore(
            dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job2)) { file },
            maxItems = 3,
        )
        assertEquals(listOf("甄嬛传", "ZHZ", "2024"), store2.getHistory())
        job2.cancelAndJoin()
    }

    @Test
    fun `清空本机搜索历史仅影响当前设备，不影响其他设备的搜索历史`() = runTest {
        val fileA = File(tempFolder.newFolder("living_room_tv"), "search_history.preferences_pb")
        val fileB = File(tempFolder.newFolder("bedroom_tv"), "search_history.preferences_pb")

        val jobA = SupervisorJob()
        val jobB = SupervisorJob()
        val storeA = DataStoreSearchHistoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA)) { fileA },
        )
        val storeB = DataStoreSearchHistoryStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobB)) { fileB },
        )

        storeA.record("甄嬛传")
        storeA.record("西游记")
        storeB.record("三体")

        storeA.clear()
        assertTrue(storeA.getHistory().isEmpty())
        assertEquals(listOf("三体"), storeB.getHistory())

        jobA.cancelAndJoin()
        jobB.cancelAndJoin()
    }

    @Test
    fun `本地持久化格式损坏时安全降级为空列表且可继续记录`() = runTest {
        val file = File(tempFolder.newFolder("corrupt_history"), "search_history.preferences_pb")
        val job = SupervisorJob()
        val dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
        val store = DataStoreSearchHistoryStore(dataStore)

        val key = stringPreferencesKey("search_history_keywords_json")
        dataStore.updateData { prefs ->
            prefs.toMutablePreferences().apply { this[key] = "not-valid-json" }
        }

        assertTrue(store.getHistory().isEmpty())
        store.record("甄嬛传")
        assertEquals(listOf("甄嬛传"), store.getHistory())
        job.cancelAndJoin()
    }
}
