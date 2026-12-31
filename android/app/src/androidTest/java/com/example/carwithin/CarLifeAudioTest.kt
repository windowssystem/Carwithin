package com.example.carwithin

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarLifeAudioTest {
    private fun field(value: Any, key: String): Any =
        checkNotNull(value.javaClass.getDeclaredField(key).apply { isAccessible = true }.get(value))

    @Test fun singlePacketNavigationStartsAndEndMarkerReleasesWorker() {
        val audio = CarLifeAudio(null, navigation = true)
        try {
            audio.configure(16000, 1, 16)
            audio.accept(ByteArray(2560), false)
            val player = field(audio, "track")
            val track = field(player, "track") as android.media.AudioTrack
            val worker = field(player, "worker") as Thread
            val until = android.os.SystemClock.elapsedRealtime() + 1500
            while (track.playbackHeadPosition == 0 && android.os.SystemClock.elapsedRealtime() < until)
                Thread.sleep(10)
            org.junit.Assert.assertTrue("short prompt did not advance", track.playbackHeadPosition > 0)
            audio.endPrompt()
            worker.join(1500)
            org.junit.Assert.assertFalse(worker.isAlive)
        } finally { audio.close() }
    }

    @Test fun mediaRecoversAfterSupplyGap() {
        val audio = CarLifeAudio(null, navigation = false, excludeFromCapture = true, oppoMedia = true)
        try {
            val frame = ByteArray(441 * 4) // 10 ms of silent stereo PCM
            audio.configure(44100, 2, 16)
            fun feed(n: Int) {
                repeat(n) {
                    audio.accept(frame, false)
                    Thread.sleep(10)
                }
            }
            feed(85)
            val player = field(audio, "track")
            val track = field(player, "track") as android.media.AudioTrack
            val first = track.playbackHeadPosition
            val before = track.underrunCount
            Thread.sleep(235)
            feed(95)
            val after = track.playbackHeadPosition
            android.util.Log.i("CarWithinProbe", "route=${track.routedDevice?.type} head=$first->$after " +
                "underruns=$before->${track.underrunCount} speed=${track.playbackParams.speed}")
            org.junit.Assert.assertTrue("media failed to start", first > 0)
            assertEquals(1f, track.playbackParams.pitch, 0.001f)
            org.junit.Assert.assertTrue(track.playbackParams.speed in 0.989f..1.001f)
            org.junit.Assert.assertTrue("media did not resume", after > first)
            org.junit.Assert.assertSame(player, field(audio, "track"))
        } finally { audio.close() }
    }

    @Test fun deadPlayerRebuiltAndValidRepeatedFormatReused() {
        val audio = CarLifeAudio(null, navigation = false)
        val frame = ByteArray(4096)
        try {
            audio.configure(44100, 2, 16)
            repeat(10) { audio.accept(frame, false) }
            val first = field(audio, "track")
            audio.configure(44100, 2, 16)
            org.junit.Assert.assertSame(first, field(audio, "track"))
            val worker = field(first, "worker") as Thread
            worker.interrupt()
            worker.join(1500)
            org.junit.Assert.assertFalse(worker.isAlive)
            audio.accept(frame, false)
            val second = field(audio, "track")
            org.junit.Assert.assertNotSame(first, second)
            audio.pause()
            audio.accept(frame, false)
            org.junit.Assert.assertNotSame(second, field(audio, "track"))
        } finally { audio.close() }
    }

    @Test
    fun invalidFormatDiscardsPcmUntilValidFormatRecovers() {
        val browser = BrowserAudioFeed()
        val packets = browser.join()
        val audio = CarLifeAudio(browser, navigation = false)

        try {
            val pcm = byteArrayOf(1, 2, 3, 4)
            audio.configure(44100, 2, 16)
            audio.accept(pcm, aac = false)
            assertEquals(44100, ByteBuffer.wrap(checkNotNull(packets.poll())).int)

            audio.configure(44100, 2, 8)
            audio.accept(pcm, aac = false)
            assertNull("Invalid configuration must discard PCM", packets.poll())

            audio.configure(16000, 1, 16)
            audio.accept(pcm, aac = false)
            val packet = ByteBuffer.wrap(checkNotNull(packets.poll()))
            assertEquals(16000, packet.int)
            assertEquals(1, packet.int)
            assertEquals(pcm.size, packet.int)
            assertArrayEquals(pcm, ByteArray(packet.remaining()).also { packet.get(it) })
        } finally {
            audio.close()
            browser.leave(packets)
        }
    }
}
