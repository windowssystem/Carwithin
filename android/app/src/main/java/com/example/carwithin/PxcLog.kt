package com.example.carwithin

import android.content.Context

/**
 * 无极 250RR（EasyConn/PXC）适配内部使用的空实现日志。
 *
 * 这一版不保留诊断日志：不写文件、不导出、不提供入口，
 * 只保留调用点，方便以后需要时替换实现。
 */
internal class PxcLog private constructor() {
    @Suppress("UNUSED_PARAMETER")
    fun log(level: String, tag: String, message: String) {
        // 诊断日志已移除
    }

    companion object {
        private val instance = PxcLog()

        @JvmStatic
        fun get(context: Context?): PxcLog = instance
    }
}
