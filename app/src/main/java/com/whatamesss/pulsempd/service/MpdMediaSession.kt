package com.whatamesss.pulsempd.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.whatamesss.pulsempd.audio.PlaybackFocus
import com.whatamesss.pulsempd.mpd.MpdClient
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.mpd.NowPlaying
import com.whatamesss.pulsempd.ui.MainActivity

/**
 * Routes Android TV and Bluetooth media keys to MPD.
 *
 * A media session is the standard way to receive remote control buttons: the
 * framework dispatches `KEYCODE_MEDIA_*` events to the active session, which
 * works even while this app is not on screen. The session stays active while
 * the app is alive and MPD is configured, even when the PulseAudio server is
 * stopped, so the remote can always control MPD. It is released when the
 * service is destroyed, which happens on exit while the server is stopped.
 *
 * All MPD commands run off the main thread; the callbacks arrive on the main
 * handler and only update the advertised playback state there.
 */
@Suppress("TooManyFunctions", "LongParameterList")
class MpdMediaSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onFocusLost: (Boolean) -> Unit = {},
    private val onFocusRestored: (Boolean) -> Unit = {},
    private val onFocusResumeCancelled: () -> Unit = {},
    private val onPlaybackInactive: () -> Unit = {},
    private val directUsbActive: () -> Boolean = { false },
    private val onTransportCommand: (MpdPlayback.Command, Boolean) -> Unit = { _, _ -> },
    private val onTransportCommandComplete: (MpdPlayback.Command) -> Unit = {},
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    private val callbacks = object : MediaSession.Callback() {
        /**
         * Transport controls work in the background too. Some TV launchers
         * send an automatic stop/pause right as the app leaves the screen, so
         * only those commands are briefly ignored during the transition.
         */
        override fun onPlay() = transport(MpdPlayback.Command.PLAY)

        override fun onPause() = transport(MpdPlayback.Command.PAUSE)

        override fun onStop() = transport(MpdPlayback.Command.STOP)

        override fun onSkipToNext() = transport(MpdPlayback.Command.NEXT)

        override fun onSkipToPrevious() = transport(MpdPlayback.Command.PREVIOUS)

        override fun onFastForward() = transport(MpdPlayback.Command.NEXT)

        override fun onRewind() = transport(MpdPlayback.Command.PREVIOUS)

        private fun transport(command: MpdPlayback.Command) {
            if (isTransitionStop(command)) return
            dispatch(command)
        }

        /**
         * Physical remote keys arrive here as `KEYCODE_MEDIA_*` events and are
         * handled whether or not the screen is visible. Shared handling also
         * covers remotes that send only the up event and keeps the same press
         * from being sent again by the accessibility or broadcast fallbacks.
         *
         * Do not install a mediaButtonReceiver PendingIntent on the session:
         * the platform fills the button KeyEvent into that PendingIntent with
         * a fill-in intent, which an immutable PendingIntent drops. Letting the
         * session callbacks receive the event directly avoids that route.
         */
        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
            val event = IntentCompat.getParcelableExtra(
                mediaButtonIntent,
                Intent.EXTRA_KEY_EVENT,
                KeyEvent::class.java,
            )
            val handled = event != null && RemoteKeyHandler.handle(event) { command ->
                dispatch(command)
                true
            }
            return if (handled) true else super.onMediaButtonEvent(mediaButtonIntent)
        }
    }

    /** Set by the main screen; used to spot launcher stop/pause on backgrounding. */
    @Volatile
    var uiVisible = false
        set(value) {
            if (field && !value) backgroundHiddenAt = clock()
            if (value) backgroundHiddenAt = null
            field = value
        }

    private var backgroundHiddenAt: Long? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val session = MediaSession(context, TAG).apply {
        setCallback(callbacks, Handler(Looper.getMainLooper()))
        setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "PulseMPD")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "PulseAudio Server")
                .build()
        )
        setSessionActivity(
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        )
        setPlaybackState(playbackState(PlaybackState.STATE_NONE))
    }

    /** Last state advertised to the system, used by the play/stop toggle. */
    private var currentPlaybackState = PlaybackState.STATE_NONE

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null
    private var focusHeld = false
    private var focusSuppressed = false
    private var mdpPlaying = false
    private var clientPlaying = false
    private var focusRetryJob: Job? = null
    private var focusLostAt = 0L
    private var outputFocusSuppressed = false
    private var resumeAfterFocusGain = false
    private var awaitingFocusResume = false
    private var focusResumeDeadline = 0L
    private var directFocusBypass = false
    private var playbackActive = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        onMain { onAudioFocusChange(change) }
    }

    /** Session token for the foreground notification's media style. */
    val sessionToken get() = session.sessionToken

    private var stateJob: Job? = null

    /** Makes the session the remote's target, on the main thread. */
    fun activate() = onMain {
        if (stateJob?.isActive == true) return@onMain
        // The poll runs immediately and requests audio focus only once MPD
        // actually reports playback, so an idle server never silences Kodi.
        startStatePolling()
    }

    /**
     * An external PulseAudio client can play even when MPD is stopped, so it
     * needs its own claim on audio focus and local playback.
     */
    fun setClientPlaying(playing: Boolean) = onMain {
        if (clientPlaying == playing) return@onMain
        clientPlaying = playing
        updateAudioFocus(currentPlaybackState)
    }

    fun release() = onMain {
        stateJob?.cancel()
        stateJob = null
        stopFocusRetry()
        mdpPlaying = false
        clientPlaying = false
        focusSuppressed = false
        directFocusBypass = false
        playbackActive = false
        val hadOutputSuppression =
            outputFocusSuppressed || resumeAfterFocusGain || awaitingFocusResume
        outputFocusSuppressed = false
        resumeAfterFocusGain = false
        awaitingFocusResume = false
        focusResumeDeadline = 0L
        if (hadOutputSuppression) onFocusResumeCancelled()
        abandonFocus()
        setLocalPlaybackEnabled(false)
        session.release()
    }

    /**
     * Called on the main thread after the service re-enabled MPD's output and
     * sent the command that resumes playback. Keeps local playback and focus
     * active until either this completes or the short resume window expires.
     */
    fun onFocusResumeCompleted() = onMain {
        if (!awaitingFocusResume) return@onMain
        awaitingFocusResume = false
        focusResumeDeadline = 0L
        mdpPlaying = true
        playbackActive = true
        currentPlaybackState = PlaybackState.STATE_PLAYING
        session.setPlaybackState(playbackState(PlaybackState.STATE_PLAYING))
        stopFocusRetry()
        if (directUsbActive()) {
            engageDirectPlaybackFocus()
        } else {
            setLocalPlaybackEnabled(focusHeld)
        }
    }

    /** Reconciles focus when direct USB playback starts or releases the DAC. */
    fun onDirectUsbActiveChanged() = onMain {
        if (directUsbActive()) {
            updateAudioFocus(currentPlaybackState)
        } else if (directFocusBypass) {
            // Do not immediately ask for focus while MPD's state may still be
            // stale after the stream ended. The next state update handles it.
            directFocusBypass = false
            stopFocusRetry()
            setLocalPlaybackEnabled(false)
        }
    }

    /** Keeps the advertised playback state current so background keys route here. */
    private fun startStatePolling() {
        stateJob?.cancel()
        stateJob = scope.launch {
            while (isActive) {
                val config = MpdPreferences.load(context)
                if (!config.isConfigured) {
                    // Keep watching while the app is alive: a fresh install
                    // resolves its default output name in the background, and
                    // the user can also enter the MPD settings while the
                    // server is stopped. Activation follows once configured.
                    if (session.isActive) {
                        session.isActive = false
                        setState(PlaybackState.STATE_NONE)
                    }
                    delay(CONFIG_POLL_MS)
                    continue
                }
                if (!session.isActive) {
                    session.isActive = true
                }
                val nowPlaying = withContext(Dispatchers.IO) {
                    MpdClient.nowPlaying(config).getOrNull()
                }
                if (nowPlaying != null) setState(nowPlaying.state.toPlaybackState())
                delay(STATE_POLL_MS)
            }
        }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun isTransitionStop(command: MpdPlayback.Command): Boolean =
        !uiVisible &&
            (command == MpdPlayback.Command.STOP || command == MpdPlayback.Command.PAUSE) &&
            backgroundHiddenAt?.let { clock() - it < BACKGROUND_TRANSITION_MS } == true

    /**
     * Runs one transport command. The advertised playback state is updated up
     * front so the system routes the next media key to the right handler; MPD
     * itself remains the source of truth.
     */
    fun dispatch(command: MpdPlayback.Command) = onMain {
        val config = MpdPreferences.load(context)
        if (!config.isConfigured) return@onMain

        if (commandStopsPlayback(command, currentPlaybackState)) {
            cancelFocusResume()
        } else if (commandStartsPlayback(command, currentPlaybackState) &&
            outputFocusSuppressed
        ) {
            suppressOutputForFocus(resume = true)
        }

        val stopsPlayback = commandStopsPlayback(command, currentPlaybackState)
        onTransportCommand(command, stopsPlayback)
        stateFor(command, currentPlaybackState)?.let(::setState)
        scope.launch(Dispatchers.IO) {
            MpdPlayback.perform(config, command)
                .onFailure { Log.w(TAG, "MPD $command failed", it) }
            onMain { onTransportCommandComplete(command) }
        }
    }

    private fun setState(state: Int) {
        currentPlaybackState = state
        session.setPlaybackState(playbackState(state))
        updateAudioFocus(state)
    }

    /**
     * Holds media audio focus while MPD is playing, disables the configured
     * MPD output while another app owns the audio stack, and restores it when
     * focus returns. The local AudioTrack is muted/restarted through
     * [PlaybackFocus] without stopping the PulseAudio server.
     */
    private fun updateAudioFocus(state: Int) {
        val wasActive = playbackActive
        mdpPlaying = state == PlaybackState.STATE_PLAYING
        val active = mdpPlaying || clientPlaying
        playbackActive = active
        cancelExpiredFocusResume(state)
        if (isDirectPlaybackActive()) {
            engageDirectPlaybackFocus()
            return
        }
        directFocusBypass = false
        when {
            awaitingFocusResume -> ensureFocusForResume()
            mdpPlaying || clientPlaying -> updatePlayingFocus()
            outputFocusSuppressed && resumeAfterFocusGain &&
                state == PlaybackState.STATE_PAUSED -> updateSuppressedPauseFocus()
            else -> releaseFocus()
        }
        setLocalPlaybackEnabled(focusHeld && wantsFocus())
        if (wasActive && !active) onPlaybackInactive()
    }

    /**
     * Direct USB samples bypass Android's audio stack, so the system focus
     * grant is not needed. Release it and keep the writer running so Kodi or
     * TV UI sounds can use Android audio (routed to SPDIF by the service)
     * without interrupting the DAC stream.
     */
    private fun isDirectPlaybackActive(): Boolean =
        directUsbActive() && (mdpPlaying || clientPlaying)

    private fun engageDirectPlaybackFocus() {
        directFocusBypass = true
        stopFocusRetry()
        if (focusHeld || focusRequest != null) abandonFocus()
        focusSuppressed = false
        setLocalPlaybackEnabled(true)
    }

    private fun cancelExpiredFocusResume(state: Int) {
        if (!awaitingFocusResume) return
        if (state == PlaybackState.STATE_STOPPED || clock() >= focusResumeDeadline) {
            cancelFocusResume()
        }
    }

    private fun ensureFocusForResume() {
        // Focus returned and the service is re-enabling MPD's output and
        // resuming playback. Keep focus and local playback alive even while
        // MPD briefly reports its automatic pause.
        if (focusHeld || focusRequest != null || focusSuppressed) return
        if (!requestFocus()) scheduleFocusRetry()
    }

    private fun updatePlayingFocus() {
        if (focusHeld) {
            stopFocusRetry()
        } else if (focusRequest != null) {
            // Delayed request or transient loss; wait for its callback.
        } else if (focusSuppressed || !requestFocus()) {
            scheduleFocusRetry()
        }
    }

    private fun updateSuppressedPauseFocus() {
        // MPD paused because the configured output was disabled while another
        // app has focus. Keep waiting for focus to return.
        if (focusHeld) return
        if (focusRequest != null) return
        if (focusSuppressed || !requestFocus()) scheduleFocusRetry()
    }

    private fun releaseFocus() {
        cancelFocusResume()
        stopFocusRetry()
        if (!outputFocusSuppressed) {
            focusSuppressed = false
        } else if (!focusHeld) {
            // Keep waiting for focus before re-enabling the output on a later
            // play command.
            focusSuppressed = true
        }
        abandonFocus()
    }

    /** Returns true when a focus request is active (granted or delayed). */
    private fun requestFocus(): Boolean {
        val manager = audioManager ?: run {
            onFocusAcquired()
            return true
        }
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
            .build()
        focusRequest = request
        val result = runCatching { manager.requestAudioFocus(request) }
            .onFailure { Log.w(TAG, "Audio focus request failed", it) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        return when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                onFocusAcquired()
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                focusHeld = false
                focusSuppressed = false
                setLocalPlaybackEnabled(false)
                true
            }
            else -> {
                focusHeld = false
                focusSuppressed = true
                focusRequest = null
                focusLostAt = clock()
                setLocalPlaybackEnabled(false)
                false
            }
        }
    }

    private fun onFocusAcquired() {
        focusHeld = true
        focusSuppressed = false
        focusLostAt = 0L
        stopFocusRetry()
        if (!outputFocusSuppressed) {
            setLocalPlaybackEnabled(mdpPlaying || awaitingFocusResume || clientPlaying)
            return
        }
        val resume = resumeAfterFocusGain
        outputFocusSuppressed = false
        resumeAfterFocusGain = false
        awaitingFocusResume = resume
        focusResumeDeadline = if (resume) {
            clock() + FOCUS_RESUME_TIMEOUT_MS
        } else {
            0L
        }
        setLocalPlaybackEnabled(mdpPlaying || resume || clientPlaying)
        onFocusRestored(resume)
    }

    private fun onAudioFocusChange(change: Int) {
        if (isDirectPlaybackActive()) {
            engageDirectPlaybackFocus()
            return
        }
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> onFocusAcquired()
            AudioManager.AUDIOFOCUS_LOSS -> {
                val resume = mdpPlaying ||
                    awaitingFocusResume ||
                    (outputFocusSuppressed && resumeAfterFocusGain)
                focusHeld = false
                focusSuppressed = true
                awaitingFocusResume = false
                focusResumeDeadline = 0L
                focusLostAt = clock()
                abandonFocus()
                suppressOutputForFocus(resume)
                setLocalPlaybackEnabled(false)
                if (resume || clientPlaying) scheduleFocusRetry()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val resume = mdpPlaying ||
                    awaitingFocusResume ||
                    (outputFocusSuppressed && resumeAfterFocusGain)
                focusHeld = false
                awaitingFocusResume = false
                focusResumeDeadline = 0L
                suppressOutputForFocus(resume)
                setLocalPlaybackEnabled(false)
            }
        }
    }

    private fun suppressOutputForFocus(resume: Boolean) {
        if (!outputFocusSuppressed) {
            outputFocusSuppressed = true
            resumeAfterFocusGain = resume
            onFocusLost(resume)
        } else if (resume && !resumeAfterFocusGain) {
            resumeAfterFocusGain = true
            onFocusLost(true)
        }
    }

    private fun cancelFocusResume() {
        val hadResume = resumeAfterFocusGain || awaitingFocusResume
        resumeAfterFocusGain = false
        awaitingFocusResume = false
        focusResumeDeadline = 0L
        if (hadResume) onFocusResumeCancelled()
    }

    private fun wantsFocus(): Boolean =
        mdpPlaying ||
            clientPlaying ||
            awaitingFocusResume ||
            (outputFocusSuppressed && resumeAfterFocusGain)

    /**
     * A permanent loss removed our request from the system. Wait until other
     * media playback is silent before asking again, so MPD does not steal
     * focus back while Kodi is still playing. MPD may report its automatic
     * pause after its output was disabled; [wantsFocus] keeps the retry alive
     * so focus is restored once the other app releases it.
     */
    private fun scheduleFocusRetry() {
        if (focusRetryJob?.isActive == true) return
        focusRetryJob = scope.launch {
            while (isActive) {
                delay(FOCUS_RETRY_MS)
                if (!wantsFocus() || focusHeld || focusRequest != null) return@launch
                val manager = audioManager
                if (manager != null && manager.isMusicActive) {
                    // Another app is actually playing. Restart the quiet
                    // window so a brief gap cannot be mistaken for an idle
                    // device and reclaimed.
                    focusLostAt = clock()
                } else if (clock() - focusLostAt >= FOCUS_RECLAIM_QUIET_MS) {
                    if (requestFocus()) return@launch
                    focusLostAt = clock()
                    delay(FOCUS_FAILED_RETRY_MS)
                }
            }
        }
    }

    private fun stopFocusRetry() {
        focusRetryJob?.cancel()
        focusRetryJob = null
    }

    private fun setLocalPlaybackEnabled(enabled: Boolean) {
        PlaybackFocus.global.setEnabled(enabled)
    }

    private fun abandonFocus() {
        focusHeld = false
        val request = focusRequest
        focusRequest = null
        if (request != null) {
            runCatching { audioManager?.abandonAudioFocusRequest(request) }
        }
    }

    private companion object {
        const val TAG = "MpdRemote"
        const val STATE_POLL_MS = 5_000L
        const val CONFIG_POLL_MS = 1_000L
        const val BACKGROUND_TRANSITION_MS = 2_000L
        const val FOCUS_RETRY_MS = 250L
        const val FOCUS_FAILED_RETRY_MS = 1_000L
        // Give a newly launched app time to start its audio track before
        // reclaiming focus after a permanent loss, and require a continuous
        // quiet window before reclaiming after other playback stops.
        const val FOCUS_RECLAIM_QUIET_MS = 3_000L
        const val FOCUS_RESUME_TIMEOUT_MS = 15_000L
    }
}

