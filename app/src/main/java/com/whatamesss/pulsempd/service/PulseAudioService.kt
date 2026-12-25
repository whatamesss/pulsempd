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
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.audio.AudioOutputRouteScheduler
import com.whatamesss.pulsempd.audio.AudioOutputRouter
import com.whatamesss.pulsempd.audio.HttpStreamPlayer
import com.whatamesss.pulsempd.audio.MediaHttpStreamPlayer
import com.whatamesss.pulsempd.audio.SharedPreferencesAudioRouteStore
import com.whatamesss.pulsempd.audio.VendorAudioOutput
import com.whatamesss.pulsempd.audio.preferredFallbackDevice
import com.whatamesss.pulsempd.mpd.HttpSource
import com.whatamesss.pulsempd.mpd.HttpSourcePreferences
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdOutputController
import com.whatamesss.pulsempd.mpd.MpdOutputPreferences
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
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
    /** Playback ended because the remote MPD stream went away, not a config error. */
    data class MpdStopped(val source: HttpSource)      : ServerState()
    data class Error(val message: String)             : ServerState()
}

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
    // The native protocol multiplexes all streams for a client over one socket.
    // Allow a single client at a time so two devices cannot fight over playback.
    private val activeClient = AtomicReference<Socket?>(null)
    private val focusResumeToken = AtomicLong(0L)
    @Volatile
    private var focusResumeJob: Job? = null
    private val mpdOutput by lazy { MpdOutputController(this) }
    private lateinit var usbAudioManager: UsbAudioManager
    private var audioRouteScheduler: AudioOutputRouteScheduler? = null
    private var vendorAudioRoutingSupported = false
    @Volatile
    private var audioRoutingEnabled = false
    private lateinit var mediaSession: MpdMediaSession
    private val mediaButtonReceiver = RemoteButtonReceiver()
    private var wakeLock: PowerManager.WakeLock? = null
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
        val vendorOutput = VendorAudioOutput()
        vendorAudioRoutingSupported = vendorOutput.isSupported
        if (vendorAudioRoutingSupported) {
            val router = AudioOutputRouter(
                output = vendorOutput,
                store = SharedPreferencesAudioRouteStore(this),
            )
            val scheduler = AudioOutputRouteScheduler(
                router = router,
                desiredActive = {
                    audioRoutingEnabled &&
                        activeBackend == AudioBackend.PULSEAUDIO &&
                        ::usbAudioManager.isInitialized &&
                        usbAudioManager.isDirectActive
                },
            )
            audioRouteScheduler = scheduler
            // Recover a route left on SPDIF if the process was killed mid-stream.
            scheduler.restoreStale()
        }
        usbAudioManager = UsbAudioManager(this)
        usbAudioManager.stateListener = {
            audioRouteScheduler?.requestUpdate()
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
        audioRouteScheduler?.shutdown()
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
        activeBackend = BackendPreferences.load(this)
        activePort = port
        ServerRunState.markStarted(this, port)
        audioRoutingEnabled = activeBackend == AudioBackend.PULSEAUDIO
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
                    usbAudioManager.setActive(false)
                    audioRoutingEnabled = false
                    mpdOutput.disableBlocking()
                    releaseOtherAudioRouting()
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
                usbAudioManager.setActive(false)
                audioRoutingEnabled = false
                mpdOutput.disableBlocking()
                releaseOtherAudioRouting()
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
        // The HTTP backend consumes MPD's HTTP stream; the PulseAudio tunnel
        // output configured for the other backend must not be enabled.
        mpdOutput.disable()
        serverJob = lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) { HttpSourceProbe.resolve(source) }
            if (!isActive) return@launch
            if (resolved == null) {
                failHttp("HTTP source not reachable")
                return@launch
            }
            httpSource = resolved
            val player = httpPlayerFactory()
            httpPlayer = player
            withContext(Dispatchers.Main) {
                player.play(
                    url = resolved.url,
                    onStarted = { onHttpStarted(resolved, player) },
                    onError = { message -> onHttpError(resolved, player, message) },
                )
            }
            awaitCancellation()
        }
    }

    private fun onHttpStarted(source: HttpSource, player: HttpStreamPlayer) {
        val isCurrent = activeBackend == AudioBackend.HTTP &&
            serverJob?.isActive == true &&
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
        releaseLocks()
        ServerRunState.markStopped(this)
        state = ServerState.MpdStopped(source)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun failHttp(message: String) {
        val job = serverJob
        serverJob = null
        job?.cancel()
        stopHttpPlayer()
        releaseLocks()
        state = ServerState.Error(message)
        updateNotification("Error: $message")
    }

    private fun stopHttpPlayer() {
        val player = httpPlayer
        httpPlayer = null
        httpSource = null
        runCatching { player?.stopAndRelease() }
            .onFailure { Log.w(TAG, "HTTP player release failed", it) }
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
                            preferredOutputDeviceProvider = {
                                preferredFallbackDevice(
                                    this@PulseAudioService,
                                    vendorAudioRoutingSupported,
                                )
                            },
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
        if (!enabled) {
            mpdOutput.disableKnownOutput()
            return
        }
        if (activeBackend != AudioBackend.PULSEAUDIO) return
        val listening = state is ServerState.Running ||
            state is ServerState.ClientConnected
        if (listening && MpdPreferences.load(this).isConfigured) {
            mpdOutput.enable()
        }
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
        cancelFocusResume()
        audioRoutingEnabled = false
        usbAudioManager.setActive(false)
        val job = serverJob
        serverJob = null
        job?.cancel()
        stopHttpPlayer()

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
        releaseOtherAudioRouting()
        releaseLocks()

        state = ServerState.Idle
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (stopService) stopSelf()
    }

    private fun releaseOtherAudioRouting() {
        audioRoutingEnabled = false
        audioRouteScheduler?.release()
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
     * Keep the CPU awake while the server is listening.
     *
     * A foreground service stops Android from freezing the process, but the
     * device can still drop into Doze and stop servicing the socket. This is a
     * partial wake lock, so it does not touch the screen, Wi-Fi, or radios.
     * It is released as soon as the server stops.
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
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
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
