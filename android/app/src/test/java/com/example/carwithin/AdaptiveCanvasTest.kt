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
