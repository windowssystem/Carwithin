package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v14: the negotiated geometry must never be stale.
 *
 * v13 copied the size out of the session inside `PxcServer.awaitMediaReady()` only, and
 * MirrorSession called that method from the body of its wait loop. A dashboard that
 * connected before the loop ran left the encoder canvas at the 1280x720 placeholder, so
 * the 848x480 picture was magnified onto it and smeared while it moved.
 */
class PxcNegotiatedGeometryTest {

    @Test
    fun theLiveSizeIsUsedWhenAwaitMediaReadyNeverRan() {
        // The dashboard handshake completed before MirrorSession's wait loop started, so
        // nothing ever called awaitMediaReady(): the size must still be the live one.
        val geometry = PxcNegotiatedGeometry { PxcSession.MediaSize(800, 480, 30) }
        val size = geometry.current()
        assertEquals(800, size.width)
        assertEquals(480, size.height)
        assertEquals(30, size.fps)
    }

    @Test
    fun theLiveSizeWinsOverTheCachedOne() {
        var live = PxcSession.MediaSize(800, 480, 30)
        val geometry = PxcNegotiatedGeometry { live }
        assertEquals(800, geometry.sync().width)
        live = PxcSession.MediaSize(1280, 720, 30)
        assertEquals(1280, geometry.current().width)
        assertEquals(1280, geometry.sync().width)
        assertEquals(1280, geometry.cached.width)
    }

    @Test
    fun syncCopiesTheLiveSizeIntoTheCache() {
        val geometry = PxcNegotiatedGeometry { PxcSession.MediaSize(800, 480, 30) }
        assertEquals(800, geometry.cached.width)
        geometry.sync()
        assertEquals(800, geometry.cached.width)
        assertEquals(480, geometry.cached.height)
        assertEquals(30, geometry.cached.fps)
    }

    @Test
    fun anUnusableLiveSizeFallsBackToTheCache() {
        val geometry = PxcNegotiatedGeometry { PxcSession.MediaSize(0, 0, 0) }
        assertEquals(PxcNegotiatedGeometry.FALLBACK_WIDTH, geometry.current().width)
        assertEquals(PxcNegotiatedGeometry.FALLBACK_HEIGHT, geometry.current().height)
    }

    @Test
    fun thePlaceholderIsGone() {
        // The 1280x720 profile placeholder must not be the fallback any more.
        assertNotEquals(1280, PxcNegotiatedGeometry.FALLBACK_WIDTH)
        assertNotEquals(720, PxcNegotiatedGeometry.FALLBACK_HEIGHT)
        assertTrue(PxcNegotiatedGeometry.FALLBACK_WIDTH * PxcNegotiatedGeometry.FALLBACK_HEIGHT <= 800 * 480)
    }
}
