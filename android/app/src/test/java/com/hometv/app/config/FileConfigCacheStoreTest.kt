package com.hometv.app.config

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.RemoteConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 双版本原子配置缓存存储行为测试（票据 05）。
 */
class FileConfigCacheStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `空缓存目录读取返回空的当前和上一版本`() = runTest {
        val store = FileConfigCacheStore(tempFolder.newFolder("empty-cache"))

        val snapshot = store.readSnapshot()
        assertNull(snapshot.current)
        assertNull(snapshot.previous)
    }

    @Test
    fun `保存新版本后原有效配置自动转入 previous，且无残留临时文件并跨实例持久化`() = runTest {
        val dir = tempFolder.newFolder("dual-version-cache")
        val store1 = FileConfigCacheStore(dir)

        val v1 = CachedConfigRecord(
            config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
            etag = "\"v1\"",
            updatedAtMs = 1_000L,
        )
        store1.saveNewCurrent(v1)

        val afterV1 = store1.readSnapshot()
        assertEquals(v1, afterV1.current)
        assertNull(afterV1.previous)

        val v2 = CachedConfigRecord(
            config = sampleConfig(revision = 2, defaultChannelId = "nature"),
            etag = "\"v2\"",
            updatedAtMs = 2_000L,
        )
        store1.saveNewCurrent(v2)

        // 使用全新实例重新从磁盘读取，验证真正落盘
        val store2 = FileConfigCacheStore(dir)
        val afterV2 = store2.readSnapshot()
        assertEquals(v2, afterV2.current)
        assertEquals(v1, afterV2.previous)

        val lingeringTemps = dir.listFiles().orEmpty().filter { it.name.contains(".tmp") }
        assertTrue("原子替换后不应残留临时文件：$lingeringTemps", lingeringTemps.isEmpty())
    }

    @Test
    fun `重复保存内容完全相同的配置仅更新元数据，不覆盖已保存的上一有效版本`() = runTest {
        val dir = tempFolder.newFolder("same-config-cache")
        val store = FileConfigCacheStore(dir)

        val v1 = CachedConfigRecord(
            config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
            etag = "\"v1\"",
            updatedAtMs = 1_000L,
        )
        val v2 = CachedConfigRecord(
            config = sampleConfig(revision = 2, defaultChannelId = "nature"),
            etag = "\"v2\"",
            updatedAtMs = 2_000L,
        )
        val v2RefreshedMeta = v2.copy(etag = "\"v2-b\"", updatedAtMs = 3_000L)

        store.saveNewCurrent(v1)
        store.saveNewCurrent(v2)
        store.saveNewCurrent(v2RefreshedMeta)

        val snapshot = store.readSnapshot()
        assertEquals(v2RefreshedMeta, snapshot.current)
        assertEquals(v1, snapshot.previous)
    }

    @Test
    fun `回退到上一有效版本后原子替换 current 并清空 previous，无可回退版本时返回 null`() = runTest {
        val dir = tempFolder.newFolder("rollback-cache")
        val store = FileConfigCacheStore(dir)

        val v1 = CachedConfigRecord(
            config = sampleConfig(revision = 10, defaultChannelId = "cctv1"),
            etag = "\"v10\"",
            updatedAtMs = 10_000L,
        )
        val v2 = CachedConfigRecord(
            config = sampleConfig(revision = 11, defaultChannelId = "nature"),
            etag = "\"v11\"",
            updatedAtMs = 20_000L,
        )
        store.saveNewCurrent(v1)
        store.saveNewCurrent(v2)

        val rolledBack = store.rollbackToPrevious()
        assertEquals(v1, rolledBack)

        val snapshot = FileConfigCacheStore(dir).readSnapshot()
        assertEquals(v1, snapshot.current)
        assertNull(snapshot.previous)

        // 再次回退应返回 null 且不破坏当前有效配置
        val secondRollback = store.rollbackToPrevious()
        assertNull(secondRollback)
        assertEquals(v1, store.readSnapshot().current)
    }

    @Test
    fun `current 文件断电损坏或内容不合规时安全忽略不崩溃，仍保留有效的 previous`() = runTest {
        val dir = tempFolder.newFolder("corrupted-cache")
        val store = FileConfigCacheStore(dir)

        val v1 = CachedConfigRecord(
            config = sampleConfig(revision = 1, defaultChannelId = "cctv1"),
            etag = "\"v1\"",
            updatedAtMs = 1_000L,
        )
        val v2 = CachedConfigRecord(
            config = sampleConfig(revision = 2, defaultChannelId = "nature"),
            etag = "\"v2\"",
            updatedAtMs = 2_000L,
        )
        store.saveNewCurrent(v1)
        store.saveNewCurrent(v2)

        // 模拟断电导致 current 文件截断损坏
        File(dir, FileConfigCacheStore.CURRENT_FILE_NAME).writeText("{ broken json")

        val snapshot = FileConfigCacheStore(dir).readSnapshot()
        assertNull("损坏的 current 应被安全忽略", snapshot.current)
        assertNotNull("有效的 previous 应仍可读取", snapshot.previous)
        assertEquals(v1, snapshot.previous)
    }

    private fun sampleConfig(revision: Int, defaultChannelId: String): RemoteConfig = RemoteConfig(
        schemaVersion = 1,
        revision = revision,
        defaultChannelId = defaultChannelId,
        channels = listOf(
            Channel(
                id = "cctv1",
                number = 1,
                name = "综合频道",
                group = "央视",
                lines = listOf(PlaybackLine(id = "l1", url = "https://demo.invalid/cctv1.m3u8", priority = 1)),
            ),
            Channel(
                id = "nature",
                number = 2,
                name = "自然频道",
                group = "纪录",
                lines = listOf(PlaybackLine(id = "l2", url = "https://demo.invalid/nature.m3u8", priority = 1)),
            ),
        ),
    )
}
