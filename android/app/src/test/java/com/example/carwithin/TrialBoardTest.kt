package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class TrialBoardTest {
    private fun ByteArray.be(i: Int, value: Int) {
        this[i] = (value ushr 8).toByte()
        this[i + 1] = value.toByte()
    }

    @Test fun deviceNamesDoNotStealTheDLOrJbdProfiles() {
        assertNull(trialBoard("DL-BMS001", true))
        assertNull(trialBoard("DL-123", false))
        assertNull(trialBoard("JBD-123", true))
        assertEquals(ReadOnlyBms.DALY, trialBoard("DL-123", true))
        assertEquals(ReadOnlyBms.DALY, trialBoard("100BALANCE", false))
        assertEquals(ReadOnlyBms.TIANPOWER, trialBoard("TP_1", false))
        assertEquals(ReadOnlyBms.TIANPOWER, trialBoard("TIANPWR", false))
        assertEquals(Triple("ff00", "ff02", "ff01"), ReadOnlyBms.TIANPOWER.channels().single())
    }

    private fun dalyFrame(d2: Boolean, cells: Int = 2): ByteArray {
        val b = ByteArray(if (d2) 127 else 131)
        b[0] = if (d2) -46 else 81
        b[1] = 3
        b[2] = (b.size - 3).toByte()
        val base = if (d2) 83 else 115
        b.be(base, 728); b.be(base + 2, 29980); b.be(base + 4, 674)
        b.be(if (d2) 101 else 123, cells)
        b.be(if (d2) 103 else 125, 1)
        b.be(if (d2) 67 else 99, 61)
        b.be(3, 3540); b.be(5, 3580)
        return bmsWithCrc(b)
    }

    @Test fun dalyFragmentsBadCrcAndLockedVariant() {
        for (d2 in listOf(true, false)) {
            val session = TrialBoardSession(ReadOnlyBms.DALY)
            if (!d2) session.request(0)
            val query = session.request(2500)!!
            // Exact iOS BMSTrialBoardsTests read-only fixtures, including the wire CRC.
            assertArrayEquals(if (d2) byteArrayOf(-46, 3, 0, 0, 0, 62, -41, -71)
                else byteArrayOf(-127, 3, 0, 0, 0, 64, 91, -6), query)
            assertEquals(0, bmsCrc(query))
            assertNull(session.request(3000))
            val frame = dalyFrame(d2)
            assertTrue(session.append(dalyFrame(d2, 49), 3100).isEmpty())
            assertTrue(session.append(frame.copyOf().apply { this[68] = 1 }, 3110).isEmpty())
            val status = frame.toList().chunked(7).flatMap { session.append(it.toByteArray(), 3200) }.single()
            assertEquals(67, status.percent)
            assertEquals(-2.0, status.amps!!, 0.0001)
            assertEquals(21.0, status.temperature!!, 0.0001)
            assertEquals(listOf(3.54, 3.58), status.cells)
            assertArrayEquals(query, session.request(4000))
            assertArrayEquals(query, session.request(6400))
            session.close()
            assertTrue(session.append(frame, 6600).isEmpty())
            assertNull(session.request(6800))
        }
    }

    @Test fun classicRequiresChecksumAndPendingRead() {
        val s = TrialBoardSession(ReadOnlyBms.DALY)
        s.request(0); s.request(2400)
        val query = s.request(4800)!!
        assertArrayEquals(byteArrayOf(-91, -128, -112, 8, 0, 0, 0, 0, 0, 0, 0, 0, -67), query)
        assertEquals(query.last(), query.take(12).sum().toByte())
        val frame = byteArrayOf(-91, 1, -112, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        frame.be(4, 520); frame.be(8, 30001); frame.be(10, 780)
        assertTrue(s.append(frame, 5000).isEmpty())
        frame[12] = frame.take(12).sum().toByte()
        assertEquals(78, s.append(frame, 5050).single().percent)
        assertTrue(s.append(frame, 5060).isEmpty())
    }

    @Test fun tianPowerCannotRefreshTelemetryWithCapacityAlone() {
        val s = TrialBoardSession(ReadOnlyBms.TIANPOWER)
        val live = ByteArray(20).apply {
            this[0] = 85; this[1] = 20; this[2] = -125; this[19] = -86
            be(3, 53); be(5, 6040); be(13, -165); be(9, -43)
        }
        val capacity = live.copyOf().apply {
            this[2] = -124; this[3] = 12; this[4] = 2; be(5, 2000); be(7, 1050)
        }
        assertArrayEquals(byteArrayOf(85, 4, -125, -86), s.request(0))
        assertTrue(s.append(capacity, 1).isEmpty())
        assertTrue(s.append(live.copyOf().apply { this[19] = 0 }, 3).isEmpty())
        assertNull(s.append(live, 4).single().remaining)
        assertArrayEquals(byteArrayOf(85, 4, -124, -86), s.request(1200))
        assertTrue(s.append(capacity, 1210).isEmpty())
        s.request(2400)
        val reading = s.append(live, 2450).single()
        assertEquals(10.5, reading.remaining!!, 0.0001)
        assertEquals(-1.65, reading.amps!!, 0.0001)
        assertEquals(-4.3, reading.temperature!!, 0.0001)
        s.request(9000)
        assertNull(s.append(live, 9100).single().capacity)
    }
}
