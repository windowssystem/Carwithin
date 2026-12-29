/*
 * v10: interruptible wait between PXC probe attempts.
 *
 * stopInternal() shuts the session pool down with shutdownNow(), which interrupts the
 * pxc-session workers. v9 slept inside probeLoop's catch block without handling
 * InterruptedException; when the interrupt flag was already set the sleep threw out of
 * probeLoop into the pool worker and killed the process (FATAL EXCEPTION: pxc-session).
 *
 * pause() swallows the interrupt, restores the interrupt flag and tells the loop to stop,
 * so an interrupted probe loop always ends normally.
 */
package com.example.carwithin

internal object PxcProbePacer {
    /** @return true to keep probing, false when the thread was interrupted and must stop. */
    fun pause(ms: Long): Boolean = try {
        Thread.sleep(ms)
        true
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }
}
