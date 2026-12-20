package com.hometv.app.config

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 仅联调独立 Compose 测试环境，先运行管理后台冒烟测试，再停管理 API。 */
class PublishedConfigTest {
    @Test
    fun `管理服务停止时仍能从静态站取得新默认频道`() {
        val port = System.getenv("HOMETV_SMOKE_PORT")?.toIntOrNull()
        assumeTrue(port != null)
        val result = runBlocking {
            OkHttpRemoteConfigFetcher(OkHttpClient()).fetch("http://127.0.0.1:$port/config.json")
        }
        require(result is FetchResult.Success)
        assertEquals(4, result.config.revision)
        assertEquals("电影库375", result.config.catalogs.single().name)
        assertEquals("cms", result.config.catalogs.single().type)
        assertEquals(4500L, result.config.playback.firstFrameMs)
        val channel = requireNotNull(result.config.findDefaultChannel())
        val guide = result.config.guide as kotlinx.serialization.json.JsonArray
        assertEquals(2, guide.size)
        val rows = kotlinx.serialization.json.Json.decodeFromJsonElement(
            kotlinx.serialization.builtins.ListSerializer(com.hometv.app.model.Programme.serializer()), guide,
        )
        val row = rows.single { it.channelId == channel.id }
        assertEquals("早间新闻", result.config.schedule.info(channel.id, row.start)?.currentProgram)
        assertEquals(true, row.canReplay(row.end))
        assertEquals("纪录", channel.group)
        assertEquals(listOf(1, 2), channel.lines.map { it.priority })
        assertEquals("测试频道375", result.config.findDefaultChannel()?.name)
    }
}
