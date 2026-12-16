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
 * works even while this app is not on screen. The session is only active while
 * the server is listening, because that is when the configured MPD output is
 * enabled and remote commands can actually reach MPD.
 *
 * All MPD commands run off the main thread; the callbacks arrive on the main
 * handler and only update the advertised playback state there.
 */
class MpdMediaSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { SystemClock.uptimeMillis() },
) {
    private val callbacks = object : MediaSession.Callback() {
        /**
         * Transport controls work in the background too. Some TV launchers
         * send an automatic stop/pause right as the app leaves the screen, so
         * only those commands are briefly ignored during the transition.
         */
        override fun onPlay() = transport("play", MpdPlayback.Command.PLAY)

        override fun onPause() = transport("pause", MpdPlayback.Command.PAUSE)

        override fun onStop() = transport("stop", MpdPlayback.Command.STOP)

        override fun onSkipToNext() = transport("next", MpdPlayback.Command.NEXT)

        override fun onSkipToPrevious() = transport("previous", MpdPlayback.Command.PREVIOUS)

        override fun onFastForward() = transport("fast-forward", MpdPlayback.Command.NEXT)

        override fun onRewind() = transport("rewind", MpdPlayback.Command.PREVIOUS)

        private fun transport(name: String, command: MpdPlayback.Command) {
            if (isTransitionStop(command)) {
                Log.i(TAG, "ignoring $name during background transition")
                return
            }
            Log.i(TAG, "transport $name")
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
            if (event?.action == KeyEvent.ACTION_DOWN) {
                Log.i(TAG, "media button ${KeyEvent.keyCodeToString(event.keyCode)}")
            }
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

    /** Session token for the foreground notification's media style. */
    val sessionToken get() = session.sessionToken

    private var stateJob: Job? = null

    /** Makes the session the remote's target, on the main thread. */
    fun activate() = onMain {
        // The poll runs immediately and requests audio focus only once MPD
        // actually reports playback, so an idle server never silences Kodi.
        startStatePolling()
    }

    fun deactivate() = onMain {
        stateJob?.cancel()
        stateJob = null
        session.isActive = false
        setState(PlaybackState.STATE_NONE)
    }

    fun release() = onMain {
        stateJob?.cancel()
        stateJob = null
        abandonFocus()
        session.release()
    }

    /** Keeps the advertised playback state current so background keys route here. */
    private fun startStatePolling() {
        stateJob?.cancel()
        stateJob = scope.launch {
            while (isActive) {
                val config = MpdPreferences.load(context)
                if (!config.isConfigured) {
                    // On a fresh install the zero-config output name is
                    // resolved in the background, possibly after the service
                    // has started listening. Wait for that one-time offer so
                    // the session still activates; once defaults were handled,
                    // an empty config means MPD is intentionally off.
                    if (session.isActive) {
                        session.isActive = false
                        setState(PlaybackState.STATE_NONE)
                    }
                    if (MpdPreferences.defaultsApplied(context)) return@launch
                    delay(CONFIG_POLL_MS)
                    continue
                }
                if (!session.isActive) {
                    session.isActive = true
                    Log.i(TAG, "media session active for background remote")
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

        stateFor(command, currentPlaybackState)?.let(::setState)
        scope.launch(Dispatchers.IO) {
            MpdPlayback.perform(config, command)
                .onSuccess { Log.i(TAG, "MPD $command sent") }
                .onFailure { Log.w(TAG, "MPD $command failed", it) }
        }
    }

    private fun setState(state: Int) {
        currentPlaybackState = state
        session.setPlaybackState(playbackState(state))
        updateAudioFocus(state == PlaybackState.STATE_PLAYING)
    }

    /**
     * Holds media audio focus only while MPD is actually playing, so Kodi and
     * other TV apps pause their playback/navigation audio instead of mixing
     * with the music. Focus is abandoned again as soon as playback stops.
     */
    private fun updateAudioFocus(playing: Boolean) {
        if (!playing) {
            abandonFocus()
        } else if (focusRequest == null) {
            val manager = audioManager ?: return
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setOnAudioFocusChangeListener { change ->
                    Log.i(TAG, "audio focus changed: $change")
                }
                .build()
            focusRequest = request
            Log.i(TAG, "requested audio focus: ${manager.requestAudioFocus(request)}")
        }
    }

    private fun abandonFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        audioManager?.abandonAudioFocusRequest(request)
    }

    private companion object {
        const val TAG = "MpdRemote"
        const val STATE_POLL_MS = 5_000L
        const val CONFIG_POLL_MS = 250L
        const val BACKGROUND_TRANSITION_MS = 2_000L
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
