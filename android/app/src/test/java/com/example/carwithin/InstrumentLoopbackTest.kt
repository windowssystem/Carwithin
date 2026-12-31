package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.*

class InstrumentLoopbackTest {
    private val local = InetAddress.getByName("127.0.0.1") as Inet4Address
    private fun server(port: Int) = ServerSocket(port,1,local).apply { soTimeout=4000 }
    private fun connect(port: Int) = Socket(local,port).apply { soTimeout=4000 }
    private fun Socket.read(size: Int) = TailingProtocol.exact(getInputStream(),size)
    private fun Socket.send(data: ByteArray) = getOutputStream().write(data)

    @Test fun tailingSevenStrictRemoteAndReconnect() {
        val idr = byteArrayOf(0,0,0,1,0x65)
        TailingSeven(local,local).use { connection ->
            connection.start()
            connect(15457).use { assertArrayEquals(byteArrayOf(2,1,0,0,0,0),it.read(6)) }
            connect(17818).use {
                val first = it.read(6)
                assertEquals(238,first[0].toInt() and 255)
                assertEquals(255,it.read(ByteBuffer.wrap(first).getInt(2)+1).last().toInt() and 255)
                assertArrayEquals(byteArrayOf(1,1,0,0,0,0),it.read(6))
            }
            repeat(2) {
                connect(15456).use { video ->
                    val header = ByteBuffer.wrap(video.read(69))
                    assertEquals(1024,header.getShort(65).toInt())
                    assertEquals(600,header.getShort(67).toInt())
                    assertTrue(connection.requestSync())
                    assertFalse(connection.offer(idr,false))
                    assertTrue(connection.offer(idr,true))
                    assertArrayEquals(idr,video.read(idr.size))
                }
            }
        }
        TailingSeven(local,InetAddress.getByName("127.0.0.2")).use { connection ->
            connection.start()
            connect(15456).use { assertEquals(-1,it.getInputStream().read()) }
        }
    }

    // Both PXC sockets carry a full control keepalive every second, even on the auxiliary stream.
    private fun Socket.pxcReply(auxiliary: Boolean): Int {
        val input = java.io.PushbackInputStream(getInputStream(), 4)
        repeat(5) {
            val head = PxcProtocol.readExact(input, 4)
            input.unread(head)
            if (ByteBuffer.wrap(head).order(LITTLE_ENDIAN).int != PxcProtocol.CMD_HEARTBEAT) {
                return if (auxiliary) PxcProtocol.readAuxiliary(input).command else PxcProtocol.readControl(input).command
            }
            val beat = PxcProtocol.readControl(input)
            assertEquals(0, beat.identifier)
            assertTrue(beat.payload.isEmpty())
        }
        error("未收到 PXC 应答")
    }

    @Test fun vogeAcceptsOnlyConfiguredMediaAndHandlesNewIdr() {
        val session = PxcSession("fixture",{ error("无需设备身份") },PxcLog.get(null),"127.0.0.1",{})
        val data = byteArrayOf(0,0,0,1,0x65,0,0,0)
        try {
            server(10930).use { wake ->
                session.start("127.0.0.1")
                wake.accept().use {
                    it.soTimeout = 3000
                    assertEquals(0x70000010,PxcProtocol.readControl(it.getInputStream()).command)
                    it.send(PxcProtocol.buildControl(0x70000011,0,"""{"status":true}""".toByteArray()))
                }
                connect(10922).use { control ->
                    control.send(PxcProtocol.buildControl(0x10000))
                    assertEquals(0x10001, control.pxcReply(auxiliary = false))
                    connect(10921).use { media ->
                        val config = ByteBuffer.allocate(16).order(LITTLE_ENDIAN).putShort(800).putShort(480).putInt(30).array()
                        media.send(PxcProtocol.buildAuxiliary(16,0,config))
                        assertEquals(17, media.pxcReply(auxiliary = true))
                        connect(10920).use { video ->
                            repeat(2) {
                                media.send(PxcProtocol.buildAuxiliary(112))
                                assertEquals(113, media.pxcReply(auxiliary = true))
                                media.send(PxcProtocol.buildAuxiliary(114))
                                assertTrue(session.consumeFrameRequest(1500))
                                // The video accept thread can run after the control socket has delivered NEXT.
                                assertTrue(session.awaitMediaReady(1500))
                                assertTrue(session.consumeFreshIdrResetRequest())
                                assertEquals(800,session.negotiatedSize().width)
                                session.sendAnnexB(data)
                                assertEquals(8,ByteBuffer.wrap(video.read(4)).order(LITTLE_ENDIAN).int)
                                assertArrayEquals(data,video.read(8))
                            }
                        }
                    }
                }
            }
        } finally { session.stop() }
    }

