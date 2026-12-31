package com.example.carwithin

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue

internal class BrowserAudioFeed {
    private val listeners = mutableSetOf<ArrayBlockingQueue<ByteArray>>()

    @Synchronized fun join() = ArrayBlockingQueue<ByteArray>(12).also { listeners.add(it) }
    @Synchronized fun leave(queue: ArrayBlockingQueue<ByteArray>) { listeners.remove(queue) }

    @Synchronized
    fun send(rate: Int, channels: Int, pcm: ByteArray) {
        if (listeners.isEmpty()) return
        val packet = ByteBuffer.allocate(12 + pcm.size).putInt(rate).putInt(channels)
            .putInt(pcm.size).put(pcm).array()
        listeners.forEach { queue ->
            if (!queue.offer(packet)) {
                queue.poll()
                queue.offer(packet)
            }
        }
    }
}

internal class CarLifeAudio(
    private val browser: BrowserAudioFeed?,
    private val navigation: Boolean,
    private val report: (String) -> Unit = {},
    private val excludeFromCapture: Boolean = false,
    private val oppoMedia: Boolean = false,
    private val physicalOutput: (() -> AudioDeviceInfo?)? = null,
    private val phoneUsage: Int = if (navigation) AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        else AudioAttributes.USAGE_MEDIA,
) {
    private var rate = 0
    private var channels = 0
    private var track: PhoneAudioOutput? = null
    private var draining: PhoneAudioOutput? = null
    private var codec: MediaCodec? = null
    private var closed = false
    private var reportedFailure = false
    private var receivedAudio = false

    @Synchronized
    fun configure(sampleRate: Int, channelConfig: Int, sampleFormat: Int) {
        if (closed) return
        val count = when (channelConfig) {
            1, AudioFormat.CHANNEL_OUT_MONO -> 1
            2, AudioFormat.CHANNEL_OUT_STEREO -> 2
            else -> 0
        }
        if (sampleRate !in rates || count == 0 || sampleFormat !in listOf(16, AudioFormat.ENCODING_PCM_16BIT)) {
            reset()
            report("音频格式不支持")
            Log.w("CarWithinAudio", "不支持的音频参数: ${sampleRate}/${channelConfig}/${sampleFormat}")
            return
        }
        if (rate == sampleRate && channels == count && track?.isClosed == false) {
            reportedFailure = false
            return
        }
        if (rate != 0 || track != null || codec != null) reset()
        channels = count
        rate = sampleRate
        reportedFailure = false
        Log.i("CarWithinAudio", "CarLife ${if (navigation) "导航" else "媒体"}音频已协商: ${rate} Hz / ${channels} 声道")
    }

    @Synchronized
    fun accept(bytes: ByteArray, aac: Boolean) {
        if (closed || rate == 0 || bytes.isEmpty() || bytes.size > 65536) return
        try {
            if (!receivedAudio) {
                receivedAudio = true
                report(if (browser == null) "已收到，等待输出" else "已收到，浏览器模式")
            }
            if (aac) decode(bytes) else play(bytes)
        } catch (failure: Exception) {
            if (!reportedFailure) {
                Log.w("CarWithinAudio", "CarLife 音频播放失败", failure)
                report("音频播放失败")
                reportedFailure = true
            }
        }
    }

    private fun decode(bytes: ByteArray) {
        val decoder = codec ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { next ->
            try {
                val index = rates.indexOf(rate)
                val config = byteArrayOf((16 or (index shr 1)).toByte(),
                    (((index and 1) shl 7) or (channels shl 3)).toByte())
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
                format.setInteger(MediaFormat.KEY_IS_ADTS, 1)
                format.setByteBuffer("csd-0", ByteBuffer.wrap(config))
                next.configure(format, null, null, 0)
                next.start()
                codec = next
            } catch (failure: Exception) {
                next.release()
                throw failure
            }
        }
        val input = decoder.dequeueInputBuffer(5000)
        if (input >= 0) {
            val buffer = checkNotNull(decoder.getInputBuffer(input))
            buffer.clear()
            val size = if (bytes.size <= buffer.remaining()) bytes.size else 0
            if (size > 0) buffer.put(bytes)
            decoder.queueInputBuffer(input, 0, size, System.nanoTime() / 1000, 0)
        }
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = decoder.outputFormat
                val outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (outputRate !in rates || outputChannels !in 1..2) return
                if (rate != outputRate || channels != outputChannels) {
                    track?.close()
                    track = null
                    rate = outputRate
                    channels = outputChannels
                }
                continue
            }
            if (index < 0) return
            try {
                decoder.getOutputBuffer(index)?.let { data ->
                    if (info.size > 0) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        play(ByteArray(info.size).also { data.get(it) })
                    }
                }
            } finally { decoder.releaseOutputBuffer(index, false) }
        }
    }

    private fun play(pcm: ByteArray) {
        if (pcm.size % (channels * 2) != 0) return
        if (browser != null) {
            browser.send(rate, channels, pcm)
            return
        }
        val player = track?.takeUnless { it.isClosed } ?: createOutput().also { track = it }
        player.send(pcm)
    }

    @Synchronized
    fun refreshRoute() {
        if (!closed && physicalOutput != null) track?.route(physicalOutput.invoke())
    }

    private fun createOutput(): PhoneAudioOutput {
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "不支持的输出格式" }
        val attributes = AudioAttributes.Builder().setUsage(phoneUsage)
        // CarWith captures the source mix. Keep our replay out of that same mix.
        if (excludeFromCapture && Build.VERSION.SDK_INT >= 29) {
            attributes.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }
        val bytesPerSecond = rate * channels * 2
        val targetBuffer = maxOf(min * 3, bytesPerSecond / 2)
        val output = AudioTrack.Builder()
            .setAudioAttributes(attributes.build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate).setChannelMask(mask).build())
            .setBufferSizeInBytes(targetBuffer)
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        if (Build.VERSION.SDK_INT >= 31) {
            // The application already primes this stream. Don't wait for a second
            // half-second buffer inside AudioTrack, especially for a one-packet prompt.
            runCatching { output.setStartThresholdInFrames(1) }
        } else if (navigation) {
            // Older AudioTrack implementations wait for the effective buffer to fill.
            // Reduce only that threshold for short prompts, leaving media capacity intact.
            runCatching { output.setBufferSizeInFrames(rate / 20) } // 50 ms, clamped by the device
        }
        val preferred = runCatching { physicalOutput?.invoke() }.getOrNull()
        val applied = preferred?.takeIf { device ->
            val accepted = output.setPreferredDevice(device)
            Log.i("CarWithinAudio", "本机音频输出偏好类型 ${device.type}，系统接受：$accepted")
            accepted
        }
        return PhoneAudioOutput(output, bytesPerSecond, minOf(targetBuffer, output.bufferSizeInFrames * channels * 2),
            report, media = oppoMedia && !navigation, initialDeviceId = applied?.id)
    }

    // A navigation end marker often follows the final PCM packet immediately.
    // Drain it in order, while explicit pause/close must still interrupt the worker.
    @Synchronized
    fun endPrompt() {
        if (!navigation) return
        draining?.close()
        draining = track
        track = null
        draining?.finish()
        codec?.release()
        codec = null
        rate = 0
    }

    @Synchronized
    fun pause() {
        draining?.close()
        draining = null
        track?.close()
        track = null
    }

    @Synchronized
    fun reset() {
        pause()
        codec?.release()
        codec = null
        receivedAudio = false
        rate = 0
    }

    @Synchronized
    fun close() {
        closed = true
        reset()
    }

    private companion object {
        val rates = listOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}


