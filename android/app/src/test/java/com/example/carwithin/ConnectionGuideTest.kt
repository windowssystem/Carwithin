package com.example.carwithin

import com.example.carwithin.InstrumentModel.*
import org.junit.Assert.*
import org.junit.Test

class ConnectionGuideTest {
    @Test fun idleSelectionIsIndependentOfOutstandingLinks() {
        val idle = ProjectionState(model = NINEBOT_FIVE)
        assertTrue(idle.copy(connected = true).canChangeModel)
        assertTrue(idle.copy(connecting = true).canChangeModel)
        assertFalse(idle.copy(carLifeRunning = true).canChangeModel)
        assertFalse(idle.copy(outputRunning = true, testPattern = true).canChangeModel)
    }

    @Test fun directOnlyProfilesNeverOfferQrOrAp() {
        val direct = setOf(NINEBOT_JPEG, NINEBOT_FIVE, NINEBOT_SEVEN, TAILING)
        assertEquals(direct, InstrumentModel.values().filter { it.p2pOnly }.toSet())
        direct.forEach {
            assertTrue(it.supportsPeer)
            assertFalse(it.supportsAp || it.hasInstrumentQr)
            assertFalse(it.acceptsHotspot("DIRECT-9c4hIpQe5", "192.168.49.1", null))
            assertTrue(it.usage.contains("P2P"))
        }
        assertTrue(NINEBOT_FIVE.usage.contains("P 键"))
        assertFalse(TAILING.usage.contains("车辆配对"))
        assertFalse(BROWSER.usage.contains("P2P"))
    }

    @Test fun specialTopologiesDoNotGetGenericConnectionActions() {
        for (model in InstrumentModel.values()) {
            assertTrue(model.setup.isNotBlank())
            if (model.usesYadea) {
                assertTrue(model.supportsAp && model.usesNamedAp)
                assertFalse(model.supportsPeer || model.hasInstrumentQr || model.matchesP2p("unknown", true))
            } else if (model == BROWSER || model.usesEasyConnBle || model == InstrumentModel.TIANYING_TA150 || model == ZONGSHEN_RC401) {
                assertFalse(model.supportsAp || model.supportsPeer || model.hasInstrumentQr)
                assertFalse(model.matchesP2p("unknown", true))
            } else if (model.apOnly) {
                assertTrue(model.supportsAp)
                assertFalse(model.supportsPeer || model.matchesP2p("SmartWF-DEMO", true))
            } else if (!model.p2pOnly) {
                assertTrue(model.supportsAp && model.supportsPeer)
            }
        }
        assertTrue(CFMOTO_800MTX.hasInstrumentQr)
        assertFalse(KOVE_625X.hasInstrumentQr)
    }

    @Test fun existingNetworkStillRequiresMatchingNameAndGateway() {
        assertFalse(ZEEHO.acceptsHotspot("home", "192.168.1.1", null))
        assertTrue(ZEEHO.acceptsHotspot("ZEEHO-123abc", "192.168.1.1", null))
        assertFalse(QJ_SAISA_450.acceptsHotspot("qj_moto_P2P_4410", "192.168.1.1", null))
        assertTrue(QJ_SAISA_550_ES.acceptsHotspot("qj_moto_P2P_4410", "192.168.1.1", null))
        assertFalse(HONDA_NWF150.acceptsHotspot("NWF150-123456", "192.168.1.1", null))
        assertFalse(CFMOTO_450MT.acceptsHotspot(null, "192.168.1.1", ""))
        assertFalse(CFMOTO_450MT.acceptsHotspot(null, "192.168.1.1", "192.168.0.1"))
        assertTrue(CFMOTO_450MT.acceptsHotspot(null, "192.168.1.1", "192.168.1.1"))
    }

    @Test fun groupOwnerRequiresExactNameAndRealAddress() {
        val name = "DIRECT-9c4hIpQe5"
        val owner = Target(name, "12:34:56:78:90:ab")
        assertTrue(owner.matchesOwner(name, null, owner.mac()))
        assertFalse(owner.matchesOwner(name, null, "12:34:56:78:90:ac"))
        assertFalse(owner.matchesOwner(name.dropLast(1), null, owner.mac()))
        for (address in listOf("02:00:00:00:00:00", "00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF")) {
            assertTrue(runCatching { Target(name, address) }.isFailure)
        }
    }

    @Test fun maskedIdentifiersAreNeverUsableForAutoConnect() {
        val mac = "12:34:56:78:90:ab"
        assertNull(hotspotIdentity(null, mac, "192.168.1.1"))
        assertNull(hotspotIdentity("<unknown ssid>", mac, "192.168.1.1"))
        assertNull(hotspotIdentity("example", "02:00:00:00:00:00", "192.168.1.1"))
        val id = hotspotIdentity("example", mac, "192.168.1.1")
        assertNotNull(id)
        assertNotEquals(id, hotspotIdentity("example", "12:34:56:78:90:ac", "192.168.1.1"))
        assertNotEquals(id, hotspotIdentity("example-2", mac, "192.168.1.1"))
        assertNotEquals(id, hotspotIdentity("example", mac, "192.168.0.1"))
    }

    @Test fun phonePreviewAndSendingAreNotDashboardReplies() {
        val running = ProjectionState(model = NINEBOT_FIVE, connected = true, outputRunning = true, outputStartedMs = 1000, pictureReady = true)
        assertTrue(running.dashboardReply(1100)!!.contains("等待"))
        assertEquals(NO_REPLY, running.dashboardReply(7100))
        val replied = running.copy(lastReplyMs = 8010)
        assertTrue(replied.dashboardReply(8500)!!.contains("仪表已回应"))
        assertEquals(NO_REPLY, replied.dashboardReply(15000))
        assertNull(replied.copy(outputRunning = false).dashboardReply(8500))
        assertNull(running.copy(model = TAILING).dashboardReply(7500))
    }
}
