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
import com.whatamesss.pulsempd.mpd.MpdOutputController
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.proto.PAConst
import com.whatamesss.pulsempd.proto.PulseClientHandler
import com.whatamesss.pulsempd.ui.BufferPreferences
import com.whatamesss.pulsempd.ui.MainActivity
import kotlinx.coroutines.*
import java.net.ServerSocket
import java.net.Socket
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
    private var activePort: Int = DEFAULT_PORT
    // The native protocol multiplexes all streams for a client over one socket.
    // Allow a single client at a time so two devices cannot fight over playback.
    private val activeClient = AtomicReference<Socket?>(null)
    private val mpdOutput by lazy { MpdOutputController(this) }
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
                    Log.i(TAG, "${intent.action}: stopping the server and disabling MPD")
                    runCatching { stopServerInternal(awaitMpdDisable = true) }
                        .onFailure { Log.w(TAG, "Shutdown cleanup failed", it) }
                }
            }
        }
    }

    // ─── Lifecycle ────────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Service created")
        createNotificationChannel()
        registerShutdownReceiver()
        registerMediaButtonReceiver()
        mediaSession = MpdMediaSession(this, lifecycleScope)
        RemoteKeyDispatcher.register(this)
        // A previous process may have died without disabling the MPD output.
        mpdOutput.disableStaleOutput()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        Log.i(TAG, "onStartCommand action=${intent?.action} startId=$startId")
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
                } else {
                    Log.i(TAG, "Sticky restart with server unwanted; stopping")
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onDestroy() {
        // Do not clear ServerRunState here: a system-initiated destroy must be
        // able to resume on the next sticky restart. Wait briefly for the MPD
        // disable because the process may not survive past onDestroy. Do not
        // call stopSelf() here either: that would tell the system this stop was
        // intentional and suppress the sticky restart.
        Log.i(
            TAG,
            "Service destroying (wanted=${ServerRunState.isWanted(this)}, state=$state)",
        )
        unregisterShutdownReceiver()
        unregisterMediaButtonReceiver()
        RemoteKeyDispatcher.unregister(this)
        stopServerInternal(awaitMpdDisable = true, stopService = false)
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
            state is ServerState.ClientConnected
        if (ServerRunState.isWanted(this) || active) {
            Log.i(TAG, "Task removed; keeping the server and MPD running")
        } else {
            Log.i(TAG, "Task removed with server stopped; exiting")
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
        activePort = port
        ServerRunState.markStarted(this, port)
        state = ServerState.Starting

        if (!enterForeground("Starting…")) {
            ServerRunState.markStopped(this)
            return
        }
        acquireLocks()

        serverJob = lifecycleScope.launch(Dispatchers.IO) {
            try {
                val ss = ServerSocket(activePort)
                serverSocket = ss
                val ip = getLocalIpAddress()
                state = ServerState.Running(activePort, ip)
                updateNotification("Listening on $ip:$activePort")
                Log.i(TAG, "Server listening on $ip:$activePort")
                // Enable MPD only once this socket is listening, and retry if
                // the network or the MPD host is not reachable yet (common
                // right after a boot).
                mpdOutput.enable()
                mediaSession.activate()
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
                    mpdOutput.disableBlocking()
                    mediaSession.deactivate()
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
                mpdOutput.disableBlocking()
                mediaSession.deactivate()
                releaseLocks()
            }
        }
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
                Log.i(TAG, "Client connected: ${client.inetAddress.hostAddress}")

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
                            onFormat = ::onPlaybackFormat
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
        Log.i(TAG, "Native output rate: ${rate ?: "unknown"} -> using $resolved Hz")
        return resolved
    }

    /**
     * Forwards a media key from the TV remote to MPD. The activity calls this
     * while it is on screen, because TV remotes deliver their transport
     * buttons as ordinary key events to the focused window. The media session
     * is the fallback when the app is in the background.
     */
    fun sendRemoteCommand(command: MpdPlayback.Command) {
        if (state !is ServerState.Running && state !is ServerState.ClientConnected) return
        mediaSession.dispatch(command)
    }

    fun stopServer() {
        ServerRunState.markStopped(this)
        stopServerInternal()
    }

    private fun stopServerInternal(
        awaitMpdDisable: Boolean = false,
        stopService: Boolean = true,
    ) {
        val job = serverJob
        serverJob = null
        job?.cancel()

        // Close the sockets first so the client handler reaches its cleanup and
        // silences AudioTrack immediately. MPD shutdown can take a socket
        // timeout, so it must not delay the audio stop.
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeClient.getAndSet(null)?.let { runCatching { it.close() } }

        // Whenever the server stops listening, stop MPD as well so it never
        // keeps writing into a tunnel that is gone. A later start (including
        // the boot receiver) enables the output again.
        if (awaitMpdDisable) mpdOutput.disableBlocking() else mpdOutput.disable()
        mediaSession.deactivate()
        releaseLocks()

        state = ServerState.Idle
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (stopService) stopSelf()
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
        Log.i(TAG, msg)
        when {
            msg.startsWith("Client connected") -> {
                val ip = msg.substringAfter(": ")
                state = ServerState.ClientConnected(ip, getLocalIpAddress(), activePort)
                updateNotification("Connected: $ip")
            }
            msg.startsWith("Client disconnected") -> {
                val runningState = serverSocket?.let {
                    ServerState.Running(activePort, getLocalIpAddress())
                } ?: ServerState.Idle
                state = runningState
                updateNotification(
                    if (runningState is ServerState.Running)
                        "Listening on ${runningState.ip}:${runningState.port}"
                    else "Idle"
                )
            }
            else -> updateNotification(msg)
        }
    }

    // ─── Notification ─────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        val mgr = getSystemService(NotificationManager::class.java)
        val ch  = NotificationChannel(
            NOTIF_CHANNEL,
            "PulseAudio Server",
            NotificationManager.IMPORTANCE_LOW
        ).apply { description = "PulseAudio server foreground service" }
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this, NOTIF_CHANNEL)
            .setContentTitle("PulseAudio Server")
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
    }
}
