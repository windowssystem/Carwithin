package com.example.carwithin

import com.example.carwithin.InstrumentModel.*
import org.junit.Assert.*
import org.junit.Test
import java.net.Inet4Address

class InstrumentDiscoveryTest {
    private val a = Target("DIRECT-c7A001", "12:34:56:78:90:aa")
    private val b = Target(a.name(), "12:34:56:78:90:bb")
    private fun ap(name: String?, mac: String? = a.mac(), gateway: String = "192.168.0.1", internet: Boolean = false): Hotspot {
        val ip = Inet4Address.getByName(gateway) as Inet4Address
        return Hotspot(P2pController.Route(null, "wifi", ip, ip, null), name, mac, gateway, internet)
    }

    @Test fun ninebotNamesDoNotSelectSize() {
        for (name in listOf(a.name(), "C7Ab12", "DIRECT-082gAb123456", "DIRECT-9c4hA901")) {
            val family = instrumentFamily(name)
            assertEquals(InstrumentFamily.NINEBOT, family)
            assertEquals(setOf(NINEBOT_JPEG, NINEBOT_FIVE, NINEBOT_SEVEN), InstrumentModel.entries.filter { family!!.includes(it) }.toSet())
        }
        assertNull(instrumentFamily("DIRECT-ABCD1234"))
        assertNull(instrumentFamily("DIRECT-082gAb12"))
        assertNull(instrumentFamily(null))
    }

    @Test fun sharingANameFamilyCannotPickAVehicle() {
        val family = instrumentFamily("ZEEHO-aabbcc")!!
        assertTrue(family.includes(QJ_SAISA_450))
        assertTrue(family.includes(ZEEHO_AE2))
        assertFalse(family.includes(TAILING))
        val tl = instrumentFamily("TL-DASH-012abc")!!
        assertTrue(tl.includes(TAILING))
        assertTrue(tl.includes(TAILING_SEVEN))
        assertFalse(IMPORTED.acceptsPeer(a))
        assertFalse(BROWSER.acceptsPeer(a))
        assertFalse(TAILING.acceptsPeer(a))
    }

    @Test fun existingGroupWinsAndNoPartialIdentityMatch() {
        assertNull(exactPeer(a, b, listOf(a)))
        assertNull(exactPeer(null, a, listOf(a)))
        assertNull(exactPeer(a, null, listOf(b)))
        assertNull(exactPeer(a, null, listOf(Target("DIRECT-c7A002", a.mac()))))
        assertEquals(a, exactPeer(a, null, listOf(b, a)))
        assertEquals(a, exactPeer(a, a, emptyList()))
    }

    @Test fun multiVehicleHistoryPreservesNamesAndSelectionOrder() {
        val other = Target("abc|def", "12:34:56:78:90:cc")
        val saved = rememberTarget(listOf(a, other, b), b)
        assertEquals(listOf(b, a, other), decodePeerHistory(encodePeerHistory(saved) + "bad"))
        assertEquals(10, (0..15).fold(emptyList<Target>()) { list, i -> rememberTarget(list, Target("device$i", a.mac())) }.size)
    }

    @Test fun knownHotspotNeedsExactIdentityAndModel() {
        val panel = ap("NWF150-12AB56")
        assertEquals(panel.gateway, HONDA_NWF150.quickAddress(panel))
        assertNotEquals(panel.identity, ap(panel.ssid, b.mac()).identity)
        assertNull(HONDA_NWF150.quickAddress(ap(panel.ssid, gateway = "192.168.2.1")))
        assertNull(HONDA_NWF150.quickAddress(ap("Home")))
        assertNull(HONDA_NWF150.quickAddress(ap(panel.ssid, null)))
        assertNull(HONDA_NWF150.quickAddress(ap(null)))
    }

    @Test fun changingInternetValidationDoesNotChangeIdentity() {
        val verified = ap("Panel")
        assertTrue(verified.sameNetwork(ap("Panel", internet = true)))
        assertFalse(verified.sameNetwork(ap("Panel", b.mac()), true))
        assertFalse(verified.sameNetwork(ap("Other"), true))
        assertFalse(verified.sameNetwork(ap("Panel", gateway = "192.168.1.1"), true))
        assertFalse(verified.sameNetwork(null, true))
        assertFalse(verified.sameNetwork(ap(null, null), true))
    }

    @Test fun unverifiedCommonGatewayAndSpecialModesAreExcluded() {
        val router = ap("Router", internet = true)
        assertNull(CFMOTO_450MT.quickAddress(router))
        assertNull(NINEBOT_FIVE.quickAddress(router))
        assertNull(ZONGSHEN_RC401.quickAddress(router))
        assertNull(IMPORTED.quickAddress(router))
        assertNull(KOVE_800X_TRAVEL_2024.quickAddress(router))
        assertEquals("192.168.0.1", CFMOTO_450MT.quickAddress(ap("Panel")))
    }

