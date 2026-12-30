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
 * Losing audio focus temporarily suppresses the output without stopping the
 * PulseAudio server. The next focus gain restores it.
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
@Suppress("TooManyFunctions")
class MpdOutputController(
    private val context: Context,
    private val onRemoteDisabled: () -> Unit = {},
    private val monitorIntervalMs: Long = MONITOR_INTERVAL_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var active = false

    @Volatile
    private var focusSuppressed = false

    private val canEnable: Boolean
        get() = active && !focusSuppressed

    private var retryJob: Job? = null
    private var disableJob: Job? = null
    private var monitorJob: Job? = null

    @Volatile
    private var monitorToken = 0L

    @Synchronized
    fun enable(onEnabled: (() -> Unit)? = null) {
        if (!MpdOutputPreferences.isEnabled(context)) return
        active = true
        retryJob?.cancel()
        retryJob = null
        stopMonitorLocked()
        if (focusSuppressed) return
        scheduleEnableLocked(onEnabled)
    }

    /** Disables the output without waiting for the MPD host. */
    @Synchronized
    fun disable() {
        val wasActive = active
        active = false
        focusSuppressed = false
        retryJob?.cancel()
        retryJob = null
        stopMonitorLocked()
        if (!wasActive && disableJob == null) return
        val config = currentOrLastEnabledConfig()
        if (config == null) return
        scheduleDisableLocked(config)
    }

    /**
     * Explicitly sends disableoutput to the configured MPD output, or to the
     * last known endpoint when MPD integration is disabled/cleared.
     *
     * Used when the server starts with the **MPD output** switch off or the
     * MPD field cleared/`null`, so any output MPD still has enabled is
     * disconnected even if our local stale flag was not set.
     */
    @Synchronized
    fun disableKnownOutput() {
        active = false
        focusSuppressed = false
        retryJob?.cancel()
        retryJob = null
        stopMonitorLocked()
        val config = currentOrLastEnabledConfig()
        if (config == null) {
            MpdOutputState.markDisabled(context)
            return
        }
        active = false
        focusSuppressed = false
        scheduleDisableLocked(config)
    }

    /**
     * Losing audio focus disables the output while the server keeps running.
     * The caller restores it through [restoreAfterFocus] when focus returns.
     * With no running server there is nothing to suppress, and remembering a
     * loss here would leave the output disabled on the next manual start.
     */
    @Synchronized
    fun suppressForFocus() {
        if (!active || focusSuppressed) return
        focusSuppressed = true
        retryJob?.cancel()
        retryJob = null
        stopMonitorLocked()
        val config = currentOrLastEnabledConfig()
        if (config == null) return
        scheduleDisableLocked(config)
    }

    /**
     * Focus is available again: re-enable the output if the server is still
     * running and invoke [onEnabled] once MPD accepted the command.
     */
    @Synchronized
    fun restoreAfterFocus(onEnabled: (() -> Unit)? = null) {
        focusSuppressed = false
        if (!active || !MpdOutputPreferences.isEnabled(context)) return
        scheduleEnableLocked(onEnabled)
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
        val config = currentOrLastEnabledConfig()
        if (config == null) {
            MpdOutputState.markDisabled(context)
            return
        }
        active = false
        focusSuppressed = false
        retryJob?.cancel()
        retryJob = null
        stopMonitorLocked()
        if (disableJob == null) {
            val previous = disableJob
            disableJob = scope.launch {
                previous?.join()
                performDisable(config)
            }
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
        val config = currentOrLastEnabledConfig()
        if (config == null) {
            MpdOutputState.markDisabled(context)
            return
        }
        active = false
        focusSuppressed = false
        retryJob?.cancel()
        retryJob = null
        stopMonitorLocked()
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
        val wasActive = active
        active = false
        focusSuppressed = false
        retryJob?.cancel()
        retryJob = null
        stopMonitorLocked()
        if (!wasActive && disableJob == null) return
        val config = currentOrLastEnabledConfig() ?: return

        val previous = disableJob
        val latch = CountDownLatch(1)
        disableJob = scope.launch {
            previous?.join()
            performDisable(config)
            latch.countDown()
        }
        runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    private fun scheduleEnableLocked(onEnabled: (() -> Unit)?) {
        retryJob?.cancel()
        val previous = disableJob
        retryJob = scope.launch {
            // A pending disable must finish first so it cannot turn the output
            // back off after we enable it.
            previous?.join()
            retryEnable(onEnabled)
        }
    }

    private fun scheduleDisableLocked(config: MpdPreferences.Config) {
        val previous = disableJob
        disableJob = scope.launch {
            previous?.join()
            performDisable(config)
        }
    }

    private suspend fun performDisable(config: MpdPreferences.Config) {
        setEnabled(config, enabled = false).onFailure {
            Log.w(TAG, "MPD disable failed for '${config.outputName}'", it)
        }
    }

    private suspend fun CoroutineScope.retryEnable(onEnabled: (() -> Unit)?) {
        var delayMs = INITIAL_RETRY_MS
        var warned = false
        val deadline = System.currentTimeMillis() + RETRY_WINDOW_MS
        var running = true

        while (isActive && canEnable && running) {
            if (!MpdOutputPreferences.isEnabled(context)) {
                break
            }
            val config = MpdPreferences.load(context)
            if (!config.isConfigured) {
                running = waitForConfig(deadline)
            } else if (tryEnableOutput(config, onEnabled)) {
                running = false
            } else {
                if (!warned) {
                    Log.w(TAG, "MPD output '${config.outputName}' not reachable yet; retrying")
                    warned = true
                }
                if (System.currentTimeMillis() >= deadline) {
                    Log.w(TAG, "Giving up on MPD output '${config.outputName}' for now")
                    running = false
                } else {
                    delay(delayMs)
                    delayMs = (delayMs * 2).coerceAtMost(MAX_RETRY_MS)
                }
            }
        }
    }

    /**
     * On a fresh install the zero-config output name is resolved in the
     * background after the server has already started. Keep watching until
     * that one-time offer is saved; once the defaults were applied, an empty
     * config is the user's choice to leave MPD switched off.
     */
    private suspend fun waitForConfig(deadline: Long): Boolean {
        if (MpdPreferences.defaultsApplied(context) ||
            System.currentTimeMillis() >= deadline
        ) {
            return false
        }
        delay(CONFIG_RETRY_MS)
        return true
    }

    private suspend fun CoroutineScope.tryEnableOutput(
        config: MpdPreferences.Config,
        onEnabled: (() -> Unit)?,
    ): Boolean {
        val enabled = setEnabled(config, enabled = true).isSuccess
        if (enabled && isActive && canEnable) {
            invokeEnabled(onEnabled)
            startMonitor(config)
        }
        return enabled
    }

    private fun invokeEnabled(onEnabled: (() -> Unit)?) {
        onEnabled?.let { callback ->
            runCatching { callback() }.onFailure {
                Log.w(TAG, "MPD enable callback failed", it)
            }
        }
    }

    @Synchronized
    private fun startMonitor(config: MpdPreferences.Config) {
        if (!active || focusSuppressed) return
        stopMonitorLocked()
        val token = monitorToken
        monitorJob = scope.launch {
            while (isActive) {
                delay(monitorIntervalMs)
                if (!isMonitorCurrent(token)) return@launch
                val enabled = MpdClient.isOutputEnabled(config).getOrNull() ?: continue
                if (!isMonitorCurrent(token)) return@launch
                if (!enabled) {
                    // Re-check before acting: an external endpoint may have
                    // re-enabled the output while the first query was in flight.
                    val stillDisabled =
                        MpdClient.isOutputEnabled(config).getOrNull() == false
                    if (!isMonitorCurrent(token)) return@launch
                    if (stillDisabled) {
                        handleRemoteDisabled(token)
                        return@launch
                    }
                }
            }
        }
    }

    private fun isMonitorCurrent(token: Long): Boolean =
        token == monitorToken &&
            active &&
            !focusSuppressed &&
            MpdOutputPreferences.isEnabled(context)

    @Synchronized
    private fun stopMonitorLocked() {
        monitorToken++
        monitorJob?.cancel()
        monitorJob = null
    }

    /**
     * Blocking MPD queries cannot be interrupted by coroutine cancellation, so
     * a canceled monitor can still finish its query. The token ensures only the
     * monitor started by the current enable may change the switch.
     */
    private fun handleRemoteDisabled(token: Long) {
        val notify = synchronized(this) {
            if (token != monitorToken) return
            if (!active || focusSuppressed || !MpdOutputPreferences.isEnabled(context)) {
                return
            }
            MpdOutputPreferences.setEnabled(context, false)
            active = false
            focusSuppressed = false
            retryJob?.cancel()
            retryJob = null
            MpdOutputState.markDisabled(context)
            stopMonitorLocked()
            true
        }
        if (notify) {
            runCatching { onRemoteDisabled() }.onFailure {
                Log.w(TAG, "MPD remote-disable callback failed", it)
            }
        }
    }

    private suspend fun setEnabled(
        config: MpdPreferences.Config,
        enabled: Boolean,
    ): Result<Unit> = mutex.withLock {
        // A retry that was already in flight when the server stopped or focus
        // was lost must not re-enable the output afterwards.
        if (enabled && !canEnable) return@withLock Result.success(Unit)
        val result = MpdClient.setOutputEnabled(config, enabled)
        if (result.isFailure) return@withLock result
        if (!enabled) {
            // Persisted so a later process can clean up after a hard kill.
            MpdOutputState.markDisabled(context)
            return@withLock Result.success(Unit)
        }
        MpdOutputState.markEnabled(context, config)
        if (canEnable && MpdOutputPreferences.isEnabled(context)) {
            return@withLock Result.success(Unit)
        }
        // The network call cannot be interrupted by cancellation. If the
        // switch or server was turned off while it was in flight, undo it
        // here instead of leaving an orphaned enabled output behind.
        Log.w(TAG, "MPD output '${config.outputName}' was disabled while enabling; reverting")
        MpdClient.setOutputEnabled(config, false)
            .onSuccess { MpdOutputState.markDisabled(context) }
            .onFailure { Log.w(TAG, "MPD revert disable failed for '${config.outputName}'", it) }
        Result.failure(IllegalStateException("MPD output enable was superseded"))
    }

    /**
     * Current MPD config when enabled, otherwise the endpoint remembered when
     * the output was last enabled, so clearing the field or setting `null`
     * can still disable a stale output left behind by a dead process.
     */
    private fun currentOrLastEnabledConfig(): MpdPreferences.Config? {
        val current = MpdPreferences.load(context)
        if (current.isConfigured) return current
        return MpdOutputState.lastEnabledConfig(context)
            ?: MpdPreferences.lastConfigured(context)
    }

    private companion object {
        const val TAG = "MpdOutput"
        const val INITIAL_RETRY_MS = 2_000L
        const val CONFIG_RETRY_MS = 250L
        const val MAX_RETRY_MS = 30_000L
        const val RETRY_WINDOW_MS = 5 * 60_000L
        const val MONITOR_INTERVAL_MS = 5_000L

        /**
         * The client uses 1s connect/read timeouts, so a normal disable takes
         * at most a couple of seconds. Stay below Android's 5s ANR limit even
         * when an interrupted retry still holds the mutex.
         */
        const val SHUTDOWN_TIMEOUT_MS = 3_000L
    }
}
