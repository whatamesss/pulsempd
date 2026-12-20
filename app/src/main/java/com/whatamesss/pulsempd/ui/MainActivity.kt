package com.whatamesss.pulsempd.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.audio.AudioBuffer
import com.whatamesss.pulsempd.databinding.ActivityMainBinding
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.proto.PAConst
import com.whatamesss.pulsempd.service.AccessibilitySession
import com.whatamesss.pulsempd.service.PulseAudioService
import com.whatamesss.pulsempd.service.RemoteKeyDispatcher
import com.whatamesss.pulsempd.service.ServerState

private const val REQUEST_PERMISSIONS = 100
private const val TAG = "MainActivity"
private const val REMOTE_PRESS_HOLD_MS = 800L
private const val REMOTE_PRESS_FLASH_MS = 140L

@Suppress("TooManyFunctions")
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var service: PulseAudioService? = null
    private var bound = false
    private var serverState: ServerState = ServerState.Idle
    private lateinit var addressDisplay: LocalAddressDisplay
    private lateinit var nowPlaying: NowPlayingRow
    private val mediaKeysDown = mutableSetOf<Int>()
    private val remoteFeedback by lazy {
        RemoteButtonFeedback(binding.btnPlayback, binding.btnPrev, binding.btnNext)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val b = binder as? PulseAudioService.LocalBinder ?: return
            service = b.service
            bound = true
            b.service.stateListener = ::onStateChanged
            b.service.uiVisible = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            onStateChanged(b.service.state)
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val override = landscapeScaleOverride(
            newBase.resources.configuration,
            newBase.resources.displayMetrics,
        )
        super.attachBaseContext(
            if (override != null) newBase.createConfigurationContext(override) else newBase
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyInitialNightMode()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Arm remote key handling for this app session, even with the server
        // stopped. It stays armed while backgrounded and is released on exit
        // with the server stopped or on shutdown; never at boot.
        AccessibilitySession.arm(this)
        installBackBehavior(this) { (service?.state ?: serverState).isServerActive() }
        addressDisplay = LocalAddressDisplay(
            lifecycleScope,
            binding.tvAddress,
            preferredHost = { MpdPreferences.load(this).host },
            savedPort = { PortPreferences.load(this) },
        )
        nowPlaying = NowPlayingRow(
            this,
            binding.layoutNowPlaying,
            binding.tvNowPlaying,
            lifecycleScope,
        )
        setupTransportButtons()

        // On a TV the remote needs a starting point; put the selection on the
        // Start/Stop button so OK toggles the server immediately. Skip this on
        // recreation so an in-progress edit keeps focus. Rotation keeps the
        // restored focus but snaps the scroll to the top in portrait and to
        // the Now Playing row in landscape.
        if (savedInstanceState == null) {
            binding.btnToggle.requestFocus()
        }
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            alignLandscapeLaunch(
                binding.root,
                binding.layoutNowPlaying,
                binding.btnToggle,
                requestFocus = savedInstanceState == null,
            )
        } else if (savedInstanceState != null) {
            alignPortraitAfterRotation(binding.root)
        }

        // Load saved port and populate the field
        val savedPort = PortPreferences.load(this)
        binding.etPort.setText(savedPort.toString())

        MpdConfigUi.bind(binding, lifecycleScope)
        binding.etMpdHost.doAfterTextChanged { renderToggleLabel() }
        binding.etMpdOutput.doAfterTextChanged { renderToggleLabel() }
        renderToggleLabel()

        bindBufferField(this, binding.etBuffer)

        setupPreferenceControls()

        // Save port when user confirms via keyboard "Done" action
        binding.etPort.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                savePort()
                true
            } else {
                false
            }
        }

        // Keep the server alive with the screen off; ask once on first launch.
        if (!isIgnoringBatteryOptimizations(this)) {
            requestIgnoreBatteryOptimizations(this)
        }

        // Bind to service if already running
        bindService(
            Intent(this, PulseAudioService::class.java),
            connection,
            Context.BIND_AUTO_CREATE
        )
    }

    private fun applyInitialNightMode() {
        val nightMode = if (AppearancePreferences.isDark(this)) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else AppCompatDelegate.MODE_NIGHT_NO
        // Only push a change. Re-applying the same mode on every create can
        // make AppCompat recreate the activity again after a night-mode change.
        if (AppCompatDelegate.getDefaultNightMode() != nightMode) {
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }

    private fun setupTransportButtons() {
        binding.btnToggle.setOnClickListener {
            clearTextFocus()
            toggleServer()
        }
        // Touch transport controls mirror the remote and talk to MPD even
        // while the PulseAudio server is stopped.
        binding.btnPlayback.setOnClickListener {
            clearTextFocus()
            sendRemoteCommand(MpdPlayback.Command.TOGGLE)
        }
        stylePlaybackButton(binding.btnPlayback)
        binding.btnPrev.setOnClickListener {
            clearTextFocus()
            sendRemoteCommand(MpdPlayback.Command.PREVIOUS)
        }
        binding.btnNext.setOnClickListener {
            clearTextFocus()
            sendRemoteCommand(MpdPlayback.Command.NEXT)
        }
    }

    private fun setupPreferenceControls() {
        binding.swDarkMode.isChecked = AppearancePreferences.isDark(this)
        binding.swDarkMode.setOnCheckedChangeListener { _, dark ->
            AppearancePreferences.setDark(this, dark)
            AppCompatDelegate.setDefaultNightMode(
                if (dark) {
                    AppCompatDelegate.MODE_NIGHT_YES
                } else {
                    AppCompatDelegate.MODE_NIGHT_NO
                }
            )
        }

        binding.cbStartAtBoot.isChecked = StartupPreferences.isEnabled(this)
        binding.cbStartAtBoot.setOnCheckedChangeListener { _, enabled ->
            StartupPreferences.setEnabled(this, enabled)
        }
    }

    override fun onPause() {
        service?.uiVisible = false
        RemoteKeyDispatcher.setUiVisible(false)
        remoteFeedback.clear()
        applyBuffer(this, binding.etBuffer)
        MpdConfigUi.save(this, binding)
        nowPlaying.stop()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        AccessibilitySession.arm(this)
        service?.uiVisible = true
        RemoteKeyDispatcher.setUiVisible(true)
        nowPlaying.update(serverState)
    }

    /**
     * TV remotes deliver their transport buttons as ordinary key events to the
     * focused window, so the activity is the reliable place to catch them while
     * the app is on screen. The media session handles them when the app is in
     * the background. Both the down and up events are consumed so the key does
     * not fall through to another app.
     *
     * Keyboard shortcuts mirror the on-screen controls: Space toggles the
     * server, P/N skip, and S plays or stops. They are left to text fields
     * while one is being edited so those letters and spaces can be typed.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val focused = currentFocus ?: binding.root.findFocus()
        val editing = focused is EditText && focused.isEnabled
        val shortcut = if (editing) null else shortcutFor(event.keyCode)
        val command = MpdPlayback.commandFor(event.keyCode)
        return when {
            shortcut != null -> {
                handleShortcut(shortcut, event)
                true
            }
            command != null -> {
                handleTransportKey(command, event)
                true
            }
            else -> super.dispatchKeyEvent(event)
        }
    }

    private fun shortcutFor(keyCode: Int): Shortcut? = when (keyCode) {
        KeyEvent.KEYCODE_SPACE -> Shortcut.ToggleServer
        KeyEvent.KEYCODE_P -> Shortcut.Transport(MpdPlayback.Command.PREVIOUS)
        KeyEvent.KEYCODE_N -> Shortcut.Transport(MpdPlayback.Command.NEXT)
        KeyEvent.KEYCODE_S -> Shortcut.Transport(MpdPlayback.Command.TOGGLE)
        else -> null
    }

    private fun handleShortcut(shortcut: Shortcut, event: KeyEvent) {
        clearTextFocus()
        when (shortcut) {
            Shortcut.ToggleServer -> handleServerShortcut(event)
            is Shortcut.Transport -> handleTransportKey(shortcut.command, event)
        }
    }

    /** Leaves text entry and dismisses the soft keyboard before a control action. */
    private fun clearTextFocus() {
        val focused = currentFocus ?: binding.root.findFocus()
        if (focused !is EditText) return
        focused.clearFocus()
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(
            binding.root.windowToken,
            0,
        )
    }

    private fun handleServerShortcut(event: KeyEvent) {
        // Keep the selection on Start/Stop. In particular, a field that was
        // disabled while the server ran can still hold focus on some devices;
        // leaving it focused would make the next Space press go to the field
        // instead of toggling the server again.
        binding.btnToggle.requestFocus()
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0) {
                mediaKeysDown.add(event.keyCode)
                binding.btnToggle.isPressed = true
                binding.btnToggle.performClick()
            }
            KeyEvent.ACTION_UP -> {
                if (mediaKeysDown.remove(event.keyCode)) {
                    binding.btnToggle.isPressed = false
                } else {
                    binding.btnToggle.performClick()
                    binding.btnToggle.isPressed = true
                    binding.btnToggle.postDelayed(
                        { binding.btnToggle.isPressed = false },
                        REMOTE_PRESS_FLASH_MS,
                    )
                }
            }
        }
    }

    private fun handleTransportKey(command: MpdPlayback.Command, event: KeyEvent) {
        when (event.action) {
            // Fire once per press. A few remotes only send the up event, so
            // use it as a fallback when no down event was seen.
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    mediaKeysDown.add(event.keyCode)
                    sendRemoteCommand(command)
                    remoteFeedback.show(command, REMOTE_PRESS_HOLD_MS)
                } else {
                    remoteFeedback.show(command, REMOTE_PRESS_HOLD_MS)
                }
            }
            KeyEvent.ACTION_UP -> {
                // Ignore the up event when the down event was handled.
                if (mediaKeysDown.remove(event.keyCode)) {
                    remoteFeedback.release(command)
                } else {
                    sendRemoteCommand(command)
                    remoteFeedback.show(command, REMOTE_PRESS_FLASH_MS)
                }
            }
        }
    }

    private sealed class Shortcut {
        object ToggleServer : Shortcut()
        data class Transport(val command: MpdPlayback.Command) : Shortcut()
    }

    private fun sendRemoteCommand(command: MpdPlayback.Command) {
        val svc = service
        if (svc != null) {
            svc.sendRemoteCommand(command)
            return
        }
        val config = MpdPreferences.load(this)
        if (!config.isConfigured) return
        lifecycleScope.launch(Dispatchers.IO) {
            MpdPlayback.perform(config, command)
                .onFailure { Log.w(TAG, "MPD $command failed", it) }
        }
    }

    override fun onDestroy() {
        service?.uiVisible = false
        RemoteKeyDispatcher.setUiVisible(false)
        remoteFeedback.clear()
        nowPlaying.stop()
        if (isFinishing &&
            !isChangingConfigurations &&
            !(service?.state ?: serverState).isServerActive()
        ) {
            AccessibilitySession.disarm(this)
        }
        if (bound) {
            service?.stateListener = null
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    // ─── Port helpers ─────────────────────────────────────────────────────────

    /** Saves the port field (falling back to the default) and returns it. */
    private fun savePort(): Int {
        val text = binding.etPort.text?.toString()?.trim() ?: ""
        val parsed = text.toIntOrNull()
        val port = if (parsed != null && parsed in 1..65535) parsed else PAConst.DEFAULT_PORT
        PortPreferences.save(this, port)
        binding.etPort.setText(port.toString())
        return port
    }

    // ─── Server control ───────────────────────────────────────────────────────

    private fun toggleServer() {
        val svc = service
        if (svc == null) return

        when (svc.state) {
            is ServerState.Idle, is ServerState.Error -> {
                if (!hasRequiredPermissions(this)) {
                    ActivityCompat.requestPermissions(
                        this, requiredPermissions().toTypedArray(), REQUEST_PERMISSIONS
                    )
                    return
                }
                // Always arm the key filter for an explicit user server start.
                AccessibilitySession.arm(this)
                MpdConfigUi.save(this, binding)
                val port = savePort()
                val intent = Intent(this, PulseAudioService::class.java)
                    .setAction(PulseAudioService.ACTION_START)
                    .putExtra(PulseAudioService.EXTRA_PORT, port)
                ContextCompat.startForegroundService(this, intent)
            }
            else -> {
                svc.stopServer()
            }
        }
    }

    private fun onStateChanged(state: ServerState) {
        runOnUiThread {
            serverState = state
            val preferredHost = MpdPreferences.load(this).host
            val isRunning = state is ServerState.Running ||
                state is ServerState.Starting ||
                state is ServerState.ClientConnected
            // Settings are editable only while the server is stopped; changes
            // take effect the next time it starts.
            setSettingsEnabled(!isRunning)

            // Readable across the room: neutral when stopped, primary while
            // starting, green while running, red on error.
            binding.tvStatus.setTextColor(
                when (state) {
                    is ServerState.Idle -> getColor(R.color.text_primary)
                    is ServerState.Starting -> getColor(R.color.colorPrimary)
                    is ServerState.Running,
                    is ServerState.ClientConnected -> getColor(R.color.status_ok)
                    is ServerState.Error -> getColor(R.color.colorError)
                }
            )

            when (state) {
                is ServerState.Idle -> {
                    renderToggleLabel()
                    binding.tvStatus.text = "Server stopped"
                    addressDisplay.showLocal()
                }
                is ServerState.Starting -> {
                    renderToggleLabel()
                    binding.tvStatus.text = "Starting…"
                    addressDisplay.showPending()
                }
                is ServerState.Running -> {
                    renderToggleLabel()
                    binding.tvStatus.text = CLIENT_NONE
                    addressDisplay.show(state.ip, state.port)
                }
                is ServerState.ClientConnected -> {
                    renderToggleLabel()
                    binding.tvStatus.text = clientStatusText(this, state.ip, state.format)
                    addressDisplay.show(state.localIp, state.port)
                    HostNames.resolve(lifecycleScope, state.ip, preferredHost) { host ->
                        if (serverState == state) {
                            binding.tvStatus.text = clientStatusText(this, host, state.format)
                        }
                    }
                }
                is ServerState.Error -> {
                    renderToggleLabel()
                    binding.tvStatus.text = "Error: ${state.message}"
                    addressDisplay.showLocal()
                }
            }

            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                nowPlaying.update(state)
            }
        }
    }

    private fun setSettingsEnabled(enabled: Boolean) {
        val focused = currentFocus ?: binding.root.findFocus()
        val focusedSetting = focused?.takeIf(::isSettingsControl)
        if (!enabled) {
            clearTextFocus()
            if (focused == null || focusedSetting != null) {
                focusedSetting?.clearFocus()
                binding.btnToggle.requestFocus()
            }
        } else if (focusedSetting != null && !focusedSetting.isEnabled) {
            // Some devices keep focus on a disabled EditText. Do not let it
            // become an active text field again when the server stops.
            focusedSetting.clearFocus()
            binding.btnToggle.requestFocus()
        }
        binding.etPort.isEnabled = enabled
        binding.etMpdHost.isEnabled = enabled
        binding.etMpdOutput.isEnabled = enabled
        binding.etBuffer.isEnabled = enabled
        binding.swDarkMode.isEnabled = enabled
        binding.cbStartAtBoot.isEnabled = enabled
    }

    private fun isSettingsControl(view: Any?): Boolean = when (view) {
        binding.etPort,
        binding.etMpdHost,
        binding.etMpdOutput,
        binding.etBuffer,
        binding.swDarkMode,
        binding.cbStartAtBoot -> true
        else -> false
    }

    private fun currentMpdConfigured(): Boolean = MpdPreferences.configFrom(
        binding.etMpdHost.text?.toString().orEmpty(),
        binding.etMpdOutput.text?.toString().orEmpty(),
    ).isConfigured

    private fun renderToggleLabel() {
        binding.btnToggle.text = toggleButtonLabel(
            isServerActive = serverState is ServerState.Starting ||
                serverState is ServerState.Running ||
                serverState is ServerState.ClientConnected,
            mpdConfigured = currentMpdConfigured(),
        )
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS &&
            grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        ) {
            toggleServer()
        } else {
            binding.tvStatus.text = "Notification permission required"
        }
    }
}

