package com.hometv.app.config

import com.hometv.app.model.RemoteConfig
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * 持久化到本机的有效远端配置记录，包含配置体、ETag 与更新时间。
 */
@Serializable
data class CachedConfigRecord(
    val config: RemoteConfig,
    val etag: String? = null,
    val updatedAtMs: Long,
)

/**
 * 双版本缓存快照：当前有效版本 + 上一有效版本。
 */
data class ConfigCacheSnapshot(
    val current: CachedConfigRecord?,
    val previous: CachedConfigRecord?,
)

/**
 * 双版本远端配置缓存存储边界（票据 05）。
 */
interface ConfigCacheStore {
    suspend fun readSnapshot(): ConfigCacheSnapshot

    suspend fun saveNewCurrent(record: CachedConfigRecord)

    suspend fun rollbackToPrevious(): CachedConfigRecord?

    suspend fun clear()
}

/**
 * 基于本地文件的双版本原子配置存储：
 * - 持久化 current（当前有效版本）与 previous（上一有效版本）；
 * - 写入采用“临时文件 + fd.sync() + 原子重命名替换”，防止电视突然断电导致配置损坏；
 * - 兼容 Android 6.0 (API 23)，不依赖 API 26+ 的 java.nio.file API。
 */
class FileConfigCacheStore(
    private val cacheDir: File,
    private val json: Json = OkHttpRemoteConfigFetcher.DefaultConfigJson,
    private val validator: RemoteConfigValidator = RemoteConfigValidator(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ConfigCacheStore {

    private val fileMutex = Mutex()
    private val currentFile: File get() = File(cacheDir, CURRENT_FILE_NAME)
    private val previousFile: File get() = File(cacheDir, PREVIOUS_FILE_NAME)

    override suspend fun readSnapshot(): ConfigCacheSnapshot = fileMutex.withLock {
        withContext(ioDispatcher) {
            ConfigCacheSnapshot(
                current = readValidatedRecord(currentFile),
                previous = readValidatedRecord(previousFile),
            )
        }
    }

    override suspend fun saveNewCurrent(record: CachedConfigRecord) {
        require(validator.validate(record.config) is ConfigValidationResult.Valid) {
            "拒绝写入未通过校验的远端配置"
        }
        fileMutex.withLock {
            withContext(ioDispatcher) {
                val existingCurrent = readValidatedRecord(currentFile)
                // 仅当新配置内容与当前有效配置确实不同时，才轮转原 current 为 previous，避免重复刷新冲掉上一有效版本
                if (existingCurrent != null && existingCurrent.config != record.config) {
                    writeRecordAtomically(previousFile, existingCurrent)
                }
                writeRecordAtomically(currentFile, record)
            }
        }
    }

    override suspend fun rollbackToPrevious(): CachedConfigRecord? = fileMutex.withLock {
        withContext(ioDispatcher) {
            val fallback = readValidatedRecord(previousFile) ?: return@withContext null
            writeRecordAtomically(currentFile, fallback)
            if (previousFile.exists()) {
                previousFile.delete()
            }
            fallback
        }
    }

    override suspend fun clear() {
        fileMutex.withLock {
            withContext(ioDispatcher) {
                if (currentFile.exists()) currentFile.delete()
                if (previousFile.exists()) previousFile.delete()
                cacheDir.listFiles()
                    ?.filter { it.name.contains(".tmp.") }
                    ?.forEach { it.delete() }
            }
        }
    }

    private fun readValidatedRecord(file: File): CachedConfigRecord? {
        if (!file.exists() || !file.isFile) return null
        val content = try {
            file.readText(Charsets.UTF_8)
        } catch (_: IOException) {
            return null
        }
        if (content.isBlank()) return null

        val record = try {
            json.decodeFromString(CachedConfigRecord.serializer(), content)
        } catch (_: SerializationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        }

        return when (validator.validate(record.config)) {
            ConfigValidationResult.Valid -> record
            is ConfigValidationResult.Invalid -> null
        }
    }

    private fun writeRecordAtomically(target: File, record: CachedConfigRecord) {
        if (!cacheDir.exists() && !cacheDir.mkdirs() && !cacheDir.exists()) {
            throw IOException("无法创建配置缓存目录")
        }
        val payload = json.encodeToString(CachedConfigRecord.serializer(), record)
            .toByteArray(Charsets.UTF_8)
        val tempFile = File(cacheDir, "${target.name}.tmp.${System.nanoTime()}")
        var renamed = false
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(payload)
                fos.flush()
                fos.fd.sync()
            }
            renamed = tempFile.renameTo(target)
            if (!renamed) {
                // 个别文件系统在目标已存在时 renameTo 可能失败，先删除旧目标再尝试替换
                if (target.exists() && target.delete()) {
                    renamed = tempFile.renameTo(target)
                }
            }
            if (!renamed) {
                throw IOException("无法原子替换配置缓存文件：${target.name}")
            }
        } finally {
            if (!renamed && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    companion object {
        const val CURRENT_FILE_NAME = "config_current.json"
        const val PREVIOUS_FILE_NAME = "config_previous.json"
    }
}
