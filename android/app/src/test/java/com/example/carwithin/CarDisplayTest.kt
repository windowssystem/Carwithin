package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class CarDisplayTest {
    private val baidu = CarDisplay(7, "Carlife_Presentation", 2454, 1080)
    private fun find(vararg displays: CarDisplay) = matchCarDisplay(displays.toList(), 800, 352, true)

    @Test fun onlyAcceptsUniqueRecognizedSecondaryDisplay() {
        assertEquals(7, find(baidu).id)
        assertNull(find(baidu.copy(id = 0)).id)
        assertNull(find(baidu, baidu.copy(id = 8)).id)
        assertNull(find(baidu.copy(name = "other")).id)
        assertNull(find(baidu.copy(height = 800)).id)
        assertNull(matchCarDisplay(listOf(baidu), 800, 352, false).id)
        assertFalse(find(baidu.copy(name = "private-owner")).reason.contains("private-owner"))
    }

    @Test fun existingHostsRequireExactDimensions() {
        for (name in listOf("com.miui.carlink", "Mirage_car_display")) {
            assertNull(matchCarDisplay(listOf(baidu.copy(name = name)), 800, 352, false).id)
            val screen = CarDisplay(4, name, 800, 352)
            assertEquals(4, matchCarDisplay(listOf(screen), 800, 352, false).id)
        }
    }

    @Test fun vogeInsetIsOptionalAndFitsPanel() {
        val model = InstrumentModel.VOGE_SR250GT
        assertEquals(OutputDisplayArea(), defaultOutputDisplayArea(model))
        assertEquals(sr250GtInset, OutputDisplayArea.decode(sr250GtInset.encode()))
        assertEquals(880 to 392, instrumentCanvas(model.profile!!, sr250GtInset))
    }
}