private const val MEDIA_ACTIONS = PlaybackState.ACTION_PLAY or
    PlaybackState.ACTION_PAUSE or
    PlaybackState.ACTION_PLAY_PAUSE or
    PlaybackState.ACTION_STOP or
    PlaybackState.ACTION_SKIP_TO_NEXT or
    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
    PlaybackState.ACTION_FAST_FORWARD or
    PlaybackState.ACTION_REWIND

private fun playbackState(state: Int): PlaybackState =
    PlaybackState.Builder()
        .setActions(MEDIA_ACTIONS)
        .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
        .build()

private fun NowPlaying.State.toPlaybackState(): Int = when (this) {
    NowPlaying.State.PLAY -> PlaybackState.STATE_PLAYING
    NowPlaying.State.PAUSE -> PlaybackState.STATE_PAUSED
    NowPlaying.State.STOP -> PlaybackState.STATE_STOPPED
}

private fun commandStopsPlayback(command: MpdPlayback.Command, currentState: Int): Boolean =
    when (command) {
        MpdPlayback.Command.STOP,
        MpdPlayback.Command.PAUSE -> true
        MpdPlayback.Command.TOGGLE ->
            currentState == PlaybackState.STATE_PLAYING ||
                currentState == PlaybackState.STATE_PAUSED
        else -> false
    }

private fun commandStartsPlayback(command: MpdPlayback.Command, currentState: Int): Boolean =
    when (command) {
        MpdPlayback.Command.PLAY -> true
        MpdPlayback.Command.TOGGLE ->
            currentState != PlaybackState.STATE_PLAYING &&
                currentState != PlaybackState.STATE_PAUSED
        else -> false
    }

private fun stateFor(command: MpdPlayback.Command, currentState: Int): Int? = when (command) {
    MpdPlayback.Command.PLAY -> PlaybackState.STATE_PLAYING
    MpdPlayback.Command.PAUSE -> PlaybackState.STATE_PAUSED
    // The toggle stops active playback and otherwise starts it, so the
    // advertised state flips based on what the session currently reports.
    MpdPlayback.Command.TOGGLE -> when (currentState) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_PAUSED -> PlaybackState.STATE_STOPPED
        else -> PlaybackState.STATE_PLAYING
    }
    MpdPlayback.Command.STOP -> PlaybackState.STATE_STOPPED
    MpdPlayback.Command.NEXT,
    MpdPlayback.Command.PREVIOUS -> null
}
