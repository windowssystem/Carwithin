package com.example.carwithin

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileWifiTest {
    private fun sample() = File("../../Examples/VehiclePresets/example.wifi-panel.cwprofile").readText()

    @Test fun profileAndGroupedImport() {
        val w = requireNotNull(readVehicleProfiles(sample()).single().wifi)
        assertTrue(w.qr)
        val ap = PanelAp("DemoPanel-B", "02:11:22:33:44:55")
        assertEquals("模拟仪表 B", w.choices(ap).single().label)
        assertTrue(w.choices(ap.copy(bssid = "02:11:22:33:44:56")).isEmpty())
        assertTrue(w.choices(ap.copy(ssid = "DemoPanel-B2")).isEmpty())
        assertTrue(w.choices(ap.copy(bssid = "02:00:00:00:00:00")).isEmpty())
        val group = JSONObject().put("schemaVersion",1).put("id","demo.group")
            .put("groupName","Demo").put("profiles",org.json.JSONArray().put(JSONObject(sample())))
        assertNotNull(readVehicleProfiles(group.toString()).single().wifi)
        assertTrue(runCatching { readVehicleProfiles(group.put("wifi",JSONObject()).toString()) }.isFailure)
    }

    @Test fun malformedOrUnsupported() {
        for (key in listOf("version","ssidPrefix","qr","configurations","script")) {
            val data = JSONObject(sample())
            data.getJSONObject("wifi").put(key, 77)
            assertTrue(runCatching { VehicleProfile(data) }.isFailure)
        }
        assertFalse(validWpa2("short"))
        assertFalse(validWpa2("a".repeat(64)))
        assertFalse(validWpa2("abcdefg\n"))
        val data = JSONObject(sample())
        data.remove("wifi")
        assertNull(VehicleProfile(data).wifi)
    }

    @Test fun selectedHotspotMustMatchProfileIdentity() {
        val data = JSONObject(sample())
        val configured = requireNotNull(VehicleProfile(data).wifi)
        assertTrue(configured.matchesHotspot("DemoPanel-B", "02:11:22:33:44:55"))
        assertFalse(configured.matchesHotspot("DemoPanel-B", "02:11:22:33:44:56"))
        val wifi = data.getJSONObject("wifi")
        wifi.remove("configurations")
        wifi.put("ssidPrefix", "TestPanel-Five")
        val scanOnly = requireNotNull(VehicleProfile(data).wifi)
        assertTrue(scanOnly.matchesHotspot("TestPanel-Five", "02:11:22:33:44:55"))
        assertFalse(scanOnly.matchesHotspot("TestPanel-Six", "02:11:22:33:44:55"))
        assertFalse(scanOnly.matchesHotspot("TestPanel-Five", "02:00:00:00:00:00"))
    }

    @Test fun passwordHintValidationAndPrefixMatch() {
        val data = JSONObject(sample())
        val wifi = data.getJSONObject("wifi")
        wifi.remove("configurations")
        wifi.put("passwordHint", "一到八")
        wifi.put("defaultPassword", "12345678")
        val parsed = requireNotNull(VehicleProfile(data).wifi)
        assertEquals("一到八", parsed.passwordHint)
        assertEquals("12345678", parsed.defaultPassword)
        assertTrue(parsed.matchesPrefix(PanelAp("DemoPanel-01", "02:11:22:33:44:55")))
        assertFalse(parsed.matchesPrefix(PanelAp("OtherPanel-01", "02:11:22:33:44:55")))
        assertFalse(parsed.matchesPrefix(PanelAp("DemoPanel-01", "02:00:00:00:00:00")))

        for (badHint in listOf("", "   ", "1234\n5678", "a".repeat(121))) {
            val bad = JSONObject(sample())
            bad.getJSONObject("wifi").put("passwordHint", badHint)
            assertTrue(runCatching { VehicleProfile(bad) }.isFailure)
        }
        val nonString = JSONObject(sample())
        nonString.getJSONObject("wifi").put("passwordHint", 12345678)
        assertTrue(runCatching { VehicleProfile(nonString) }.isFailure)

        for (badPass in listOf("", "a".repeat(64), "1234567\n", "一到八123456")) {
            val bad = JSONObject(sample())
            bad.getJSONObject("wifi").put("defaultPassword", badPass)
            assertTrue(runCatching { VehicleProfile(bad) }.isFailure)
        }
        val prefixPrefill = JSONObject(sample())
        prefixPrefill.getJSONObject("wifi").apply {
            remove("defaultPasswords")
            put("passwordHint", "123")
            put("defaultPassword", "DemoX@")
            put("autoFillPassword", true)
        }
        val parsedPrefix = requireNotNull(VehicleProfile(prefixPrefill).wifi)
        assertEquals("123", parsedPrefix.passwordHint)
        assertEquals(listOf("DemoX@"), parsedPrefix.presetPasswords)
        assertTrue(parsedPrefix.autoFillPassword)
        assertFalse(validWpa2("DemoX@"))
        assertTrue(validPasswordPrefill("DemoX@"))

        val nonStringPass = JSONObject(sample())
        nonStringPass.getJSONObject("wifi").put("defaultPassword", 12345678)
        assertTrue(runCatching { VehicleProfile(nonStringPass) }.isFailure)
    }

    @Test fun multipleDefaultPasswordsAndAutoFill() {
        val sampleWifi = requireNotNull(readVehicleProfiles(sample()).single().wifi)
        assertTrue(sampleWifi.autoFillPassword)
        assertEquals(listOf("12345678", "88888888", "00000000"), sampleWifi.presetPasswords)

        val duplicate = JSONObject(sample())
        duplicate.getJSONObject("wifi").put("defaultPasswords", org.json.JSONArray(listOf("12345678", "12345678")))
        assertTrue(runCatching { VehicleProfile(duplicate) }.isFailure)

        val tooMany = JSONObject(sample())
        tooMany.getJSONObject("wifi").put("defaultPasswords", org.json.JSONArray((1..7).map { "pass000$it" }))
        assertTrue(runCatching { VehicleProfile(tooMany) }.isFailure)

        val autoFillWithoutPassword = JSONObject(sample())
        autoFillWithoutPassword.getJSONObject("wifi").apply {
            remove("defaultPassword")
            remove("defaultPasswords")
            put("passwordHint", "SeePanel")
            put("autoFillPassword", true)
        }
        assertTrue(runCatching { VehicleProfile(autoFillWithoutPassword) }.isFailure)
    }
}
