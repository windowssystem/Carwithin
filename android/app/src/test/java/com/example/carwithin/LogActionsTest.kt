package com.example.carwithin

import org.junit.Test
import org.junit.Assert.assertEquals

class LogActionsTest {
    @Test fun hidesIdentifiersAndPasswords() {
        assertEquals("连接 [MAC] [敏感内容已隐藏]\n正常 20 FPS",
            logForSharing("连接 12:ab:34:56:78:90 password=test\n正常 20 FPS"))
    }
}
