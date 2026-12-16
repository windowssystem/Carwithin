package com.example.carwithin

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YadeaProtocolTest {
    private fun hex(text: String): ByteArray =
        text.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun startupAndEndFramesMatchReferenceVectors() {
        val heartbeat = hex("59 44 3C 00 00 00 10 1F 00 00 00 08 1A 0B 1B 04 05 06 FF FF C0 4B 4A")
        val start = hex("59 44 3C 00 00 00 10 10 00 00 00 08 05 9A F0 FF 00 00 05 9A 91 4B 4A")
        val end = hex("59 44 3C 00 00 00 10 13 00 00 00 08 02 FF FF FF FF FF FF FF 62 4B 4A")
        assertArrayEquals(heartbeat, YadeaProtocol.heartbeat(2026, 11, 27, 4, 5, 6))
        assertArrayEquals(start, YadeaProtocol.start())
        assertArrayEquals(end, YadeaProtocol.end())
        assertArrayEquals(heartbeat + start, YadeaProtocol.startup(2026, 11, 27, 4, 5, 6))
    }

    @Test
    fun replyReaderHandlesSplitCoalescedAndChecksumMismatch() {
        val reader = YadeaProtocol.ReplyReader()
        reader.append(hex("00 59 00 59"))
        assertNull(reader.poll())

        // Real SUM8 is 0xF1; 0x00 verifies tolerance for peer checksum mismatches.
        val response = hex("44 4C 00 00 00 10 20 00 00 00 08 04 00 02 58 00 00 F6 19 00 4B 4A")
        val end = hex("59 44 4C 00 00 00 08 23 00 00 00 00 77 4B 4A")
        reader.append(response.copyOfRange(0, 13))
        assertNull(reader.poll())
        reader.append(response.copyOfRange(13, response.size))
        reader.append(end)

        val startReply = reader.poll()
        assertEquals(YadeaProtocol.START_RESPONSE, startReply?.command())
        val display = YadeaProtocol.display(startReply?.payload())
        assertEquals(YadeaProtocol.Display(1024, 600, 25, true, 0, 0xF6), display)
        assertEquals(YadeaProtocol.END_RESPONSE, reader.poll()?.command())
        assertNull(reader.poll())
    }

    @Test
    fun displayFallsBackPerFieldWhenOutOfRangeOrMissing() {
        assertNull(YadeaProtocol.display(ByteArray(7)))
        assertEquals(YadeaProtocol.Display(800, 480, 10, false, null, null),
            YadeaProtocol.Display.fallback())
        assertEquals(YadeaProtocol.Display(800, 480, 10, false, 0, 0),
            YadeaProtocol.display(ByteArray(8)))
        val invalid = hex("00 64 00 10 00 00 00 00")
        assertEquals(YadeaProtocol.Display(800, 480, 10, false, 0, 0), YadeaProtocol.display(invalid))
    }

    @Test
    fun crc16MatchesModbusReference() {
        assertEquals(0x4B37, YadeaProtocol.imageCRC("123456789".toByteArray()))
        assertEquals(0xFFFF, YadeaProtocol.imageCRC(ByteArray(0)))
        val payload = ByteArray(81_920) { index -> ((index * 37) xor (index shr 3)).toByte() }
        var crc = 0xFFFF
        for (byte in payload) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        assertEquals(crc and 0xFFFF, YadeaProtocol.imageCRC(payload))
    }

    @Test
    fun imageDatagramsMatchWireBytesAndChunkAt1434Bytes() {
        val datagrams = ArrayList<ByteArray>()
        val sink = object : YadeaProtocol.DatagramSink {
            override fun send(datagram: ByteArray) {
                datagrams.add(datagram)
            }
        }
        assertEquals(1, YadeaProtocol.forEachImageDatagram("123456789".toByteArray(), 1, 0x0123456789L, sink))
        assertArrayEquals(
            hex("59 44 3C 00 00 00 25 12 00 00 00 1D 37 4B 00 09 00 00 00 01 00 00 00 09 " +
                "00 00 00 00 23 45 67 89 31 32 33 34 35 36 37 38 39 5A 4B 4A"),
            datagrams[0]
        )

        datagrams.clear()
        val jpeg = ByteArray(1435) { (it and 0xFF).toByte() }
        assertEquals(2, YadeaProtocol.forEachImageDatagram(jpeg, 42, 100, sink))
        val first = datagrams[0]
        val last = datagrams[1]
        assertEquals(1469, first.size)
        assertEquals(36, last.size)
        assertEquals(first[12], last[12])
        assertEquals(first[13], last[13])
        assertEquals(1434, YadeaProtocol.be16(first, 14))
        assertEquals(1, YadeaProtocol.be16(last, 14))
        assertEquals(42, java.nio.ByteBuffer.wrap(first, 16, 4).int)
        assertEquals(1435, java.nio.ByteBuffer.wrap(first, 20, 4).int)
        assertEquals(0, java.nio.ByteBuffer.wrap(first, 24, 4).int)
        assertEquals(1434, java.nio.ByteBuffer.wrap(last, 24, 4).int)
        assertEquals(100, java.nio.ByteBuffer.wrap(first, 28, 4).int)
        val reassembled = first.copyOfRange(32, first.size - 3) + last.copyOfRange(32, last.size - 3)
        assertArrayEquals(jpeg, reassembled)
    }

    @Test
    fun apCredentialHelpersMatchReference() {
        assertTrue(YadeaProtocol.matchesInstrumentName("YD02030405ICM"))
        assertTrue(YadeaProtocol.matchesInstrumentName("yd1234icm"))
        assertFalse(YadeaProtocol.matchesInstrumentName("YDIC"))
        assertFalse(YadeaProtocol.matchesInstrumentName("Ninebot"))

        assertEquals("Yadea@C1:BB:CC:DD:EE:05",
            YadeaProtocol.passwordFromAP("YD02030405ICM", "AA:BB:CC:DD:EE:FF"))
        assertEquals("Yadea@AA:BB:CC:DD:EE:FF",
            YadeaProtocol.passwordFromAP("YDXXXXICM", "AA:BB:CC:DD:EE:FF"))

        assertEquals(YadeaProtocol.APProfile("YD02030405ICM", "Yadea@AA:83:02:03:04:05", "AA:83:02:03:04:05"),
            YadeaProtocol.profileFromBLEMAC("AA:01:02:03:04:05"))
        assertNull(YadeaProtocol.profileFromBLEMAC("AA:01:02"))
        assertNull(YadeaProtocol.profileFromBLEMAC("AA:01:02:03:04:ZZ"))
    }

    @Test
    fun yadeaPresetUsesUdpJpegAndNamedAp() {
        val model = InstrumentModel.YADEA
        val profile = requireNotNull(model.profile)
        assertEquals(StreamProfile.Transport.YADEA_JPEG_UDP, profile.transport())
        assertEquals(StreamProfile.Codec.JPEG, profile.codec())
        assertEquals(10, profile.fps())
        assertTrue(model.supportsAp)
        assertTrue(model.usesNamedAp)
        assertTrue(model.usesYadea)
        assertEquals("192.168.7.1", model.apGateway)
        assertTrue(model.matches("YD02030405ICM"))
        assertFalse(model.matches("Ninebot"))
        assertTrue(profile.acceptsMediaSize(1024, 600))
        assertFalse(profile.acceptsMediaSize(100, 600))
    }

    @Test
    fun yadeaCanvasCropsLetterboxedCarWithContentToFill() {
        // CarWith 按 800×480 布局缩进 800×384 画布后，可见内容约 640×384；居中裁剪后应铺满整个画布。
        assertArrayEquals(intArrayOf(0, 38, 640, 345), centerCropBounds(640, 384, 800, 384))
        // 若直接收到 800×480 的横屏画面，居中裁剪成 800×384，宽度不再缩小。
        assertArrayEquals(intArrayOf(0, 48, 800, 432), centerCropBounds(800, 480, 800, 384))
        // 已经是目标比例时保持 1:1 不裁剪。
        assertArrayEquals(intArrayOf(0, 0, 800, 384), centerCropBounds(800, 384, 800, 384))
        // 方向不一致（竖屏内容放进横屏仪表）时不做裁剪放大，只等比完整显示。
        val fitted = fitBounds(480, 800, 800, 384)
        assertEquals(0f, fitted[1], 0.01f)
        assertEquals(384f, fitted[3], 0.01f)
        assertTrue(fitted[2] - fitted[0] < 300f)
    }

    @Test
    fun loopbackSessionNegotiatesSendsJpegAndFinishesGracefully() {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
        val server = ServerSocket(0, 1, loopback)
        val udpReceiver = DatagramSocket(0, loopback)
        udpReceiver.soTimeout = 3000
        val serverError = AtomicReference<Throwable?>()
        val serverThread = Thread {
            try {
                server.accept().use { client ->
                    client.soTimeout = 3000
                    val reader = YadeaProtocol.ReplyReader()
                    val input = client.getInputStream()
                    val buffer = ByteArray(4096)
                    fun readCommand(): Int {
                        val deadline = System.currentTimeMillis() + 3000
                        while (System.currentTimeMillis() < deadline) {
                            while (true) {
                                val reply = reader.poll() ?: break
                                return reply.command()
                            }
                            try {
                                val count = input.read(buffer)
                                if (count < 0) throw IOException("EOF")
                                reader.append(buffer, 0, count)
                            } catch (_: SocketTimeoutException) {
                            }
                        }
                        throw IOException("等待命令超时")
                    }
                    assertEquals(0x1F, readCommand())
                    assertEquals(0x10, readCommand())
                    client.getOutputStream().write(
                        hex("59 44 4C 00 00 00 10 20 00 00 00 08 04 00 02 58 00 00 F6 19 F1 4B 4A")
                    )
                    client.getOutputStream().flush()
                    assertEquals(0x13, readCommand())
                    client.getOutputStream().write(hex("59 44 4C 00 00 00 08 23 00 00 00 00 77 4B 4A"))
                    client.getOutputStream().flush()
                }
            } catch (problem: Throwable) {
                serverError.set(problem)
            }
        }
        serverThread.start()

        val connection = YadeaConnection { }
        try {
            val display = connection.start(loopback, loopback, null, server.localPort, udpReceiver.localPort, 3000, 3000)
            assertEquals(1024, display.width())
            assertEquals(600, display.height())
            assertEquals(25, display.fps())
            assertTrue(display.negotiated())

            val image = ByteArray(1500) { it.toByte() }
            assertEquals(2, connection.sendJPEG(image, 100))
            val reassembled = ByteArrayOutputStream()
            val buffer = ByteArray(1600)
            repeat(2) {
                val packet = DatagramPacket(buffer, buffer.size)
                udpReceiver.receive(packet)
                val datagram = buffer.copyOfRange(0, packet.length)
                assertEquals(0x12, datagram[7].toInt() and 0xFF)
                reassembled.write(datagram, 32, datagram.size - 35)
            }
            assertArrayEquals(image, reassembled.toByteArray())
            connection.checkHealth()
            connection.finish(500)
        } finally {
            connection.close()
            server.close()
            udpReceiver.close()
            serverThread.join(3000)
        }
        assertFalse(serverThread.isAlive)
        serverError.get()?.let { throw AssertionError("loopback server failed", it) }
    }

    @Test
    fun negativeReplyRaisesNrcCode() {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
        val server = ServerSocket(0, 1, loopback)
        val udp = DatagramSocket(0, loopback)
        val serverThread = Thread {
            try {
                server.accept().use { client ->
                    client.soTimeout = 2000
                    client.getInputStream().read(ByteArray(4096))
                    client.getOutputStream().write(hex("59 44 4C 00 00 00 09 F1 00 00 00 01 05 4C 4B 4A"))
                    client.getOutputStream().flush()
                    Thread.sleep(200)
                }
            } catch (_: Throwable) {
            }
        }
        serverThread.start()
        val connection = YadeaConnection { }
        try {
            val failure = try {
                connection.start(loopback, loopback, null, server.localPort, udp.localPort, 2000, 2000)
                null
            } catch (error: IOException) {
                error
            }
            assertTrue("expected NRC failure, got $failure", failure?.message?.contains("0x05") == true)
        } finally {
            connection.close()
            server.close()
            udp.close()
            serverThread.join(3000)
        }
    }

    @Test
    fun startFallsBackWhenDisplayReplyTimesOut() {
        val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
        val server = ServerSocket(0, 1, loopback)
        val udp = DatagramSocket(0, loopback)
        val serverThread = Thread {
            try {
                server.accept().use { client ->
                    client.soTimeout = 2000
                    client.getInputStream().read(ByteArray(4096))
                    Thread.sleep(500)
                }
            } catch (_: Throwable) {
            }
        }
        serverThread.start()
        val connection = YadeaConnection { }
        try {
            val display = connection.start(loopback, loopback, null, server.localPort, udp.localPort, 2000, 200)
            assertFalse(display.negotiated())
            assertEquals(800, display.width())
            assertEquals(480, display.height())
            assertEquals(10, display.fps())
        } finally {
            connection.close()
            server.close()
            udp.close()
            serverThread.join(3000)
        }
    }
}
