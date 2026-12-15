package com.whatamesss.pulsempd.service

import android.util.Log
import android.view.KeyEvent
import com.whatamesss.pulsempd.mpd.MpdPlayback

private const val TAG = "RemoteKey"

/**
 * Turns remote transport key events into MPD commands while the main screen is
 * in the background. Shared by the accessibility key filter, the media button
 * broadcast fallback, and media session callbacks so the same physical press
 * cannot be sent twice when more than one path receives it.
 */
internal object RemoteKeyHandler {
    private data class EventId(
        val action: Int,
        val keyCode: Int,
        val downTime: Long,
        val eventTime: Long,
    )

    private data class HandledEvent(val id: EventId, val at: Long)

    private data class PressedEvent(val downTime: Long, val at: Long)

    private const val DEDUPE_WINDOW_MS = 500L
    private const val PRESS_TIMEOUT_MS = 5_000L

    private val lock = Any()
    private val pressedKeys = mutableMapOf<Int, PressedEvent>()
    private val recentHandled = ArrayDeque<HandledEvent>()

    fun handle(
        event: KeyEvent,
        dispatch: (MpdPlayback.Command) -> Boolean = RemoteKeyDispatcher::dispatchBackground,
    ): Boolean {
        val command = MpdPlayback.commandFor(event.keyCode) ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> handleDown(event, command, dispatch)
            KeyEvent.ACTION_UP -> handleUp(event, command, dispatch)
            else -> false
        }
    }

    private fun handleDown(
        event: KeyEvent,
        command: MpdPlayback.Command,
        dispatch: (MpdPlayback.Command) -> Boolean,
    ): Boolean = synchronized(lock) {
        val now = nowMs()
        val id = EventId(event.action, event.keyCode, event.downTime, event.eventTime)
        when {
            isDuplicateLocked(id, now) -> true
            event.repeatCount > 0 -> isPressedLocked(event.keyCode, event.downTime, now)
            else -> dispatchDownLocked(event, command, id, now, dispatch)
        }
    }

    private fun handleUp(
        event: KeyEvent,
        command: MpdPlayback.Command,
        dispatch: (MpdPlayback.Command) -> Boolean,
    ): Boolean = synchronized(lock) {
        val now = nowMs()
        val id = EventId(event.action, event.keyCode, event.downTime, event.eventTime)
        when {
            isDuplicateLocked(id, now) -> true
            consumePressedLocked(event.keyCode, event.downTime, now) -> {
                rememberLocked(id, now)
                true
            }
            else -> dispatchUpLocked(event, command, id, now, dispatch)
        }
    }

    private fun dispatchDownLocked(
        event: KeyEvent,
        command: MpdPlayback.Command,
        id: EventId,
        now: Long,
        dispatch: (MpdPlayback.Command) -> Boolean,
    ): Boolean {
        val handled = dispatch(command)
        if (handled) {
            pressedKeys[event.keyCode] = PressedEvent(event.downTime, now)
            rememberLocked(id, now)
            Log.i(TAG, "remote ${KeyEvent.keyCodeToString(event.keyCode)}")
        }
        return handled
    }

    private fun dispatchUpLocked(
        event: KeyEvent,
        command: MpdPlayback.Command,
        id: EventId,
        now: Long,
        dispatch: (MpdPlayback.Command) -> Boolean,
    ): Boolean {
        // Some remotes send only the up event; use it as a fallback when no
        // down event was handled.
        val handled = dispatch(command)
        if (handled) {
            rememberLocked(id, now)
            Log.i(TAG, "remote ${KeyEvent.keyCodeToString(event.keyCode)}")
        }
        return handled
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    private fun isDuplicateLocked(id: EventId, now: Long): Boolean {
        while (recentHandled.isNotEmpty() && now - recentHandled.first().at > DEDUPE_WINDOW_MS) {
            recentHandled.removeFirst()
        }
        return recentHandled.any { it.id == id }
    }

    private fun rememberLocked(id: EventId, now: Long) {
        recentHandled.addLast(HandledEvent(id, now))
        while (recentHandled.size > 16) recentHandled.removeFirst()
    }

    private fun isPressedLocked(keyCode: Int, downTime: Long, now: Long): Boolean {
        val pressed = pressedKeys[keyCode]
        return pressed != null &&
            now - pressed.at <= PRESS_TIMEOUT_MS &&
            pressed.downTime == downTime
    }

    private fun consumePressedLocked(keyCode: Int, downTime: Long, now: Long): Boolean {
        val pressed = pressedKeys.remove(keyCode)
        return pressed != null &&
            now - pressed.at <= PRESS_TIMEOUT_MS &&
            pressed.downTime == downTime
    }
}
