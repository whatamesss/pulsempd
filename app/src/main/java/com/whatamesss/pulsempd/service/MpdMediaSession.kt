package com.whatamesss.pulsempd.service

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.whatamesss.pulsempd.mpd.MpdClient
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.mpd.NowPlaying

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
) {
    private val callbacks = object : MediaSession.Callback() {
        /**
         * Transport controls only act while the main screen is visible.
         *
         * Some TV launchers send a stop/pause transport command to the active
         * session when an app goes to the background; gating on visibility
         * keeps that from stopping MPD. Physical media buttons still arrive
         * through [onMediaButtonEvent], which works in the background too.
         */
        override fun onPlay() = transport("play", MpdPlayback.Command.PLAY)

        override fun onPause() = transport("pause", MpdPlayback.Command.PAUSE)

        override fun onStop() = transport("stop", MpdPlayback.Command.STOP)

        override fun onSkipToNext() = transport("next", MpdPlayback.Command.NEXT)

        override fun onSkipToPrevious() = transport("previous", MpdPlayback.Command.PREVIOUS)

        override fun onFastForward() = transport("fast-forward", MpdPlayback.Command.NEXT)

        override fun onRewind() = transport("rewind", MpdPlayback.Command.PREVIOUS)

        private fun transport(name: String, command: MpdPlayback.Command) {
            Log.i(TAG, "transport $name")
            if (uiVisible) dispatch(command)
        }

        /**
         * Physical remote keys arrive here as `KEYCODE_MEDIA_*` events and are
         * handled whether or not the screen is visible.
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
            val command = event?.let { MpdPlayback.commandFor(it.keyCode) }
                ?: return super.onMediaButtonEvent(mediaButtonIntent)
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                dispatch(command)
            }
            return true
        }
    }

    /** Set by the main screen so transport callbacks can ignore background stops. */
    @Volatile
    var uiVisible = false

    private val session = MediaSession(context, TAG).apply {
        setCallback(callbacks, Handler(Looper.getMainLooper()))
        setFlags(
            MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or
                MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        setPlaybackState(playbackState(PlaybackState.STATE_NONE))
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focusRequest: AudioFocusRequest? = null

    /** Last state advertised to the system, used by the play/stop toggle. */
    private var currentPlaybackState = PlaybackState.STATE_NONE

    /** Makes the session the remote's target; must be called on the main thread. */
    fun activate() {
        val config = MpdPreferences.load(context)
        if (!config.isConfigured) return

        // Audio focus is what makes the system treat this as the active media
        // session, so the remote's stop/skip keys are routed here instead of to
        // whatever was playing before.
        requestFocus()
        session.isActive = true
        // The server only enables the MPD output when it is ready to receive
        // audio, so assume playback until MPD reports otherwise.
        setState(PlaybackState.STATE_PLAYING)
        scope.launch {
            val nowPlaying = withContext(Dispatchers.IO) {
                MpdClient.nowPlaying(config).getOrNull()
            }
            if (nowPlaying != null) setState(nowPlaying.state.toPlaybackState())
        }
    }

    fun deactivate() {
        session.isActive = false
        setState(PlaybackState.STATE_NONE)
        abandonFocus()
    }

    fun release() {
        abandonFocus()
        session.release()
    }

    private fun requestFocus() {
        if (focusRequest != null) return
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

    private fun abandonFocus() {
        val request = focusRequest ?: return
        focusRequest = null
        audioManager?.abandonAudioFocusRequest(request)
    }

    /**
     * Runs one transport command. The advertised playback state is updated up
     * front so the system routes the next media key to the right handler; MPD
     * itself remains the source of truth.
     */
    fun dispatch(command: MpdPlayback.Command) {
        val config = MpdPreferences.load(context)
        if (!config.isConfigured) return

        stateFor(command)?.let(::setState)
        scope.launch(Dispatchers.IO) {
            MpdPlayback.perform(config, command)
                .onSuccess { Log.i(TAG, "MPD $command sent") }
                .onFailure { Log.w(TAG, "MPD $command failed", it) }
        }
    }

    private fun stateFor(command: MpdPlayback.Command): Int? = when (command) {
        MpdPlayback.Command.PLAY -> PlaybackState.STATE_PLAYING
        MpdPlayback.Command.PAUSE -> PlaybackState.STATE_PAUSED
        // The toggle stops active playback and otherwise starts it, so the
        // advertised state flips based on what the session currently reports.
        MpdPlayback.Command.TOGGLE -> when (currentPlaybackState) {
            PlaybackState.STATE_PLAYING,
            PlaybackState.STATE_PAUSED -> PlaybackState.STATE_STOPPED
            else -> PlaybackState.STATE_PLAYING
        }
        MpdPlayback.Command.STOP -> PlaybackState.STATE_STOPPED
        MpdPlayback.Command.NEXT,
        MpdPlayback.Command.PREVIOUS -> null
    }

    private fun setState(state: Int) {
        currentPlaybackState = state
        session.setPlaybackState(playbackState(state))
    }

    private fun playbackState(state: Int): PlaybackState =
        PlaybackState.Builder()
            .setActions(ACTIONS)
            .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build()

    private fun NowPlaying.State.toPlaybackState(): Int = when (this) {
        NowPlaying.State.PLAY -> PlaybackState.STATE_PLAYING
        NowPlaying.State.PAUSE -> PlaybackState.STATE_PAUSED
        NowPlaying.State.STOP -> PlaybackState.STATE_STOPPED
    }

    private companion object {
        const val TAG = "MpdRemote"

        const val ACTIONS = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_FAST_FORWARD or
            PlaybackState.ACTION_REWIND
    }
}
