package com.example.carwithin

import com.example.carwithin.vendor.media.H264Decoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class PortraitCanvasAndDecoderTest {
    @Test fun mtLandscapeUsesMtxHandshakeWithoutPortraitOrLegacyDefaults() {
        val model = InstrumentModel.CFMOTO_800MT_COMPAT
        val profile = requireNotNull(model.profile)
        assertEquals(1280 to 656, instrumentCanvas(profile, OutputDisplayArea()))
        assertEquals(30, profile.fps())
        assertTrue(profile.usesMtxHandshake() && profile.controlHeartbeat())
        assertTrue(model.usesNamedAp && model.matches("DIRECT-CFMOTO_ABCD") && model.hasInstrumentQr)
        assertTrue(!CarLifeResolutionMode.MTX_NATIVE.availableFor(model))
        val legacy = requireNotNull(InstrumentModel.CFMOTO_800MT.profile)
        assertEquals(1280 to 720, instrumentCanvas(legacy, OutputDisplayArea()))
        assertTrue(!legacy.usesMtxHandshake())
        val portrait = requireNotNull(InstrumentModel.CFMOTO_800MTX.profile)
        assertEquals(448 to 736, portrait.width() to portrait.height())
    }

    @Test fun oddCropWithInterleavedChromaUsesAbsoluteColumn() {
        val colors = IntArray(4)
        val y = ByteBuffer.wrap(ByteArray(6) { 128.toByte() })
        val u = ByteBuffer.wrap(byteArrayOf(80,0,220.toByte(),0,80))
        val v = ByteBuffer.wrap(byteArrayOf(220.toByte(),0,80,0,220.toByte()))
        H264Decoder.convertYuv420ToArgb(y,6,1,u,6,2,v,6,2,
            1,0,4,1,4,1,colors,ByteArray(4),ByteArray(5),ByteArray(5),
            IntArray(4),IntArray(4),IntArray(4))
        assertRedDominant(colors[0])
        assertBlueDominant(colors[1])
        assertBlueDominant(colors[2])
        assertRedDominant(colors[3])
    }

    @Test
    fun scaledSizeRespectsTargetBoundsAndAspect() {
        assertArrayEquals(intArrayOf(448, 736), H264Decoder.scaledSize(1080, 1776, 448, 736))
        assertArrayEquals(intArrayOf(448, 736), H264Decoder.scaledSize(672, 1104, 448, 736))
        assertArrayEquals(intArrayOf(448, 254), H264Decoder.scaledSize(848, 480, 448, 736))
        assertArrayEquals(intArrayOf(848, 480), H264Decoder.scaledSize(848, 480, 1024, 600))
        assertArrayEquals(intArrayOf(1080, 1776), H264Decoder.scaledSize(1080, 1776, 0, 0))
    }

    @Test
    fun smoothAndHighResCarLifeCanvasesMatch800MtxPortraitAndKeepOtherDefaultsUnchanged() {
        assertEquals(CarLifeResolutionMode.INSTRUMENT_SMOOTH, defaultCarLifeResolutionMode(InstrumentModel.CFMOTO_800MTX))
        assertEquals(CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL, defaultCarLifeResolutionMode(InstrumentModel.ZONGSHEN_RT150E))
        assertEquals(CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL, defaultCarLifeResolutionMode(InstrumentModel.KOVE_800X_HARD))
        assertEquals(CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL, defaultCarLifeResolutionMode(InstrumentModel.NINEBOT_FIVE))
        assertEquals(CarLifeResolutionMode.INSTRUMENT_SMOOTH, defaultCarLifeResolutionMode(InstrumentModel.TIANYING_TA150))
        assertEquals(CarLifeResolutionMode.INSTRUMENT_SMOOTH,
            portraitResolutionMode(InstrumentModel.TIANYING_TA150, CarLifeResolutionMode.HD_720))
        assertEquals(CarLifeResolutionMode.HD_720,
            portraitResolutionMode(InstrumentModel.CFMOTO_800MTX, CarLifeResolutionMode.HD_720))

        assertEquals(
            672 to 1104,
            resolveCarLifeCanvas(CarLifeResolutionMode.INSTRUMENT_SMOOTH, InstrumentModel.CFMOTO_800MTX, 1080, 2400),
        )
        assertEquals(
            1080 to 1776,
            resolveCarLifeCanvas(CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL, InstrumentModel.CFMOTO_800MTX, 1080, 2400),
        )
        assertEquals(
            480 to 800,
            resolveCarLifeCanvas(CarLifeResolutionMode.INSTRUMENT_SMOOTH, InstrumentModel.TIANYING_TA150, 1080, 2400),
        )
        assertEquals(
            480 to 800,
            resolveCarLifeCanvas(CarLifeResolutionMode.INSTRUMENT_PROPORTIONAL, InstrumentModel.TIANYING_TA150, 1080, 2400),
        )
        assertEquals(
            480 to 800,
            InstrumentModel.TIANYING_TA150.profile!!.let { it.width() to it.height() },
        )
        assertEquals(
            1280 to 720,
            resolveCarLifeCanvas(CarLifeResolutionMode.INSTRUMENT_SMOOTH, InstrumentModel.CFMOTO_800MT, 1080, 2400),
        )
        assertEquals(
            1600 to 768,
            resolveCarLifeCanvas(CarLifeResolutionMode.INSTRUMENT_SMOOTH, InstrumentModel.ZEEHO_AE3, 1080, 2400),
        )
        assertEquals(
            1920 to 904,
            resolveCarLifeCanvas(CarLifeResolutionMode.INSTRUMENT_SMOOTH, InstrumentModel.ZEEHO_AE4I, 1080, 2400),
        )
    }

    @Test
    fun convertYuv420ToArgbHandlesPlanarWithCropAndDownscaling() {
        val totalW = 12
        val totalH = 10
        val cropLeft = 2
        val cropTop = 2
        val srcW = 8
        val srcH = 8
        val yStride = 16
        val uStride = 8
        val vStride = 8

        val yPlane = ByteArray(totalH * yStride)
        val uPlane = ByteArray((totalH / 2) * uStride) { 128.toByte() }
        val vPlane = ByteArray((totalH / 2) * vStride) { 128.toByte() }

        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                val py = cropTop + y
                val px = cropLeft + x
                val luma = if (y < srcH / 2) 235 else 128
                yPlane[py * yStride + px] = luma.toByte()
            }
        }
        // Bottom-left quadrant -> red tint (U=80, V=220); bottom-right -> blue tint (U=220, V=80).
        for (uvY in (cropTop / 2 + srcH / 4) until (cropTop / 2 + srcH / 2)) {
            for (uvX in (cropLeft / 2) until (cropLeft / 2 + srcW / 4)) {
                uPlane[uvY * uStride + uvX] = 80.toByte()
                vPlane[uvY * vStride + uvX] = 220.toByte()
            }
            for (uvX in (cropLeft / 2 + srcW / 4) until (cropLeft / 2 + srcW / 2)) {
                uPlane[uvY * uStride + uvX] = 220.toByte()
                vPlane[uvY * vStride + uvX] = 80.toByte()
            }
        }

        val yb = ByteBuffer.wrap(yPlane)
        val ub = ByteBuffer.wrap(uPlane)
        val vb = ByteBuffer.wrap(vPlane)

        // 1:1 8x8 output
        val argbFull = IntArray(srcW * srcH)
        val fullLuma = H264Decoder.convertYuv420ToArgb(
            yb, yStride, 1,
            ub, uStride, 1,
            vb, vStride, 1,
            cropLeft, cropTop, srcW, srcH, srcW, srcH,
            argbFull, ByteArray(srcW), ByteArray(srcW / 2), ByteArray(srcW / 2),
            IntArray(srcW), IntArray(srcW), IntArray(srcW),
        )
        assertEquals((235 + 128) / 2, fullLuma)
        assertEquals(0xFFFFFFFF.toInt(), argbFull[0])
        assertRedDominant(argbFull[6 * srcW + 1])
        assertBlueDominant(argbFull[6 * srcW + 6])

        // Verify caller buffer positions remain untouched.
        assertEquals(0, yb.position())
        assertEquals(0, ub.position())
        assertEquals(0, vb.position())

        // Downscaled 8x8 -> 4x4 output
        val outW = 4
        val outH = 4
        val argbScaled = IntArray(outW * outH)
        val scaledLuma = H264Decoder.convertYuv420ToArgb(
            yb, yStride, 1,
            ub, uStride, 1,
            vb, vStride, 1,
            cropLeft, cropTop, srcW, srcH, outW, outH,
            argbScaled, ByteArray(srcW), ByteArray(srcW / 2), ByteArray(srcW / 2),
            IntArray(outW), IntArray(outW), IntArray(outW),
        )
        assertEquals((235 + 128) / 2, scaledLuma)
        assertEquals(0xFFFFFFFF.toInt(), argbScaled[0])
        assertRedDominant(argbScaled[3 * outW + 0])
        assertBlueDominant(argbScaled[3 * outW + 3])
    }

    @Test
    fun convertYuv420ToArgbHandlesTightLastRowSemiPlanarNv12() {
        val w = 8
        val h = 4
        val yPlane = ByteArray(w * h) { 128.toByte() }
        // Interleaved U, V plane where V starts at offset 1 and has limit = (h / 2) * w - 1 (missing trailing unused U slot byte).
        val uvInterleaved = ByteArray((h / 2) * w)
        var i = 0
        while (i < uvInterleaved.size) {
            uvInterleaved[i] = 220.toByte() // U -> blue tint
            uvInterleaved[i + 1] = 80.toByte() // V
            i += 2
        }
        val yb = ByteBuffer.wrap(yPlane)
        val ub = ByteBuffer.wrap(uvInterleaved)
        val vb = ByteBuffer.wrap(uvInterleaved, 1, uvInterleaved.size - 1).slice()

        val argb = IntArray(w * h)
        val uvRowBytes = (w / 2 - 1) * 2 + 1
        val avg = H264Decoder.convertYuv420ToArgb(
            yb, w, 1,
            ub, w, 2,
            vb, w, 2,
            0, 0, w, h, w, h,
            argb, ByteArray(w), ByteArray(uvRowBytes), ByteArray(uvRowBytes),
            IntArray(w), IntArray(w), IntArray(w),
        )
        assertEquals(128, avg)
        assertBlueDominant(argb[argb.lastIndex])
    }

    private fun assertRedDominant(pixel: Int) {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        assertTrue("Expected red-dominant pixel, got r=$r g=$g b=$b", r > b + 80 && r > g + 80)
    }

    private fun assertBlueDominant(pixel: Int) {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        assertTrue("Expected blue-dominant pixel, got r=$r g=$g b=$b", b > r + 80 && b > g + 50)
    }
}
