package com.whatamesss.pulsempd.audio

import android.media.AudioDeviceInfo
import android.media.AudioTrack
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.whatamesss.pulsempd.proto.PASampleFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class AudioPlayerTest {

    @Before
    fun resetFocus() {
        PlaybackFocus.global.resetForTests()
    }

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
    fun startPrefersConfiguredOutputDevice() {
        val device = mockk<AudioDeviceInfo>(relaxed = true)
        val track = mockk<AudioTrack>(relaxed = true)
        val player = AudioPlayer(
            sampleRate = 48_000,
            channels = 2,
            paFormat = PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ -> track },
            preferredDeviceProvider = { device },
        )

        player.start()
        verify { track.setPreferredDevice(device) }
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
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } returnsMany listOf(2, 2)

        setPrivateTrack(player, track)
        player.write(byteArrayOf(1, 2, 3, 4))

        verify(exactly = 2) {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        }
    }

    @Test
    fun writeStopsOnNegativeWriteResult() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } returns -1

        setPrivateTrack(player, track)
        player.write(byteArrayOf(1, 2, 3, 4))

        verify(exactly = 1) {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        }
    }

    @Test
    fun writeReturnsWhenTrackNotPlaying() {
        val player = AudioPlayer(44_100, 1, PASampleFormat.S16LE)
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_STOPPED

        setPrivateTrack(player, track)
        player.write(byteArrayOf(1, 2, 3, 4))

        verify(exactly = 0) {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        }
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
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } answers {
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

    @Test
    fun directOutputWritesRawSourcePcmWithoutCreatingTrack() {
        val sink = RecordingSink()
        val direct = FakeDirectOutput(available = true, version = 1L) { sink }
        val created = AtomicInteger(0)
        val player = AudioPlayer(
            44_100, 2, PASampleFormat.FLOAT32LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ ->
                created.incrementAndGet()
                mockk(relaxed = true)
            },
            directOutput = direct,
        )
        val input = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)

        player.start()
        player.write(input)
        player.flush()

        assertEquals(0, created.get())
        assertEquals(1, direct.openCount.get())
        assertEquals(1, sink.flushCount)
        assertArrayEquals(input, sink.writes.single())
        assertFalse(sink.closed)

        player.stop()
        assertTrue(sink.closed)
    }

    @Test
    fun directFailureFallsBackToAudioTrackWithoutRetrying() {
        val sink = RecordingSink(failWrites = true)
        val direct = FakeDirectOutput(available = true, version = 1L) { sink }
        val track = mockk<AudioTrack>(relaxed = true)
        val written = java.io.ByteArrayOutputStream()
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } answers {
            val data = firstArg<ByteArray>()
            val offset = secondArg<Int>()
            val length = thirdArg<Int>()
            written.write(data, offset, length)
            length
        }
        val created = AtomicInteger(0)
        val player = AudioPlayer(
            44_100, 2, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ ->
                created.incrementAndGet()
                track
            },
            directOutput = direct,
        )
        val input = byteArrayOf(1, 0, 2, 0)

        player.start()
        player.write(input)
        player.write(byteArrayOf(3, 0, 4, 0))

        assertEquals(1, created.get())
        assertEquals(1, direct.openCount.get())
        assertTrue(sink.closed)
        assertArrayEquals(
            byteArrayOf(1, 0, 2, 0, 3, 0, 4, 0),
            written.toByteArray()
        )
        player.stop()
    }

    @Test
    fun directFailureAfterOutputDeactivatesDropsChunkInsteadOfStartingTrack() {
        val sink = RecordingSink(failWrites = true)
        val direct = FakeDirectOutput(available = true, version = 1L) { sink }
        val created = AtomicInteger(0)
        val player = AudioPlayer(
            44_100, 2, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ ->
                created.incrementAndGet()
                mockk(relaxed = true)
            },
            directOutput = direct,
        )

        player.start()
        direct.available = false
        player.write(byteArrayOf(1, 0, 2, 0))

        assertEquals(0, created.get())
        assertTrue(sink.closed)
        player.stop()
    }

    @Test
    fun hotplugDetachAndAttachSwitchesBetweenUsbAndTrack() {
        val firstSink = RecordingSink()
        val secondSink = RecordingSink()
        val direct = FakeDirectOutput(available = true, version = 1L) { firstSink }
        val track = mockk<AudioTrack>(relaxed = true)
        val trackWritten = java.io.ByteArrayOutputStream()
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } answers {
            val data = firstArg<ByteArray>()
            val offset = secondArg<Int>()
            val length = thirdArg<Int>()
            trackWritten.write(data, offset, length)
            length
        }
        val created = AtomicInteger(0)
        val player = AudioPlayer(
            44_100, 2, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ ->
                created.incrementAndGet()
                track
            },
            directOutput = direct,
        )

        player.start()
        player.write(byteArrayOf(1, 0, 2, 0))
        assertArrayEquals(byteArrayOf(1, 0, 2, 0), firstSink.writes.single())

        direct.available = false
        direct.version = 2L
        player.write(byteArrayOf(3, 0, 4, 0))
        assertTrue(firstSink.closed)
        assertEquals(1, created.get())
        assertArrayEquals(byteArrayOf(3, 0, 4, 0), trackWritten.toByteArray())

        direct.available = true
        direct.version = 3L
        direct.sinkFactory = { secondSink }
        player.write(byteArrayOf(5, 0, 6, 0))
        assertArrayEquals(byteArrayOf(5, 0, 6, 0), secondSink.writes.single())
        verify { track.stop() }
        verify { track.release() }

        player.stop()
        assertTrue(secondSink.closed)
    }

    @Test
    fun focusLossDiscardsQueuedPcmAndFocusGainRebuildsTrack() {
        val focus = PlaybackFocus()
        val firstTrack = mockk<AudioTrack>(relaxed = true)
        val secondTrack = mockk<AudioTrack>(relaxed = true)
        every { firstTrack.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { secondTrack.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every {
            firstTrack.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } returns 4
        val secondWritten = CountDownLatch(1)
        every {
            secondTrack.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } answers {
            secondWritten.countDown()
            4
        }
        val created = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val player = AudioPlayer(
            44_100, 1, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ ->
                if (created.getAndIncrement() == 0) firstTrack else secondTrack
            },
            focus = focus
        )
        try {
            player.startBuffered(scope, 100)
            assertTrue(player.enqueue(byteArrayOf(1, 2, 3, 4)))

            focus.setEnabled(false)
            verify(timeout = 2_000) { firstTrack.pause() }
            verify(timeout = 2_000) { firstTrack.flush() }
            assertFalse(player.latencySnapshot().playing)
            assertTrue(player.enqueue(byteArrayOf(5, 6, 7, 8)))
            val drained = awaitQueueEmpty(player)
            assertTrue("Queue should drain while focus is lost", drained)
            val discarded = player.latencySnapshot()
            assertEquals(8L, discarded.writeIndex)
            assertEquals(8L, discarded.readIndex)
            assertEquals(0L, discarded.sinkUsec)
            assertFalse(discarded.playing)

            focus.setEnabled(true)
            val deadline = System.currentTimeMillis() + 2_000
            while (created.get() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertTrue("A fresh track should be created after focus returns", created.get() >= 2)
            assertTrue(player.enqueue(byteArrayOf(9, 10, 11, 12)))
            assertTrue(secondWritten.await(2, TimeUnit.SECONDS))
            verify(timeout = 2_000) { secondTrack.play() }
        } finally {
            player.stop()
            scope.cancel()
        }
    }

    @Test
    fun writeErrorRecoversWithFreshTrackForNextFrame() {
        val firstTrack = mockk<AudioTrack>(relaxed = true)
        val secondTrack = mockk<AudioTrack>(relaxed = true)
        every { firstTrack.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { secondTrack.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every {
            firstTrack.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } returns -32
        val secondWritten = CountDownLatch(1)
        every {
            secondTrack.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } answers {
            secondWritten.countDown()
            4
        }
        val created = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val player = AudioPlayer(
            44_100, 1, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ ->
                if (created.getAndIncrement() == 0) firstTrack else secondTrack
            }
        )
        try {
            player.startBuffered(scope, 100)
            assertTrue(player.enqueue(byteArrayOf(1, 2, 3, 4)))
            verify(timeout = 2_000) { firstTrack.release() }
            val deadline = System.currentTimeMillis() + 2_000
            while (created.get() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
            assertTrue(player.enqueue(byteArrayOf(5, 6, 7, 8)))
            assertTrue(secondWritten.await(2, TimeUnit.SECONDS))
        } finally {
            player.stop()
            scope.cancel()
        }
    }

    @Test
    fun latencySnapshotTracksQueueInFlightAndFlush() {
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { track.playbackHeadPosition } returns 0
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } returns 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val player = AudioPlayer(
            44_100, 1, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ -> track },
        )
        try {
            player.startBufferedBytes(scope, capacityBytes = 8)
            assertTrue(player.enqueue(byteArrayOf(1, 2, 3, 4)))
            val taken = awaitLatency(player) {
                it.writeIndex == 4L && it.readIndex == 4L
            }
            assertEquals(4L, taken.writeIndex)
            assertEquals(4L, taken.readIndex)
            // Four source bytes at 44.1 kHz mono are ~45 us in flight.
            assertTrue(taken.sinkUsec >= 45L)
            assertTrue(taken.playing)

            // The writer is still stuck on the first packet, so this audio is
            // counted between read and write indices instead of sink latency.
            assertTrue(player.enqueue(byteArrayOf(5, 6, 7, 8)))
            val queued = player.latencySnapshot()
            assertEquals(8L, queued.writeIndex)
            assertEquals(4L, queued.readIndex)
            assertEquals(taken.sinkUsec, queued.sinkUsec)

            player.flush()
            val flushed = player.latencySnapshot()
            assertEquals(8L, flushed.writeIndex)
            assertEquals(8L, flushed.readIndex)
            assertEquals(0L, flushed.sinkUsec)
            assertFalse(flushed.playing)
        } finally {
            player.stop()
            scope.cancel()
        }
    }

    @Test
    fun sourceBytesForNanosUsesStreamByteClock() {
        assertEquals(0L, sourceBytesForNanos(0L, 176_400L))
        assertEquals(176_400L, sourceBytesForNanos(1_000_000_000L, 176_400L))
        assertEquals(17_640L, sourceBytesForNanos(100_000_000L, 176_400L))
        assertEquals(
            176_400L + 88_200L,
            sourceBytesForNanos(1_500_000_000L, 176_400L)
        )
    }

    @Test
    fun latencySnapshotReportsPlayingAndUnderrunDurationsInBytes() {
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { track.playbackHeadPosition } returns 0
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } returns 0
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val player = AudioPlayer(
            44_100, 1, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ -> track },
        )
        try {
            player.startBufferedBytes(scope, capacityBytes = 8)

            // An idle running stream is underrun, measured in source bytes
            // so libpulse can compare it with sink_usec.
            val idle = awaitLatency(player) { it.underrunFor > 0L }
            assertFalse(idle.playing)
            assertEquals(0L, idle.playingFor)

            // Once PCM is queued and in flight, the stream is playing and
            // playing_for grows from zero while underrun_for clears.
            assertTrue(player.enqueue(byteArrayOf(1, 2, 3, 4)))
            val playing = awaitLatency(player) {
                it.playing && it.playingFor > 0L
            }
            assertTrue(playing.underrunFor == 0L)
            assertTrue(playing.sinkUsec > 0L)
        } finally {
            player.stop()
            scope.cancel()
        }
    }

    @Test
    fun latencySnapshotReportsUnplayedAudioTrackFrames() {
        val track = mockk<AudioTrack>(relaxed = true)
        every { track.playState } returns AudioTrack.PLAYSTATE_PLAYING
        every { track.playbackHeadPosition } returns 1
        every {
            track.write(any<ByteArray>(), any(), any(), AudioTrack.WRITE_NON_BLOCKING)
        } answers { thirdArg<Int>() }
        val player = AudioPlayer(
            44_100, 1, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ -> track },
        )

        player.start()
        player.write(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        val latency = player.latencySnapshot()

        // 4 frames written, 1 frame already played: 3 pending frames = 6 bytes.
        assertEquals(68L, latency.sinkUsec)
        assertTrue(latency.playing)
        player.stop()
    }

    @Test
    fun latencySnapshotIncludesDirectSinkPendingBytes() {
        val sink = RecordingSink().apply { pendingSourceBytesValue = 20L }
        val direct = FakeDirectOutput(available = true, version = 1L) { sink }
        val player = AudioPlayer(
            44_100, 2, PASampleFormat.S16LE,
            minBufferSizeProvider = { _, _, _ -> 1024 },
            trackFactory = { _, _, _, _, _ -> mockk(relaxed = true) },
            directOutput = direct,
        )

        player.start()
        player.write(byteArrayOf(1, 0, 2, 0))
        val latency = player.latencySnapshot()

        assertEquals(113L, latency.sinkUsec)
        assertTrue(latency.playing)
        player.stop()
    }

    private fun awaitLatency(
        player: AudioPlayer,
        predicate: (PlaybackLatency) -> Boolean,
    ): PlaybackLatency {
        val deadline = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < deadline) {
            val snapshot = player.latencySnapshot()
            if (predicate(snapshot)) return snapshot
            Thread.sleep(5)
        }
        throw AssertionError("Timed out waiting for latency snapshot")
    }

    private fun awaitQueueEmpty(player: AudioPlayer): Boolean {
        val deadline = System.currentTimeMillis() + 2_000
        while (player.queuedBytes() > 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        return player.queuedBytes() == 0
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

    private class FakeDirectOutput(
        @Volatile var available: Boolean,
        @Volatile override var version: Long,
        @Volatile var sinkFactory: () -> DirectAudioSink? = { null },
    ) : DirectAudioOutput {
        val openCount = AtomicInteger(0)

        override fun isAvailable(): Boolean = available

        override fun open(sampleRate: Int, channels: Int, format: Int): DirectAudioSink? {
            openCount.incrementAndGet()
            return sinkFactory()
        }
    }

    private class RecordingSink(private val failWrites: Boolean = false) : DirectAudioSink {
        val writes = mutableListOf<ByteArray>()
        @Volatile
        var flushCount = 0
        @Volatile
        var closed = false
        @Volatile
        var pendingSourceBytesValue = 0L

        override fun write(data: ByteArray, offset: Int, length: Int): Int {
            if (failWrites) return -1
            synchronized(writes) {
                writes.add(data.copyOfRange(offset, offset + length))
            }
            return length
        }

        override fun flush() {
            flushCount++
        }

        override fun pendingSourceBytes(): Long = pendingSourceBytesValue

        override fun close() {
            closed = true
        }
    }
}