    @Test fun verifyHeartbeatRequiresRightCounterAndMode() {
        val peer = InetAddress.getByName("127.0.0.2") as Inet4Address
        val route = P2pController.Route(null,"lo",local,peer,null)
        val worker = Executors.newSingleThreadExecutor()
        try {
            DatagramSocket(5013,peer).use { remote ->
                remote.soTimeout = 3000
                for (model in listOf(InstrumentModel.NINEBOT_FIVE, InstrumentModel.NINEBOT_SEVEN, InstrumentModel.NINEBOT_JPEG)) {
                    for (invalid in listOf(true,false)) {
                        val result = worker.submit<Boolean> { verifyInstrument(model,route,"test") }
                        val p = DatagramPacket(ByteArray(128),128)
                        remote.receive(p)
                        val answer = p.data.copyOf(if (model==InstrumentModel.NINEBOT_SEVEN) 24 else 20)
                        answer[3] = (answer.size/4-1).toByte()
                        answer[7] = 1
                        answer.fill(0,8,12)
                        answer[16] = 2
                        if (!invalid || model == InstrumentModel.NINEBOT_FIVE) {
                            val stale = answer.clone()
                            stale[12] = (stale[12].toInt() xor 1).toByte()
                            remote.send(DatagramPacket(stale, stale.size, p.socketAddress))
                        }
                        if (model == InstrumentModel.NINEBOT_FIVE) {
                            val second = DatagramPacket(ByteArray(128),128)
                            remote.receive(second)
                            assertEquals(p.socketAddress, second.socketAddress)
                            assertArrayEquals(p.data.copyOf(p.length), second.data.copyOf(second.length))
                        }
                        if (invalid) answer[12]++
                        remote.send(DatagramPacket(answer,answer.size,p.socketAddress))
                        assertEquals(model.name,!invalid,result.get(2,TimeUnit.SECONDS))
                    }
                }
            }
        } finally { worker.shutdownNow() }
    }
    @Test fun declaredJpegNegotiatesAndSendsTemplate() {
        val rules = """{"version":1,"start":[{"sendHex":"A3 10","reply":{"bytes":7,"prefixHex":"A3 11"}}],
            "displayReply":{"step":0,"widthOffset":2,"heightOffset":4,"fpsOffset":6,"bigEndian":true},
            "output":{"width":960,"height":480,"fps":10},"chunkBytes":1024,"frameLimit":65536,
            "packetHeader":["hex:CA FE","u32be:frame","u32le:offset","u16be:chunkBytes","u8:sum8"]}"""
        val preset = readVehicleProfiles("""{"schemaVersion":1,"id":"example.jpeg","revision":1,
            "name":"模拟仪表","address":"192.168.50.20","engine":"declared-jpeg-v1","controlPort":19090,
            "videoPort":19091,"protocolRules":$rules}""").single()
        val worker = Executors.newSingleThreadExecutor()
        try {
            server(19090).use { server ->
                java.net.DatagramSocket(19091,local).use { socket ->
                    socket.soTimeout = 4000
                    val sender = worker.submit {
                        DeclaredOutput(preset,P2pController.Route(null,"lo",local,local,null)).use { output ->
                            assertArrayEquals(intArrayOf(800,480,20),output.start())
                            output.send(byteArrayOf(1,2,3),false,0)
                        }
                    }
                    server.accept().use { tcp ->
                        tcp.soTimeout = 4000
                        assertArrayEquals("A310".hexPacket(),tcp.read(2))
                        tcp.send("A311032001E014".hexPacket())
                        sender.get(4,TimeUnit.SECONDS)
                        val packet = java.net.DatagramPacket(ByteArray(100),100)
                        socket.receive(packet)
                        assertArrayEquals("CA FE 00000000 00000000 0003 06 010203".hexPacket(),packet.data.copyOf(packet.length))
                    }
                }
            }
        } finally { worker.shutdownNow() }
    }
}
