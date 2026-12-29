package com.example.carwithin

import android.media.AudioDeviceInfo
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class ProjectionDiagnosticsTest {
    private val state = ProjectionState(model = InstrumentModel.HONDA_NWG150,
        logs = listOf("password=secret 192.168.0.1"), connection = "private network")

    @Test fun stagesAndPrivacy() {
        val start = ProjectionDiagnostics()
        assertTrue(start.stage(state).contains("发现"))
        assertTrue(start.stage(state.copy(connecting = true)).contains("建立"))
        val route = start.begin("Wi-Fi 直连", false)
        assertTrue(route.stage(state).contains("握手"))
        val negotiated = route.copy(negotiated = true)
        assertTrue(negotiated.stage(state).contains("CarLife"))
        val ready = negotiated.copy(sourceSize = "1024×608")
        assertTrue(ready.stage(state).contains("仪表首帧"))
        val sent = ready.copy(submitted = true, replied = true)
        val text = sent.summary(state, "Android 13")
        for (s in listOf("NWG150","实车显示待确认","已收到","1024×608")) assertTrue(text.contains(s))
        for (s in listOf("secret","192.168.","private network","实车已出画","NS150LA")) assertFalse(text.contains(s))
        val next = sent.copy(failure = "超时").begin("仪表热点", true)
        assertFalse(next.negotiated || next.submitted || next.replied)
        assertNull(next.failure)
        assertTrue(next.summary(state,"Android").contains("动态测试图"))
    }

    @Test fun auxiliaryFrameErrorDoesNotNameAnotherBrand() {
        val bad = byteArrayOf(114,0,1,32,0,0,0,0)
        val e = assertThrows(IOException::class.java) { TailingProtocol.readAuxiliary(ByteArrayInputStream(bad)) }
        assertFalse(e.message.orEmpty().contains("台铃"))
        assertEquals("仪表请求格式异常",outputProblem(e.message.orEmpty()))
        assertEquals("等待超时",outputProblem("SocketTimeoutException"))
    }

    @Test fun onlyDeviceCategoriesInAudioSummary() {
        assertEquals("手机扬声器",audioDestination(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals("蓝牙设备",audioDestination(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals("蓝牙设备",audioDestination(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals("有线耳机",audioDestination(AudioDeviceInfo.TYPE_USB_HEADSET))
    }
}
