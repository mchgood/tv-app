package com.hometv.app.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * 与平台类解耦的解码器候选项模型，用于纯 JVM 单元测试验证过滤与回退逻辑。
 */
data class DecoderCandidate(
    val name: String,
    val softwareOnly: Boolean,
)

/**
 * 支持自动 / 硬件优先 / 软件优先模式的自定义 MediaCodecSelector（兼容 Android 6.0 / API 23+）。
 *
 * 策略：
 * - AUTO：沿用系统与 Media3 默认排序；
 * - HARDWARE：优先过滤出非软件解码器；若当前 MIME 无可用硬件解码器则安全回退原列表；
 * - SOFTWARE：优先匹配 softwareOnly / OMX.google. / c2.android. 解码器；无匹配时安全回退原列表，绝不崩溃。
 */
@OptIn(UnstableApi::class)
class DecoderMediaCodecSelector(
    private val mode: DecoderMode,
    private val delegate: MediaCodecSelector = MediaCodecSelector.DEFAULT,
) : MediaCodecSelector {

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): MutableList<MediaCodecInfo> {
        val all = try {
            delegate.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        } catch (_: Throwable) {
            return mutableListOf()
        }
        if (all.isEmpty() || mode == DecoderMode.AUTO) {
            return all.toMutableList()
        }
        val filtered = when (mode) {
            DecoderMode.AUTO -> all
            DecoderMode.HARDWARE -> all.filterNot { isSoftwareCodec(it.name, it.softwareOnly) }
            DecoderMode.SOFTWARE -> all.filter { isSoftwareCodec(it.name, it.softwareOnly) }
        }
        return if (filtered.isNotEmpty()) {
            filtered.toMutableList()
        } else {
            all.toMutableList()
        }
    }

    companion object {
        fun isSoftwareCodec(name: String, softwareOnly: Boolean): Boolean {
            if (softwareOnly) return true
            val normalized = name.trim()
            return normalized.startsWith("OMX.google.", ignoreCase = true) ||
                normalized.startsWith("c2.android.", ignoreCase = true)
        }

        fun filterCandidates(
            mode: DecoderMode,
            candidates: List<DecoderCandidate>,
        ): List<DecoderCandidate> {
            if (candidates.isEmpty() || mode == DecoderMode.AUTO) return candidates
            val filtered = when (mode) {
                DecoderMode.AUTO -> candidates
                DecoderMode.HARDWARE -> candidates.filterNot { isSoftwareCodec(it.name, it.softwareOnly) }
                DecoderMode.SOFTWARE -> candidates.filter { isSoftwareCodec(it.name, it.softwareOnly) }
            }
            return filtered.ifEmpty { candidates }
        }

        /**
         * 构建挂载自定义解码器选择策略的 DefaultRenderersFactory，始终启用解码失败回退保护。
         */
        fun createRenderersFactory(
            context: Context,
            mode: DecoderMode,
        ): DefaultRenderersFactory {
            val extensionMode = if (mode == DecoderMode.SOFTWARE) {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            } else {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            }
            return DefaultRenderersFactory(context.applicationContext)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(extensionMode)
                .setMediaCodecSelector(DecoderMediaCodecSelector(mode))
        }
    }
}
