/*
 * The media geometry the dashboard negotiated.
 */
package com.example.carwithin

/**
 * v14: the negotiated media geometry.
 *
 * The size always comes from the live session; the cached copy is only the fallback for a
 * session that has not received a config-capture yet.
 *
 * v13 copied the size out of the session inside `awaitMediaReady()` alone, and
 * MirrorSession only called that method from the body of its wait loop. A dashboard that
 * connected before the loop ran left the encoder canvas at the 1280x720 placeholder, so
 * the 848x480 picture was magnified onto it and smeared while it moved.
 */
internal class PxcNegotiatedGeometry(private val source: () -> PxcSession.MediaSize) {

    /** The last size copied out of the session; the fallback before a config-capture. */
    @Volatile
    var cached: PxcSession.MediaSize = PxcSession.MediaSize(FALLBACK_WIDTH, FALLBACK_HEIGHT, FALLBACK_FPS)
        private set

    /** Copies the live size into the cache and returns it. */
    fun sync(): PxcSession.MediaSize {
        val live = source()
        if (isUsable(live)) cached = live
        return cached
    }

    /** The live size when the session has one, otherwise the cached size. */
    fun current(): PxcSession.MediaSize {
        val live = source()
        return if (isUsable(live)) live else cached
    }

    private fun isUsable(size: PxcSession.MediaSize): Boolean =
        size.width > 0 && size.height > 0 && size.fps > 0

    companion object {
        /** The panel size the capture payload carries; never the 1280x720 placeholder. */
        const val FALLBACK_WIDTH = 800
        const val FALLBACK_HEIGHT = 480
        const val FALLBACK_FPS = 30
    }
}
