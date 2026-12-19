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
        assertEquals(2, result.config.revision)
        assertEquals("测试频道375", result.config.findDefaultChannel()?.name)
    }
}
