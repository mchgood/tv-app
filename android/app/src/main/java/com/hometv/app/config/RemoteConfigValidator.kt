package com.hometv.app.config

import com.hometv.app.model.PlaybackPolicy
import com.hometv.app.model.RemoteConfig

/**
 * 远端配置严格校验结果。
 * 失败结果仅包含脱敏错误码与结构化中文错误原因，不包含完整播放地址或凭据。
 */
sealed interface ConfigValidationResult {
    data object Valid : ConfigValidationResult

    data class Invalid(
        val code: String,
        val message: String,
    ) : ConfigValidationResult
}

/**
 * 远端配置严格校验器（票据 05）。
 * 校验内容对齐 contracts/README.md：
 * 1. 已知 schemaVersion（当前仅支持 1）；
 * 2. 非空 channels；
 * 3. 频道 ID/名称/分组非空且频道 ID 无重复；
 * 4. 每个频道至少一条播放线路，线路 ID/URL 非空、优先级 >= 0、同频道线路 ID 无重复；
 * 5. defaultChannelId 非空且存在于 channels；
 * 6. 合法的播放超时和重试参数（> 0 且在安全范围内）。
 */
class RemoteConfigValidator {

    fun validate(config: RemoteConfig): ConfigValidationResult {
        if (config.schemaVersion != RemoteConfig.SUPPORTED_SCHEMA_VERSION) {
            return ConfigValidationResult.Invalid(
                code = "UNSUPPORTED_SCHEMA_VERSION",
                message = "不支持的远端配置版本：${config.schemaVersion}",
            )
        }

        if (config.channels.isEmpty()) {
            return ConfigValidationResult.Invalid(
                code = "EMPTY_CHANNELS",
                message = "远端配置频道表为空",
            )
        }

        val channelIds = HashSet<String>(config.channels.size)
        for (channel in config.channels) {
            if (channel.id.isBlank()) {
                return ConfigValidationResult.Invalid(
                    code = "BLANK_CHANNEL_ID",
                    message = "存在编号为空的频道",
                )
            }
            if (!channelIds.add(channel.id)) {
                return ConfigValidationResult.Invalid(
                    code = "DUPLICATE_CHANNEL_ID",
                    message = "存在重复的频道编号：${channel.id}",
                )
            }
            if (channel.name.isBlank()) {
                return ConfigValidationResult.Invalid(
                    code = "BLANK_CHANNEL_NAME",
                    message = "频道名称不能为空（频道编号：${channel.id}）",
                )
            }
            if (channel.group.isBlank()) {
                return ConfigValidationResult.Invalid(
                    code = "BLANK_CHANNEL_GROUP",
                    message = "频道分组不能为空（频道编号：${channel.id}）",
                )
            }
            if (channel.lines.isEmpty()) {
                return ConfigValidationResult.Invalid(
                    code = "EMPTY_CHANNEL_LINES",
                    message = "频道缺少有效播放线路（频道编号：${channel.id}）",
                )
            }

            val lineIds = HashSet<String>(channel.lines.size)
            for (line in channel.lines) {
                if (line.id.isBlank()) {
                    return ConfigValidationResult.Invalid(
                        code = "BLANK_LINE_ID",
                        message = "存在编号为空的播放线路（频道编号：${channel.id}）",
                    )
                }
                if (!lineIds.add(line.id)) {
                    return ConfigValidationResult.Invalid(
                        code = "DUPLICATE_LINE_ID",
                        message = "频道内存在重复的播放线路编号：${line.id}",
                    )
                }
                if (line.url.isBlank()) {
                    return ConfigValidationResult.Invalid(
                        code = "BLANK_LINE_URL",
                        message = "播放线路地址不能为空（线路编号：${line.id}）",
                    )
                }
                if (line.priority < 0) {
                    return ConfigValidationResult.Invalid(
                        code = "INVALID_LINE_PRIORITY",
                        message = "播放线路优先级非法（线路编号：${line.id}）",
                    )
                }
            }
        }

        if (config.defaultChannelId.isBlank() || config.defaultChannelId !in channelIds) {
            return ConfigValidationResult.Invalid(
                code = "INVALID_DEFAULT_CHANNEL",
                message = "默认频道不存在于频道列表中",
            )
        }

        val policy = config.playback
        val policyValid = policy.firstFrameMs > 0L &&
            policy.stallMs > 0L &&
            policy.retryMs > 0L &&
            policy.firstFrameMs in PlaybackPolicy.MIN_FIRST_FRAME_MS..PlaybackPolicy.MAX_FIRST_FRAME_MS &&
            policy.stallMs in PlaybackPolicy.MIN_STALL_MS..PlaybackPolicy.MAX_STALL_MS &&
            policy.retryMs in PlaybackPolicy.MIN_RETRY_MS..PlaybackPolicy.MAX_RETRY_MS
        if (!policyValid) {
            return ConfigValidationResult.Invalid(
                code = "INVALID_PLAYBACK_POLICY",
                message = "播放超时或重试参数超出合法范围",
            )
        }

        return ConfigValidationResult.Valid
    }
}