/** AudioTrack backpressure stays off the CarLife socket thread. */
private class PhoneAudioOutput(
    private val track: AudioTrack,
    private val bytesPerSecond: Int,
    private val bufferBytes: Int,
    private val report: (String) -> Unit,
    private val media: Boolean,
    initialDeviceId: Int?,
) : AutoCloseable {
    private val queue = ArrayBlockingQueue<ByteArray>(32)
    private var preferredId = initialDeviceId
    private val prebufferMs = if (media) 300L else 150L
    private val prebufferTarget = minOf(maxOf(1, (bytesPerSecond * prebufferMs / 1000L).toInt()), maxOf(1, if (media) bufferBytes * 2 / 3 else bufferBytes / 2))
    @Volatile private var closed = false
    @Volatile private var finishing = false
    val isClosed: Boolean get() = closed || finishing
    private val worker = Thread(::play, "CarWithin phone audio").apply { start() }

    fun finish() {
        if (!isClosed) {
            finishing = true
            queue.offer(ByteArray(0))
        }
    }

    fun route(device: AudioDeviceInfo?) {
        // Virtual device changes can generate more callbacks. Reapplying the same
        // preference can invalidate both the playback and capture tracks on ColorOS.
        if (closed || preferredId == device?.id) return
        if (runCatching { track.setPreferredDevice(device) }.getOrDefault(false)) preferredId = device?.id
    }

    fun send(pcm: ByteArray) {
        if (closed) return
        if (!queue.offer(pcm)) {
            queue.poll()
            queue.offer(pcm)
        }
    }

    private fun play() {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
        try {
            var lastRoute = -1
            fun observeRoute() {
                val route = track.routedDevice?.type ?: return
                if (route == lastRoute) return
                lastRoute = route
                report("最近输出至" + audioDestination(route))
                Log.i("CarWithinAudio", "手机音频路由类型 $route")
            }
            // Do not pause to refill. On ColorOS that can also stall the capture mix.
            var supply = if (media) MediaSupply(bytesPerSecond, bufferBytes) else null
            fun checkSupply(written: Int) {
                val controller = supply ?: return
                val count = track.underrunCount
                val speed = controller.update(android.os.SystemClock.elapsedRealtime(), written, count) ?: return
                try {
                    track.playbackParams = track.playbackParams.setPitch(1f).setSpeed(speed)
                    Log.i("CarWithinAudio", "媒体欠载累计 $count 次，播放速率 $speed")
                } catch (failure: RuntimeException) {
                    supply = null
                    Log.w("CarWithinAudio", "设备不支持媒体速率调整", failure)
                }
            }
            var playing = false
            var buffered = 0
            while (!closed) {
                if (finishing && queue.isEmpty()) {
                    if (!playing && buffered > 0) track.play()
                    if (playing || buffered > 0) observeRoute()
                    if (playing || buffered > 0) track.stop()
                    return
                }
                val frame = if (playing) {
                    queue.poll(250, java.util.concurrent.TimeUnit.MILLISECONDS)
                } else if (buffered > 0) {
                    queue.poll(120, java.util.concurrent.TimeUnit.MILLISECONDS)
                } else {
                    queue.take()
                }
                if (frame == null) {
                    if (playing) {
                        // Upstream stopped sending frames without an explicit stop message; stop cleanly
                        // so queued audio finishes playing without AudioFlinger spinning in ACTIVE underrun.
                        track.stop()
                        supply?.reset()
                        playing = false
                        buffered = 0
                    } else if (buffered > 0) {
                        track.play()
                        checkSupply(buffered)
                        observeRoute()
                        playing = true
                    }
                    continue
                }
                if (frame.isEmpty()) continue
                val primed = if (playing) 0 else buffered
                if (!playing && buffered + frame.size >= bufferBytes) {
                    track.play()
                    playing = true
                }
                var written = 0
                while (!closed && written < frame.size) {
                    val count = track.write(frame, written, frame.size - written, AudioTrack.WRITE_BLOCKING)
                    if (count <= 0) {
                        if (!closed) report("音频写入失败")
                        if (!closed) Log.w("CarWithinAudio", "手机 AudioTrack 写入失败: $count")
                        return
                    }
                    written += count
                }
                if (closed) return
                if (!playing) {
                    buffered += written
                    if (buffered >= prebufferTarget) {
                        track.play()
                        playing = true
                    }
                }
                if (playing) {
                    observeRoute()
                    checkSupply(primed + written)
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (failure: IllegalStateException) {
            if (!closed) report("手机音频输出异常")
            if (!closed) Log.w("CarWithinAudio", "手机音频输出异常", failure)
        } finally {
            closed = true
            track.release()
        }
    }

    override fun close() {
        closed = true
        // Pausing unblocks a pending blocking write before the worker releases the track.
        runCatching { track.pause() }
        worker.interrupt()
    }
}
