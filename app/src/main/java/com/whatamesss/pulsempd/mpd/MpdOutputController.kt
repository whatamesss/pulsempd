package com.whatamesss.pulsempd.mpd

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Keeps the configured MPD output in sync with the server lifecycle: enabled
 * while the PulseAudio server is listening, disabled the moment it stops.
 *
 * Commands run on a private IO scope instead of the service lifecycle, so a
 * slow or unreachable MPD host cannot block the Stop button or cancel the
 * disable when the service shuts down.
 *
 * Enabling is retried: right after a boot the network or the MPD host is often
 * not reachable yet, and a single failed attempt used to leave the output
 * disabled until the user pressed Start/Stop.
 *
 * Disabling is deliberate and never skipped. [disable] is fire-and-forget for
 * interactive stops; [disableBlocking] waits briefly so the command still runs
 * when the process is about to die (for example in `onDestroy`).
 */
class MpdOutputController(
    private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var active = false

    private var retryJob: Job? = null
    private var disableJob: Job? = null

    @Synchronized
    fun enable() {
        active = true
        retryJob?.cancel()
        retryJob = scope.launch {
            // A pending disable must finish first so it cannot turn the output
            // back off after we enable it.
            disableJob?.join()
            retryEnable()
        }
    }

    /** Disables the output without waiting for the MPD host. */
    @Synchronized
    fun disable() {
        if (!active && disableJob == null) return
        active = false
        retryJob?.cancel()
        retryJob = null
        val config = MpdPreferences.load(context)
        if (!config.isConfigured) return
        disableJob = scope.launch { performDisable(config) }
    }

    /**
     * Disables an output left enabled by a previous process.
     *
     * Called when the service is created, before it starts listening. A process
     * that was killed (or a shutdown that never reached us) cannot run its own
     * disable, so the marker in [MpdOutputState] is the only record that MPD
     * may still be pointed at a tunnel that no longer exists.
     */
    @Synchronized
    fun disableStaleOutput() {
        if (!MpdOutputState.mayBeEnabled(context)) return
        val config = MpdPreferences.load(context)
        if (!config.isConfigured) {
            MpdOutputState.markDisabled(context)
            return
        }
        active = false
        retryJob?.cancel()
        retryJob = null
        if (disableJob == null) {
            disableJob = scope.launch { performDisable(config) }
        }
    }

    /**
     * Blocking form of [disableStaleOutput] for broadcast receivers and other
     * short-lived components that may be killed as soon as their callback
     * returns. Waits up to [timeoutMs] for the disable command.
     */
    @Synchronized
    fun disableStaleBlocking(timeoutMs: Long = SHUTDOWN_TIMEOUT_MS) {
        if (!MpdOutputState.mayBeEnabled(context)) return
        val config = MpdPreferences.load(context)
        if (!config.isConfigured) {
            MpdOutputState.markDisabled(context)
            return
        }
        active = false
        retryJob?.cancel()
        retryJob = null
        val previous = disableJob
        val latch = CountDownLatch(1)
        disableJob = scope.launch {
            previous?.join()
            performDisable(config)
            latch.countDown()
        }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    /**
     * Disables the output and waits up to [timeoutMs] for the command to finish.
     * Call from a background thread, or from teardown where a short wait is
     * preferable to leaving MPD playing into a tunnel that no longer exists.
     */
    @Synchronized
    fun disableBlocking(timeoutMs: Long = SHUTDOWN_TIMEOUT_MS) {
        if (!active && disableJob == null) return
        active = false
        retryJob?.cancel()
        retryJob = null
        val config = MpdPreferences.load(context)
        if (!config.isConfigured) return

        val previous = disableJob
        val latch = CountDownLatch(1)
        disableJob = scope.launch {
            previous?.join()
            performDisable(config)
            latch.countDown()
        }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    private suspend fun performDisable(config: MpdPreferences.Config) {
        setEnabled(config, enabled = false).onFailure {
            Log.w(TAG, "MPD disable failed for '${config.outputName}'", it)
        }
    }

    private suspend fun CoroutineScope.retryEnable() {
        var delayMs = INITIAL_RETRY_MS
        var warned = false
        var done = false
        val deadline = System.currentTimeMillis() + RETRY_WINDOW_MS

        while (isActive && active && !done) {
            val config = MpdPreferences.load(context)
            if (!config.isConfigured) {
                // On a fresh install the zero-config output name is resolved
                // in the background after the server has already started.
                // Keep watching until that one-time offer is saved; once the
                // defaults were applied, an empty config is the user's choice
                // to leave MPD switched off.
                if (MpdPreferences.defaultsApplied(context) ||
                    System.currentTimeMillis() >= deadline
                ) {
                    done = true
                } else {
                    delay(CONFIG_RETRY_MS)
                }
            } else if (setEnabled(config, enabled = true).isSuccess) {
                Log.i(TAG, "MPD output '${config.outputName}' enabled")
                done = true
            } else {
                if (!warned) {
                    Log.w(TAG, "MPD output '${config.outputName}' not reachable yet; retrying")
                    warned = true
                }
                if (System.currentTimeMillis() >= deadline) {
                    Log.w(TAG, "Giving up on MPD output '${config.outputName}' for now")
                    done = true
                } else {
                    delay(delayMs)
                    delayMs = (delayMs * 2).coerceAtMost(MAX_RETRY_MS)
                }
            }
        }
    }

    private suspend fun setEnabled(
        config: MpdPreferences.Config,
        enabled: Boolean,
    ): Result<Unit> = mutex.withLock {
        // A retry that was already in flight when the server stopped must not
        // re-enable the output after the disable command.
        if (enabled && !active) return@withLock Result.success(Unit)
        MpdClient.setOutputEnabled(config, enabled).onSuccess {
            // Persisted so a later process can clean up after a hard kill.
            if (enabled) MpdOutputState.markEnabled(context) else MpdOutputState.markDisabled(context)
        }
    }

    private companion object {
        const val TAG = "MpdOutput"
        const val INITIAL_RETRY_MS = 2_000L
        const val CONFIG_RETRY_MS = 250L
        const val MAX_RETRY_MS = 30_000L
        const val RETRY_WINDOW_MS = 5 * 60_000L

        /**
         * The client uses 1s connect/read timeouts, so a normal disable takes
         * at most a couple of seconds. Stay below Android's 5s ANR limit even
         * when an interrupted retry still holds the mutex.
         */
        const val SHUTDOWN_TIMEOUT_MS = 3_000L
    }
}
