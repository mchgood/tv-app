package com.hometv.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 远端配置相对资源路径完整解析测试（对齐 contracts/README.md）。
 */
class RemoteConfigResolveTest {

    @Test
    fun `相对路径的 logo、line url、epg、catalog endpoint 与 update apk 均基于配置地址解析`() {
        val raw = RemoteConfig(
            schemaVersion = 1,
            revision = 3,
            defaultChannelId = "ch1",
            channels = listOf(
                Channel(
                    id = "ch1",
                    number = 1,
                    name = "自然",
                    group = "纪录",
                    logo = "logos/nature.png",
                    lines = listOf(
                        PlaybackLine(id = "l1", url = "streams/nature.m3u8", priority = 1),
                        PlaybackLine(id = "l2", url = "../backup/nature.ts", priority = 2),
                        PlaybackLine(id = "l3", url = "//cdn.demo.invalid/nature.flv", priority = 3),
                    ),
                ),
            ),
            epg = "epg/guide.xml",
            catalogs = listOf(
                CatalogSource(id = "vod1", type = "applecms", endpoint = "vod/api.json"),
                CatalogSource(id = "vod2", type = "custom", endpoint = "/shared/vod.json"),
            ),
            update = UpdateInfo(
                mode = "recommended",
                versionCode = 2,
                apk = "releases/hometv-v2.apk",
                sha256 = "placeholder",
                notes = "稳定性提升",
            ),
        )

        val resolved = raw.resolveRelativeAssets("https://demo.invalid/pub/v1/config.json")

        val ch1 = resolved.channels.single()
        assertEquals("https://demo.invalid/pub/v1/logos/nature.png", ch1.logo)
        assertEquals("https://demo.invalid/pub/v1/streams/nature.m3u8", ch1.lines[0].url)
        assertEquals("https://demo.invalid/pub/backup/nature.ts", ch1.lines[1].url)
        assertEquals("https://cdn.demo.invalid/nature.flv", ch1.lines[2].url)
        assertEquals("https://demo.invalid/pub/v1/epg/guide.xml", resolved.epg)
        assertEquals("https://demo.invalid/pub/v1/vod/api.json", resolved.catalogs[0].endpoint)
        assertEquals("https://demo.invalid/shared/vod.json", resolved.catalogs[1].endpoint)
        assertEquals("https://demo.invalid/pub/v1/releases/hometv-v2.apk", resolved.update?.apk)
    }

    @Test
    fun `绝对协议地址 http、https、rtsp、udp、rtp 与空字段保持原样不被改动`() {
        val raw = RemoteConfig(
            schemaVersion = 1,
            revision = 4,
            defaultChannelId = "ch1",
            channels = listOf(
                Channel(
                    id = "ch1",
                    number = 1,
                    name = "综合",
                    group = "央视",
                    logo = "   ",
                    lines = listOf(
                        PlaybackLine(id = "l1", url = "http://demo.invalid/live.ts", priority = 1),
                        PlaybackLine(id = "l2", url = "https://demo.invalid/live.m3u8", priority = 2),
                        PlaybackLine(id = "l3", url = "rtsp://demo.invalid:554/live", priority = 3),
                        PlaybackLine(id = "l4", url = "udp://@239.0.0.1:5000", priority = 4),
                        PlaybackLine(id = "l5", url = "rtp://239.0.0.2:5002", priority = 5),
                    ),
                ),
            ),
            epg = "https://demo.invalid/epg.xml",
            catalogs = listOf(
                CatalogSource(id = "vod1", type = "applecms", endpoint = "https://demo.invalid/vod"),
            ),
            update = UpdateInfo(
                mode = "silent",
                versionCode = 3,
                apk = "https://demo.invalid/app.apk",
            ),
        )

        val resolved = raw.resolveRelativeAssets("https://demo.invalid/pub/config.json")

        val ch1 = resolved.channels.single()
        assertNull(ch1.logo)
        assertEquals("http://demo.invalid/live.ts", ch1.lines[0].url)
        assertEquals("https://demo.invalid/live.m3u8", ch1.lines[1].url)
        assertEquals("rtsp://demo.invalid:554/live", ch1.lines[2].url)
        assertEquals("udp://@239.0.0.1:5000", ch1.lines[3].url)
        assertEquals("rtp://239.0.0.2:5002", ch1.lines[4].url)
        assertEquals("https://demo.invalid/epg.xml", resolved.epg)
        assertEquals("https://demo.invalid/vod", resolved.catalogs[0].endpoint)
        assertEquals("https://demo.invalid/app.apk", resolved.update?.apk)
    }
}
