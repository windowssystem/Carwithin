package com.example.carwithin

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanQrTest {
    @Test fun liveFrame() {
        for (text in listOf("https://github.com/example/sample", "WIFI:S:Demo;T:WPA;P:testonly;;")) {
            val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 240, 240)
            val data = ByteArray(640*480*3/2) { 127 }
            for (y in 0 until 240) for (x in 0 until 240)
                data[(y+100)*640+x+160] = if (code[x,y]) 0 else -1
            assertEquals(text, decodePreview(data,640,480))
        }
    }
}
