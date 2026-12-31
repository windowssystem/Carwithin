package com.example.carwithin

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** A local, synthetic dash. No network traffic leaves loopback. */
class CycloneSessionTest {
    @Test fun dualControlAndRenewal() = exercise(InstrumentModel.ZONGSHEN_RC401)
    @Test fun rt250Negotiation() = exercise(InstrumentModel.ZONGSHEN_RT250)

    @Test fun vogeTimeSyncAndFrameLoss() = exercise(InstrumentModel.VOGE_SR250GT)

    @Test fun nwtReverseConnectionDuringProbeRetry() = exercise(InstrumentModel.WUYANG_NWT150_PRO_2025)
    @Test fun nwtCompatibilityNegotiation() = exercise(InstrumentModel.WUYANG_NWT150_COMPAT)
    @Test fun nkStandardClockAndHeartbeats() = exercise(InstrumentModel.CFMOTO_800NK_STANDARD)
    @Test fun zontes703HeartbeatComparison() = exercise(InstrumentModel.ZONTES_703RR_HEARTBEAT)
    @Test fun nwzNegotiation() = exercise(InstrumentModel.HONDA_NWZ150)
    @Test fun storrPortraitNegotiation() = exercise(InstrumentModel.GAOKIN_STORR500)
    @Test fun ds625TimeBeforeMedia() = exercise(InstrumentModel.VOGE_DS625X_2026)
    @Test fun xiao600RepeatedStatus() = exercise(InstrumentModel.QJ_XIAO_600_2024)
    @Test fun qj600TimeBeforeMedia() = exercise(InstrumentModel.QJ_SAI_600_RS)
    @Test fun koveTravelTimeBeforeMedia() = exercise(InstrumentModel.KOVE_800X_TRAVEL_2023)
    @Test fun ufr150Control() = exercise(InstrumentModel.HAOJUE_UFR150_VVL)
    @Test fun zontes175DualHeartbeat() = exercise(InstrumentModel.ZONTES_175V_2026)
    @Test fun zontesDualHeartbeat() = exercise(InstrumentModel.ZONTES_368G)
    @Test fun cfmotoDualHeartbeat() = exercise(InstrumentModel.CFMOTO_500SR)

    @Test fun legacyCFMOTO_450MT() {
        repeat(2) { exercise(InstrumentModel.CFMOTO_450MT) }
    }
    @Test fun legacyCFMOTO_450NK() = exercise(InstrumentModel.CFMOTO_450NK)
    @Test fun legacyCFMOTO_675NK() = exercise(InstrumentModel.CFMOTO_675NK)
    @Test fun legacyCFMOTO_800NK_ADVANCED() = exercise(InstrumentModel.CFMOTO_800NK_ADVANCED)
    @Test fun legacyBENELLI_552X_2024_TEST2() = exercise(InstrumentModel.BENELLI_552X_2024_TEST2)
    @Test fun legacyBENELLI_552X_2025() = exercise(InstrumentModel.BENELLI_552X_2025)
    @Test fun legacyBENELLI_552X_2026() = exercise(InstrumentModel.BENELLI_552X_2026)

