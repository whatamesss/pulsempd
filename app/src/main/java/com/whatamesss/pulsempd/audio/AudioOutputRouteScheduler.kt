package com.whatamesss.pulsempd.audio

import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serializes Android audio-route changes on a dedicated daemon thread.
 *
 * USB state callbacks fire on the playback/protocol thread while direct
 * sinks open and close. Vendor audio-policy IPC and preference commits must
 * never block that thread: if the TV audio output stalls while the route is
 * changing, blocking the protocol reader would stop draining the tunnel and
 * could back up MPD's other endpoints too.
 */
internal class AudioOutputRouteScheduler(
    private val router: AudioOutputRouter,
    private val desiredActive: () -> Boolean,
    private val executor: ExecutorService = newExecutor(),
) {
    private val updateQueued = AtomicBoolean(false)
    private val lock = Any()

    /** Recover a persisted route left behind by a killed process, off-thread. */
    fun restoreStale() {
        execute {
            synchronized(lock) {
                runCatching { router.restore() }
                    .onFailure { Log.w(TAG, "Could not restore saved audio route", it) }
            }
        }
    }

    /**
     * Coalesces route updates. The desired state is recomputed when the
     * queued task actually runs, so a rapid open/close or stop sequence
     * cannot apply a stale route after release().
     */
    fun requestUpdate() {
        if (!updateQueued.compareAndSet(false, true)) return
        val accepted = execute {
            updateQueued.set(false)
            synchronized(lock) {
                runCatching { router.update(desiredActive()) }
                    .onFailure { Log.w(TAG, "Could not update Android audio route", it) }
            }
        }
        if (!accepted) updateQueued.set(false)
    }

    /** Restores synchronously so shutdown does not leave SPDIF selected. */
    fun release() {
        synchronized(lock) {
            runCatching { router.restore() }
                .onFailure { Log.w(TAG, "Could not restore Android audio route", it) }
        }
    }

    fun shutdown() {
        executor.shutdownNow()
    }

    private fun execute(task: () -> Unit): Boolean = try {
        executor.execute(task)
        true
    } catch (e: RejectedExecutionException) {
        Log.w(TAG, "Audio routing worker is shut down", e)
        false
    }

    private companion object {
        const val TAG = "AudioOutputRoute"

        fun newExecutor(): ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "AudioOutputRoute").apply { isDaemon = true }
        }
    }
}
