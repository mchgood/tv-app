package com.hometv.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 票据 25 播放选项数据模型、技术信息格式化与解码器过滤策略测试（JVM 边界）。
 */
class PlayerOptionsAndDecoderTest {

    @Test
    fun `解码模式按自动-硬件-软件循环切换且具备中文标签`() {
        assertEquals("自动", DecoderMode.AUTO.label)
        assertEquals("硬件解码", DecoderMode.HARDWARE.label)
        assertEquals("软件解码", DecoderMode.SOFTWARE.label)

        assertEquals(DecoderMode.HARDWARE, DecoderMode.AUTO.next())
        assertEquals(DecoderMode.SOFTWARE, DecoderMode.HARDWARE.next())
        assertEquals(DecoderMode.AUTO, DecoderMode.SOFTWARE.next())
        assertEquals(DecoderMode.SOFTWARE, DecoderMode.AUTO.previous())
    }

    @Test
    fun `画面比例按原始-16比9-4比3-铺满循环切换`() {
        assertEquals("原始", AspectRatioMode.ORIGINAL.label)
        assertEquals("16:9", AspectRatioMode.RATIO_16_9.label)
        assertEquals("4:3", AspectRatioMode.RATIO_4_3.label)
        assertEquals("铺满", AspectRatioMode.FILL.label)

        assertEquals(AspectRatioMode.RATIO_16_9, AspectRatioMode.ORIGINAL.next())
        assertEquals(AspectRatioMode.RATIO_4_3, AspectRatioMode.RATIO_16_9.next())
        assertEquals(AspectRatioMode.FILL, AspectRatioMode.RATIO_4_3.next())
        assertEquals(AspectRatioMode.ORIGINAL, AspectRatioMode.FILL.next())
    }

    @Test
    fun `点播倍速支持五档预设并正确格式化与循环`() {
        assertEquals(listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f), PlaybackSpeed.PRESETS)
        assertEquals("0.75x", PlaybackSpeed.format(0.75f))
        assertEquals("1.0x", PlaybackSpeed.format(1.0f))
        assertEquals("1.25x", PlaybackSpeed.format(1.25f))
        assertEquals("1.5x", PlaybackSpeed.format(1.5f))
        assertEquals("2.0x", PlaybackSpeed.format(2.0f))

        assertEquals(1.25f, PlaybackSpeed.next(1.0f))
        assertEquals(0.75f, PlaybackSpeed.next(2.0f))
        assertEquals(2.0f, PlaybackSpeed.previous(0.75f))
    }

    @Test
    fun `播放技术信息缺失时安全显示破折号，正常值清晰格式化`() {
        val empty = PlaybackMetrics()
        assertEquals("—", empty.formattedResolution())
        assertEquals("—", empty.formattedFrameRate())
        assertEquals("—", empty.formattedBitrate())

        val hd = PlaybackMetrics(
            videoWidth = 1920,
            videoHeight = 1080,
            frameRate = 25f,
            bitrateBps = 4_200_000L,
        )
        assertEquals("1920 × 1080", hd.formattedResolution())
        assertEquals("25 fps", hd.formattedFrameRate())
        assertEquals("4.2 Mbps", hd.formattedBitrate())

        val ntsc = PlaybackMetrics(
            videoWidth = 1280,
            videoHeight = 720,
            frameRate = 29.97f,
            bitrateBps = 850_000L,
        )
        assertEquals("1280 × 720", ntsc.formattedResolution())
        assertEquals("29.97 fps", ntsc.formattedFrameRate())
        assertEquals("850 Kbps", ntsc.formattedBitrate())
    }

    @Test
    fun `解码器选择策略按自动、硬件、软件过滤，无匹配时安全回退不返回空列表`() {
        val hw = DecoderCandidate(name = "OMX.amlogic.avc.decoder.awesome", softwareOnly = false)
        val googleSw = DecoderCandidate(name = "OMX.google.h264.decoder", softwareOnly = false)
        val c2Sw = DecoderCandidate(name = "c2.android.avc.decoder", softwareOnly = true)
        val flaggedSw = DecoderCandidate(name = "vendor.custom.sw.decoder", softwareOnly = true)
        val all = listOf(hw, googleSw, c2Sw, flaggedSw)

        assertTrue(DecoderMediaCodecSelector.isSoftwareCodec("OMX.google.h264.decoder", false))
        assertTrue(DecoderMediaCodecSelector.isSoftwareCodec("c2.android.avc.decoder", false))
        assertTrue(DecoderMediaCodecSelector.isSoftwareCodec("vendor.sw", true))
        assertFalse(DecoderMediaCodecSelector.isSoftwareCodec("OMX.amlogic.avc.decoder.awesome", false))

        // 自动模式保留原列表顺序
        assertEquals(all, DecoderMediaCodecSelector.filterCandidates(DecoderMode.AUTO, all))

        // 硬件模式仅保留非软件解码器
        assertEquals(listOf(hw), DecoderMediaCodecSelector.filterCandidates(DecoderMode.HARDWARE, all))

        // 软件模式匹配 softwareOnly / OMX.google. / c2.android.
        assertEquals(
            listOf(googleSw, c2Sw, flaggedSw),
            DecoderMediaCodecSelector.filterCandidates(DecoderMode.SOFTWARE, all),
        )

        // 硬件模式在仅存在软件解码器时安全回退原列表，绝不返回空
        val swOnly = listOf(googleSw, c2Sw)
        assertEquals(swOnly, DecoderMediaCodecSelector.filterCandidates(DecoderMode.HARDWARE, swOnly))

        // 软件模式在仅存在硬件解码器时安全回退原列表，绝不返回空
        val hwOnly = listOf(hw)
        assertEquals(hwOnly, DecoderMediaCodecSelector.filterCandidates(DecoderMode.SOFTWARE, hwOnly))

        // 空候选列表安全返回空
        assertEquals(emptyList<DecoderCandidate>(), DecoderMediaCodecSelector.filterCandidates(DecoderMode.HARDWARE, emptyList()))
    }
}
