package com.example.carwithin

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException

/** A session-local 703RR diagnostic. Never retain a video payload, network name or exception text. */
internal class PxcTrace(private val publish: (String) -> Unit) {
    private var size = "未协商"
    private var firstFrame = "未发送"
    private var started = 0L
    private var frames = 0
    private var control = 0
    private var media = 0
    private var sent = 0
    private var replies = 0
    private var ended = false

    @Synchronized fun negotiated(width: Int, height: Int, encoder: Int) {
        size = "$width×$height · 编码 $encoder"
    }

    @Synchronized fun received(command: Int) {
        when (command) {
            0x70000000 -> control++
            0x70000001 -> replies++
            0x40 -> media++
        }
    }

    @Synchronized fun sentHeartbeat() { sent++ }

    @Synchronized fun frame(number: Int, data: ByteArray) {
        if (ended) return
        if (number == 1) {
            started = System.nanoTime()
            firstFrame = listOf(7 to "SPS", 8 to "PPS", 5 to "IDR")
                .filter { Avc.hasNal(data, it.first) }.joinToString("/") { it.second }.ifEmpty { "未见参数集或 IDR" }
        }
        frames = number
        if (number == 1 || number % 60 == 0) publish(summary())
    }

    // Keep the first fault. Closing sibling sockets can generate secondary SocketExceptions.
    @Synchronized fun failed(port: Int, error: Exception) {
        if (ended) return
        ended = true
        val channel = when (port) {
            10920 -> "视频 10920"
            10921 -> "媒体 10921"
            10922 -> "控制 10922"
            else -> "会话"
        }
        val reason = when (error) {
            is EOFException -> "对端关闭"
            is SocketTimeoutException -> "等待超时"
            is SocketException -> "连接异常"
            else -> "异常"
        }
        publish(summary() + "\n首次异常 · $channel $reason")
    }

    private fun summary(): String {
        val elapsed = if (frames > 0) " · 首帧后 " + (System.nanoTime() - started) / 1_000_000 + " ms" else ""
        return "仪表协商 · $size · 首帧 $firstFrame · 已发 $frames 帧$elapsed\n" +
            "心跳 · 收到控制 $control / 媒体 $media · 主动发送 $sent / 收到应答 $replies"
    }
}
