package com.example.carwithin

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Exercise the phone encoder and MirrorSession callbacks against local dashboards. */
class DashboardVideoTest {
    private val local = InetAddress.getByName("127.0.0.1") as Inet4Address
    private fun server(port: Int) = ServerSocket(port, 1, local).apply { soTimeout = 8000 }
    private fun connect(port: Int) = Socket(local, port).apply { soTimeout = 8000 }
    private fun Socket.read(size: Int) = TailingProtocol.exact(getInputStream(), size)
    private fun Socket.send(bytes: ByteArray) = getOutputStream().write(bytes)

    private fun stream(model: InstrumentModel, lost: Boolean, exercise: (MirrorSession) -> Unit) {
        val worker = Executors.newSingleThreadExecutor()
        val logs = java.util.concurrent.CopyOnWriteArrayList<String>()
        val events = mutableListOf<String>()
        val session = MirrorSession(InstrumentationRegistry.getInstrumentation().targetContext,
            P2pController.Route(null, "lo", local, local, null), null, false, model.profile, null,
            object : MirrorSession.Listener {
                override fun stats(message: String) = Unit
                override fun log(message: String) { logs.add(message) }
                override fun finished() { events.add("finished") }
                override fun transportLost(reason: String) { events.add("lost") }
            })
        try {
            val running = worker.submit { session.run() }
            exercise(session)
            running.get(8, TimeUnit.SECONDS)
            assertEquals(logs.joinToString(), listOf(if (lost) "lost" else "finished"), events)
        } finally {
            session.stop()
            worker.shutdownNow()
        }
    }

    @Test fun vogeEncodedFramesThenVideoEof() {
        server(10930).use { wake ->
            stream(InstrumentModel.VOGE_SR250GT, true) {
                wake.accept().use { peer ->
                    peer.soTimeout = 4000
                    assertEquals(0x70000010, TailingProtocol.read(peer.getInputStream()).command())
                    peer.send(TailingProtocol.message(0x70000011, """{"status":true}"""))
                }
                connect(10922).use { control ->
                    control.send(TailingProtocol.message(0x10010, """{"HUID":"test-dash"}"""))
                    assertEquals(0x10011, TailingProtocol.read(control.getInputStream(), true).command())
                    connect(10921).use { media ->
                        connect(10920).use { video ->
                            val size = ByteBuffer.allocate(4).order(LITTLE_ENDIAN).putShort(1024).putShort(608).array()
                            for (command in listOf(16, 112)) {
                                media.send(TailingProtocol.auxiliary(command, 42, if (command == 16) size else null))
                                assertEquals(command + 1, TailingProtocol.readAuxiliary(media.getInputStream()).command())
                            }
                            repeat(5) { index ->
                                video.send(TailingProtocol.auxiliary(114, 42, null))
                                val sizeBytes = ByteBuffer.wrap(video.read(4)).order(LITTLE_ENDIAN).int
                                assertTrue(sizeBytes in 5..2097152)
                                val frame = video.read(sizeBytes)
                                if (index == 0) assertTrue(Avc.hasNal(frame, 7) && Avc.hasNal(frame, 8) && Avc.hasNal(frame, 5))
                            }
                            video.shutdownOutput()
                            // Keep both control sockets alive until the sender detects the video failure.
                            assertEquals(-1, video.getInputStream().read())
                        }
                    }
                }
            }
        }
    }

