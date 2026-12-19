package com.hometv.app.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread

/**
 * RTP 组播解包与本地回环 UDP 读取验证测试。
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23])
class RtpPacketUnpackerTest {

    @Test
    fun `剥离标准 12 字节 RTP 头、CSRC 与扩展头并保留完整 TS 荷载`() {
        val tsPayload = byteArrayOf(0x47, 0x40, 0x00, 0x10, 0x11, 0x22)
        // V=2 (0x80), X=1 (0x10), CC=1 (0x01) -> 0x91
        val header = byteArrayOf(
            0x91.toByte(), 0x21, 0x00, 0x01,
            0x00, 0x00, 0x00, 0x02,
            0x12, 0x34, 0x56, 0x78,
            // 1 个 CSRC (4 字节)
            0x01, 0x02, 0x03, 0x04,
            // 扩展头：profile(2) + length=1(2) + 4 字节扩展数据
            0xBE.toByte(), 0xDE.toByte(), 0x00, 0x01,
            0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(),
        )
        val packet = header + tsPayload

        val range = RtpPacketUnpacker.locatePayload(packet, packet.size)
        assertEquals(header.size, range.offset)
        assertEquals(tsPayload.size, range.length)
        assertArrayEquals(tsPayload, packet.copyOfRange(range.offset, range.offset + range.length))
    }

    @Test
    fun `忽略非 RTP v2 或截断损坏包不崩溃`() {
        val tooShort = byteArrayOf(0x80.toByte(), 0x21, 0x00)
        assertEquals(0, RtpPacketUnpacker.locatePayload(tooShort, tooShort.size).length)

        val wrongVersion = ByteArray(20).apply { this[0] = 0x40 } // V=1
        assertEquals(0, RtpPacketUnpacker.locatePayload(wrongVersion, wrongVersion.size).length)
    }

    @Test
    fun `本地回环端口实测 RtpMulticastDataSource 解包输出纯 TS 字节`() {
        val probeSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val port = probeSocket.localPort
        probeSocket.close()

        val tsPayload = byteArrayOf(0x47, 0x1F, 0xFF.toByte(), 0x10, 0x55, 0x66, 0x77, 0x88.toByte())
        val rtpHeader = byteArrayOf(
            0x80.toByte(), 0x21, 0x00, 0x01,
            0x00, 0x00, 0x00, 0x0A,
            0x01, 0x02, 0x03, 0x04,
        )
        val rtpPacket = rtpHeader + tsPayload

        val dataSource = RtpMulticastDataSource(socketTimeoutMillis = 2_000)
        try {
            dataSource.open(DataSpec(Uri.parse("rtp://127.0.0.1:$port")))

            val sender = thread(start = true) {
                Thread.sleep(60)
                DatagramSocket().use { sock ->
                    val dp = DatagramPacket(
                        rtpPacket,
                        rtpPacket.size,
                        InetAddress.getByName("127.0.0.1"),
                        port,
                    )
                    sock.send(dp)
                }
            }

            val output = ByteArray(32)
            val read = dataSource.read(output, 0, output.size)
            sender.join(1_000)

            assertEquals(tsPayload.size, read)
            assertArrayEquals(tsPayload, output.copyOf(read))
            assertTrue(output[0] == 0x47.toByte())
        } finally {
            dataSource.close()
        }
    }

    @Test
    fun `组播地址不可解析或受限时抛出脱敏 UdpDataSourceException`() {
        val rtpSource = RtpMulticastDataSource(socketTimeoutMillis = 500)
        try {
            rtpSource.open(DataSpec(Uri.parse("rtp://secret-host.invalid:5002")))
            org.junit.Assert.fail("不可解析组播主机应抛出 UdpDataSourceException")
        } catch (ex: androidx.media3.datasource.UdpDataSource.UdpDataSourceException) {
            org.junit.Assert.assertFalse(
                "异常消息不应暴露主机名",
                ex.message.orEmpty().contains("secret-host.invalid"),
            )
        } finally {
            rtpSource.close()
        }

        val udpSource = SafeUdpMulticastDataSource(socketTimeoutMillis = 500)
        try {
            udpSource.open(DataSpec(Uri.parse("udp://secret-udp.invalid:5000")))
            org.junit.Assert.fail("不可解析 UDP 主机应抛出 UdpDataSourceException")
        } catch (ex: androidx.media3.datasource.UdpDataSource.UdpDataSourceException) {
            org.junit.Assert.assertFalse(
                "异常消息不应暴露主机名",
                ex.message.orEmpty().contains("secret-udp.invalid"),
            )
        } finally {
            udpSource.close()
        }
    }
}