    private fun exercise(model: InstrumentModel) {
        val local = InetAddress.getByName("127.0.0.1") as Inet4Address
        val profile = checkNotNull(model.profile)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val summaries = java.util.concurrent.CopyOnWriteArrayList<String>()
        val connection = TailingConnection(context, P2pController.Route(null, "lo", local, local, null),
            profile, object : MirrorSession.Listener {
                override fun finished() = Unit
                override fun log(message: String) {
                    if ("命令汇总" in message) summaries.add(message)
                }
                override fun stats(message: String) = Unit
            })
        val executor = Executors.newSingleThreadExecutor()
        val clients = mutableListOf<Socket>()
        fun client(port: Int) = Socket(local, port).apply { soTimeout = 4500; clients.add(this) }
        fun control() = client(10922).apply {
            getOutputStream().write(TailingProtocol.message(0x10010, """{"HUID":"test-dash"}"""))
            val reply = TailingProtocol.read(getInputStream(), true)
            assertEquals(0x10011, reply.command())
            assertTrue(String(reply.payload()).contains(profile.pxcPackage(context.packageName)))
            if (profile.legacyPxc()) {
                val identity = org.json.JSONObject(String(reply.payload()))
                assertEquals(126, identity.getInt("versionCode"))
                assertEquals(216, identity.getString("pubkey").length)
                assertEquals(172, identity.getString("encryptedHUID").length)
                val advanced = model == InstrumentModel.CFMOTO_800NK_ADVANCED
                assertEquals(if (advanced) 128 else 0, identity.getInt("supportFunction"))
                assertEquals(advanced, identity.optBoolean("supportScreenTouch"))
            }
        }
        fun expect(s: Socket, id: Int) {
            assertEquals(id, TailingProtocol.read(s.getInputStream(), true).command())
        }
        try {
            ServerSocket(10930, 1, local).use { wake ->
                wake.soTimeout = 8000
                val started = executor.submit { connection.start() }
                wake.accept().use { peer ->
                    peer.soTimeout = 3500
                    assertEquals(0x70000010, TailingProtocol.read(peer.getInputStream()).command())
                    // NWT can complete the reverse exchange after closing the wake probe without a reply.
                    if (!profile.nwt150Pro2025())
                        peer.getOutputStream().write(TailingProtocol.message(0x70000011, """{"status":true}"""))
                }
                val main = control()
                val other = if (profile.rc401()) control() else null
                if (profile.vogeSr250Gt()) {
                    assertFalse(connection.shouldReopen(java.net.SocketTimeoutException()))
                    // No reply to the CFMOTO-specific request. The next reply must be time sync.
                    for (code in listOf(0x10600, 0x10450, 0x10050))
                        main.getOutputStream().write(TailingProtocol.message(code, null))
                    expect(main, 0x10451)
                    expect(main, 0x10051)
                }
                fun command(s: Socket, code: Int, expectedId: Int = 17): ByteArray {
                    s.getOutputStream().write(TailingProtocol.message(code, 17, null))
                    val reply = TailingProtocol.read(s.getInputStream(), true)
                    assertEquals(code + 1, reply.command())
                    assertEquals(expectedId, reply.id())
                    return reply.payload()
                }
                if (profile.legacyPxc()) {
                    command(main, 0x10000, 0)
                    command(main, 0x10040, 0)
                    assertTrue(command(main, 0x10450, 0).isEmpty())
                    assertEquals(45, command(main, 0x10600, 0).size)
                    main.getOutputStream().write(TailingProtocol.message(0x103e0, """{"sn":"test"}"""))
                    expect(main, 0x103e1)
                    expect(main, 0x201c0)
                }
                if (profile.nwt150Pro2025()) {
                    for (code in listOf(0x103b0, 0x10430, 0x10630, 0x104a0))
                        assertTrue(command(main, code).isEmpty())
                }
                if (profile.cfmoto800Nk()) {
                    assertEquals(45, command(main, 0x10600).size)
                    assertTrue(String(command(main, 0x10450)).contains("currentTimeZone"))
                }
                if (model == InstrumentModel.WUYANG_NWT150_COMPAT) {
                    main.getOutputStream().write(TailingProtocol.message(0x103e0, """{"sn":"test"}"""))
                    expect(main, 0x201c0)
                }
                val secondary = if (profile.transport() == StreamProfile.Transport.PXC_HEARTBEAT_TCP ||
                    profile.cfmoto800Nk() || profile.zontes175V()) {
                    client(10922).also { second ->
                        repeat(2) {
                            command(main, 0x10000)
                            command(second, 0x20000)
                        }
                    }
                } else null
                if (profile.ufr150Vvl()) {
                    command(main, 0x10630)
                    command(main, 0x107a0)
                }
                if (profile.qj600Rs() || profile.travel23()) {
                    command(main, 0x10000)
                    for (code in listOf(0x10450, 0x10430, 0x10430)) {
                        val clock = command(main, code, expectedId = 0)
                        assertEquals(45, clock.size)
                        assertEquals(-2, ByteBuffer.wrap(clock).order(ByteOrder.LITTLE_ENDIAN).int)
                        assertTrue(String(clock, 16, 29, Charsets.US_ASCII).matches(Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{9}""")))
                        assertTrue(command(main, 0x10630).isEmpty())
                    }
                }
                val video = client(10920)
                val media = client(10921)
                val panelHeight = when (model) {
                    InstrumentModel.GAOKIN_STORR500 -> 638
                    InstrumentModel.BENELLI_552X_2025 -> 480
                    else -> profile.height()
                }
                val size = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort(profile.width().toShort())
                    .putShort(panelHeight.toShort()).array()
                fun mediaRequest(id: Int, body: ByteArray?) {
                    media.getOutputStream().write(TailingProtocol.auxiliary(id, 42, body))
                    val reply = TailingProtocol.readAuxiliary(media.getInputStream())
                    assertEquals(id + 1, reply.command())
                    assertEquals(if (profile.legacyPxc() || (profile.travel23() && id == 16)) 0 else 42, reply.token())
                }
                mediaRequest(16, size)
                if (profile.legacyPxc() && model != InstrumentModel.CFMOTO_450MT) {
                    video.getOutputStream().write(TailingProtocol.auxiliary(128, 456, null))
                    val ack = TailingProtocol.readAuxiliary(video.getInputStream())
                    assertEquals(129, ack.command())
                    assertEquals(0, ack.token())
                } else mediaRequest(112, null)
                started.get(4, TimeUnit.SECONDS)
                assertEquals(profile.width(), connection.mediaWidth())
                val expectedHeight = if (model == InstrumentModel.CFMOTO_800NK_ADVANCED) 704 else profile.height()
                assertEquals(expectedHeight, connection.mediaHeight())
                if (profile.legacyPxc()) {
                    for (channel in listOf(video, media, video)) {
                        val frame = byteArrayOf(0, 0, 0, 1, 0x65, 9)
                        channel.getOutputStream().write(TailingProtocol.auxiliary(114, 42, null))
                        connection.sendAvc(frame)
                        assertArrayEquals(byteArrayOf(6, 0, 0, 0), TailingProtocol.exact(channel.getInputStream(), 4))
                        assertArrayEquals(frame, TailingProtocol.exact(channel.getInputStream(), 6))
                    }
                }
                if (profile.vogeSr250Gt()) {
                    val frame = byteArrayOf(0, 0, 0, 1, 0x65, 1)
                    video.getOutputStream().write(TailingProtocol.auxiliary(114, 42, null))
                    connection.sendAvc(frame)
                    assertArrayEquals(byteArrayOf(6,0,0,0), TailingProtocol.exact(video.getInputStream(), 4))
                    assertArrayEquals(frame, TailingProtocol.exact(video.getInputStream(), frame.size))
                    assertFalse(connection.shouldReopen(java.io.IOException("invalid frame")))
                    assertTrue(connection.shouldReopen(java.net.SocketTimeoutException()))
                    video.shutdownOutput()
                    try {
                        connection.sendAvc(frame)
                        fail("expected end of video stream")
                    } catch (end: java.io.EOFException) {
                        assertTrue(connection.shouldReopen(end))
                    }
                }
                if (secondary != null) {
                    // Detect duplicate timers or an ACK loop after repeating each channel role.
                    // Exercise both roles beyond the reported five- and ten-second dropouts.
                    repeat(6) {
                        for (socket in listOf(main, secondary)) {
                            expect(socket, 0x70000000)
                            socket.getOutputStream().write(TailingProtocol.message(0x70000001, null))
                        }
                        command(main, 0x10000)
                        command(secondary, 0x20000)
                        val slice = byteArrayOf(0, 0, 0, 1, 0x65, 1)
                        video.getOutputStream().write(TailingProtocol.auxiliary(114, 42, null))
                        connection.sendAvc(slice)
                        assertArrayEquals(byteArrayOf(6, 0, 0, 0), TailingProtocol.exact(video.getInputStream(), 4))
                        assertArrayEquals(slice, TailingProtocol.exact(video.getInputStream(), slice.size))
                    }
                }
                if (profile.cfmoto800Nk()) {
                    assertTrue(connection.shouldReopen(java.io.EOFException()))
                    assertFalse(connection.shouldReopen(java.io.IOException("invalid payload")))
                }
                if (other != null) {
                    repeat(2) { expect(main, 0x201d0); expect(other, 0x201d0) }
                    expect(main, 0x70000000)
                    expect(main, 0x201d0)
                    expect(other, 0x201d0)
                }
                connection.close()
                assertEquals(-1, main.getInputStream().read())
                if (secondary != null) assertEquals(-1, secondary.getInputStream().read())
                if (profile.vogeSr250Gt()) {
                    connection.close()
                    val summary = summaries.single()
                    assertTrue("0x10450" in summary && "10921=[0x10, 0x70]" in summary)
                    assertFalse("test-dash" in summary)
                }
            }
        } finally {
            connection.close()
            clients.forEach { it.close() }
            executor.shutdownNow()
        }
    }
}
