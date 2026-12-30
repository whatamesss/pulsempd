package com.whatamesss.pulsempd.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.audio.HttpStreamPlayer
import com.whatamesss.pulsempd.audio.MediaHttpStreamPlayer
import com.whatamesss.pulsempd.mpd.HttpSource
import com.whatamesss.pulsempd.mpd.HttpSourcePreferences
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdClient
import com.whatamesss.pulsempd.mpd.MpdOutputController
import com.whatamesss.pulsempd.mpd.MpdOutputPreferences
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.mpd.NetworkNames
import com.whatamesss.pulsempd.proto.PAConst
import com.whatamesss.pulsempd.proto.PulseClientHandler
import com.whatamesss.pulsempd.ui.BufferPreferences
import com.whatamesss.pulsempd.usb.UsbAudioManager
import com.whatamesss.pulsempd.ui.MainActivity
import kotlinx.coroutines.*
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val TAG             = "PulseAudioService"
private const val NOTIF_CHANNEL   = "pulsempd"
private const val NOTIF_ID        = 1
private const val DEFAULT_PORT    = PAConst.DEFAULT_PORT
private const val MIN_OUTPUT_RATE     = 8_000
private const val MAX_OUTPUT_RATE     = 192_000
private const val FALLBACK_OUTPUT_RATE = 48_000
private const val DISCONNECT_AFTER_DISABLE_MS = 750L

sealed class ServerState {
    object Idle      : ServerState()
    object Starting  : ServerState()
    data class Running(val port: Int, val ip: String) : ServerState()
    data class ClientConnected(
        val ip: String,
        val localIp: String,
        val port: Int,
        val format: String = "",
    ) : ServerState()
    data class Streaming(val source: HttpSource)       : ServerState()
    /** The HTTP stream player stopped while MPD playback may still be running. */
    data class StreamStopped(val source: HttpSource)    : ServerState()
    data class Error(val message: String)             : ServerState()
}

@Suppress("LargeClass")
class PulseAudioService : LifecycleService() {

    inner class LocalBinder : Binder() {
        val service get() = this@PulseAudioService
    }

    private val binder = LocalBinder()

    // Observable state for the UI
    var state: ServerState = ServerState.Idle
        private set(v) { field = v; stateListener?.invoke(v) }

    var stateListener: ((ServerState) -> Unit)? = null

    /** Invoked when direct-USB readiness or active playback changes. */
    var usbStateListener: (() -> Unit)? = null
    /** Invoked when the MPD output switch/preference is changed remotely. */
    var mpdOutputChangedListener: (() -> Unit)? = null

    /**
     * Whether the main screen is resumed. The media session uses this to ignore
     * transport stop/pause commands that a TV launcher sends when the app goes
     * to the background, while still honouring real button presses.
     */
    var uiVisible: Boolean
        get() = if (::mediaSession.isInitialized) mediaSession.uiVisible else false
        set(value) {
            if (::mediaSession.isInitialized) mediaSession.uiVisible = value
        }

    private var serverSocket: ServerSocket? = null
    private var serverJob: Job? = null
    private var activeBackend: AudioBackend = AudioBackend.PULSEAUDIO
    @Volatile
    private var activePort: Int = DEFAULT_PORT
    private var httpSource: HttpSource? = null
    private var httpPlayer: HttpStreamPlayer? = null
    private var httpPendingTrackCommands = 0
    private var httpTrackRestartSource: HttpSource? = null
    private var httpStopPending = false
    private var httpStopSource: HttpSource? = null
    // The native protocol multiplexes all streams for a client over one socket.
    // Allow a single client at a time so two devices cannot fight over playback.
    private val activeClient = AtomicReference<Socket?>(null)
    private val focusResumeToken = AtomicLong(0L)
    private val mpdLifecycleLock = Any()
    private var mpdLifecycleVersion = 0L
    @Volatile
    private var focusResumeJob: Job? = null
    private val mpdOutput by lazy {
        MpdOutputController(
            context = this,
            onRemoteDisabled = ::onMpdOutputRemotelyDisabled,
        )
    }
    private lateinit var usbAudioManager: UsbAudioManager
    private lateinit var mediaSession: MpdMediaSession
    private val mediaButtonReceiver = RemoteButtonReceiver()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    private var lastNotificationText = "Starting…"

