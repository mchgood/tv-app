package com.hometv.app.config

import com.hometv.app.model.Channel
import com.hometv.app.model.PlaybackLine
import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.model.RemoteConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 远端配置严格校验器行为测试（票据 05）。
 */
class RemoteConfigValidatorTest {

    private val validator = RemoteConfigValidator()

    @Test
    fun `合法远端配置应通过校验`() {
        val result = validator.validate(validConfig())
        assertEquals(ConfigValidationResult.Valid, result)
    }

    @Test
    fun `未知 schemaVersion 应校验失败并返回中文错误原因`() {
        val result = validator.validate(validConfig(schemaVersion = 2))
        assertInvalid(result, expectedCode = "UNSUPPORTED_SCHEMA_VERSION")
    }

    @Test
    fun `空频道表应校验失败并返回中文错误原因`() {
        val result = validator.validate(validConfig(channels = emptyList()))
        assertInvalid(result, expectedCode = "EMPTY_CHANNELS")
    }

    @Test
    fun `频道编号为空或重复时应校验失败`() {
        val blankIdChannel = sampleChannel(id = "   ")
        assertInvalid(
            validator.validate(validConfig(channels = listOf(blankIdChannel), defaultChannelId = "   ")),
            expectedCode = "BLANK_CHANNEL_ID",
        )

        val duplicated = listOf(
            sampleChannel(id = "cctv1", name = "综合一"),
            sampleChannel(id = "cctv1", name = "综合二"),
        )
        assertInvalid(
            validator.validate(validConfig(channels = duplicated, defaultChannelId = "cctv1")),
            expectedCode = "DUPLICATE_CHANNEL_ID",
        )
    }

    @Test
    fun `频道名称或分组为空时应校验失败`() {
        val blankName = listOf(sampleChannel(id = "cctv1", name = ""))
        assertInvalid(
            validator.validate(validConfig(channels = blankName, defaultChannelId = "cctv1")),
            expectedCode = "BLANK_CHANNEL_NAME",
        )

        val blankGroup = listOf(sampleChannel(id = "cctv1", group = "  "))
        assertInvalid(
            validator.validate(validConfig(channels = blankGroup, defaultChannelId = "cctv1")),
            expectedCode = "BLANK_CHANNEL_GROUP",
        )
    }

    @Test
    fun `频道缺少播放线路或线路字段非法与重复时应校验失败且不泄露播放地址`() {
        val noLines = listOf(sampleChannel(id = "cctv1", lines = emptyList()))
        assertInvalid(
            validator.validate(validConfig(channels = noLines, defaultChannelId = "cctv1")),
            expectedCode = "EMPTY_CHANNEL_LINES",
        )

        val blankLineId = listOf(
            sampleChannel(
                id = "cctv1",
                lines = listOf(PlaybackLine(id = "", url = "https://demo.invalid/secret-token-a.m3u8", priority = 1)),
            ),
        )
        val blankIdResult = validator.validate(validConfig(channels = blankLineId, defaultChannelId = "cctv1"))
        assertInvalid(blankIdResult, expectedCode = "BLANK_LINE_ID")
        assertFalse((blankIdResult as ConfigValidationResult.Invalid).message.contains("secret-token"))

        val duplicateLineId = listOf(
            sampleChannel(
                id = "cctv1",
                lines = listOf(
                    PlaybackLine(id = "l1", url = "https://demo.invalid/a.m3u8", priority = 1),
                    PlaybackLine(id = "l1", url = "https://demo.invalid/b.m3u8", priority = 2),
                ),
            ),
        )
        assertInvalid(
            validator.validate(validConfig(channels = duplicateLineId, defaultChannelId = "cctv1")),
            expectedCode = "DUPLICATE_LINE_ID",
        )

        val blankUrl = listOf(
            sampleChannel(
                id = "cctv1",
                lines = listOf(PlaybackLine(id = "l1", url = "   ", priority = 1)),
            ),
        )
        assertInvalid(
            validator.validate(validConfig(channels = blankUrl, defaultChannelId = "cctv1")),
            expectedCode = "BLANK_LINE_URL",
        )

        val negativePriority = listOf(
            sampleChannel(
                id = "cctv1",
                lines = listOf(PlaybackLine(id = "l1", url = "https://demo.invalid/a.m3u8", priority = -1)),
            ),
        )
        assertInvalid(
            validator.validate(validConfig(channels = negativePriority, defaultChannelId = "cctv1")),
            expectedCode = "INVALID_LINE_PRIORITY",
        )
    }

    @Test
    fun `默认频道为空或不在频道列表中时应校验失败`() {
        assertInvalid(
            validator.validate(validConfig(defaultChannelId = "")),
            expectedCode = "INVALID_DEFAULT_CHANNEL",
        )
        assertInvalid(
            validator.validate(validConfig(defaultChannelId = "not-exists")),
            expectedCode = "INVALID_DEFAULT_CHANNEL",
        )
    }

    @Test
    fun `播放超时和重试参数小于等于零或超出合理范围时应校验失败`() {
        val invalidPolicies = listOf(
            PlaybackPolicy(firstFrameMs = 0L, stallMs = 8_000L, retryMs = 30_000L),
            PlaybackPolicy(firstFrameMs = -100L, stallMs = 8_000L, retryMs = 30_000L),
            PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 0L, retryMs = 30_000L),
            PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 0L),
            PlaybackPolicy(firstFrameMs = 500L, stallMs = 8_000L, retryMs = 30_000L),
            PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 120_000L, retryMs = 30_000L),
            PlaybackPolicy(firstFrameMs = 5_000L, stallMs = 8_000L, retryMs = 1_000L),
        )
        for (policy in invalidPolicies) {
            assertInvalid(
                validator.validate(validConfig(playback = policy)),
                expectedCode = "INVALID_PLAYBACK_POLICY",
            )
        }
    }

    private fun assertInvalid(result: ConfigValidationResult, expectedCode: String) {
        assertTrue("期望校验失败，实际：$result", result is ConfigValidationResult.Invalid)
        val invalid = result as ConfigValidationResult.Invalid
        assertEquals(expectedCode, invalid.code)
        assertTrue("中文错误原因不应为空", invalid.message.isNotBlank())
        assertTrue("错误原因应包含中文字符：${invalid.message}", invalid.message.any { it.code in 0x4E00..0x9FFF })
    }

    private fun validConfig(
        schemaVersion: Int = RemoteConfig.SUPPORTED_SCHEMA_VERSION,
        defaultChannelId: String = "cctv1",
        channels: List<Channel> = listOf(sampleChannel(id = "cctv1")),
        playback: PlaybackPolicy = PlaybackPolicy(),
    ): RemoteConfig = RemoteConfig(
        schemaVersion = schemaVersion,
        revision = 1,
        defaultChannelId = defaultChannelId,
        channels = channels,
        playback = playback,
    )

    private fun sampleChannel(
        id: String,
        name: String = "综合频道",
        group: String = "央视",
        lines: List<PlaybackLine> = listOf(
            PlaybackLine(id = "l1", url = "https://demo.invalid/cctv1.m3u8", priority = 1),
        ),
    ): Channel = Channel(
        id = id,
        number = 1,
        name = name,
        group = group,
        lines = lines,
    )
}
