package com.example.carwithin

import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import com.example.carwithin.vendor.media.H264Decoder
import org.junit.Assert.*
import org.junit.Test

/** Exercise the actual Android codec, its crop/stride layout and the dashboard bitmap path. */
class InstrumentDecoderTest {
    @Test fun nwtNativeCanvas() = roundTrip(1024, 600, 1024, 600)
    @Test fun landscapeHd() = roundTrip(1920, 1080, 848, 480)
    @Test fun portraitMtx() = roundTrip(672, 1104, 448, 736)

    private fun roundTrip(w: Int, h: Int, maxW: Int, maxH: Int) {
        val expected = H264Decoder.scaledSize(w,h,maxW,maxH)
        var error: String? = null
        var rendered = 0
        var valid = true
        val decoder = H264Decoder(object : H264Decoder.Listener {
            override fun onDecoderReady(width: Int, height: Int) = Unit
            override fun onFrameRendered(totalFrames: Long, luminance: Int) = Unit
            override fun onDecoderError(message: String) { error = message }
            override fun onBitmap(bitmap: Bitmap) {
                val left = bitmap.getPixel(bitmap.width / 4, bitmap.height / 2)
                val right = bitmap.getPixel(bitmap.width * 3 / 4, bitmap.height / 2)
                valid = valid && bitmap.width == expected[0] && bitmap.height == expected[1] &&
                    Color.red(left) > Color.blue(left) + 80 && Color.blue(right) > Color.red(right) + 80
                rendered++
            }
        }, maxW, maxH, 30)
        val encoder = MediaCodec.createEncoderByType("video/avc")
        try {
            val format = MediaFormat.createVideoFormat("video/avc", w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 3500000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 24)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            try {
                encoder.start()
                val paint = android.graphics.Paint().apply { color = Color.BLUE }
                val info = MediaCodec.BufferInfo()
                val until = SystemClock.elapsedRealtime() + 5000
                var config = byteArrayOf()
                while (rendered < 5 && error == null && SystemClock.elapsedRealtime() < until) {
                    val canvas = surface.lockHardwareCanvas()
                    canvas.drawColor(Color.RED)
                    canvas.drawRect(w / 2f, 0f, w.toFloat(), h.toFloat(), paint)
                    surface.unlockCanvasAndPost(canvas)
                    var slot = encoder.dequeueOutputBuffer(info, 30000)
                    while (slot >= 0) {
                        val data = ByteArray(info.size)
                        encoder.getOutputBuffer(slot)!!.get(data)
                        encoder.releaseOutputBuffer(slot, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) config = data
                        else {
                            val frame = config + data
                            config = byteArrayOf()
                            decoder.feed(frame, 0, frame.size, info.presentationTimeUs, w, h)
                        }
                        slot = encoder.dequeueOutputBuffer(info, 0)
                    }
                    Thread.sleep(35)
                }
                assertNull(error)
                assertTrue("received $rendered decoded frames", rendered >= 5)
                assertTrue("wrong colors or dimensions", valid)
            } finally { surface.release() }
        } finally {
            decoder.release()
            encoder.release()
        }
    }
}
