package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v11: a missing dashboard is a waiting state, not a session-ending failure. The retry
 * interval backs off 3/5/10 s and caps at 30 s, and the retry counter keeps increasing.
 */
class PxcDashboardWaitTest {

    @Test
    fun retryIntervalsBackOffAndCapAtThirtySeconds() {
        assertEquals(3_000L, PxcDashboardWait.delayMs(1))
        assertEquals(5_000L, PxcDashboardWait.delayMs(2))
        assertEquals(10_000L, PxcDashboardWait.delayMs(3))
        assertEquals(30_000L, PxcDashboardWait.delayMs(4))
        assertEquals(30_000L, PxcDashboardWait.delayMs(5))
        assertEquals(30_000L, PxcDashboardWait.delayMs(99))
        assertEquals("retry 0 is treated as the first attempt", 3_000L, PxcDashboardWait.delayMs(0))
    }

    @Test
    fun retryCounterIncrementsWithoutWrapping() {
        var retry = 0
        repeat(5) { index ->
            retry = PxcDashboardWait.nextRetry(retry)
            assertEquals(index + 1, retry)
        }
        assertEquals("saturate instead of wrapping negative", Int.MAX_VALUE, PxcDashboardWait.nextRetry(Int.MAX_VALUE))
    }

    @Test
    fun absentDashboardPlansWaitInsteadOfThrowing() {
        // target == null is the "no mDNS / no saved address / no gateway" absence path.
        val plan = PxcDashboardWait.plan(1, target = null)
        assertEquals(1, plan.retry)
        assertEquals(3_000L, plan.nextMs)
        assertTrue("UI must explain the wait", plan.message.contains("已重试 1 次"))
        assertTrue("log must carry retry and nextMs", plan.logDetail.contains("retry=1"))
        assertTrue("missing target must be reported as none", plan.logDetail.contains("target=none"))
    }

    @Test
    fun absenceLoopKeepsCountingAndCapsDelay() {
        var retry = 0
        val delays = arrayListOf<Long>()
        repeat(7) {
            val plan = PxcDashboardWait.plan(PxcDashboardWait.nextRetry(retry), target = null)
            retry = plan.retry
            delays += plan.nextMs
        }
        assertEquals(
            listOf(3_000L, 5_000L, 10_000L, 30_000L, 30_000L, 30_000L, 30_000L),
            delays,
        )
        assertEquals(7, retry)
    }

    @Test
    fun elapsedAttemptTimeIsSubtractedSoWaitLinesStayWithinThirtySeconds() {
        assertEquals(7_000L, PxcDashboardWait.remainingMs(10_000L, 3_000L))
        assertEquals("a long attempt must not add a full extra interval", 0L, PxcDashboardWait.remainingMs(30_000L, 37_000L))
        val plan = PxcDashboardWait.plan(4, target = "192.168.43.1:10921", elapsedMs = 6_000L)
        assertEquals(24_000L, plan.nextMs)
        assertTrue(plan.logDetail.contains("target=192.168.43.1:10921"))
    }
}
