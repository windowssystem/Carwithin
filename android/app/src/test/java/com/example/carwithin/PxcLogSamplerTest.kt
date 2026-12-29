package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v9 log downsampling.
 *
 * Aux 114 arrives at 60-70 Hz and must not produce a line per frame; the same holds for
 * aux 64 and the 0x70000000/0x70000001 control heartbeats. Real control commands keep
 * their per-line record.
 */
class PxcLogSamplerTest {

    @Test
    fun aux114LogsOnlyEvery300thPoll() {
        val sampler = PxcLogSampler()
        val logged = mutableListOf<Long>()
        for (i in 1..900) {
            val sample = sampler.onFrame(PxcProtocol.AUX_DATA_NEXT)
            assertEquals(i.toLong(), sample.count)
            if (sample.log) logged += sample.count
        }
        assertEquals(listOf(300L, 600L, 900L), logged)
    }

    @Test
    fun aux64HeartbeatIsNeverLoggedPerFrame() {
        val sampler = PxcLogSampler()
        repeat(1_000) {
            assertFalse(sampler.onFrame(PxcProtocol.AUX_MEDIA_HEARTBEAT).log)
        }
    }

    @Test
    fun controlHeartbeatsAreSampledEvery300() {
        val sampler = PxcLogSampler()
        var logged = 0
        for (i in 1..300) {
            if (sampler.onFrame(PxcProtocol.CMD_HEARTBEAT).log) logged++
        }
        assertEquals("one line per 300 0x70000000 heartbeats", 1, logged)

        var noReplyLogged = 0
        for (i in 1..599) {
            if (sampler.onFrame(PxcProtocol.CMD_HEARTBEAT_NO_REPLY).log) noReplyLogged++
        }
        assertEquals("0x70000001 sampled at #300 only within 599 frames", 1, noReplyLogged)
    }

    @Test
    fun realControlCommandsKeepTheirPerLineRecord() {
        val sampler = PxcLogSampler()
        for (command in intArrayOf(0x10000, 0x10010, 0x103e0, 0x104a0, 0x10450)) {
            repeat(500) {
                val sample = sampler.onFrame(command)
                assertTrue("0x${command.toString(16)} must always log", sample.log)
                assertEquals(-1L, sample.count)
            }
        }
    }
}
