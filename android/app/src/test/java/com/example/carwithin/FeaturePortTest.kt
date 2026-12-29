package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject

class FeaturePortTest {
    @Test fun slowSamplesReduceRateAndGoodSamplesRecover() {
        val q = NinebotQuality()
        q.sample(150,0)
        assertEquals(1500000,q.rate(1500000))
        q.sample(160,1000)
        assertEquals(1200000,q.rate(1500000))
        assertEquals(70,q.quality(80))
        repeat(6) { q.sample(30,2000L+1000*it) }
        assertEquals(1500000,q.rate(1500000))
        val report = ByteArray(32).apply { this[0]=129.toByte(); this[1]=201.toByte(); this[3]=7; this[12]=13 }
        assertFalse(q.report(report.copyOf(31),10000))
        assertTrue(q.report(report,10000))
        assertFalse(q.report(report,10500))
        assertEquals(70,q.quality(80))
        report[8]=1
        assertFalse(q.report(report,13000))
    }

    @Test fun browserOnlyAcceptsLocalWifiAdapters() {
        fun valid(iface: String, address: String) = browserHotspot(iface,InetAddress.getByName(address) as Inet4Address)
        assertTrue(valid("ap0","192.168.43.1"))
        assertTrue(valid("swlan1","172.20.10.1"))
        assertTrue(valid("wlan0","10.3.0.1"))
        for (name in listOf("tun0","rmnet0","p2p0","usb0","lo")) assertFalse(valid(name,"10.0.0.1"))
        assertFalse(valid("ap1","127.0.0.1"))
        assertFalse(valid("ap1","8.8.8.8"))
    }

    @Test fun dashboardTouchUsesOnePointerAndReleasesOutside() {
        val list = mutableListOf<Int>()
        val touch = DashboardTouch { action,_,_ -> list.add(action) }
        fun event(action: Int, id: Int=0, x: Int=120) {
            val raw = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN).putShort(action.toShort())
                .putShort(x.toShort()).putShort(55).putShort(id.toShort()).array()
            touch.receive(raw,false) { a,b -> if (a<800) a/800f to b/480f else null }
        }
        event(3); event(2); event(2,1); event(3); event(1,1); event(1)
        event(2); event(3,x=801); touch.release()
        assertEquals(listOf(0,2,1,0,1),list)
        assertEquals(87,dashboardButton(byteArrayOf(0x41,0x10,2,0)))
        assertEquals(85,dashboardButton("""{"code":"0x1040","type":2}""".toByteArray()))
        assertEquals(HandlebarAction.OK,HandlebarAction.dashboard(dashboardButton(byteArrayOf(7,17,2,0))!!))
        assertEquals(HandlebarAction.VOICE,HandlebarAction.dashboard(dashboardButton(byteArrayOf(7,17,4,0))!!))
        assertNull(dashboardButton(byteArrayOf(0x41,0x10,1,0)))
    }

    @Test fun vehiclePresetsUseIndependentTransports() {
        val v = InstrumentModel.VOGE_250RR.profile!!
        val t = InstrumentModel.TAILING_SEVEN.profile!!
        assertFalse(v.easyConn())
        assertFalse(t.easyConn())
        assertTrue(InstrumentModel.TAILING.p2pOnly)
        assertTrue(InstrumentModel.TAILING_SEVEN.supportsAp)
        assertEquals(1024,t.width())
        assertEquals(600,t.height())
        assertEquals(800,v.width())
        assertEquals(480,v.height())
        assertEquals(800 to 480,cachedInstrumentSize("800x480"))
        assertNull(cachedInstrumentSize("8192x480"))
        assertNull(cachedInstrumentSize("801x480"))
    }

    @Test fun acceptsIosExamplesAndRejectsPublicDestinations() {
        val dir = File("../../Examples/VehiclePresets")
        val profiles = dir.listFiles().orEmpty().filter { it.extension=="cwprofile" }.flatMap { readVehicleProfiles(it.readText()) }
        assertTrue(profiles.size >= 5)
        val declared = profiles.first { it.rules != null }
        val invalid = JSONObject(declared.raw.toString()).put("address","8.8.8.8")
        assertTrue(runCatching { VehicleProfile(invalid) }.isFailure)
        invalid.put("address","192.168.50.20").getJSONObject("protocolRules").put("chunkBytes",65535)
        assertTrue(runCatching { VehicleProfile(invalid) }.isFailure)
        assertTrue(runCatching { readVehicleProfiles(" ".repeat(32769)) }.isFailure)
    }
}