    /**
     * `adb reboot` and a normal power-off do not reliably call `onDestroy`, so
     * the shutdown broadcasts are the last chance to stop MPD while the process
     * (and usually the network) still exists. ACTION_SHUTDOWN is not delivered
     * to manifest receivers, so it has to be registered at runtime.
     */
    private val shutdownReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SHUTDOWN, Intent.ACTION_REBOOT -> {
                    // Release the key filter before power off so it is not
                    // enabled (or rebound) at the next boot.
                    ServerRunState.markStopped(this@PulseAudioService)
                    AccessibilitySession.disarm(this@PulseAudioService)
                    runCatching { stopServerInternal(awaitMpdDisable = true) }
                        .onFailure { Log.w(TAG, "Shutdown cleanup failed", it) }
                }
            }
        }
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        activeBackend = BackendPreferences.load(this)
        // A sticky restart after the process was killed keeps an armed session;
        // recreate the accessibility binding that died with the old process.
        AccessibilitySession.restore(this)
        createNotificationChannel()
        usbAudioManager = UsbAudioManager(this)
        usbAudioManager.stateListener = {
            if (::mediaSession.isInitialized) mediaSession.onDirectUsbActiveChanged()
            usbStateListener?.invoke()
        }
        usbAudioManager.register()
        registerShutdownReceiver()
        registerMediaButtonReceiver()
        mediaSession = MpdMediaSession(
            this,
            lifecycleScope,
            onFocusLost = { _ ->
                // Losing focus only pauses the local side; the service stays
                // alive so playback can resume when focus returns.
                cancelFocusResume()
                if (activeBackend == AudioBackend.HTTP) {
                    httpPlayer?.pause()
                } else {
                    mpdOutput.suppressForFocus()
                }
            },
            onFocusRestored = ::onFocusRestored,
            onFocusResumeCancelled = ::cancelFocusResume,
            onPlaybackInactive = {
                lifecycleScope.launch(Dispatchers.IO) {
                    usbAudioManager.releaseDirectSinks()
                }
            },
            directUsbActive = {
                ::usbAudioManager.isInitialized && usbAudioManager.isDirectActive
            },
            onTransportCommand = ::onTransportCommand,
            onTransportCommandComplete = ::onTransportCommandComplete,
        )
        RemoteKeyDispatcher.register(this)
        // Keep remote control available while the app is alive, even when the
        // PulseAudio server is stopped. Releasing the session on service
        // destruction releases it when the app is exited with the server off.
        mediaSession.activate()
        // A previous process may have died without disabling the MPD output.
        mpdOutput.disableStaleOutput()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> {
                val port = intent.getIntExtra(EXTRA_PORT, DEFAULT_PORT)
                startServer(port)
            }
            ACTION_STOP -> stopServer()
            // A null intent means Android restarted the service after killing
            // it. Resume only if the user had left the server running.
            null -> {
                if (ServerRunState.isWanted(this)) {
                    startServer(ServerRunState.port(this))
                } else if (!AccessibilitySession.isArmed(this)) {
                    // Otherwise this sticky restart has no server, no armed
                    // key filter, and no task; stop instead of lingering.
                    stopSelf()
                }
                // While the key filter is still armed the dispatcher must
                // stay alive to handle remote keys in the background.
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        // A process killed while the server was running can be recreated by
        // an activity binding before Android delivers the sticky restart.
        // Resume the wanted server here so the UI does not show "Server
        // stopped" while MPD still expects the tunnel.
        if (state is ServerState.Idle &&
            serverJob?.isActive != true &&
            ServerRunState.isWanted(this)
        ) {
            startServer(ServerRunState.port(this))
        }
        return binder
    }

    override fun onDestroy() {
        // Do not clear ServerRunState here: a system-initiated destroy must be
        // able to resume on the next sticky restart. Wait briefly for the MPD
        // disable because the process may not survive past onDestroy. Do not
        // call stopSelf() here either: that would tell the system this stop was
        // intentional and suppress the sticky restart.
        unregisterShutdownReceiver()
        unregisterMediaButtonReceiver()
        RemoteKeyDispatcher.unregister(this)
        stopServerInternal(awaitMpdDisable = true, stopService = false)
        usbAudioManager.unregister()
        mediaSession.release()
        super.onDestroy()
    }

    /**
     * The UI being closed must not stop the server or MPD. `stopWithTask` is
     * false and the service is foreground, so keep listening; only an explicit
     * Stop (or shutdown) ends playback.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val active = state is ServerState.Starting ||
            state is ServerState.Running ||
            state is ServerState.ClientConnected ||
            state is ServerState.Streaming
        if (!(ServerRunState.isWanted(this) || active)) {
            AccessibilitySession.disarm(this)
            stopServerInternal()
        }
    }

    private fun registerShutdownReceiver() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SHUTDOWN)
            addAction(Intent.ACTION_REBOOT)
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                shutdownReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }.onFailure { Log.w(TAG, "Could not register the shutdown receiver", it) }
    }

    private fun unregisterShutdownReceiver() {
        runCatching { unregisterReceiver(shutdownReceiver) }
            .onFailure { Log.w(TAG, "Shutdown receiver was not registered", it) }
    }

    /**
     * While the service is alive, also listen for media button broadcasts.
     * Some TV firmwares deliver the remote's play/pause key as a broadcast
     * instead of routing it to the active media session or accessibility key
     * filter.
     */
    private fun registerMediaButtonReceiver() {
        val filter = IntentFilter(Intent.ACTION_MEDIA_BUTTON).apply { priority = 1000 }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                mediaButtonReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
        }.onFailure { Log.w(TAG, "Could not register media button receiver", it) }
    }

    private fun unregisterMediaButtonReceiver() {
        runCatching { unregisterReceiver(mediaButtonReceiver) }
            .onFailure { Log.w(TAG, "Media button receiver was not registered", it) }
    }

    // ─── Server control ───────────────────────────────────────────────────────

    fun startServer(port: Int = DEFAULT_PORT) {
        if (serverJob?.isActive == true) {
            // A repeated startForegroundService()/startService() call still
            // requires a startForeground() in this onStartCommand; otherwise
            // Android kills the service a few seconds later for not entering
            // the foreground.
            enterForeground(lastNotificationText)
            return
        }
        synchronized(mpdLifecycleLock) { mpdLifecycleVersion++ }
        clearHttpCommandState()
        activeBackend = BackendPreferences.load(this)
        activePort = port
        ServerRunState.markStarted(this, port)
        state = ServerState.Starting

        val startingText = if (activeBackend == AudioBackend.HTTP) "Connecting…" else "Starting…"
        if (enterForeground(startingText)) {
            acquireLocks()
            if (activeBackend == AudioBackend.HTTP) {
                startHttp()
            } else {
                startPulseAudio()
            }
        } else {
            ServerRunState.markStopped(this)
        }
    }

    private fun startPulseAudio() {
        usbAudioManager.setActive(true)
        serverJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val ss = openServerSocket(activePort)
                serverSocket = ss
                val ip = getLocalIpAddress()
                state = ServerState.Running(activePort, ip)
                updateNotification("Listening on $ip:$activePort")
                // With MPD output switched off (or the MPD field cleared/
                // `null`), explicitly disconnect any output MPD may still
                // have enabled so another PulseAudio client can connect.
                // Otherwise keep the normal MPD enable/retry behavior.
                val mpdConfigured =
                    MpdPreferences.load(this@PulseAudioService).isConfigured &&
                        MpdOutputPreferences.isEnabled(this@PulseAudioService)
                if (!mpdConfigured) {
                    mpdOutput.disableKnownOutput()
                } else {
                    mpdOutput.enable()
                }
                acceptClients(ss)

                // The accept loop only ends by itself when the socket failed
                // while the service still wanted to run. That means the server
                // is no longer listening, so MPD must be stopped too.
                if (isActive) {
                    Log.e(TAG, "Server stopped accepting clients unexpectedly")
                    runCatching { serverSocket?.close() }
                    serverSocket = null
                    state = ServerState.Error("Server stopped listening")
                    updateNotification("Error: server stopped listening")
                    ServerRunState.markStopped(this@PulseAudioService)
                    usbAudioManager.setActive(false)
                    mpdOutput.disableBlocking()
                    releaseLocks()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isActive) {
                    Log.e(TAG, "Server error", e)
                    state = ServerState.Error(e.message ?: "Unknown error")
                    updateNotification("Error: ${e.message}")
                }
                // Any error stops the server from listening, so MPD must not
                // keep writing into the tunnel.
                ServerRunState.markStopped(this@PulseAudioService)
                usbAudioManager.setActive(false)
                mpdOutput.disableBlocking()
                releaseLocks()
            }
        }
    }

    /**
     * Binds the tunnel port with SO_REUSEADDR and retries briefly so a
     * SIGKILL can leave accepted connections in TIME_WAIT without delaying
     * the replacement listener.
     */
    private suspend fun openServerSocket(port: Int): ServerSocket {
        var lastFailure: Exception? = null
        repeat(SOCKET_BIND_ATTEMPTS) { attempt ->
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(port))
                return socket
            } catch (e: Exception) {
                runCatching { socket.close() }
                lastFailure = e
                if (attempt + 1 < SOCKET_BIND_ATTEMPTS) delay(SOCKET_BIND_RETRY_MS)
            }
        }
        val failure = lastFailure
        if (failure != null) throw failure
        error("Could not bind port $port")
    }

    private fun startHttp() {
        usbAudioManager.setActive(false)
        mediaSession.setClientPlaying(false)
        val source = HttpSourcePreferences.load(this)
        updateNotification("Connecting to ${source.display}…")
        // The HTTP backend consumes MPD's HTTP stream; disconnect the Pulse
        // output configured for the other backend so it cannot also play.
        mpdOutput.disableKnownOutput()
        serverJob = lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) { HttpSourceProbe.resolve(source) }
            if (!isActive) return@launch
            if (resolved == null) {
                failHttp("HTTP source not reachable")
                return@launch
            }
            httpSource = resolved
            playHttpResolved(resolved)
        }
    }

    private suspend fun CoroutineScope.playHttpResolved(source: HttpSource) {
        val player = httpPlayerFactory()
        httpPlayer = player
        withContext(Dispatchers.Main) {
            player.play(
                url = source.url,
                onStarted = { onHttpStarted(source, player) },
                onError = { message -> onHttpError(source, player, message) },
            )
        }
        awaitCancellation()
    }

    private fun launchHttpPlayback(source: HttpSource) {
        val previous = serverJob
        serverJob = null
        previous?.cancel()
        releaseHttpPlayer()
        httpSource = source
        serverJob = lifecycleScope.launch {
            playHttpResolved(source)
        }
    }

    private fun releaseHttpPlayer() {
        val player = httpPlayer
        httpPlayer = null
        runCatching { player?.stopAndRelease() }
            .onFailure { Log.w(TAG, "HTTP player release failed", it) }
    }

    private fun onHttpStarted(source: HttpSource, player: HttpStreamPlayer) {
        val isCurrent = activeBackend == AudioBackend.HTTP &&
            httpPlayer === player &&
            httpSource == source
        if (isCurrent) {
            state = ServerState.Streaming(source)
            updateNotification("Streaming ${source.url}")
        }
    }

    /**
     * A stream that fails after playback started usually means MPD or its HTTP
     * output stopped. Keep the configured source and show a warning instead of
     * treating it as a bad address that must be re-entered.
     */
    private fun onHttpError(source: HttpSource, player: HttpStreamPlayer, message: String) {
        if (httpPlayer !== player) return
        if (state is ServerState.Streaming) {
            onHttpStopped(source)
        } else {
            failHttp(message.ifBlank { "HTTP stream failed" })
        }
    }

    private fun onHttpStopped(source: HttpSource) {
        val job = serverJob
        serverJob = null
        job?.cancel()
        stopHttpPlayer()
        clearHttpCommandState()
        releaseLocks()
        ServerRunState.markStopped(this)
        state = ServerState.StreamStopped(source)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun failHttp(message: String) {
        val job = serverJob
        serverJob = null
        job?.cancel()
        stopHttpPlayer()
        clearHttpCommandState()
        releaseLocks()
        ServerRunState.markStopped(this)
        state = ServerState.Error(message)
        updateNotification("Error: $message")
    }

    private fun stopHttpPlayer() {
        releaseHttpPlayer()
        httpSource = null
    }

    private fun clearHttpCommandState() {
        httpPendingTrackCommands = 0
        httpTrackRestartSource = null
        httpStopPending = false
        httpStopSource = null
    }

    private fun onTransportCommand(command: MpdPlayback.Command, stopsPlayback: Boolean) {
        if (activeBackend != AudioBackend.HTTP) return
        when (command) {
            MpdPlayback.Command.NEXT,
            MpdPlayback.Command.PREVIOUS -> prepareHttpTrackChange()
            MpdPlayback.Command.STOP,
            MpdPlayback.Command.TOGGLE -> if (stopsPlayback) stopHttpOutputImmediately()
            else -> Unit
        }
    }

    private fun onTransportCommandComplete(command: MpdPlayback.Command) {
        if (activeBackend != AudioBackend.HTTP) return
        when (command) {
            MpdPlayback.Command.NEXT,
            MpdPlayback.Command.PREVIOUS -> finishHttpTrackChange()
            MpdPlayback.Command.STOP,
            MpdPlayback.Command.TOGGLE -> finishHttpStop()
            else -> Unit
        }
    }

    /**
     * Drops the old HTTP connection before MPD skips so the next MediaPlayer
     * connection starts with an empty buffer and negotiates the new stream's
     * sample rate from scratch.
     */
    private fun prepareHttpTrackChange() {
        val source = httpSource
        val active = state is ServerState.Streaming ||
            state is ServerState.Starting ||
            httpPlayer != null ||
            serverJob?.isActive == true ||
            httpPendingTrackCommands > 0
        if (source == null || !active) return
        if (httpPlayer != null || serverJob?.isActive == true) {
            val job = serverJob
            serverJob = null
            job?.cancel()
            releaseHttpPlayer()
            httpSource = source
        }
        httpTrackRestartSource = source
        httpPendingTrackCommands++
    }

    private fun finishHttpTrackChange() {
        if (httpPendingTrackCommands <= 0) return
        httpPendingTrackCommands--
        if (httpPendingTrackCommands > 0) return
        val source = httpTrackRestartSource
        httpTrackRestartSource = null
        if (source != null && canResumeHttpTrackChange()) {
            launchHttpPlayback(source)
        }
    }

    private fun canResumeHttpTrackChange(): Boolean =
        ServerRunState.isWanted(this) &&
            state !is ServerState.StreamStopped &&
            state !is ServerState.Error &&
            state !is ServerState.Idle

    /**
     * A transport stop must silence MediaPlayer immediately instead of letting
     * its buffered audio drain after MPD stops. Final service teardown waits
     * for the MPD command to complete.
     */
    private fun stopHttpOutputImmediately() {
        val active = httpPlayer != null ||
            serverJob?.isActive == true ||
            state is ServerState.Starting ||
            state is ServerState.Streaming
        if (!active) return
        val source = httpSource ?: HttpSourcePreferences.load(this)
        httpPendingTrackCommands = 0
        httpTrackRestartSource = null
        val job = serverJob
        serverJob = null
        job?.cancel()
        releaseHttpPlayer()
        httpSource = null
        httpStopPending = true
        httpStopSource = source
        ServerRunState.markStopped(this)
        state = ServerState.StreamStopped(source)
        updateNotification("Stream stopped")
    }

    private fun finishHttpStop() {
        if (!httpStopPending) return
        val source = httpStopSource
        httpStopPending = false
        httpStopSource = null
        if (source == null) return
        releaseLocks()
        ServerRunState.markStopped(this)
        state = ServerState.StreamStopped(source)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun CoroutineScope.acceptClients(ss: ServerSocket) {
        while (isActive) {
            val client: Socket = try {
                ss.accept()
            } catch (e: Exception) {
                if (isActive) Log.w(TAG, "Accept error", e)
                return
            }
            if (!isActive) {
                runCatching { client.close() }
                return
            }
            if (!activeClient.compareAndSet(null, client)) {
                val host = client.inetAddress.hostAddress
                Log.w(TAG, "Rejected extra client: $host (one client allowed)")
                onStatus("Rejected extra client: $host (one client allowed)")
                runCatching { client.close() }
            } else {
                client.tcpNoDelay = true

                // Run the handler in a child scope so stopping the server
                // cancels it and closes the socket.
                launch {
                    try {
                        val handler = PulseClientHandler(
                            client,
                            ::onStatus,
                            this,
                            BufferPreferences.load(this@PulseAudioService),
                            nativeOutputRate(),
                            onFormat = ::onPlaybackFormat,
                            directOutput = usbAudioManager,
                            onPlaybackActive = mediaSession::setClientPlaying,
                        )
                        withContext(Dispatchers.IO) { handler.run() }
                    } finally {
                        activeClient.compareAndSet(client, null)
                        runCatching { client.close() }
                    }
                }
            }
        }
    }

    /**
     * Sample rate the device mixes at. Advertising anything else makes the
     * tunnel client resample and can make the sink fail to reconfigure when a
     * 48 kHz stream arrives.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun nativeOutputRate(): Int {
        val rate = try {
            getSystemService(AudioManager::class.java)
                ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
                ?.toIntOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "Could not read the native output rate", e)
            null
        }
        val resolved = rate?.takeIf { it in MIN_OUTPUT_RATE..MAX_OUTPUT_RATE } ?: FALLBACK_OUTPUT_RATE
        return resolved
    }

    /**
     * Forwards a media key or on-screen transport button to MPD. This works
     * whether or not the PulseAudio server is running; the service only exists
     * while the app is alive, so exiting the app with the server stopped
     * releases remote control.
     */
    fun sendRemoteCommand(command: MpdPlayback.Command) {
        mediaSession.dispatch(command)
    }

    /**
     * Applies the MPD output switch immediately. Turning it off disconnects
     * any output MPD still has enabled; turning it on enables the configured
     * output only when this PulseAudio server is already listening.
     */
    fun setMpdOutputEnabled(enabled: Boolean) {
        synchronized(mpdLifecycleLock) {
            mpdLifecycleVersion++
            if (!enabled) {
                mpdOutput.disableKnownOutput()
                closeDisabledClientLater()
                return
            }
            if (activeBackend != AudioBackend.PULSEAUDIO) return
            val listening = state is ServerState.Running ||
                state is ServerState.ClientConnected
            if (listening && MpdPreferences.load(this).isConfigured) {
                mpdOutput.enable()
            }
        }
    }

    private fun onMpdOutputRemotelyDisabled() {
        synchronized(mpdLifecycleLock) { mpdLifecycleVersion++ }
        closeDisabledClientLater()
        mpdOutputChangedListener?.invoke()
    }

    /**
     * MPD usually closes the stream itself when its output is disabled, but if
     * the socket lingers the status line would keep showing the MPD client.
     * Re-check after a short delay and only close the exact connection that was
     * active at disable time, never a fresh client that re-enabled the output.
     */
    private fun closeDisabledClientLater() {
        val client = activeClient.get() ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            delay(DISCONNECT_AFTER_DISABLE_MS)
            val config = MpdPreferences.load(this@PulseAudioService)
            if (!config.isConfigured) return@launch
            val clientIp = client.inetAddress?.hostAddress ?: return@launch
            // A tunnel client from another host (for example a PulseAudio
            // tunnel sink on a PC) is not MPD's own output stream. Never close
            // it just because the MPD output is off.
            if (!isConfiguredMpdHost(clientIp, config)) return@launch
            val enabled = MpdClient.isOutputEnabled(config).getOrNull() ?: return@launch
            if (!enabled && activeClient.get() === client) {
                runCatching { client.close() }
            }
        }
    }

    /**
     * A client connection from the configured MPD host means that output was
     * enabled again outside this app (for example from Cantata). Mirror that
     * state into the MPD output switch and restart the disable monitor.
     */
    private fun syncMpdOutputStateFromClient(clientIp: String) {
        if (activeBackend != AudioBackend.PULSEAUDIO) return
        val config = MpdPreferences.load(this)
        if (!config.isConfigured) return
        val lifecycleVersion = synchronized(mpdLifecycleLock) { mpdLifecycleVersion }
        val preferenceVersion = MpdOutputPreferences.revision()
        lifecycleScope.launch(Dispatchers.IO) {
            if (!isConfiguredMpdHost(clientIp, config)) return@launch
            val enabled = MpdClient.isOutputEnabled(config).getOrNull() ?: return@launch
            if (!enabled) return@launch
            if (applyExternalMpdEnable(config, lifecycleVersion, preferenceVersion)) {
                mpdOutputChangedListener?.invoke()
            }
        }
    }

    private fun isConfiguredMpdHost(
        clientIp: String,
        config: MpdPreferences.Config,
    ): Boolean {
        val normalizedIp = runCatching {
            java.net.InetAddress.getByName(clientIp).hostAddress
        }.getOrDefault(clientIp)
        val hosts = NetworkNames.resolvedAddresses(config.host)
        return clientIp in hosts || normalizedIp in hosts
    }

    private fun applyExternalMpdEnable(
        config: MpdPreferences.Config,
        lifecycleVersion: Long,
        preferenceVersion: Long,
    ): Boolean = synchronized(mpdLifecycleLock) {
        if (activeBackend != AudioBackend.PULSEAUDIO) return false
        if (mpdLifecycleVersion != lifecycleVersion) return false
        if (MpdOutputPreferences.revision() != preferenceVersion) return false
        if (MpdPreferences.load(this) != config) return false
        if (serverSocket?.isClosed != false || serverJob?.isActive != true) return false
        val changed = !MpdOutputPreferences.isEnabled(this)
        if (changed && !MpdOutputPreferences.setEnabledIfUnchanged(
                this,
                preferenceVersion,
                true,
            )
        ) {
            return false
        }
        mpdOutput.enable()
        changed
    }

    /**
     * The USB indicator is green while direct USB is playing or a supported
     * DAC is connected and idle. Android fallback/HTTP playback greys it out.
     */
    fun isUsbIndicatorGreen(): Boolean {
        if (!::usbAudioManager.isInitialized) return false
        val readyAndIdle = usbAudioManager.isReady &&
            state !is ServerState.ClientConnected &&
            state !is ServerState.Streaming
        return usbAudioManager.isDirectActive || readyAndIdle
    }

    /** True while direct USB playback is actively resampling to the DAC. */
    fun isUsbResampling(): Boolean =
        ::usbAudioManager.isInitialized && usbAudioManager.isResampling

    /** Label for the USB indicator, including the attached DAC model when known. */
    fun usbIndicatorLabel(): String {
        val model = if (::usbAudioManager.isInitialized) usbAudioManager.dacModel else null
        return if (model.isNullOrBlank()) "USB:" else "USB: $model"
    }

    fun stopServer() {
        ServerRunState.markStopped(this)
        stopServerInternal()
    }

    private fun stopServerInternal(
        awaitMpdDisable: Boolean = false,
        stopService: Boolean = true,
    ) {
        synchronized(mpdLifecycleLock) { mpdLifecycleVersion++ }
        cancelFocusResume()
        usbAudioManager.setActive(false)
        val job = serverJob
        serverJob = null
        job?.cancel()
        stopHttpPlayer()
        clearHttpCommandState()

        // Close the sockets first so the client handler reaches its cleanup and
        // silences AudioTrack immediately. MPD shutdown can take a socket
        // timeout, so it must not delay the audio stop.
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeClient.getAndSet(null)?.let { runCatching { it.close() } }
        mediaSession.setClientPlaying(false)

        // Whenever the server stops listening, stop MPD as well so it never
        // keeps writing into a tunnel that is gone. A later start (including
        // the boot receiver) enables the output again.
        if (awaitMpdDisable) mpdOutput.disableBlocking() else mpdOutput.disable()
        releaseLocks()

        state = ServerState.Idle
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (stopService) stopSelf()
    }

    private fun onFocusRestored(resume: Boolean) {
        if (activeBackend == AudioBackend.HTTP) {
            if (resume) httpPlayer?.resume()
            mediaSession.onFocusResumeCompleted()
        } else {
            restoreMpdAfterFocus(resume)
        }
    }

    /**
     * Focus returned: re-enable the configured output, and once MPD accepted
     * that command resume playback if MPD paused itself when its only output
     * was disabled. The token lets stop/pause cancel a pending resume.
     */
    private fun restoreMpdAfterFocus(resume: Boolean) {
        val token = focusResumeToken.incrementAndGet()
        focusResumeJob?.cancel()
        focusResumeJob = null
        mpdOutput.restoreAfterFocus {
            if (!resume || focusResumeToken.get() != token) return@restoreAfterFocus
            val job = lifecycleScope.launch(Dispatchers.IO) {
                if (focusResumeToken.get() != token) return@launch
                val config = MpdPreferences.load(this@PulseAudioService)
                if (!config.isConfigured) return@launch
                MpdPlayback.play(config)
                    .onSuccess {
                        if (focusResumeToken.get() == token) {
                            mediaSession.onFocusResumeCompleted()
                        }
                    }
                    .onFailure {
                        Log.w(TAG, "Could not resume MPD after focus returned", it)
                    }
            }
            focusResumeJob = job
        }
    }

    private fun cancelFocusResume() {
        focusResumeToken.incrementAndGet()
        focusResumeJob?.cancel()
        focusResumeJob = null
    }

    // ─── Background survival ─────────────────────────────────────────────────

    private fun enterForeground(text: String): Boolean {
        lastNotificationText = text
        val notification = buildNotification(text)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIF_ID, notification)
            }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Could not enter the foreground", e)
            state = ServerState.Error("Background start blocked")
            stopSelf()
            false
        }
    }

    /**
     * Keep the CPU awake and Wi-Fi out of power save while the server is
     * listening or streaming.
     *
     * A foreground service stops Android from freezing the process, but the
     * device can still drop into Doze, stop servicing the socket, or let Wi-Fi
     * power save add latency to the audio stream. All locks are released as
     * soon as the server stops.
     */
    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        if (wakeLock == null) {
            runCatching {
                val power = getSystemService(PowerManager::class.java)
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PulseMPD:server")
                    .apply {
                        setReferenceCounted(false)
                        acquire()
                    }
            }.onFailure { Log.w(TAG, "Wake lock unavailable", it) }
        }

        acquireWifiLocks()
    }

    /**
     * Keep Wi-Fi out of power save while the server is listening or streaming.
     *
     * Android 10+ low-latency locks are only honored while the app is in the
     * foreground and the screen is on, so also hold a high-performance lock
     * for background/screen-off playback. The system picks the active mode.
     */
    private fun acquireWifiLocks() {
        if (wifiLocks.isNotEmpty()) return
        val wifi = applicationContext.getSystemService(WifiManager::class.java) ?: return
        val modes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            listOf(
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF,
            )
        } else {
            @Suppress("DEPRECATION")
            listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF)
        }
        wifiLocks = modes.mapNotNull { mode ->
            runCatching {
                wifi.createWifiLock(mode, "PulseMPD:server").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }.onFailure { Log.w(TAG, "Wi-Fi lock unavailable", it) }.getOrNull()
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLocks.forEach { lock ->
            runCatching { if (lock.isHeld) lock.release() }
                .onFailure { Log.w(TAG, "Wi-Fi lock release failed", it) }
        }
        wifiLocks = emptyList()
    }

    private fun onPlaybackFormat(summary: String) {
        val current = state
        if (current is ServerState.ClientConnected) {
            state = current.copy(format = summary)
        }
    }

    private fun onStatus(msg: String) {
        when {
            msg.startsWith("Client connected") -> {
                val ip = msg.substringAfter(": ")
                state = ServerState.ClientConnected(ip, getLocalIpAddress(), activePort)
                updateNotification("Connected: $ip")
                syncMpdOutputStateFromClient(ip)
            }
            msg.startsWith("Client disconnected") -> {
                val socket = serverSocket
                when {
                    // Do not overwrite a real server error when the client
                    // handler reports its cleanup just after the error path.
                    state is ServerState.Error -> Unit
                    socket != null && !socket.isClosed -> {
                        val running = ServerState.Running(activePort, getLocalIpAddress())
                        state = running
                        updateNotification("Listening on ${running.ip}:${running.port}")
                    }
                    else -> {
                        state = ServerState.Idle
                        updateNotification("Idle")
                    }
                }
            }
            else -> updateNotification(msg)
        }
    }

    // ─── Notification ─────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        val ch  = NotificationChannel(
            NOTIF_CHANNEL,
            "PulseMPD",
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = "PulseMPD audio playback foreground service" }
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, NOTIF_CHANNEL)
            .setContentTitle(
                if (activeBackend == AudioBackend.HTTP) "HTTP Audio Stream" else "PulseAudio Server"
            )
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
            )
        // Android 12 otherwise holds the foreground notification back for ten
        // seconds, which makes the service look like it stopped.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private fun updateNotification(text: String) {
        lastNotificationText = text
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.notify(NOTIF_ID, buildNotification(text))
    }

    // ─── Helpers ──────────────────────────────────────────────────────────────

    private fun getLocalIpAddress(): String {
        return try {
            java.net.NetworkInterface.getNetworkInterfaces()
                .asSequence()
                .flatMap { it.inetAddresses.asSequence() }
                .firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }
                ?.hostAddress ?: "0.0.0.0"
        } catch (_: Exception) { "0.0.0.0" }
    }

    companion object {
        const val ACTION_START = "com.whatamesss.pulsempd.START"
        const val ACTION_STOP  = "com.whatamesss.pulsempd.STOP"
        const val EXTRA_PORT   = "com.whatamesss.pulsempd.EXTRA_PORT"

        @Volatile
        internal var httpPlayerFactory: () -> HttpStreamPlayer = { MediaHttpStreamPlayer() }

        internal fun resetHttpPlayerFactoryForTests() {
            httpPlayerFactory = { MediaHttpStreamPlayer() }
        }

        private const val SOCKET_BIND_ATTEMPTS = 20
        private const val SOCKET_BIND_RETRY_MS = 100L
    }
}
