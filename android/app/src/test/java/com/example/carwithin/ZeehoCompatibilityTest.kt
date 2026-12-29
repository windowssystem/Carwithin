package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class ZeehoCompatibilityTest {
    @Test fun legacySizeAndAe5iSourceArea() {
        val legacy = StreamProfile.zeeho62()
        assertTrue(legacy.acceptsMediaSize(1024, 480))
        assertTrue(legacy.acceptsMediaSize(1024, 484))
        assertTrue(legacy.acceptsMediaSize(1024, 488))
        assertFalse(legacy.acceptsMediaSize(1024, 600))
        val model = InstrumentModel.ZEEHO_AE5I
        val area = defaultOutputDisplayArea(model)
        assertEquals(1024 to 484, instrumentCanvas(requireNotNull(model.profile), area))
        assertEquals(OutputDisplayArea(), defaultOutputDisplayArea(InstrumentModel.TAILING))
    }

    @Test fun onlyZeehoStripsTrailingNulPadding() {
        val json = """{"status":true}"""
        val padded = json.toByteArray() + byteArrayOf(0, 0)
        assertEquals(json, TailingProtocol.jsonText(padded, true))
        assertEquals(json.length + 2, TailingProtocol.jsonText(padded, false).length)
        assertTrue(org.json.JSONObject(TailingProtocol.jsonText(padded, true)).getBoolean("status"))
    }
}
