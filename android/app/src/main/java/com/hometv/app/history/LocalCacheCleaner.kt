package com.hometv.app.history

import android.content.Context
import coil.Coil
import java.io.File

/**
 * 本机临时缓存清理器：
 * 仅清理图片/网络临时缓存目录及内存图片缓存，绝不删除已生效的直播远端配置、本机收藏或观看历史。
 */
object LocalCacheCleaner {

    fun clearAppCache(context: Context): Long {
        runCatching {
            Coil.imageLoader(context).memoryCache?.clear()
        }
        return clearDirectoryContents(context.cacheDir)
    }

    fun clearDirectoryContents(directory: File?): Long {
        if (directory == null || !directory.exists() || !directory.isDirectory) return 0L
        var clearedBytes = 0L
        directory.listFiles()?.forEach { child ->
            clearedBytes += deleteRecursivelyAndCount(child)
        }
        return clearedBytes
    }

    private fun deleteRecursivelyAndCount(target: File): Long {
        var bytes = 0L
        if (target.isDirectory) {
            target.listFiles()?.forEach { child ->
                bytes += deleteRecursivelyAndCount(child)
            }
        } else if (target.isFile) {
            bytes += target.length().coerceAtLeast(0L)
        }
        runCatching { target.delete() }
        return bytes
    }
}
