package com.whatamesss.pulsempd.proto

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import com.whatamesss.pulsempd.audio.AudioBuffer
import com.whatamesss.pulsempd.audio.DirectAudioOutput
import com.whatamesss.pulsempd.audio.DirectAudioSink
import com.whatamesss.pulsempd.audio.PlaybackFocus
import com.whatamesss.pulsempd.audio.pcmBytesPerFrame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Suppress("LargeClass")
class PulseClientHandlerTest {

    @Before
    fun resetPlaybackFocus() {
        PlaybackFocus.global.resetForTests()
    }

    @Test
    fun authAndSetClientNameReplyWithExpectedFields() {
        withHarness { h ->
            h.sendCommand(
                command = PACommand.AUTH,
                tag = 1,
                body = {
                    it.writeU32(30)
                    it.writeArbitrary(ByteArray(PAConst.COOKIE_LENGTH))
                }
            )

            val authReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), authReply.readU32())
            assertEquals(1L, authReply.readU32())
            assertEquals(PAConst.PROTOCOL_VERSION.toLong(), authReply.readU32())

            h.sendCommand(
                command = PACommand.SET_CLIENT_NAME,
                tag = 2,
                body = {
                    it.writeProplistStrings(mapOf("application.name" to "unit-test-client"))
                }
            )

