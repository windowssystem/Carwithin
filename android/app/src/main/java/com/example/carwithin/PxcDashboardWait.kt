/*
 * v11: dashboard-absence waiting policy.
 *
 * Before v11 a missing dashboard ended the whole MirrorSession after the 20 s
 * negotiation window, which looked like "投上去没一会儿又退出来了". The local CarLife
 * preview does not need the dashboard, so the session now stays alive and retries in
 * the background: 3 s -> 5 s -> 10 s -> 30 s, then every 30 s forever, until the user
 * stops or the dashboard shows up. Pure JVM so the policy is unit-testable.
 */
package com.example.carwithin

internal data class PxcWaitPlan(
    /** 1-based retry number shown in logs and the UI. */
    val retry: Int,
    /** Sleep left before the next attempt, already taking the failed attempt into account. */
    val nextMs: Long,
    /** UI-facing line: waiting is a state, never a session-ending failure. */
    val message: String,
    /** Diagnostics detail for the PXC_WAIT_DASHBOARD line. */
    val logDetail: String,
)

internal object PxcDashboardWait {
    /** Retry intervals after attempt #1, #2, ...; the last value repeats forever. */
    private val intervalsMs = longArrayOf(3_000L, 5_000L, 10_000L, 30_000L)

    /** @param retry 1-based retry number (1 => 3 s). Values below 1 use the first interval. */
    fun delayMs(retry: Int): Long =
        intervalsMs[(retry.coerceAtLeast(1) - 1).coerceAtMost(intervalsMs.lastIndex)]

    /** Next retry number; saturates instead of wrapping after Int.MAX_VALUE. */
    fun nextRetry(retry: Int): Int =
        if (retry >= Int.MAX_VALUE) Int.MAX_VALUE else retry + 1

    /**
     * Sleep left after an attempt that already took [elapsedMs]. Counting the interval
     * from the attempt start keeps the gap between PXC_WAIT_DASHBOARD lines <= 30 s even
     * when mDNS resolution (up to 6 s) or a probe timeout (up to 7 s) eats the interval.
     */
    fun remainingMs(intervalMs: Long, elapsedMs: Long): Long =
        (intervalMs - elapsedMs).coerceAtLeast(0L)

    /** UI line; retry=1 means "已重试 1 次". */
    fun waitMessage(retry: Int): String =
        "等待仪表…已重试 $retry 次（确认热点与仪表投屏页）"

    /** One diagnostics line per retry; the backoff itself keeps this throttled. */
    fun logDetail(retry: Int, nextMs: Long, target: String?): String =
        "retry=$retry nextMs=$nextMs target=${target ?: "none"}"

    /**
     * Plans the wait after an absent or unanswered dashboard. A null [target] is the
     * "no mDNS / no saved address / no gateway" case and still yields a wait plan.
     */
    fun plan(retry: Int, target: String?, elapsedMs: Long = 0L): PxcWaitPlan {
        val number = retry.coerceAtLeast(1)
        val nextMs = remainingMs(delayMs(number), elapsedMs)
        return PxcWaitPlan(
            retry = number,
            nextMs = nextMs,
            message = waitMessage(number),
            logDetail = logDetail(number, nextMs, target),
        )
    }
}