    @Test fun unknownPeerIsManualOnlyAndCannotReplaceSavedVehicle() {
        val changed = Target("NewName", a.mac())
        val live = ProjectionState(model = NINEBOT_FIVE, existingPeer = changed)
        assertTrue(live.canManuallySelect(changed))
        assertFalse(live.canManuallySelect(a))
        assertFalse(live.canManuallySelect(Target(changed.name(), b.mac())))
        assertFalse(live.copy(existingPeer = null).canManuallySelect(changed))
        assertFalse(NINEBOT_FIVE.canRememberPeer(changed))
        assertTrue(NINEBOT_FIVE.canRememberPeer(a))
        assertFalse(NINEBOT_FIVE.acceptsPeer(changed))
    }

    @Test fun manualSelectionCannotOverrideTransportOrActiveSession() {
        val live = ProjectionState(model = NINEBOT_FIVE, existingPeer = a)
        for (model in listOf(WUYANG_NWT150_COMPAT, SYM_CRUISYM_250_2026, BROWSER, TAILING, ZEEHO))
            assertFalse(live.copy(model = model).canManuallySelect(a))
        for (busy in listOf(live.copy(connecting = true), live.copy(connected = true),
            live.copy(outputRunning = true), live.copy(wakingVehicle = true), live.copy(pendingCarLifeStart = true)))
            assertFalse(busy.canManuallySelect(a))
    }

    @Test fun hotspotNamesOnlySuggestNamedProfilesAndKeepBothRadios() {
        val first = PanelAp("NWF150-12AB56", a.mac())
        val other = first.copy(bssid = b.mac())
        val router = PanelAp("Home", b.mac())
        assertEquals(listOf(first, other, router), nearbyHotspots(
            listOf(router, first, other, first, PanelAp("", "")), HONDA_NWF150))
        assertEquals(listOf(HONDA_NWF150), suggestedApModels(first.ssid))
        assertTrue(suggestedApModels(router.ssid).isEmpty())
        assertFalse(NINEBOT_FIVE in suggestedApModels(a.name()))
        assertFalse(NINEBOT_FIVE.supportsAp)
    }

    @Test fun stationConnectionIsVisibleWithoutRequiringItsName() {
        assertTrue(CurrentWifi(0).title.contains("未检测到"))
        assertEquals("Wi-Fi 已连接 · 名称不可见", CurrentWifi(1).title)
        assertEquals("已连接 · Panel", CurrentWifi(1, "Panel").title)
        assertFalse(CurrentWifi(2, "Panel").title.contains("Panel"))
    }

    @Test fun externalGroupIsReusedOnlyWhenExactAndDoesNotAuthorizeOtherPeers() {
        val live = ProjectionState(model = NINEBOT_FIVE, existingPeer = a)
        assertTrue(live.canManuallySelect(a))
        assertFalse(live.canManuallySelect(b))
        assertNull(exactPeer(b, a, listOf(b)))
        assertNull(NINEBOT_FIVE.quickAddress(ap("Panel")))
        assertNull(HONDA_NWF150.quickAddress(ap(null)))
    }

    @Test fun connectionHintsCoverSingleAndDualModes() {
        assertTrue(NINEBOT_FIVE.discoveryHint().contains("仅支持直连"))
        assertTrue(SYM_HUSKY150_2026.discoveryHint().contains("仅支持热点"))
        assertTrue(ZEEHO.discoveryHint().contains("优先使用直连"))
        assertTrue(BROWSER.discoveryHint().contains("尺寸"))
    }

    @Test fun waitForWifiAndStableP2pAfterToggle() {
        assertEquals(PeerRecoveryStep.WAIT, peerRecoveryStep(1000, 2800, 0, false))
        assertEquals(PeerRecoveryStep.WAIT, peerRecoveryStep(1000, 6000, -1, true))
        assertEquals(PeerRecoveryStep.WAIT, peerRecoveryStep(1000, 7200, 7100, true))
        assertEquals(PeerRecoveryStep.RECONNECT, peerRecoveryStep(1000, 8900, 7100, true))
        assertEquals(PeerRecoveryStep.RECONNECT, peerRecoveryStep(1000, 2800, 0, true))
        assertEquals(PeerRecoveryStep.EXPIRED, peerRecoveryStep(1000, 31000, 30500, true))
    }

    @Test fun selectingHonorBeforeBindingShouldNotStartAHostSession() {
        val live = ProjectionState(model = NINEBOT_FIVE)
        assertTrue(live.waitForInstrumentSelection())
        assertTrue(live.copy(model = HONDA_NWF150).waitForInstrumentSelection())
        assertFalse(live.copy(connected = true).waitForInstrumentSelection())
        assertFalse(live.copy(model = BROWSER).waitForInstrumentSelection())
    }

    @Test fun commonDevicesDoNotBuryTheMatchingPeer() {
        val other = Target("Android", b.mac())
        val tailing = Target("TL-DASH-012abc", "12:34:56:78:90:cc")
        assertEquals(listOf(a,tailing,other),prioritizedPeers(NINEBOT_FIVE, listOf(other,tailing,a)))
        assertEquals(listOf(tailing,a,other),prioritizedPeers(BROWSER, listOf(other,tailing,a)))
    }
}
