package com.hometv.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.UdpDataSource
import com.hometv.app.source.StreamProtocolDetector
import java.io.IOException

/**
 * RTP 数据包荷载范围定位结果。
 */
data class RtpPayloadRange(
    val offset: Int,
    val length: Int,
)

/**
 * RFC 3550 RTP 固定头解析工具：剥离 12 字节固定头、CSRC 列表、可选扩展头与填充字节，提取纯 MPEG-TS 荷载。
 */
object RtpPacketUnpacker {
    private const val MIN_RTP_HEADER_BYTES = 12
    private const val RTP_VERSION = 2

    fun locatePayload(packet: ByteArray, length: Int): RtpPayloadRange {
        val validLength = minOf(length, packet.size)
        if (validLength < MIN_RTP_HEADER_BYTES) {
            return RtpPayloadRange(0, 0)
        }

        val firstByte = packet[0].toInt() and 0xFF
        val version = (firstByte ushr 6) and 0x03
        if (version != RTP_VERSION) {
            return RtpPayloadRange(0, 0)
        }

        val hasPadding = (firstByte and 0x20) != 0
        val hasExtension = (firstByte and 0x10) != 0
        val csrcCount = firstByte and 0x0F

        var offset = MIN_RTP_HEADER_BYTES + csrcCount * 4
        if (offset > validLength) {
            return RtpPayloadRange(0, 0)
        }

        if (hasExtension) {
            if (offset + 4 > validLength) {
                return RtpPayloadRange(0, 0)
            }
            val extensionWords =
                ((packet[offset + 2].toInt() and 0xFF) shl 8) or (packet[offset + 3].toInt() and 0xFF)
            offset += 4 + extensionWords * 4
            if (offset > validLength) {
                return RtpPayloadRange(0, 0)
            }
        }

        var end = validLength
        if (hasPadding) {
            val paddingLength = packet[validLength - 1].toInt() and 0xFF
            if (paddingLength <= 0 || paddingLength > end - offset) {
                return RtpPayloadRange(0, 0)
            }
            end -= paddingLength
        }

        val payloadLength = end - offset
        return if (payloadLength > 0) {
            RtpPayloadRange(offset, payloadLength)
        } else {
            RtpPayloadRange(0, 0)
        }
    }
}

/**
 * RTP-over-UDP 组播数据源：
 * 复用 Media3 [UdpDataSource] 接收组播/单播 UDP 数据报，自动剥离 RFC 3550 RTP 头部输出 MPEG-TS 字节流；
 * 当网络或设备限制无法打开组播套接字时，抛出脱敏异常（不暴露组播地址或端口）。
 */
@OptIn(UnstableApi::class)
class RtpMulticastDataSource(
    private val maxPacketSize: Int = UdpDataSource.DEFAULT_MAX_PACKET_SIZE,
    private val socketTimeoutMillis: Int = UdpDataSource.DEFAULT_SOCKET_TIMEOUT_MILLIS,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val maxPacketSize: Int = UdpDataSource.DEFAULT_MAX_PACKET_SIZE,
        private val socketTimeoutMillis: Int = UdpDataSource.DEFAULT_SOCKET_TIMEOUT_MILLIS,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            RtpMulticastDataSource(maxPacketSize, socketTimeoutMillis)
    }

    private val delegate = UdpDataSource(maxPacketSize, socketTimeoutMillis)
    private val packetBuffer = ByteArray(maxPacketSize)
    private var currentUri: Uri? = null
    private var payloadOffset: Int = 0
    private var payloadRemaining: Int = 0
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        val normalized = StreamProtocolDetector.normalizeMulticastUrl(dataSpec.uri.toString())
        val udpUri = if (normalized.startsWith("rtp://", ignoreCase = true)) {
            Uri.parse("udp://" + normalized.substring("rtp://".length))
        } else {
            Uri.parse(normalized)
        }
        val udpSpec = dataSpec.buildUpon().setUri(udpUri).build()
        transferInitializing(dataSpec)
        try {
            delegate.open(udpSpec)
        } catch (ex: Throwable) {
            throw UdpDataSource.UdpDataSourceException(
                IOException("RTP 组播接收受限或网络不可用（需在支持 IGMP 组播的家庭内网运行）", ex),
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            )
        }
        opened = true
        payloadOffset = 0
        payloadRemaining = 0
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0

        var attempts = 0
        while (payloadRemaining <= 0) {
            if (attempts++ >= MAX_INVALID_PACKETS_SKIP) {
                return C.RESULT_END_OF_INPUT
            }
            val received = delegate.read(packetBuffer, 0, packetBuffer.size)
            if (received == C.RESULT_END_OF_INPUT) {
                return C.RESULT_END_OF_INPUT
            }
            if (received <= 0) {
                continue
            }
            val range = RtpPacketUnpacker.locatePayload(packetBuffer, received)
            if (range.length > 0) {
                payloadOffset = range.offset
                payloadRemaining = range.length
            }
        }

        val toCopy = minOf(payloadRemaining, length)
        System.arraycopy(packetBuffer, payloadOffset, buffer, offset, toCopy)
        payloadOffset += toCopy
        payloadRemaining -= toCopy
        bytesTransferred(toCopy)
        return toCopy
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        payloadOffset = 0
        payloadRemaining = 0
        try {
            delegate.close()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    companion object {
        private const val MAX_INVALID_PACKETS_SKIP = 16
    }
}

/**
 * UDP 组播安全包装数据源：规范化 `udp://@` 写法并在网络/设备受限时映射为脱敏异常（不暴露组播地址）。
 */
@OptIn(UnstableApi::class)
class SafeUdpMulticastDataSource(
    private val maxPacketSize: Int = UdpDataSource.DEFAULT_MAX_PACKET_SIZE,
    private val socketTimeoutMillis: Int = UdpDataSource.DEFAULT_SOCKET_TIMEOUT_MILLIS,
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val maxPacketSize: Int = UdpDataSource.DEFAULT_MAX_PACKET_SIZE,
        private val socketTimeoutMillis: Int = UdpDataSource.DEFAULT_SOCKET_TIMEOUT_MILLIS,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            SafeUdpMulticastDataSource(maxPacketSize, socketTimeoutMillis)
    }

    private val delegate = UdpDataSource(maxPacketSize, socketTimeoutMillis)
    private var currentUri: Uri? = null
    private var opened: Boolean = false

    override fun open(dataSpec: DataSpec): Long {
        currentUri = dataSpec.uri
        val normalized = StreamProtocolDetector.normalizeMulticastUrl(dataSpec.uri.toString())
        val normalizedSpec = dataSpec.buildUpon().setUri(Uri.parse(normalized)).build()
        transferInitializing(dataSpec)
        try {
            val length = delegate.open(normalizedSpec)
            opened = true
            transferStarted(dataSpec)
            return length
        } catch (ex: Throwable) {
            throw UdpDataSource.UdpDataSourceException(
                IOException("UDP 组播接收受限或网络不可用（需在支持 IGMP 组播的家庭内网运行）", ex),
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            )
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = delegate.read(buffer, offset, length)
        if (read > 0) {
            bytesTransferred(read)
        }
        return read
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        try {
            delegate.close()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
