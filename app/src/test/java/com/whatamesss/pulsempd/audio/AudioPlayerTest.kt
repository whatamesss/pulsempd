package com.whatamesss.pulsempd.audio

import android.media.AudioTrack
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.whatamesss.pulsempd.proto.PASampleFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class AudioPlayerTest {

    @Test
    fun startCreatesTrackAndPlays() {
        val track = mockk<AudioTrack>(relaxed = true)
        val player = AudioPlayer(
            sampleRate = 48_000,
            channels = 2,
            paFormat = PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ -> track }
        )

        player.start()
        verify { track.play() }
    }

    @Test
    fun bytesPerFrameMatchesFormats() {
        assertEquals(8, pcmBytesPerFrame(PASampleFormat.FLOAT32LE, 2))
        assertEquals(8, pcmBytesPerFrame(PASampleFormat.S32BE, 2))
        assertEquals(8, pcmBytesPerFrame(PASampleFormat.S24_32LE, 2))
        assertEquals(6, pcmBytesPerFrame(PASampleFormat.S24LE, 2))
        assertEquals(6, pcmBytesPerFrame(PASampleFormat.S24BE, 2))
        assertEquals(4, pcmBytesPerFrame(PASampleFormat.S16LE, 2))
    }

    @Test
    fun toS16Converts24BitLittleEndian() {
        val player = AudioPlayer(48_000, 1, PASampleFormat.S24LE)
        val input = byteArrayOf(
            0x00, 0xFF.toByte(), 0x7F,   //  0x7FFF00
            0x00, 0xFF.toByte(), 0xFF.toByte() // -0x000100
        )
        val out = invokeToS16(player, input)
        val shorts = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x7FFF, shorts.short.toInt())
        assertEquals(-1, shorts.short.toInt())
    }

    @Test
    fun toS16Converts24BitBigEndian() {
        val player = AudioPlayer(96_000, 1, PASampleFormat.S24BE)
        val input = byteArrayOf(
            0x7F, 0xFF.toByte(), 0x00,   //  0x7FFF00
            0xFF.toByte(), 0xFF.toByte(), 0x00 // -0x000100
        )
        val out = invokeToS16(player, input)
        val shorts = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x7FFF, shorts.short.toInt())
        assertEquals(-1, shorts.short.toInt())
    }

    @Test
    fun toS16Converts24In32Container() {
        val player = AudioPlayer(48_000, 1, PASampleFormat.S24_32LE)
        val input = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x007FFFFF)               // +8388607
            .putInt(0xFF800000.toInt())       // -8388608
            .putInt(0x00010000)               // +65536
            .array()

        val out = invokeToS16(player, input)
        val shorts = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x7FFF, shorts.short.toInt())
        assertEquals(0x8000.toShort().toInt(), shorts.short.toInt())
        // S24_32 is LSB-aligned. Reading bits 16..31 instead (the old bug)
        // turned this sample into 1, i.e. near silence.
        assertEquals(0x0100, shorts.short.toInt())
    }

    @Test
    fun toS16ConvertsFloat32LittleEndian() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.FLOAT32LE)
        val input = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putFloat(-1f)
            .putFloat(0f)
            .putFloat(1f)
            .array()

        val out = invokeToS16(player, input)
        val shorts = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(-32767, shorts.short.toInt())
        assertEquals(0, shorts.short.toInt())
        assertEquals(32767, shorts.short.toInt())
    }

    @Test
    fun toS16ConvertsS32BigEndian() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S32BE)
        val input = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .putInt(0x7FFF0000)
            .putInt(0x80000000.toInt())
            .array()

        val out = invokeToS16(player, input)
        val shorts = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x7FFF.toShort().toInt(), shorts.short.toInt())
        assertEquals(0x8000.toShort().toInt(), shorts.short.toInt())
    }

    @Test
    fun toS16SwapsBigEndianS16() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16BE)
        val input = byteArrayOf(0x12, 0x34, 0x56, 0x78).map { it.toByte() }.toByteArray()
        val out = invokeToS16(player, input)
        assertArrayEquals(byteArrayOf(0x34, 0x12, 0x78, 0x56).map { it.toByte() }.toByteArray(), out)
    }

    @Test
    fun toS16PassesThroughS16LeAndNullTrackOperationsAreSafe() {
        val player = AudioPlayer(44_100, 2, PASampleFormat.S16LE)
        val input = byteArrayOf(1, 2, 3, 4)
        assertArrayEquals(input, invokeToS16(player, input))

        player.setVolume(2f)
        player.setMute(true)
        player.pause()
        player.write(byteArrayOf(1, 2, 3))
        player.stop()
    }

    @Test
    fun writeUsesTrackAndLoopsUntilAllBytesConsumed() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { track.write(any<ByteArray>(), any(), any()) } returnsMany listOf(2, 2)

        setPrivateTrack(player, track)
        player.write(byteArrayOf(1, 2, 3, 4))

        verify(exactly = 2) { track.write(any<ByteArray>(), any(), any()) }
    }

    @Test
    fun writeStopsOnNegativeWriteResult() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { track.write(any<ByteArray>(), any(), any()) } returns -1

        setPrivateTrack(player, track)
        player.write(byteArrayOf(1, 2, 3, 4))

        verify(exactly = 1) { track.write(any<ByteArray>(), any(), any()) }
    }

    @Test
    fun writeReturnsWhenTrackNotPlaying() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_STOPPED

        setPrivateTrack(player, track)
        player.write(byteArrayOf(1, 2, 3, 4))

        verify(exactly = 0) { track.write(any<ByteArray>(), any(), any()) }
    }

    @Test
    fun pauseVolumeMuteAndStopDelegateToTrack() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.pause() } just runs
        every { track.stop() } just runs
        every { track.release() } just runs
        every { track.setVolume(any()) } returns 0

        setPrivateTrack(player, track)

        player.pause()
        player.setVolume(2f)
        player.setMute(true)
        player.stop()

        verify { track.pause() }
        verify { track.flush() }
        verify { track.setVolume(1f) }
        verify { track.setVolume(0f) }
        verify { track.stop() }
        verify { track.release() }
    }

    @Test
    fun stopReleasesTrackWhenCalledFromCancelledCoroutine() {
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.pause() } just runs
        every { track.flush() } just runs
        every { track.stop() } just runs
        every { track.release() } just runs

        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        setPrivateTrack(player, track)
        setPrivateJob(player, Job())

        runBlocking {
            val job = launch {
                cancel()
                player.stop()
            }
            job.join()
        }

        verify { track.pause() }
        verify { track.flush() }
        verify { track.release() }
    }

    @Test
    fun unmuteRestoresPreviousVolume() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        val volumes = mutableListOf<Float>()
        every { track.setVolume(capture(volumes)) } returns 0

        setPrivateTrack(player, track)

        player.setVolume(0.4f)
        player.setMute(true)
        player.setMute(false)

        assertEquals(listOf(0.4f, 0f, 0.4f), volumes)
    }

    @Test
    fun stopHandlesTrackExceptions() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.stop() } throws RuntimeException("boom")

        setPrivateTrack(player, track)
        player.stop()
    }

    @Test
    fun flushWaitsForInFlightWriteBeforePausingTrack() {
        val track = mockk<AudioTrack>(relaxed = true)
        val events = mutableListOf<String>()
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { track.pause() } answers { events.add("pause") }
        every { track.flush() } answers { events.add("flush") }
        every { track.play() } answers { events.add("play") }
        val writeEntered = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        every { track.write(any<ByteArray>(), any(), any()) } answers {
            synchronized(events) { events.add("write-start") }
            writeEntered.countDown()
            assertTrue(releaseWrite.await(5, TimeUnit.SECONDS))
            synchronized(events) { events.add("write-end") }
            4
        }

        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        setPrivateTrack(player, track)
        val writer = thread { player.write(byteArrayOf(1, 2, 3, 4)) }
        assertTrue(writeEntered.await(5, TimeUnit.SECONDS))
        val flusher = thread { player.flush() }
        val deadline = System.currentTimeMillis() + 2_000
        while (flusher.state != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
            Thread.sleep(5)
        }
        assertEquals(listOf("write-start"), synchronized(events) { events.toList() })

        releaseWrite.countDown()
        writer.join(5_000)
        flusher.join(5_000)

        assertFalse(writer.isAlive)
        assertFalse(flusher.isAlive)
        assertEquals(
            listOf("write-start", "write-end", "pause", "flush", "play"),
            synchronized(events) { events.toList() }
        )
    }

    private fun invokeToS16(player: AudioPlayer, pcm: ByteArray): ByteArray {
        val m = AudioPlayer::class.java.getDeclaredMethod("toS16", ByteArray::class.java)
        m.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return m.invoke(player, pcm) as ByteArray
    }

    private fun setPrivateTrack(player: AudioPlayer, track: AudioTrack?) {
        val f = AudioPlayer::class.java.getDeclaredField("track")
        f.isAccessible = true
        f.set(player, track)
    }

    private fun setPrivateJob(player: AudioPlayer, job: Job) {
        val f = AudioPlayer::class.java.getDeclaredField("playbackJob")
        f.isAccessible = true
        f.set(player, job)
    }
}
