package com.example.carwithin

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class LogActionsTest {
    @Test fun hidesIdentifiersAndPasswords() {
        assertEquals("连接 [MAC] [敏感内容已隐藏]\n正常 20 FPS",
            logForSharing("连接 12:ab:34:56:78:90 password=test\n正常 20 FPS"))
    }
    @Test fun exportKeepsContextAndHidesConnectionDetails() {
        val summary = "CarWithin 1.4.1（16） · Android 16\n升仕 703RR · OPPO Car+\n等待 CarLife 视频首帧"
        val log = """
            09:42:15.136 亿连 P2P：热点就绪 ssid=DIRECT-private info
            09:42:16.240 仪表热点就绪：private hotspot / 12:ab:34:56:78:90
            09:42:17.100 连接 192.168.49.1 与 fe80::a41%wlan0
            09:42:18.100 浏览器 http://192.168.1.20:9888/secret/code
            09:42:19.100 已发送视频 800×480
        """.trimIndent()
        val text = diagnosticLogForSharing(summary, "16.27.2_build", log, "留存日志")
        for (expected in listOf(summary, "16.27.2_build", "09:42:15.136", "800×480", "留存日志")) {
            assertTrue(expected in text)
        }
        for (private in listOf("DIRECT-private", "private hotspot", "12:ab", "192.168", "fe80:", "secret/code")) {
            assertFalse(private in text)
        }
    }

    @Test fun hidesFullAddressesAndNamedDevicesButPreservesTimestamps() {
        assertEquals("10:20:30.123 [IP] [IP] [IP]", logForSharing(
            "10:20:30.123 2001:db8:01:2:3:4:5:6 fe80::1%wlan0 ::1"))
        val log = """
            已为当前车辆保存仪表 private
            亿连 BLE：开始连接 private
            仪表上报：HUName=private HUID=private
            access_token=private
            已建热点 private
        """.trimIndent()
        assertFalse("private" in logForSharing(log))
        assertTrue("1.2.3.4" in diagnosticLogForSharing("设备", "1.2.3.4", "", "日志"))
    }

    @Test fun emptyHistoryStillExportsCurrentSnapshot() {
        val text = diagnosticLogForSharing("等待 CarLife 首帧", "bad\nversion", "", "留存日志")
        assertTrue("等待 CarLife 首帧" in text && "暂无日志" in text)
        assertFalse("bad" in text)
    }
}
