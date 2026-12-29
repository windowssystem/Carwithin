package com.example.carwithin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * v10 crash fix: stopInternal() interrupts the pxc-session pool; an interrupted probe wait
 * must end the loop instead of letting InterruptedException escape into the pool worker
 * (v9 escaped from the catch-block sleep and produced FATAL EXCEPTION: pxc-session).
 */
class PxcProbePacerTest {

    @Test
    fun pauseReturnsTrueWhenNotInterrupted() {
        assertTrue(PxcProbePacer.pause(1))
        assertFalse(Thread.currentThread().isInterrupted)
    }

    @Test
    fun pauseConsumesInterruptAndReportsStop() {
        Thread.currentThread().interrupt()
        try {
            assertFalse("interrupted wait must ask the loop to stop", PxcProbePacer.pause(60_000))
            assertTrue("interrupt flag must be restored", Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted() // clear the flag so the test runner thread stays clean
        }
    }

    /**
     * Same shape as probeLoop: a worker keeps pausing until told to stop. Interrupting it
     * must terminate the worker with no uncaught exception (the v9 failure mode).
     */
    @Test
    fun interruptedProbeLoopEndsWithoutUncaughtException() {
        val uncaught = AtomicReference<Throwable?>(null)
        val finished = CountDownLatch(1)
        val worker = Thread {
            try {
                repeat(30) {
                    if (!PxcProbePacer.pause(60_000)) return@Thread
                }
            } finally {
                finished.countDown()
            }
        }
        worker.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> uncaught.set(e) }
        worker.start()
        Thread.sleep(50)
        worker.interrupt()
        assertTrue("worker must stop promptly", finished.await(2, TimeUnit.SECONDS))
        worker.join(2_000)
        assertFalse(worker.isAlive)
        assertNull("InterruptedException must not escape the loop", uncaught.get())
        assertTrue("interrupt flag must survive on the worker", worker.isInterrupted)
    }
}
