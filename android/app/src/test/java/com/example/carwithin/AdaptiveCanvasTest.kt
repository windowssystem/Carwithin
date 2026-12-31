package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class AdaptiveCanvasTest {
    @Test fun resizingClosesOldMp4AndDeliversANewHeader() {
        val avc = BrowserAvcFeed()
        val sps = byteArrayOf(0,0,0,1,103,66,0,30)
        val pps = byteArrayOf(0,0,0,1,104,1)
        val frame = byteArrayOf(0,0,0,1,101,1)
        val old = avc.join()
        avc.offer(frame, true, sps, pps, 848, 480, 1000)
        assertTrue(old.started)
        val next = avc.join()
        avc.offer(frame, true, sps, pps, 1376, 980, 2000)
        assertTrue(old.closed)
        assertEquals(0, old.packets.remove().size)
        assertFalse(next.closed)
        assertTrue(next.packets.remove().size > 6)
        assertTrue(next.packets.remove().isNotEmpty())
    }

    @Test fun initialBrowserCanvasUses720pWithoutChangingInstrumentDefaults() {
        assertEquals(1280 to 720, DEFAULT_BROWSER_CANVAS)
        assertNull(savedBrowserCanvas(null))
        assertNull(savedBrowserCanvas("0×720"))
        assertNull(savedBrowserCanvas("bad"))
        assertEquals(1066 to 600, savedBrowserCanvas("1066×600"))
        assertEquals(1854 to 944, savedBrowserCanvas("1855×945"))
        assertEquals(848 to 480, instrumentCanvas(StreamProfile.defaults(), OutputDisplayArea()))
    }

    @Test fun followViewportButIgnoreMinorResize() {
        assertEquals(1376 to 980, browserCanvasSize(1377, 981))
        assertEquals(1854 to 944, browserCanvasSize(1854, 944))
        assertTrue(needsCanvasChange(848 to 480, 1376 to 980))
        assertTrue(needsCanvasChange(1376 to 980, 1854 to 944))
        assertFalse(needsCanvasChange(1854 to 944, 1854 to 934))
        assertFalse(needsCanvasChange(1920 to 1080, 1280 to 720))
        assertTrue(needsCanvasChange(848 to 480, 1920 to 1080))
        assertNull(browserCanvasSize(0, 982))
    }

    @Test fun browserLabelSeparatesLivePictureFromNextStart() {
        val live = ProjectionState(pictureReady = true, browserUrl = "local", width = 848, height = 480)
        assertEquals("CarLife 画面 848×480", browserCanvasLabel(live))
        val pending = live.copy(nextBrowserCanvas = 1280 to 720)
        assertTrue(browserCanvasLabel(pending)!!.contains("重新启动 CarLife 后将尝试 1280×720"))
        assertEquals("CarLife 画面 1280×720", browserCanvasLabel(pending.copy(width = 1280, height = 720)))
        assertNull(browserCanvasLabel(pending.copy(pictureReady = false)))
        assertNull(browserCanvasLabel(pending.copy(browserUrl = null)))
    }

    @Test fun manualResizeRequiresActiveSupportedBrowserHost() {
        val live = ProjectionState(pictureReady = true, browserUrl = "local", carLifeRunning = true,
            diagnostics = ProjectionDiagnostics(LocalCarLifeHost.OPPO), nextBrowserCanvas = 1280 to 720)
        assertTrue(live.canApplyBrowserCanvas())
        val jovi = live.copy(diagnostics = ProjectionDiagnostics(LocalCarLifeHost.VIVO_JOVI))
        assertTrue(jovi.canApplyBrowserCanvas())
        val adjusted = jovi.copy(nextBrowserCanvas = null, adjustedBrowserRequest = 2560 to 1440,
            width = 1920, height = 1080)
        assertFalse(adjusted.canApplyBrowserCanvas())
        assertTrue(browserCanvasLabel(adjusted)!!.contains("1920×1080"))
        assertTrue(browserCanvasLabel(jovi)!!.contains("开始连接"))
        assertFalse(jovi.copy(browserUrl = null).canApplyBrowserCanvas())
        assertFalse(jovi.copy(carLifeRunning = false).canApplyBrowserCanvas())
        assertFalse(jovi.copy(model = InstrumentModel.CFMOTO_800NK_STANDARD).canApplyBrowserCanvas())
        assertTrue(browserCanvasLabel(live)!!.contains("浏览器目标 1280×720"))
        assertFalse(live.copy(pictureReady = false).canApplyBrowserCanvas())
        assertFalse(live.copy(nextBrowserCanvas = live.width to live.height).canApplyBrowserCanvas())
        assertFalse(live.copy(diagnostics = ProjectionDiagnostics(LocalCarLifeHost.BAIDU_CARLIFE)).canApplyBrowserCanvas())
        assertFalse(live.copy(model = InstrumentModel.CFMOTO_800NK_STANDARD).canApplyBrowserCanvas())
    }

    @Test fun largerBrowserCanvasKeepsAspectAndCanFallBackForOtherHosts() {
        assertEquals(2560 to 1440, browserCanvasSize(2560, 1440))
        assertEquals(2560 to 1440, browserCanvasSize(3840, 2160))
        assertEquals(2560 to 1080, browserCanvasSize(2560, 1080))
        assertEquals(1920 to 1080, savedBrowserCanvas("2560×1440", allowQhd = false))
        assertTrue((2560 to 1440).requiresQhd())
        assertFalse((1920 to 1080).requiresQhd())
    }

    @Test fun manualConfirmationHasTimeBeforeRollback() {
        assertEquals(30000L, browserRetryDelay(LocalCarLifeHost.VIVO_JOVI))
        assertEquals(8000L, browserRetryDelay(LocalCarLifeHost.OPPO))
        assertEquals(8000L, browserRetryDelay(LocalCarLifeHost.BAIDU_CARLIFE))
    }

    @Test fun joviAcceptsCallsWithoutAssumingMusicPlayback() {
        assertTrue(isJoviBluetoothOutput(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertFalse(isBluetoothMedia(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(isJoviBluetoothOutput(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertFalse(isJoviBluetoothOutput(android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
    }

    @Test fun ownershipExpiresWhenPrimaryStopsReporting() {
        val owner = BrowserScreenOwner()
        assertTrue(owner.accepts("A", 0))
        assertFalse(owner.accepts("B", 5000))
        assertTrue(owner.accepts("A", 7000))
        assertFalse(owner.accepts("B", 15000))
        assertTrue(owner.accepts("B", 20000))
        assertFalse(owner.accepts("A", 21000))
    }

    @Test fun nativeAndNegotiatedPanelGeometry() {
        val five = StreamProfile.defaults()
        assertEquals(848 to 480, instrumentCanvas(five, OutputDisplayArea()))
        assertEquals(1024 to 600, instrumentCanvas(StreamProfile.sevenInch(), OutputDisplayArea()))
        assertEquals(800 to 384, instrumentCanvas(five, OutputDisplayArea(),800,384))
        assertEquals(480 to 800, instrumentCanvas(five, OutputDisplayArea(),480,800))
        assertEquals(800 to 440, instrumentCanvas(five, OutputDisplayArea(24,24,10,30)))
    }
}
