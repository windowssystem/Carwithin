package com.example.carwithin

import com.example.carwithin.InstrumentModel.*
import java.io.EOFException
import java.net.InetAddress
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class Dashboard141Test {
    @Test fun nwtCompatibilityOnlyBorrowsTheHandshake() {
        val compat = WUYANG_NWT150_COMPAT
        val profile = requireNotNull(compat.profile)
        assertEquals(1024 to 600, profile.width() to profile.height())
        assertEquals(HONDA_NWG150.profile!!.transport(), profile.transport())
        assertEquals("com.sundirohonda.app", profile.pxcPackage("example"))
        assertTrue(profile.hondaWake())
        assertFalse(profile.nwt150Pro2025())
        assertTrue(WUYANG_NWT150_PRO_2025.profile!!.nwt150Pro2025())
        assertEquals(608, WUYANG_NWT150_PRO_2025.profile!!.height())
        assertTrue(compat.acceptsHotspot("DIRECT-go-NWT150-01ABCD","192.168.49.1",null))
        assertTrue(compat.matchesP2p("NWT150-01ABCD", false))
        for (invalid in listOf(null, "NWT150", "NWG150-01ABCD", "DIRECT-go-NWZ150-01ABCD",
            "NWT150-01ABCD-other", "NWT150-000")) {
            assertFalse(compat.matchesP2p(invalid, true))
            assertFalse(compat.acceptsHotspot(invalid,"192.168.49.1",null))
        }
        assertFalse(HONDA_NWG150.matches("NWT150-01ABCD"))
    }

    @Test fun standardNkKeepsItsOwnCanvasAndTransport() {
        val nk = CFMOTO_800NK_STANDARD
        val p = nk.profile!!
        assertEquals(800 to 480, p.width() to p.height())
        assertTrue(nk.hasInstrumentQr && nk.canProbe && nk.usesNamedAp)
        assertTrue(nk.acceptsHotspot("DIRECT-go-CFMOTO-1234AB", "192.168.49.1", null))
        assertFalse(nk.matches("other-CFMOTO-1234AB"))
        assertFalse(nk.matches("DIRECT-go-CFMOTO-"))
        assertTrue(p.usesMtxHandshake() && p.controlHeartbeat() && p.retriesPxc())
        assertFalse(p.legacyPxc() || p.cfmoto800Mtx())
        assertFalse(CFMOTO_800MTX.profile!!.retriesPxc())
        assertFalse(CarLifeResolutionMode.MTX_NATIVE.availableFor(nk))
        assertEquals(386, CFMOTO_5.profile!!.height())
        assertEquals(712, CFMOTO_800NK_ADVANCED.profile!!.height())
        assertTrue(CFMOTO_800NK_ADVANCED.profile!!.legacyPxc())
        val input = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putShort(803).putShort(491)
        val reply = TailingConnection.easyConnCaptureReply(input.array(), p.usesMtxHandshake())
        val size = ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(800, size.getShort(4).toInt())
        assertEquals(480, size.getShort(6).toInt())
    }

    @Test fun serviceMustBeForTheSelectedHost() {
        val ip = InetAddress.getByName("192.168.49.1")
        val other = InetAddress.getByName("192.168.49.2")
        val name = "net.easyconn.carman.neutral"
        assertEquals(EasyConnDiscovery.Endpoint(10931,name), EasyConnDiscovery.validated(ip,ip,10931,name))
        for (addr in listOf(null, other)) assertNull(EasyConnDiscovery.validated(ip,addr,10930,name))
        for (bad in listOf(null, "", "name", "a.b\n", "a/b.c")) assertNull(EasyConnDiscovery.validated(ip,ip,10930,bad))
        for (port in listOf(-1,0,65536)) assertNull(EasyConnDiscovery.validated(ip,ip,port,name))
    }

    @Test fun zontesComparisonChangesOnlyKeepalive() {
        val normal = ZONTES_703RR.profile!!
        val alternate = ZONTES_703RR_HEARTBEAT.profile!!
        assertFalse(normal.controlHeartbeat())
        assertTrue(alternate.controlHeartbeat())
        assertEquals(StreamProfile.easyConn(normal.width(), normal.height(), normal.fps(), normal.bitrate(),
            StreamProfile.Transport.PXC_HEARTBEAT_TCP), alternate)
        assertTrue(ZONTES_703RR.is703rr && ZONTES_703RR_HEARTBEAT.is703rr)
        assertFalse(ZONTES_368G.is703rr)
    }

    @Test fun firstChannelFailureSurvivesSecondaryCloseWithoutLeakingPayload() {
        val reports = mutableListOf<String>()
        val trace = PxcTrace { reports.add(it) }
        trace.negotiated(1024,426,2)
        trace.received(0x40)
        trace.received(0x70000000)
        trace.sentHeartbeat()
        trace.received(0x70000001)
        trace.frame(1, byteArrayOf(0,0,1,0x67,0,0,1,0x68,0,0,0,1,0x65))
        trace.frame(179, byteArrayOf())
        trace.failed(10921, EOFException("private ssid 192.168.3.1"))
        trace.failed(10920, SocketException("closed"))
        trace.frame(180, byteArrayOf())
        assertEquals(2, reports.size)
        val diag = ProjectionDiagnostics(pxcSummary = reports.last())
        val state = ProjectionState(model = ZONTES_703RR)
        val text = diag.summary(state, "Android")
        for (v in listOf("SPS/PPS/IDR", "1024×426", "已发 179 帧", "控制 1 / 媒体 1",
            "主动发送 1 / 收到应答 1", "媒体 10921 对端关闭")) assertTrue(text, v in text)
        for (v in listOf("private","192.168.","10920","closed")) assertFalse(v in text)
        assertNull(diag.begin("测试", false).pxcSummary)
        assertFalse("10921" in diag.summary(state.copy(model = ZONTES_368E), "Android"))
    }
}
