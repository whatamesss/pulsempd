package com.whatamesss.pulsempd.mpd

import android.view.KeyEvent

/**
 * Transport commands exposed to the TV remote and Bluetooth remotes. These map
 * one-to-one onto MPD protocol commands (`mpc play`, `mpc stop`, `mpc next`,
 * `mpc prev`).
 */
object MpdPlayback {

    enum class Command { PLAY, PAUSE, TOGGLE, STOP, NEXT, PREVIOUS }

    /**
     * Hisense TVs report the remote's Play button as vendor keycode 298, which
     * `KeyEvent.keyCodeToString()` names `KEYCODE_TIMESHIFT`, in addition to
     * [KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE]. The constant is not part of the
     * public SDK, so it is matched by name as well; firmware does not always
     * resolve `keyCodeFromString("KEYCODE_TIMESHIFT")` to the number it
     * reports from `keyCodeToString()` (for example 333 instead of 298 here).
     */
    internal val timeshiftKeyCode: Int = runCatching {
        KeyEvent.keyCodeFromString(TIMESHIFT_KEY_NAME)
    }.getOrDefault(KeyEvent.KEYCODE_UNKNOWN)
        .takeIf { it != KeyEvent.KEYCODE_UNKNOWN } ?: -1

    /**
     * Maps an Android media key to the MPD command it should run.
     *
     * Most TV remotes send the same play/pause or play key for their single
     * Play/Stop button, so both toggle between playing and stopped (not
     * paused) using MPD's state. A dedicated Pause key pauses directly.
     *
     * Remotes also differ a lot in which keycodes their transport buttons send,
     * so several aliases are accepted: track skip shows up as next/previous,
     * skip, step, fast-forward/rewind, or the channel/page buttons. Kodi maps
     * both channel and page keys to page navigation, so page keys need to be
     * consumed as well when the accessibility key filter is active.
     */
    fun commandFor(
        keyCode: Int,
        timeshiftKeyCode: Int = this.timeshiftKeyCode,
        keyCodeName: String? = null,
    ): Command? = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK -> Command.TOGGLE
        KeyEvent.KEYCODE_MEDIA_PAUSE -> Command.PAUSE
        KeyEvent.KEYCODE_MEDIA_STOP,
        KeyEvent.KEYCODE_MEDIA_EJECT,
        KeyEvent.KEYCODE_MEDIA_CLOSE -> Command.STOP
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
        KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
        KeyEvent.KEYCODE_CHANNEL_UP,
        KeyEvent.KEYCODE_PAGE_UP -> Command.NEXT
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_REWIND,
        KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
        KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
        KeyEvent.KEYCODE_CHANNEL_DOWN,
        KeyEvent.KEYCODE_PAGE_DOWN -> Command.PREVIOUS
        else -> if (isTimeshiftKey(keyCode, timeshiftKeyCode, keyCodeName)) {
            Command.TOGGLE
        } else {
            null
        }
    }

    private fun isTimeshiftKey(
        keyCode: Int,
        timeshiftKeyCode: Int,
        keyCodeName: String?,
    ): Boolean {
        if (timeshiftKeyCode >= 0 && keyCode == timeshiftKeyCode) return true
        val name = keyCodeName ?: runCatching {
            KeyEvent.keyCodeToString(keyCode)
        }.getOrNull()
        return name == TIMESHIFT_KEY_NAME
    }

    private const val TIMESHIFT_KEY_NAME = "KEYCODE_TIMESHIFT"

    fun perform(config: MpdPreferences.Config, command: Command): Result<Unit> =
        when (command) {
            Command.PLAY -> play(config)
            Command.PAUSE -> pause(config)
            Command.TOGGLE -> togglePlayStop(config)
            Command.STOP -> stop(config)
            Command.NEXT -> next(config)
            Command.PREVIOUS -> previous(config)
        }

    /**
     * Plays when MPD is stopped, and stops when it is playing or paused. The
     * state comes from MPD itself, so the toggle stays correct if playback was
     * changed from another `mpc` client.
     */
    fun togglePlayStop(config: MpdPreferences.Config): Result<Unit> =
        MpdClient.nowPlaying(config).fold(
            onSuccess = { now ->
                when (now.state) {
                    NowPlaying.State.PLAY,
                    NowPlaying.State.PAUSE -> stop(config)
                    NowPlaying.State.STOP -> play(config)
                }
            },
            onFailure = { Result.failure(it) },
        )

    fun play(config: MpdPreferences.Config): Result<Unit> =
        MpdClient.sendCommand(config, "play")

    fun pause(config: MpdPreferences.Config): Result<Unit> {
        val explicit = MpdClient.sendCommand(config, "pause 1")
        if (explicit.isSuccess) return explicit
        // Some MPD builds reject the argument form; the bare command toggles,
        // which pauses because playback is active when a Pause button is used.
        return MpdClient.sendCommand(config, "pause")
    }

    fun stop(config: MpdPreferences.Config): Result<Unit> =
        MpdClient.sendCommand(config, "stop")

    fun next(config: MpdPreferences.Config): Result<Unit> =
        MpdClient.sendCommand(config, "next")

    fun previous(config: MpdPreferences.Config): Result<Unit> =
        MpdClient.sendCommand(config, "previous")
}
