package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class PortraitPreferenceTest {
    private val mtx = InstrumentModel.CFMOTO_800MTX
    private val landscape = InstrumentModel.CFMOTO_800MT

    @Test fun portraitAndLandscapeSelectionsAreIndependent() {
        val prefs = mutableMapOf(resolutionPreference(landscape) to CarLifeResolutionMode.HD_1080.name)
        fun read(model: InstrumentModel) = savedResolution(model, prefs[resolutionPreference(model)])
        assertEquals(CarLifeResolutionMode.INSTRUMENT_SMOOTH, read(mtx))
        prefs[resolutionPreference(mtx)] = CarLifeResolutionMode.MTX_NATIVE.name
        assertEquals(CarLifeResolutionMode.HD_1080, read(landscape))
        assertEquals(448 to 736, resolveCarLifeCanvas(read(mtx), mtx, 1080, 2400))
        assertEquals(CarLifeResolutionMode.INSTRUMENT_SMOOTH, savedResolution(mtx, "unknown"))
    }

    @Test fun nativeIsOnlyAvailableForMtx() {
        val native = CarLifeResolutionMode.MTX_NATIVE
        assertEquals(listOf(mtx), InstrumentModel.entries.filter { native.availableFor(it) })
        assertEquals(defaultCarLifeResolutionMode(landscape), savedResolution(landscape, native.name))
    }
}
