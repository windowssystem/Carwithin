package com.example.carwithin

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticClipboardTest {
    @Test fun copyUsesRedactedLogAndMarksItSensitive() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val component = ComponentActivity::class.java.name
        val monitor = instrumentation.addMonitor(component, null, false)
        // Android restricts clipboard reads to the focused app. Launch the debug test activity.
        instrumentation.uiAutomation.executeShellCommand("am start -W -n ${target.packageName}/$component")
            .use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
        val activity = requireNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 5000))
        try {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val logs = listOf("设备名称：private-name", "连接 192.0.2.3 password=private-credential")
                copyConnectionLog(activity, "Jovi 1280×720", "7.0.0.9", logs)
                val manager = activity.getSystemService(ClipboardManager::class.java)
                val clip = requireNotNull(manager.primaryClip)
                val text = clip.getItemAt(0).text.toString()
                assertTrue(clip.description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
                assertTrue(text.contains("7.0.0.9") && text.contains("1280×720"))
                assertTrue(text.contains("最近连接日志") && text.contains("Jovi"))
                assertFalse(text.contains("private-") || text.contains("192.0.2.3"))
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
