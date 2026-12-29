/*
 * PXC server adapter for MirrorSession.
 * Protocol facts re-implemented from App/PxcConnection.swift (GPL-3.0, same repository).
 */
package com.example.carwithin

import android.content.Context

internal class PxcServer(
    context: Context,
    private val logger: PxcLog,
    manualIp: String?,
    private val onLog: (String) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private val resolvedManualIp = requireNotNull(manualIp)
    private val session = PxcSession(appContext.packageName, { PxcIdentity.get(appContext) }, logger, resolvedManualIp, onLog)

    /**
     * v14: the negotiated geometry is read live from the session.
     *
     * v13 copied it into fields that only [awaitMediaReady] filled. MirrorSession calls
     * that method from the body of its wait loop, so a dashboard that connected before the
     * loop ran left the size at the 1280x720 placeholder and the encoder magnified the
     * 848x480 picture onto that canvas. The size is now always the live one; the cached
     * copy is only the fallback for a session without a config-capture yet.
     */
    private val negotiated = PxcNegotiatedGeometry { session.negotiatedSize() }

    fun negotiatedWidth(): Int = negotiated.current().width
    fun negotiatedHeight(): Int = negotiated.current().height
    fun negotiatedFps(): Int = negotiated.current().fps

    /**
     * v14: copies the live negotiated geometry into the cache and returns it.
     *
     * MirrorSession calls this once the dashboard is ready, whether or not the wait loop
     * ever ran [awaitMediaReady].
     */
    fun refreshNegotiated(): PxcSession.MediaSize = negotiated.sync()

    /**
     * v11: starts listeners and the background connect/retry worker, then returns.
     * Dashboard absence is not fail-fast anymore; call [awaitMediaReady] in a loop.
     */
    fun startAndRemember(localIp: String) {
        logger.log("INFO", "PXC_SERVER", "startAndRemember localIp=$localIp manualIp=${resolvedManualIp ?: ""}")
        session.start(localIp)
    }

    /**
     * Waits up to [timeoutMs] for the dashboard handshake. On success the negotiated
     * geometry is copied out and the target is remembered.
     */
    fun awaitMediaReady(timeoutMs: Long): Boolean {
        val ready = session.awaitMediaReady(timeoutMs)
        if (ready) {
            negotiated.sync()
        }
        return ready
    }

    /** v11: retries spent waiting for the dashboard, for the UI status line. */
    fun waitRetries(): Int = session.waitRetries()

    fun awaitFrameRequest(timeoutMs: Long): Boolean = session.consumeFrameRequest(timeoutMs)
    /** v9 non-consuming peek: gates encoder submits so nothing encodes without a poll. */
    fun hasPendingFrameRequest(): Boolean = session.hasFrameRequest()
    /** True once per media command 112: serve a brand-new IDR before anything else. */
    fun consumeFreshIdrResetRequest(): Boolean = session.consumeFreshIdrResetRequest()
    fun mediaReadyElapsedMs(): Long = session.mediaReadyElapsedMs()
    fun lastControlCmdStr(): String = session.lastControlCmdStr()
    fun lastAuxCmdStr(): String = session.lastAuxCmdStr()

    fun sendAvc(annexB: ByteArray) = session.sendAnnexB(annexB)

    fun checkHealth() = session.checkHealth()

    fun isMediaReady(): Boolean = session.isMediaReady()

    fun sentFrames(): Int = session.sentFrames()

    fun lastTarget(): String = session.lastTarget()

    fun stop() {
        logger.log("INFO", "PXC_SERVER", "stop requested framesSent=${session.sentFrames()} target=${session.lastTarget()}")
        session.stop()
    }
}
