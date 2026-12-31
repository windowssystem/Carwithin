package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class HonorStartupTest {
    private fun sample(w: Int = 848, h: Int = 480, outside: Int = 0, icon: Boolean = true, text: Boolean = true) =
        honorSplash(w, h) { x, y ->
            val dx = (x - w / 2) * 100 / h
            val dy = kotlin.math.abs(y - h / 2) * 100 / h
            when {
                icon && dx in -29..-17 && dy < 6 -> 0x3388ff
                text && dx in -10..29 && dy < 4 && dx % 2 == 0 -> 0xffffff
                else -> outside
            }
        }

    @Test fun requiresDarkSurroundIconAndText() {
        assertTrue(sample())
        assertTrue(sample(1024, 384))
        assertFalse(sample(icon = false))
        assertFalse(sample(text = false))
        assertFalse(sample(outside = 0x888888))
        assertFalse(honorSplash(848, 480) { _, _ -> 0 })
        assertFalse(honorSplash(320, 480) { _, _ -> error("portrait") })
    }

    @Test fun retriesOnlyOnceEvenIfFramesKeepArriving() {
        val first = HonorStartup(false)
        val second = HonorStartup(true)
        for (time in 0L..40_000L step 1000L) {
            assertEquals(if (time == 10_000L) HonorStartup.Action.RETRY else null, first.observe(time) { true })
            assertEquals(if (time == 10_000L) HonorStartup.Action.REPORT else null, second.observe(time) { true })
        }
        assertEquals(HonorStartup.Action.CLEARED, second.observe(41_000) { false })
    }

    @Test fun gapNormalFrameAndLateLogoDoNotRestartProjection() {
        val guard = HonorStartup(false)
        for (time in 0L..45_000L step 1000L) {
            if (time in 6000L..9000L) continue
            assertNull(guard.observe(time) { time != 18_000L && time != 23_000L })
        }
    }

    @Test fun pendingAndStalledOverridePreviouslySubmittedFrames() {
        val active = ProjectionState(model = InstrumentModel.NINEBOT_FIVE, connected = true,
            outputRunning = true, carLifeRunning = true,
            diagnostics = ProjectionDiagnostics(host = LocalCarLifeHost.HONOR, path = "直连", submitted = true))
        assertEquals("已提交仪表画面", active.receiverStatus)
        for (state in listOf(active.copy(honorStalled = true), active.copy(honorRetrying = true))) {
            assertTrue(state.receiverStatus.contains("荣耀"))
            assertEquals(state.receiverStatus, state.diagnostics.stage(state))
        }
    }
}
