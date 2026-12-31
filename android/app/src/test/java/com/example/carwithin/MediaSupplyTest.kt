package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaSupplyTest {
    private val supply = MediaSupply(1000, 500)

    @Test fun preventsStarvationAndReturnsToNormalAfterRefill() {
        assertNull(supply.update(0, 300, 0))
        assertNull(supply.update(100, 100, 0))
        assertEquals(0.99f, supply.update(280, 50, 0))
        repeat(649) { assertNull(supply.update(300L + it * 20, 20, 0)) }
        assertEquals(1f, supply.update(13280, 21, 0))
        assertNull(supply.update(13380, 100, 0))
    }

    @Test fun actualUnderrunCorrectsOverestimateAndCorrectionIsBounded() {
        assertNull(supply.update(0, 450, 4))
        assertEquals(0.99f, supply.update(30, 20, 5))
        assertNull(supply.update(25000, 10, 6))
        assertEquals(1f, supply.update(25030, 10, 6))
        assertNull(supply.update(25040, 10, 6))
        assertEquals(0.99f, supply.update(28030, 10, 6))
    }

    @Test fun stoppedTimeIsNotCountedAsConsumption() {
        assertNull(supply.update(0, 300, 0))
        assertEquals(0.99f, supply.update(200, 20, 0))
        supply.reset()
        assertEquals(1f, supply.update(4000, 310, 1))
        supply.reset()
        assertNull(supply.update(10000, 300, 2))
    }
}
