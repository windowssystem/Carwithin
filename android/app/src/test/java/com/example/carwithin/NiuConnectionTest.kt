package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test
import java.io.*
import java.net.*
import java.util.concurrent.*

class NiuConnectionTest {
    private val ack = byteArrayOf(0x5a, 0xa5.toByte(), 0, 6, 6, 7, 0, 0, 0, 0x96.toByte())

    @Test fun profileAndNamesAreScoped() {
        val model = InstrumentModel.NIU_NX_PRO
        val profile = model.profile!!
        assertEquals(StreamProfile.Transport.NIU_NX_TCP, profile.transport())
        assertEquals(profile, StreamProfile.decode(profile.encode()))
        assertEquals(800 to 480, profile.width() to profile.height())
        assertFalse(profile.easyConn())
        assertTrue(model.matches("NIU-DEMO"))
        assertTrue(model.matches("DIRECT-A2-NIU_NX"))
        assertFalse(model.matches("Home-NIU-DEMO"))
        assertFalse(model.matches("NIU-"))
        assertFalse(model.acceptsHotspot("Home", "192.168.1.1", null))
    }

    @Test fun resyncsAfterNoiseAndReadsAdjacentReplies() {
        val input = DataInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 0x5a) + ack + ack))
        repeat(2) { assertEquals(0x0607, NiuConnection.readReply(input, ByteArray(8192))) }
        assertThrows(EOFException::class.java) { NiuConnection.readReply(input, ByteArray(8192)) }
    }

    @Test fun rejectsInvalidLengthsAndTruncatedInput() {
        for (data in listOf(ack.copyOf(8), ack.clone().apply { this[3] = 0 },
            ack.clone().apply { this[2] = 0x7f }, ack.clone().apply { this[9] = 0 }, ByteArray(8192))) {
            assertThrows(IOException::class.java) {
                NiuConnection.readReply(DataInputStream(ByteArrayInputStream(data)), ByteArray(8192))
            }
        }
    }

    @Test fun reassemblesFullAndPartialFragments() {
        for (n in listOf(1, 4095, 4096, 4097, 8192, 70000)) {
            val frame = ByteArray(n) { it.toByte() }
            val bytes = ByteArrayOutputStream()
            NiuConnection.writeFrame(bytes, frame)
            val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
            var pos = 0
            while (pos < n) {
                assertEquals(0x5aa5, input.readUnsignedShort())
                val size = input.readUnsignedShort() - 16
                assertEquals(minOf(n - pos, 4096), size)
                assertEquals(0x305, input.readUnsignedShort())
                assertArrayEquals(ByteArray(6), ByteArray(6).also { input.readFully(it) })
                assertEquals(n, input.readUnsignedByte() * 65536 + input.readUnsignedShort())
                assertEquals((n - pos - 1) / 4096, input.readUnsignedShort())
                assertArrayEquals(frame.copyOfRange(pos, pos + size), ByteArray(size).also { input.readFully(it) })
                assertEquals(0, input.readUnsignedShort())
                assertEquals(0x96, input.readUnsignedByte())
                pos += size
            }
            assertEquals(-1, input.read())
        }
    }

    @Test fun handlesSplitHandshakeThenReconnects() {
        val ip = InetAddress.getByName("127.0.0.1") as Inet4Address
        val route = P2pController.Route(null, "lo", ip, ip, null)
        ServerSocket(0, 1, ip).use { server ->
            server.soTimeout = 8000
            val executor = Executors.newSingleThreadExecutor()
            try {
                repeat(2) {
                    val remote = executor.submit {
                        server.accept().use { socket ->
                            socket.soTimeout = 8000
                            val input = DataInputStream(socket.getInputStream())
                            assertEquals(0x0509, NiuConnection.readReply(input, ByteArray(64)))
                            assertEquals(0x0507, NiuConnection.readReply(input, ByteArray(64)))
                            ack.forEach { socket.getOutputStream().write(it.toInt()) }
                            assertEquals(0x0507, NiuConnection.readReply(input, ByteArray(64)))
                            assertEquals(0x0305, NiuConnection.readReply(input, ByteArray(64)))
                            assertEquals(-1, input.read())
                        }
                    }
                    NiuConnection().use { session ->
                        session.start(route, server.localPort)
                        session.send(byteArrayOf(4, 5, 6))
                    }
                    remote.get(10, TimeUnit.SECONDS)
                }
            } finally { executor.shutdownNow() }
        }
    }
}