internal fun toggleButtonLabel(isServerActive: Boolean, mpdConfigured: Boolean): String = when {
    isServerActive && mpdConfigured -> "Stop Pulse server and disable MPD output"
    isServerActive -> "Stop Pulse server"
    mpdConfigured -> "Start Pulse server and enable MPD output"
    else -> "Start Pulse server"
}

/**
 * Saves the buffer field. Empty or non-numeric input falls back to the stored
 * value; valid input is clamped to the supported range.
 */
private fun applyBuffer(context: Context, field: EditText) {
    val parsed = field.text?.toString()?.trim()?.toIntOrNull()
    val millis = if (parsed == null) {
        BufferPreferences.load(context)
    } else {
        AudioBuffer.clampMillis(parsed)
    }
    BufferPreferences.save(context, millis)
    field.setText(millis.toString())
}

/** Loads the buffer value and saves it when the field loses focus or is done. */
private fun bindBufferField(context: Context, field: EditText) {
    field.setText(BufferPreferences.load(context).toString())
    field.setOnFocusChangeListener { _, focused ->
        if (!focused) applyBuffer(context, field)
    }
    field.setOnEditorActionListener { _, actionId, _ ->
        if (actionId == EditorInfo.IME_ACTION_DONE) {
            applyBuffer(context, field)
            true
        } else {
            false
        }
    }
}
