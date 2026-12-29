package com.example.carwithin

import android.media.AudioManager
import android.view.KeyEvent
import android.view.MotionEvent
import org.json.JSONObject

internal fun dashboardButton(payload: ByteArray): Int? {
    if (payload.size !in 2..512) return null
    val (key, action) = if (payload.first().toInt() == 123) {
        val json = runCatching { JSONObject(String(payload).trimEnd('\u0000')) }.getOrNull() ?: return null
        val value = listOf("code","btnCode","key").firstNotNullOfOrNull { json.opt(it)?.toString() } ?: return null
        val code = value.toIntOrNull() ?: value.removePrefix("0x").toIntOrNull(16) ?: return null
        code to (if (json.has("type")) json.optInt("type",-1) else 2)
    } else if (payload.size == 2 || payload.size >= 4) {
        payload.le16(0) to if (payload.size == 2) 2 else payload.le16(2)
    } else return null
    if (action != 2 && action != 4) return null
    return when (key) {
        0x1103 -> KeyEvent.KEYCODE_DPAD_LEFT
        0x1104 -> KeyEvent.KEYCODE_DPAD_RIGHT
        0x1105 -> KeyEvent.KEYCODE_DPAD_UP
        0x1106 -> KeyEvent.KEYCODE_DPAD_DOWN
        0x1107 -> if (action == 4) KeyEvent.KEYCODE_VOICE_ASSIST else KeyEvent.KEYCODE_DPAD_CENTER
        0x2012 -> KeyEvent.KEYCODE_BACK
        0x1040 -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        0x1041 -> KeyEvent.KEYCODE_MEDIA_NEXT
        0x1042 -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        0x1050 -> KeyEvent.KEYCODE_VOLUME_UP
        0x1051 -> KeyEvent.KEYCODE_VOLUME_DOWN
        else -> null
    }
}

internal fun AudioManager.handleDashboardKey(code: Int) {
    if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
        adjustStreamVolume(AudioManager.STREAM_MUSIC,if (code == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1,0)
    } else {
        dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN,code))
        dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP,code))
    }
}

private fun ByteArray.le16(i: Int) = (this[i].toInt() and 255) or ((this[i+1].toInt() and 255) shl 8)

/** CarLife 接口只接受一根手指。离开画面或关闭开关时释放最后的触点。 */
internal class DashboardTouch(private val send: (Int,Float,Float) -> Boolean) {
    private var slot = -1
    private var x = 0f
    private var y = 0f

    fun release() {
        if (slot >= 0) send(MotionEvent.ACTION_UP,x,y)
        slot = -1
    }

    fun receive(bytes: ByteArray, zeeho: Boolean, map: (Int,Int) -> Pair<Float,Float>?) {
        if (bytes.size !in 8..64) return
        val base = if (zeeho && bytes.size >= 16 && bytes.le16(0) > 4) 8 else 0
        val kind = bytes.le16(base)
        val id = bytes.le16(base+6)
        if (slot != -1 && id != slot) return
        val down = if (zeeho) kind in 1..2 else kind == 2 || kind == 3 && slot == id
        if (!down) {
            if (if (zeeho) kind in 0..4 else kind == 1) release()
            return
        }
        val point = map(bytes.le16(base+2),bytes.le16(base+4)) ?: return release()
        x = point.first
        y = point.second
        if (send(if (slot == -1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE,x,y)) slot = id
    }
}

internal enum class HandlebarAction(val title: String, val code: Int) {
    NONE("不映射",0), NEXT("下一项",6), PREVIOUS("上一项",7), OK("确认",20),
    BACK("返回",14), LEFT("向左",21), RIGHT("向右",22), UP("向上",23), DOWN("向下",24),
    VOICE("语音助手",33), NEXT_TRACK("下一曲",16), PREVIOUS_TRACK("上一曲",15);

    companion object {
        fun dashboard(key: Int) = when (key) {
            KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> UP
            KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
            KeyEvent.KEYCODE_DPAD_CENTER -> OK
            KeyEvent.KEYCODE_BACK -> BACK
            KeyEvent.KEYCODE_VOICE_ASSIST -> VOICE
            else -> null
        }
    }
}

internal enum class BarGesture(val title: String, val default: HandlebarAction) {
    PLUS("音量加 · 单击",HandlebarAction.NEXT),
    MINUS("音量减 · 单击",HandlebarAction.PREVIOUS),
    DOUBLE_PLUS("音量加 · 双击",HandlebarAction.OK),
    DOUBLE_MINUS("音量减 · 双击",HandlebarAction.BACK)
}