    @Test fun zxmotoEncodedParameterSetsAndManualStop() {
        server(11113).use { ey ->
            server(11111).use { video ->
                stream(InstrumentModel.ZXMOTO_500RR_2026, false) { session ->
                    ey.accept().use {
                        video.accept().use { peer ->
                            peer.soTimeout = 8000
                            assertArrayEquals(ZxmotoConnection.dimensions(4, 400, 800), peer.read(16))
                            peer.send(ByteBuffer.allocate(13).order(LITTLE_ENDIAN).put(0x4f).put(0x4b)
                                .putShort(400).putShort(800).putShort(800).putShort(400).put(30).putShort(4000).array())
                            var sps = false
                            var pps = false
                            var key = false
                            var stopped = false
                            for (i in 1..40) {
                                val header = ByteBuffer.wrap(peer.read(12)).order(LITTLE_ENDIAN)
                                val command = header.get(3).toInt()
                                val size = header.getInt(8)
                                assertTrue(size in 0..2097152)
                                val body = peer.read(size)
                                if (command == 5) { stopped = true; break }
                                if (command != 0) continue
                                val frame = body.copyOfRange(4, size)
                                if (Avc.hasNal(frame, 7)) sps = true
                                if (Avc.hasNal(frame, 8)) pps = true
                                if (Avc.hasNal(frame, 5)) {
                                    assertTrue(sps && pps)
                                    assertFalse(Avc.hasNal(frame, 7) || Avc.hasNal(frame, 8))
                                    if (!key) session.stop()
                                    key = true
                                }
                            }
                            assertTrue(key && stopped)
                        }
                    }
                }
            }
        }
    }

    @Test fun sevenReverseChannelsAndVideoReconnect() {
        stream(InstrumentModel.TAILING_SEVEN, false) { session ->
            val heartbeat = (1..80).firstNotNullOfOrNull {
                runCatching { connect(15457) }.getOrNull().also { if (it == null) Thread.sleep(60) }
            } ?: error("未监听台铃心跳")
            heartbeat.use {
                assertArrayEquals(byteArrayOf(2,1,0,0,0,0),it.read(6))
                connect(17818).use { control ->
                    val header = control.read(6)
                    assertEquals(238,header[0].toInt() and 255)
                    val n = ByteBuffer.wrap(header).getInt(2)
                    assertEquals(255,control.read(n+1).last().toInt() and 255)
                    assertArrayEquals(byteArrayOf(1,1,0,0,0,0),control.read(6))
                    repeat(2) {
                        connect(15456).use { video ->
                            val data = ByteBuffer.wrap(video.read(69))
                            assertEquals(1024,data.getShort(65).toInt())
                            assertEquals(600,data.getShort(67).toInt())
                            val frame = video.read(8192)
                            assertTrue(Avc.hasNal(frame,7))
                            assertTrue(Avc.hasNal(frame,8))
                            assertTrue(Avc.hasNal(frame,5))
                        }
                    }
                }
                session.stop()
            }
        }
    }

    @Test fun voge250NegotiatesAndRequestsFreshKeyFrames() {
        server(10930).use { wake ->
            stream(InstrumentModel.VOGE_250RR,false) { session ->
                wake.accept().use {
                    it.soTimeout = 3000
                    assertEquals(0x70000010,PxcProtocol.readControl(it.getInputStream()).command)
                    it.send(PxcProtocol.buildControl(0x70000011,0,"""{"status":true}""".toByteArray()))
                }
                connect(10922).use { control ->
                    control.send(PxcProtocol.buildControl(PxcProtocol.CMD_CHANNEL_CONTROL))
                    connect(10921).use { media ->
                        val config = ByteBuffer.allocate(16).order(LITTLE_ENDIAN).putShort(800).putShort(480).putInt(30).array()
                        media.send(PxcProtocol.buildAuxiliary(16,0,config))
                        assertEquals(17,PxcProtocol.readAuxiliary(media.getInputStream()).command)
                        connect(10920).use { video ->
                            repeat(2) {
                                media.send(PxcProtocol.buildAuxiliary(112))
                                assertEquals(113,PxcProtocol.readAuxiliary(media.getInputStream()).command)
                                media.send(PxcProtocol.buildAuxiliary(114))
                                val n = ByteBuffer.wrap(video.read(4)).order(LITTLE_ENDIAN).int
                                assertTrue(n in 1..2000000)
                                val data = video.read(n)
                                assertTrue(Avc.hasNal(data,7))
                                assertTrue(Avc.hasNal(data,8))
                                assertTrue(Avc.hasNal(data,5))
                            }
                            session.stop()
                        }
                    }
                }
            }
        }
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