            val setNameReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), setNameReply.readU32())
            assertEquals(2L, setNameReply.readU32())
            assertEquals(0L, setNameReply.readU32())
            assertTrue(h.awaitStatusContaining("PA client ready"))
            assertEquals(listOf("unit-test-client"), h.clientNames())
        }
    }

    @Test
    fun unsupportedCommandReturnsCommandError() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(command = 999, tag = 77)

            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.ERROR.toLong(), reply.readU32())
            assertEquals(77L, reply.readU32())
            assertEquals(PAError.COMMAND.toLong(), reply.readU32())
        }
    }

    @Test
    fun setSinkVolumeAndMuteUpdateSharedStateAndEmitSubscribeEvents() {
        withHarness { h ->
            resetAudioState()
            h.authV16()

            h.sendCommand(
                command = PACommand.SET_SINK_VOLUME,
                tag = 3,
                body = {
                    it.writeU32(0)
                    it.writeString("AndroidSink")
                    it.writeCVolume(longArrayOf(22_000L, 55_000L))
                }
            )

            val volumeReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), volumeReply.readU32())
            assertEquals(3L, volumeReply.readU32())

            val volumeEvent = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.SUBSCRIBE_EVENT.toLong(), volumeEvent.readU32())
            assertEquals(0L, volumeEvent.readU32())
            assertEquals((PASubscription.EVENT_CHANGE or PASubscription.FACILITY_SINK).toLong(), volumeEvent.readU32())
            assertEquals(0L, volumeEvent.readU32())
            assertEquals(55_000L, ServerAudioState.sinkVolume.get())

            h.sendCommand(
                command = PACommand.SET_SINK_MUTE,
                tag = 4,
                body = {
                    it.writeU32(0)
                    it.writeString("AndroidSink")
                    it.writeBoolean(true)
                }
            )

            val muteReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), muteReply.readU32())
            assertEquals(4L, muteReply.readU32())
            val muteEvent = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.SUBSCRIBE_EVENT.toLong(), muteEvent.readU32())
            assertEquals(0L, muteEvent.readU32())
            assertEquals((PASubscription.EVENT_CHANGE or PASubscription.FACILITY_SINK).toLong(), muteEvent.readU32())
            assertEquals(0L, muteEvent.readU32())
            assertEquals(true, ServerAudioState.sinkMuted.get())
        }
    }

    @Test
    fun getServerInfoReturnsConfiguredNamesAndDefaults() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(command = PACommand.GET_SERVER_INFO, tag = 9)

            val r = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), r.readU32())
            assertEquals(9L, r.readU32())
            assertEquals("PulseAudio (Android)", r.readString())
            assertEquals("15.0", r.readString())
            assertEquals("android", r.readString())
            assertEquals("android-device", r.readString())
            val (fmt, ch, rate) = r.readSampleSpec()
            assertEquals(PAConst.SAMPLE_FORMAT, fmt)
            assertEquals(PAConst.CHANNELS, ch)
            assertEquals(PAConst.SAMPLE_RATE.toLong(), rate)
            assertEquals("AndroidSink", r.readString())
            assertEquals("AndroidSource", r.readString())
            assertEquals(0L, r.readU32())
            assertEquals(byteArrayOf(1, 2).toList(), r.readChannelMap().toList())
        }
    }

    @Test
    fun latencyHandlersEchoClientTimestamp() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.GET_PLAYBACK_LATENCY,
                tag = 11,
                body = {
                    it.writeU32(0)
                    it.writeTimeval(123L, 456L)
                }
            )

            val playback = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), playback.readU32())
            assertEquals(11L, playback.readU32())
            readUsec(playback)
            readUsec(playback)
            playback.readBoolean()
            assertEquals(Pair(123L, 456L), playback.readTimeval())

            h.sendCommand(
                command = PACommand.GET_RECORD_LATENCY,
                tag = 12,
                body = {
                    it.writeU32(1)
                    it.writeTimeval(999L, 111L)
                }
            )

            val record = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), record.readU32())
            assertEquals(12L, record.readU32())
            readUsec(record)
            readUsec(record)
            record.readBoolean()
            assertEquals(Pair(999L, 111L), record.readTimeval())
        }
    }

    @Test
    fun lookupSinkReturnsIndexAndSourceIsMissing() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.LOOKUP_SINK,
                tag = 20,
                body = { it.writeString("AndroidSink") }
            )
            val sink = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), sink.readU32())
            assertEquals(20L, sink.readU32())
            assertEquals(0L, sink.readU32())

            h.sendCommand(
                command = PACommand.LOOKUP_SOURCE,
                tag = 21,
                body = { it.writeString("AndroidSource") }
            )
            val source = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.ERROR.toLong(), source.readU32())
            assertEquals(21L, source.readU32())
            assertEquals(PAError.NO_ENTITY.toLong(), source.readU32())
        }
    }

    @Test
    fun getSinkInfoReflectsSharedVolumeAndMuteAndSourceIsMissing() {
        withHarness { h ->
            h.authV16()
            ServerAudioState.sinkVolume.set(44_444L)
            ServerAudioState.sinkMuted.set(true)

            h.sendCommand(
                command = PACommand.GET_SINK_INFO,
                tag = 30,
                body = {
                    it.writeU32(0)
                    it.writeString("AndroidSink")
                }
            )

            val sink = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), sink.readU32())
            assertEquals(30L, sink.readU32())
            assertEquals(0L, sink.readU32())
            assertEquals("AndroidSink", sink.readString())
            assertEquals("Android Speaker Sink", sink.readString())
            sink.readSampleSpec()
            sink.readChannelMap()
            sink.readU32()
            val sinkVol = sink.readCVolume()
            assertEquals(44_444L, sinkVol[0])
            assertEquals(true, sink.readBoolean())

            h.sendCommand(
                command = PACommand.GET_SOURCE_INFO,
                tag = 31,
                body = {
                    it.writeU32(0)
                    it.writeString("AndroidSource")
                }
            )

            val source = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.ERROR.toLong(), source.readU32())
            assertEquals(31L, source.readU32())
            assertEquals(PAError.NO_ENTITY.toLong(), source.readU32())
        }
    }

    @Test
    fun createAndDeletePlaybackStreamReplyAndAck() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 40,
                body = { writePlaybackCreateBodyV16(it, corked = true) }
            )

            val requestedTl = 16_384L
            val createReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), createReply.readU32())
            assertEquals(40L, createReply.readU32())
            assertEquals(0L, createReply.readU32())
            assertEquals(0L, createReply.readU32())
            assertEquals(requestedTl, createReply.readU32())
            assertEquals(PAConst.MAX_BYTES.toLong(), createReply.readU32())
            assertEquals(requestedTl, createReply.readU32())
            assertEquals(8_192L, createReply.readU32())
            assertEquals(4_096L, createReply.readU32())

            h.sendCommand(
                command = PACommand.DELETE_PLAYBACK_STREAM,
                tag = 41,
                body = { it.writeU32(0) }
            )
            val deleteReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), deleteReply.readU32())
            assertEquals(41L, deleteReply.readU32())
            assertTrue(h.awaitFormat("16:44.1k"))
        }
    }

    @Test
    fun playbackActiveTracksCreateCorkAndDelete() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 45,
                body = { writePlaybackCreateBodyV16(it, corked = false) }
            )
            assertReplyTag(h.readCommandFrame(), 45)
            assertTrue(h.awaitPlaybackStates(listOf(true)))

            h.sendCommand(
                command = PACommand.CORK_PLAYBACK_STREAM,
                tag = 46,
                body = {
                    it.writeU32(0)
                    it.writeBoolean(true)
                }
            )
            assertReplyTag(h.readCommandFrame(), 46)
            assertTrue(h.awaitPlaybackStates(listOf(true, false)))

            h.sendCommand(
                command = PACommand.CORK_PLAYBACK_STREAM,
                tag = 47,
                body = {
                    it.writeU32(0)
                    it.writeBoolean(false)
                }
            )
            assertReplyTag(h.readCommandFrame(), 47)
            assertTrue(h.awaitPlaybackStates(listOf(true, false, true)))

            h.sendCommand(
                command = PACommand.DELETE_PLAYBACK_STREAM,
                tag = 48,
                body = { it.writeU32(0) }
            )
            assertReplyTag(h.readCommandFrame(), 48)
            assertTrue(h.awaitPlaybackStates(listOf(true, false, true, false)))
        }
    }

    @Test
    fun createPlaybackFollowsRequestedTlengthWithinConfiguredBounds() {
        withHarness(bufferMillis = 500) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 42,
                // Corked so no writer coroutine races the reply on slow CI VMs.
                body = {
                    writePlaybackCreateBodyV16(it, corked = true, tlength = 24_576L)
                }
            )

            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(42L, reply.readU32())
            assertEquals(0L, reply.readU32())
            assertEquals(0L, reply.readU32())
            assertEquals(24_576L, reply.readU32())          // requested_bytes
            assertEquals(PAConst.MAX_BYTES.toLong(), reply.readU32())
            assertEquals(24_576L, reply.readU32())          // negotiated tlength
            assertEquals(8_192L, reply.readU32())           // prebuf
            assertEquals(4_096L, reply.readU32())           // minreq
        }
    }

    @Test
    fun createPlaybackClampsRequestedTlengthToConfiguredBounds() {
        withHarness(bufferMillis = 500) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 42,
                body = {
                    writePlaybackCreateBodyV16(
                        it,
                        corked = true,
                        tlength = 1_000_000L,
                    )
                }
            )

            val configuredTl = AudioBuffer.bytesForMillis(
                500,
                44_100,
                pcmBytesPerFrame(PASampleFormat.S16LE, 2),
            ).toLong()
            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(42L, reply.readU32())
            reply.readU32()                                  // channel
            reply.readU32()                                  // sink input
            assertEquals(configuredTl, reply.readU32())      // requested_bytes
            reply.readU32()                                  // maxlength
            assertEquals(configuredTl, reply.readU32())      // tlength
            reply.readU32()                                  // prebuf
            reply.readU32()                                  // minreq
        }
    }

    @Test
    fun playbackRequestCreditContinuesWhileQueueIsFullAndCorked() {
        withHarness(bufferMillis = 200) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 49,
                body = { writePlaybackCreateBodyV16(it, corked = true, tlength = 16_384L) }
            )
            val create = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), create.readU32())
            assertEquals(49L, create.readU32())
            create.readU32()                            // channel
            create.readU32()                            // sink input
            val initial = create.readU32()
            create.readU32()                            // maxlength
            val tlength = create.readU32()
            create.readU32()                            // prebuf
            create.readU32()                            // minreq
            assertEquals(tlength, initial)

            // Fill the bounded queue and leave it corked. A queue-space-based
            // credit scheme would send no REQUEST until PCM is consumed.
            h.sendAudio(channel = 0, payload = ByteArray(tlength.toInt()))

            val granted = h.awaitRequestCredit(tag = 49)
            assertTrue("Expected a wall-clock REQUEST grant, got $granted", granted > 0L)
        }
    }

    @Test
    fun playbackLatencyReplyReportsQueueAndFlushedIndices() {
        withHarness(bufferMillis = 500) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 51,
                body = { writePlaybackCreateBodyV16(it, corked = true) }
            )
            val create = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), create.readU32())
            assertEquals(51L, create.readU32())
            create.readU32()                            // channel
            create.readU32()                            // sink input
            create.readU32()                            // initial credit
            create.readU32()                            // maxlength
            create.readU32()                            // tlength
            create.readU32()                            // prebuf
            create.readU32()                            // minreq

            h.sendAudio(channel = 0, payload = ByteArray(8))
            val queued = h.requestPlaybackLatency(tag = 52)
            assertEquals(8L, queued.writeIndex)
            assertEquals(0L, queued.readIndex)
            assertEquals(0L, queued.sinkUsec)
            assertFalse(queued.playing)
            assertEquals(0L, queued.underrunFor)
            assertEquals(0L, queued.playingFor)

            h.sendCommand(command = PACommand.FLUSH_PLAYBACK_STREAM, tag = 53) {
                it.writeU32(0)
            }
            h.awaitReply(tag = 53)
            // The accepted total includes flushed audio, so read_index
            // advances over it and the writer-to-reader difference is zero.
            val flushed = h.requestPlaybackLatency(tag = 54)
            assertEquals(8L, flushed.writeIndex)
            assertEquals(8L, flushed.readIndex)
            assertEquals(0L, flushed.sinkUsec)
            assertFalse(flushed.playing)
        }
    }

    @Test
    fun nativeSinkRateIsAdvertisedForServerAndSink() {
        withHarness(sinkRate = 48_000) { h ->
            h.authV16()

            h.sendCommand(command = PACommand.GET_SERVER_INFO, tag = 60)
            val server = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), server.readU32())
            assertEquals(60L, server.readU32())
            server.readString()   // server name
            server.readString()   // version
            server.readString()   // user
            server.readString()   // host
            val (fmt, ch, rate) = server.readSampleSpec()
            assertEquals(PAConst.SAMPLE_FORMAT, fmt)
            assertEquals(PAConst.CHANNELS, ch)
            assertEquals(48_000L, rate)

            h.sendCommand(
                command = PACommand.GET_SINK_INFO,
                tag = 61,
                body = {
                    it.writeU32(0)
                    it.writeString("AndroidSink")
                }
            )
            val sink = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), sink.readU32())
            assertEquals(61L, sink.readU32())
            sink.readU32()        // index
            sink.readString()     // name
            sink.readString()     // description
            val (sinkFmt, sinkCh, sinkRate) = sink.readSampleSpec()
            assertEquals(PAConst.SAMPLE_FORMAT, sinkFmt)
            assertEquals(PAConst.CHANNELS, sinkCh)
            assertEquals(48_000L, sinkRate)
        }
    }

    @Test
    fun playbackDefaultsScaleWithNativeSinkRate() {
        withHarness(sinkRate = 48_000) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 62,
                // Corked so no writer coroutine races the reply on slow CI VMs.
                body = { w ->
                    w.writeSampleSpec(PASampleFormat.S16LE, 2, 48_000)
                    w.writeChannelMap(byteArrayOf(1, 2))
                    w.writeU32(PAConst.INVALID_INDEX)
                    w.writeString("AndroidSink")
                    w.writeU32(PAConst.INVALID_INDEX)  // maxlength -> default
                    w.writeBoolean(true)
                    w.writeU32(0L)                     // tlength hint, ignored
                    w.writeU32(PAConst.INVALID_INDEX)  // prebuf -> default
                    w.writeU32(PAConst.INVALID_INDEX)  // minreq -> default
                    w.writeU32(0L)
                    w.writeCVolume(longArrayOf(PAConst.VOLUME_NORM, PAConst.VOLUME_NORM))
                    repeat(7) { w.writeBoolean(false) }
                    w.writeBoolean(false)
                    w.writeBoolean(false)
                    w.writeProplistStrings(mapOf("application.name" to "unit-test-client"))
                    repeat(5) { w.writeBoolean(false) }
                }
            )

            val bytesPerFrame = pcmBytesPerFrame(PASampleFormat.S16LE, 2)
            val expectedTl = AudioBuffer.bytesForMillis(
                AudioBuffer.DEFAULT_MILLIS, 48_000, bytesPerFrame
            ).toLong()
            val expectedPre = AudioBuffer.bytesForMillis(400, 48_000, bytesPerFrame).toLong()
            val expectedMin = AudioBuffer.bytesForMillis(200, 48_000, bytesPerFrame).toLong()
            val expectedMax = AudioBuffer.bytesForMillis(1_600, 48_000, bytesPerFrame).toLong()

            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(62L, reply.readU32())
            assertEquals(0L, reply.readU32())        // channel
            assertEquals(0L, reply.readU32())        // sink input
            assertEquals(expectedTl, reply.readU32()) // requested_bytes
            assertEquals(maxOf(expectedMax, expectedTl), reply.readU32())
            assertEquals(expectedTl, reply.readU32()) // tlength
            assertEquals(expectedPre, reply.readU32())
            assertEquals(expectedMin, reply.readU32())
        }
    }

    @Test
    fun playbackNegotiationAlignsBufferAttributesToFrames() {
        withHarness(bufferMillis = 333) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 48,
                body = {
                    writePlaybackCreateBodyV16(
                        it,
                        corked = true,
                        rate = 44_100,
                        tlength = 16_385L,
                    )
                }
            )
            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(48L, reply.readU32())
            reply.readU32()                            // channel
            reply.readU32()                            // sink input
            reply.readU32()                            // initial credit
            reply.readU32()                            // maxlength
            val tlength = reply.readU32()
            reply.readU32()                            // prebuf
            reply.readU32()                            // minreq
            val expectedTl = 16_384L
            assertEquals(expectedTl, tlength)
            assertEquals(0L, tlength % 4L)
        }
    }

    @Test
    fun playbackStreamWritesToDirectOutputWhenAvailable() {
        val received = ByteArrayOutputStream()
        val written = CountDownLatch(1)
        val sink = object : DirectAudioSink {
            override fun write(data: ByteArray, offset: Int, length: Int): Int {
                synchronized(received) { received.write(data, offset, length) }
                written.countDown()
                return length
            }

            override fun flush() = Unit
            override fun close() = Unit
        }
        val direct = object : DirectAudioOutput {
            override val version: Long = 1L
            override fun isAvailable(): Boolean = true
            override fun open(sampleRate: Int, channels: Int, format: Int): DirectAudioSink = sink
        }
        withHarness(directOutput = direct) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 44,
                body = {
                    writePlaybackCreateBodyV16(
                        it,
                        corked = false,
                        format = PASampleFormat.S16LE,
                        rate = 44_100
                    )
                }
            )
            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(44L, reply.readU32())

            val pcm = byteArrayOf(1, 0, 2, 0)
            h.sendAudio(0, pcm)
            assertTrue(written.await(5, TimeUnit.SECONDS))
            assertArrayEquals(pcm, synchronized(received) { received.toByteArray() })
        }
    }

    @Test
    fun stalledDirectOutputStillGrantsCreditAndAnswersLatency() {
        val writeAttempts = CountDownLatch(1)
        val sink = object : DirectAudioSink {
            override fun write(data: ByteArray, offset: Int, length: Int): Int {
                writeAttempts.countDown()
                return 0
            }

            override fun flush() = Unit
            override fun close() = Unit
        }
        val direct = object : DirectAudioOutput {
            override val version: Long = 1L
            override fun isAvailable(): Boolean = true
            override fun open(sampleRate: Int, channels: Int, format: Int): DirectAudioSink = sink
        }
        withHarness(bufferMillis = 200, directOutput = direct) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 61,
                body = {
                    writePlaybackCreateBodyV16(
                        it,
                        corked = false,
                        format = PASampleFormat.S16LE,
                        rate = 44_100
                    )
                }
            )
            val create = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), create.readU32())
            assertEquals(61L, create.readU32())
            create.readU32()                            // channel
            create.readU32()                            // sink input
            val initialCredit = create.readU32()
            assertTrue(initialCredit > 0L)

            // The direct sink consumes nothing, so the writer retries the
            // same chunk while the bounded queue fills and evicts.
            h.sendAudio(channel = 0, payload = ByteArray(initialCredit.toInt()))
            assertTrue("Direct writer never attempted a write", writeAttempts.await(5, TimeUnit.SECONDS))

            val granted = h.awaitRequestCredit(tag = 61)
            assertTrue("Stalled output blocked credit refill, got $granted", granted > 0L)

            val latency = h.requestPlaybackLatency(tag = 62)
            assertTrue("Stalled output blocked latency reply", latency.writeIndex >= initialCredit)
        }
    }

    @Test
    fun createPlaybackAccepts24Bit48kStream() {
        withHarness(bufferMillis = 500) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 43,
                body = {
                    writePlaybackCreateBodyV16(
                        it,
                        corked = true,
                        format = PASampleFormat.S24_32LE,
                        rate = 48_000
                    )
                }
            )

            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(43L, reply.readU32())
            reply.readU32()  // channel
            reply.readU32()  // sink input
            reply.readU32()  // requested bytes
            reply.readU32()  // maxlength
            reply.readU32()  // tlength
            reply.readU32()  // prebuf
            reply.readU32()  // minreq

            val (fmt, ch, rate) = reply.readSampleSpec()
            assertEquals(PASampleFormat.S24_32LE, fmt)
            assertEquals(2, ch)
            assertEquals(48_000L, rate)
        }
    }

    @Test
    fun createPlaybackAcceptsFloat32At96k() {
        withHarness(bufferMillis = 500) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 44,
                body = {
                    writePlaybackCreateBodyV16(
                        it,
                        corked = true,
                        format = PASampleFormat.FLOAT32LE,
                        rate = 96_000
                    )
                }
            )

            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(44L, reply.readU32())
            reply.readU32()
            reply.readU32()
            reply.readU32()
            reply.readU32()
            reply.readU32()
            reply.readU32()
            reply.readU32()

            val (fmt, ch, rate) = reply.readSampleSpec()
            assertEquals(PASampleFormat.FLOAT32LE, fmt)
            assertEquals(2, ch)
            assertEquals(96_000L, rate)
        }
    }

    @Test
    fun flushRestoresWriteCredit() {
        withHarness(bufferMillis = 200) { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 46,
                body = { writePlaybackCreateBodyV16(it, corked = true) }
            )

            val create = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), create.readU32())
            assertEquals(46L, create.readU32())
            assertEquals(0L, create.readU32())          // channel
            create.readU32()                            // sink input
            val requested = create.readU32()             // initial credit
            create.readU32()                            // maxlength
            val tlength = create.readU32()
            create.readU32()                            // prebuf
            create.readU32()                            // minreq

            assertEquals(tlength, requested)

            // The client uses up every byte of credit. The stream is corked,
            // so the writer does not consume the queued PCM.
            h.sendAudio(channel = 0, payload = ByteArray(requested.toInt()))
            h.sendCommand(command = PACommand.FLUSH_PLAYBACK_STREAM, tag = 47) {
                it.writeU32(0)
            }

            assertReplyTag(h.readCommandFrame(), 47)

            var granted = -1L
            repeat(5) {
                if (granted >= 0) return@repeat
                val frame = h.readCommandFrame()
                val r = TagStructReader(frame.payload)
                if (r.readU32() == PACommand.REQUEST.toLong()) {
                    r.readU32()  // tag
                    assertEquals(0L, r.readU32())  // channel
                    granted = r.readU32()
                }
            }

            // Flushing dropped a full buffer. Without a fresh REQUEST the
            // client stays at zero writable bytes and playback stalls.
            assertEquals(tlength, granted)
        }
    }

    @Test
    fun unsupportedFormatReportsNotSupportedNotModinit() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_PLAYBACK_STREAM,
                tag = 45,
                body = {
                    writePlaybackCreateBodyV16(
                        it,
                        corked = true,
                        format = PASampleFormat.U8
                    )
                }
            )

            val reply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.ERROR.toLong(), reply.readU32())
            assertEquals(45L, reply.readU32())
            // PA_ERR_NOTSUPPORTED is 19; 14 is PA_ERR_MODINIT ("Module
            // initialization failed"), which is what the client used to see.
            assertEquals(19L, reply.readU32())
        }
    }

    @Test
    fun setSourceVolumeAndMuteAreAckedWithoutEvents() {
        withHarness { h ->
            h.authV16()

            h.sendCommand(
                command = PACommand.SET_SOURCE_VOLUME,
                tag = 50,
                body = {
                    it.writeU32(0)
                    it.writeString("AndroidSource")
                    it.writeCVolume(longArrayOf(31_000L))
                }
            )
            val volumeReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), volumeReply.readU32())
            assertEquals(50L, volumeReply.readU32())
            assertEquals(0, volumeReply.remaining())

            h.sendCommand(
                command = PACommand.SET_SOURCE_MUTE,
                tag = 51,
                body = {
                    it.writeU32(0)
                    it.writeString("AndroidSource")
                    it.writeBoolean(true)
                }
            )
            val muteReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), muteReply.readU32())
            assertEquals(51L, muteReply.readU32())
            assertEquals(0, muteReply.remaining())
        }
    }

    @Test
    fun statAndAckCommandsReturnReply() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(command = PACommand.STAT, tag = 60)
            val stat = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), stat.readU32())
            assertEquals(60L, stat.readU32())
            repeat(5) { assertEquals(0L, stat.readU32()) }

            h.sendCommand(command = PACommand.SUBSCRIBE, tag = 61)
            val sub = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), sub.readU32())
            assertEquals(61L, sub.readU32())

            h.sendCommand(command = PACommand.GET_CARD_INFO_LIST, tag = 62)
            val card = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), card.readU32())
            assertEquals(62L, card.readU32())
        }
    }

    @Test
    fun createRecordStreamIsRejectedAndRecordCommandsAck() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(
                command = PACommand.CREATE_RECORD_STREAM,
                tag = 70,
                body = { writeRecordCreateBodyV16(it, peakDetect = true) }
            )

            val createReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.ERROR.toLong(), createReply.readU32())
            assertEquals(70L, createReply.readU32())
            assertEquals(PAError.NOT_SUPPORTED.toLong(), createReply.readU32())

            h.sendCommand(
                command = PACommand.CORK_PLAYBACK_STREAM,
                tag = 71,
                body = {
                    it.writeU32(0)
                    it.writeBoolean(true)
                }
            )
            val corkReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), corkReply.readU32())
            assertEquals(71L, corkReply.readU32())

            h.sendCommand(
                command = PACommand.DELETE_RECORD_STREAM,
                tag = 72,
                body = { it.writeU32(1) }
            )
            val deleteReply = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), deleteReply.readU32())
            assertEquals(72L, deleteReply.readU32())
        }
    }

    @Test
    fun ackOnlyCommandsReturnReply() {
        withHarness { h ->
            h.authV16()
            h.sendCommand(command = PACommand.DRAIN_PLAYBACK_STREAM, tag = 80) {
                it.writeU32(0)
            }
            assertReplyTag(h.readCommandFrame(), 80)

            h.sendCommand(command = PACommand.FLUSH_PLAYBACK_STREAM, tag = 81) {
                it.writeU32(0)
            }
            assertReplyTag(h.readCommandFrame(), 81)

            h.sendCommand(command = PACommand.TRIGGER_PLAYBACK_STREAM, tag = 82)
            assertReplyTag(h.readCommandFrame(), 82)

            h.sendCommand(command = PACommand.PREBUF_PLAYBACK_STREAM, tag = 83)
            assertReplyTag(h.readCommandFrame(), 83)

            h.sendCommand(command = PACommand.CORK_RECORD_STREAM, tag = 84)
            assertReplyTag(h.readCommandFrame(), 84)

            h.sendCommand(command = PACommand.FLUSH_RECORD_STREAM, tag = 85)
            assertReplyTag(h.readCommandFrame(), 85)
        }
    }

    @Test
    fun sourceAndSinkInfoListCommandsReply() {
        withHarness { h ->
            h.authV16()

            h.sendCommand(command = PACommand.GET_SINK_INFO_LIST, tag = 90)
            val sink = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), sink.readU32())
            assertEquals(90L, sink.readU32())
            assertEquals(0L, sink.readU32())

            h.sendCommand(command = PACommand.GET_SOURCE_INFO_LIST, tag = 91)
            val source = TagStructReader(h.readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), source.readU32())
            assertEquals(91L, source.readU32())
            assertEquals(0, source.remaining())
        }
    }

    private data class LatencyReply(
        val sinkUsec: Long,
        val playing: Boolean,
        val writeIndex: Long,
        val readIndex: Long,
        val underrunFor: Long,
        val playingFor: Long,
    )

    private fun readUsec(r: TagStructReader): Long {
        assertEquals(PATag.USEC, r.readTag())
        val hi = r.readRawU32()
        val lo = r.readRawU32()
        return (hi shl 32) or lo
    }



    private fun writePlaybackCreateBodyV16(
        w: TagStructWriter,
        corked: Boolean,
        format: Int = PASampleFormat.S16LE,
        rate: Long = 44_100,
        tlength: Long = 16_384L,
    ) {
        w.writeSampleSpec(format, 2, rate)
        w.writeChannelMap(byteArrayOf(1, 2))
        w.writeU32(PAConst.INVALID_INDEX)
        w.writeString("AndroidSink")
        w.writeU32(PAConst.MAX_BYTES.toLong())
        w.writeBoolean(corked)
        w.writeU32(tlength)
        w.writeU32(8_192L)
        w.writeU32(4_096L)
        w.writeU32(0L)
        w.writeCVolume(longArrayOf(PAConst.VOLUME_NORM, PAConst.VOLUME_NORM))
        repeat(7) { w.writeBoolean(false) }
        w.writeBoolean(false)
        w.writeBoolean(false)
        w.writeProplistStrings(mapOf("application.name" to "unit-test-client"))
        w.writeBoolean(false)
        w.writeBoolean(false)
        w.writeBoolean(false)
        w.writeBoolean(false)
        w.writeBoolean(false)
    }

    private fun writeRecordCreateBodyV16(w: TagStructWriter, peakDetect: Boolean) {
        w.writeSampleSpec(PASampleFormat.S16LE, 1, 44_100)
        w.writeChannelMap(byteArrayOf(3))
        w.writeU32(PAConst.INVALID_INDEX)
        w.writeString("AndroidSource")
        w.writeU32(PAConst.MAX_BYTES.toLong())
        w.writeBoolean(false)
        w.writeU32(4_096L)
        repeat(7) { w.writeBoolean(false) }
        w.writeBoolean(peakDetect)
        w.writeBoolean(false)
        w.writeProplistStrings(mapOf("application.name" to "unit-test-client"))
        w.writeU32(0)
        w.writeBoolean(false)
        w.writeBoolean(false)
        w.writeBoolean(false)
    }

    private fun assertReplyTag(frame: PulseFrame, tag: Long) {
        val r = TagStructReader(frame.payload)
        assertEquals(PACommand.REPLY.toLong(), r.readU32())
        assertEquals(tag, r.readU32())
    }

    private fun withHarness(
        bufferMillis: Int = AudioBuffer.DEFAULT_MILLIS,
        sinkRate: Int = PAConst.SAMPLE_RATE,
        directOutput: DirectAudioOutput? = null,
        block: (Harness) -> Unit
    ) {
        val harness = Harness(bufferMillis, sinkRate, directOutput)
        try {
            block(harness)
        } finally {
            harness.close()
        }
    }

    private fun resetAudioState() {
        ServerAudioState.sinkVolume.set(PAConst.VOLUME_NORM)
        ServerAudioState.sinkMuted.set(false)
    }

    private class Harness(
        bufferMillis: Int = AudioBuffer.DEFAULT_MILLIS,
        sinkRate: Int = PAConst.SAMPLE_RATE,
        directOutput: DirectAudioOutput? = null
    ) {
        private val serverSocket = ServerSocket(0)
        private val clientSocket = Socket("127.0.0.1", serverSocket.localPort).apply { soTimeout = 10_000 }
        private val serverClient = serverSocket.accept()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val statuses = mutableListOf<String>()
        private val formats = mutableListOf<String>()
        private val clientNames = mutableListOf<String>()
        private val playbackStates = mutableListOf<Boolean>()
        private val handler = PulseClientHandler(
            serverClient,
            { msg -> synchronized(statuses) { statuses.add(msg) } },
            scope,
            bufferMillis,
            sinkRate,
            onFormat = { summary -> synchronized(formats) { formats.add(summary) } },
            directOutput = directOutput,
            onPlaybackActive = { active ->
                synchronized(playbackStates) { playbackStates.add(active) }
            },
            onClientName = { name -> synchronized(clientNames) { clientNames.add(name) } },
        )
        private val runner = thread(start = true, name = "PulseClientHandlerTest") { handler.run() }
        private val input = BufferedInputStream(clientSocket.getInputStream())
        private val output = BufferedOutputStream(clientSocket.getOutputStream())

        fun authV16() {
            sendCommand(
                command = PACommand.AUTH,
                tag = 100,
                body = {
                    it.writeU32(16)
                    it.writeArbitrary(ByteArray(PAConst.COOKIE_LENGTH))
                }
            )
            val reply = TagStructReader(readCommandFrame().payload)
            assertEquals(PACommand.REPLY.toLong(), reply.readU32())
            assertEquals(100L, reply.readU32())
        }

        fun sendCommand(command: Int, tag: Long, body: (TagStructWriter) -> Unit = {}) {
            val w = TagStructWriter()
            w.writeU32(command.toLong())
            w.writeU32(tag)
            body(w)
            PulseFrame.command(w.toByteArray()).writeTo(output)
        }

        fun sendAudio(channel: Int, payload: ByteArray) {
            PulseFrame.audio(channel, payload).writeTo(output)
        }

        fun readCommandFrame(): PulseFrame {
            repeat(100) {
                val frame = PulseFrame.read(input)
                if (frame.isCommand) return frame
            }
            throw AssertionError("Expected command frame")
        }

        fun awaitReply(tag: Long, timeoutMs: Long = 5_000) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val frame = readCommandFrame()
                val r = TagStructReader(frame.payload)
                if (r.readU32() == PACommand.REPLY.toLong() && r.readU32() == tag) {
                    return
                }
            }
            throw AssertionError("Timed out waiting for REPLY tag $tag")
        }

        fun requestPlaybackLatency(tag: Long): LatencyReply {
            sendCommand(
                command = PACommand.GET_PLAYBACK_LATENCY,
                tag = tag,
                body = {
                    it.writeU32(0)
                    it.writeTimeval(1L, 2L)
                }
            )
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline) {
                val frame = readCommandFrame()
                val r = TagStructReader(frame.payload)
                if (r.readU32() != PACommand.REPLY.toLong() || r.readU32() != tag) {
                    continue
                }
                val sink = readUsec(r)
                readUsec(r)                             // source output latency
                val playing = r.readBoolean()
                r.readTimeval()                         // echoed client time
                r.readTimeval()                         // server time
                val writeIndex = readTaggedInt(r, PATag.S64)
                val readIndex = readTaggedInt(r, PATag.S64)
                val underrun = readTaggedInt(r, PATag.U64)
                val playingFor = readTaggedInt(r, PATag.U64)
                return LatencyReply(
                    sink,
                    playing,
                    writeIndex,
                    readIndex,
                    underrun,
                    playingFor,
                )
            }
            throw AssertionError("Timed out waiting for latency reply $tag")
        }

        private fun readTaggedInt(r: TagStructReader, expectedTag: Byte): Long {
            assertEquals(expectedTag, r.readTag())
            val hi = r.readRawU32()
            val lo = r.readRawU32()
            return (hi shl 32) or lo
        }

        private fun readUsec(r: TagStructReader): Long =
            readTaggedInt(r, PATag.USEC)

        fun awaitRequestCredit(tag: Long, timeoutMs: Long = 5_000): Long {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val frame = readCommandFrame()
                val r = TagStructReader(frame.payload)
                when (r.readU32()) {
                    PACommand.REQUEST.toLong() -> {
                        r.readU32()                    // tag
                        assertEquals(0L, r.readU32())  // channel
                        return r.readU32()
                    }
                    PACommand.REPLY.toLong() -> {
                        val replyTag = r.readU32()
                        if (replyTag == tag) return -1L
                    }
                }
            }
            throw AssertionError("Timed out waiting for REQUEST tag $tag")
        }

        fun hasStatusContaining(text: String): Boolean {
            synchronized(statuses) {
                return statuses.any { msg -> msg.contains(text) }
            }
        }

        fun clientNames(): List<String> = synchronized(clientNames) { clientNames.toList() }

        fun awaitStatusContaining(text: String, timeoutMs: Long = 5_000): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (hasStatusContaining(text)) return true
                Thread.sleep(10)
            }
            return hasStatusContaining(text)
        }

        fun awaitPlaybackStates(expected: List<Boolean>, timeoutMs: Long = 5_000): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                synchronized(playbackStates) {
                    if (playbackStates == expected) return true
                }
                Thread.sleep(10)
            }
            synchronized(playbackStates) { return playbackStates == expected }
        }

        fun awaitFormat(text: String, timeoutMs: Long = 5_000): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                synchronized(formats) {
                    if (formats.any { it == text }) return true
                }
                Thread.sleep(10)
            }
            synchronized(formats) { return formats.any { it == text } }
        }

        fun close() {
            runCatching { clientSocket.close() }
            runCatching { serverClient.close() }
            runCatching { serverSocket.close() }
            scope.cancel()
            runner.join(5_000)
        }
    }
}
