package com.hometv.app.favorites

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 本机频道收藏存储接缝测试（票据 04 / Q44 / A09）：
 * 验证冷启动重启保留、设备本机目录隔离、添加/取消/清空及异常文件降级。
 */
class DataStoreChannelFavoritesStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `切换收藏状态持久化到本地磁盘，重建实例模拟冷启动后完整保留且保持顺序`() = runTest {
        val file = File(tempFolder.newFolder("device_a"), "channel_favorites.preferences_pb")

        // 实例 1：依次收藏 nature、sports，再取消 nature，再收藏 cctv1
        val job1 = SupervisorJob()
        val store1 = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job1)) { file },
        )
        assertTrue(store1.getFavoriteChannelIds().isEmpty())
        assertTrue(store1.toggleFavorite("nature"))
        assertTrue(store1.toggleFavorite("sports"))
        assertEquals(listOf("nature", "sports"), store1.getFavoriteChannelIds().toList())
        assertEquals(setOf("nature", "sports"), store1.favoriteChannelIds.first())

        assertFalse(store1.toggleFavorite("nature"))
        assertTrue(store1.toggleFavorite("cctv1"))
        assertEquals(listOf("sports", "cctv1"), store1.getFavoriteChannelIds().toList())
        job1.cancelAndJoin()

        // 实例 2：模拟冷启动重新打开同一本机文件
        val job2 = SupervisorJob()
        val store2 = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job2)) { file },
        )
        assertEquals(listOf("sports", "cctv1"), store2.getFavoriteChannelIds().toList())
        assertEquals(setOf("sports", "cctv1"), store2.favoriteChannelIds.first())
        job2.cancelAndJoin()
    }

    @Test
    fun `不同本机目录代表两台独立设备，收藏与清空操作互不影响`() = runTest {
        val deviceAFile = File(tempFolder.newFolder("tv_living_room"), "channel_favorites.preferences_pb")
        val deviceBFile = File(tempFolder.newFolder("tv_bedroom"), "channel_favorites.preferences_pb")

        val jobA = SupervisorJob()
        val jobB = SupervisorJob()
        val storeA = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobA)) { deviceAFile },
        )
        val storeB = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + jobB)) { deviceBFile },
        )

        storeA.setFavorite("nature", true)
        storeA.setFavorite("cctv1", true)
        storeB.setFavorite("sports", true)

        assertEquals(setOf("nature", "cctv1"), storeA.getFavoriteChannelIds())
        assertEquals(setOf("sports"), storeB.getFavoriteChannelIds())

        // 清空设备 A 收藏不影响设备 B
        storeA.clear()
        assertTrue(storeA.getFavoriteChannelIds().isEmpty())
        assertEquals(setOf("sports"), storeB.getFavoriteChannelIds())

        jobA.cancelAndJoin()
        jobB.cancelAndJoin()
    }

    @Test
    fun `忽略空白频道编号、去重幂等且支持清空收藏`() = runTest {
        val file = File(tempFolder.newFolder("favorites_edge"), "channel_favorites.preferences_pb")
        val job = SupervisorJob()
        val store = DataStoreChannelFavoritesStore(
            PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file },
        )

        assertFalse(store.toggleFavorite("   "))
        store.setFavorite("  nature  ", true)
        store.setFavorite("nature", true)
        assertEquals(listOf("nature"), store.getFavoriteChannelIds().toList())

        store.clear()
        assertTrue(store.getFavoriteChannelIds().isEmpty())
        job.cancelAndJoin()
    }

    @Test
    fun `本地持久化写入异常格式时安全降级为空集合且后续可正常写入收藏`() = runTest {
        val file = File(tempFolder.newFolder("favorites_corrupt"), "channel_favorites.preferences_pb")
        val job = SupervisorJob()
        val dataStore = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
        val store = DataStoreChannelFavoritesStore(dataStore)

        // 注入损坏 JSON 内容模拟本地存储异常
        val key = stringPreferencesKey("favorite_channel_ids_json")
        dataStore.updateData { prefs ->
            prefs.toMutablePreferences().apply { this[key] = "{invalid_json" }
        }

        // 读取降级为空集合，不抛异常阻塞直播，随后可正常收藏
        assertTrue(store.getFavoriteChannelIds().isEmpty())
        assertTrue(store.toggleFavorite("nature"))
        assertEquals(setOf("nature"), store.getFavoriteChannelIds())
        job.cancelAndJoin()
    }
}
