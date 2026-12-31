package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test
import java.io.DataInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EryaSessionTest {
    @Test fun jpegRequiresOneAckPerFrame() = exercise(false)
    @Test fun ityActivatesAndSendsWholeFrame() = exercise(true)

    private fun exercise(ity: Boolean) {
        val local = InetAddress.getByName("127.0.0.1") as Inet4Address
        val executor = Executors.newSingleThreadExecutor()
        val route = P2pController.Route(null,"lo",local,local,null)
        val session = EryaConnection(ity)
        try {
            ServerSocket(0,1,local).use { ctrl ->
                ServerSocket(0,1,local).use { media ->
                    ctrl.soTimeout = 4000
                    media.soTimeout = 4000
                    val ports = EryaPorts(media.localPort,ctrl.localPort)
                    val size = executor.submit<EryaConnection.Size> { session.start(route,ports) }
                    ctrl.accept().use { c ->
                        c.soTimeout = 3000
                        if (ity) {
                            val input = DataInputStream(c.getInputStream())
                            assertEquals(0x4559,input.readUnsignedShort())
                            val length = input.readInt()
                            assertEquals(0,input.readInt())
                            val payload = ByteArray(length)
                            input.readFully(payload)
                            assertTrue(String(payload).contains("activate"))
                        }
                        media.accept().use { m ->
                            m.soTimeout = 3000
                            val input = DataInputStream(m.getInputStream())
                            val output = m.getOutputStream()
                            fun packet(command: Int): ByteArray {
                                assertEquals(0xaabbcc00.toInt() + command, input.readInt())
                                assertEquals(0,input.readInt())
                                val length = Integer.reverseBytes(input.readInt())
                                assertTrue(length in 0..128)
                                return ByteArray(length).also { input.readFully(it) }
                            }
                            assertEquals(4,packet(4).size)
                            if (ity) output.write(byteArrayOf(-2,-2))
                            output.write(ByteBuffer.allocate(13).order(ByteOrder.LITTLE_ENDIAN)
                                .put(79).put(75).putInt(0).putShort(800).putShort(400).put(25)
                                .putShort(if (ity) 2000 else 420).array())
                            assertEquals(EryaConnection.Size(800,400),size.get(3,TimeUnit.SECONDS))
                            val frame = if (ity) byteArrayOf(0,0,0,1,101,1,0,0,1,65,2) else byteArrayOf(-1,-40,-1,-39)
                            repeat(2) {
                                val sent = executor.submit { session.send(frame) }
                                if (!ity) {
                                    m.soTimeout = 150
                                    try {
                                        input.readByte()
                                        fail("unexpected frame before ACK")
                                    } catch (_: SocketTimeoutException) {
                                        assertFalse(sent.isDone)
                                    } finally { m.soTimeout = 3000 }
                                    val ack = """{"ack":1}""".toByteArray()
                                    output.write(Kove450RRConnection.packet(15,ack.size).put(ack).array())
                                }
                                sent.get(3,TimeUnit.SECONDS)
                                assertArrayEquals(frame,packet(7).drop(4).toByteArray())
                            }
                            session.close()
                            assertEquals(0,packet(5).size)
                        }
                    }
                }
            }
        } finally {
            session.close()
            executor.shutdownNow()
        }
    }
}
