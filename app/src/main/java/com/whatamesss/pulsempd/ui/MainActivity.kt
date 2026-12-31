package com.whatamesss.pulsempd.ui

import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.View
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.whatamesss.pulsempd.BuildConfig
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.audio.AudioBuffer
import com.whatamesss.pulsempd.databinding.ActivityMainBinding
import com.whatamesss.pulsempd.mpd.HttpSource
import com.whatamesss.pulsempd.mpd.HttpSourcePreferences
import com.whatamesss.pulsempd.mpd.HttpSourceProbe
import com.whatamesss.pulsempd.mpd.MpdPlayback
import com.whatamesss.pulsempd.mpd.MpdOutputController
import com.whatamesss.pulsempd.mpd.MpdOutputPreferences
import com.whatamesss.pulsempd.mpd.MpdPreferences
import com.whatamesss.pulsempd.service.AccessibilitySession
import com.whatamesss.pulsempd.service.AudioBackend
import com.whatamesss.pulsempd.service.BackendPreferences
import com.whatamesss.pulsempd.service.PulseAudioService
import com.whatamesss.pulsempd.service.RemoteKeyDispatcher
import com.whatamesss.pulsempd.service.ServerRunState
import com.whatamesss.pulsempd.service.ServerState

private const val REQUEST_PERMISSIONS = 100
private const val TAG = "MainActivity"
private const val REMOTE_PRESS_HOLD_MS = 800L
private const val REMOTE_PRESS_FLASH_MS = 140L
private const val HTTP_FIELD_HINT = "host:port"
private const val HTTP_FAILURE_HINT = "set host:port"
private const val KEY_FOCUSED_VIEW_ID = "focused_view_id"

@Suppress("TooManyFunctions", "LargeClass")
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var service: PulseAudioService? = null
    private var bound = false
    private var serverState: ServerState = ServerState.Idle
    private lateinit var addressDisplay: LocalAddressDisplay
    private lateinit var nowPlaying: NowPlayingRow
    private val mediaKeysDown = mutableSetOf<Int>()
    private var backend: AudioBackend = AudioBackend.PULSEAUDIO
    private var updatingMpdOutput = false
    private var updatingRemoteControl = false
    private var httpSourceFailed = false
    private var updatingHttpField = false
    private var updatingBackendRadios = false
    private var httpProbeJob: Job? = null
    private val remoteFeedback by lazy {
        RemoteButtonFeedback(binding.btnPlayback, binding.btnPrev, binding.btnNext)
    }
    private val bluetoothAudioCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            runOnUiThread { updateBluetoothStatus() }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            runOnUiThread { updateBluetoothStatus() }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val b = binder as? PulseAudioService.LocalBinder ?: return
            service = b.service
            bound = true
            b.service.stateListener = ::onStateChanged
            b.service.usbStateListener = {
                runOnUiThread { updateUsbIndicator(this@MainActivity, binding, service) }
            }
            b.service.mpdOutputChangedListener = {
                runOnUiThread {
                    syncMpdOutputSwitch()
                    renderToggleLabel()
                }
            }
            b.service.uiVisible = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            onStateChanged(b.service.state)
            updateUsbIndicator(this@MainActivity, binding, service)
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            service?.usbStateListener = null
            service?.mpdOutputChangedListener = null
            service = null
            bound = false
            updateUsbIndicator(this@MainActivity, binding, null)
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
        bindVersionLabel()
        expandLandscapeControlsIfNeeded(
            binding,
            resources.configuration,
            resources.displayMetrics,
        )
        backend = BackendPreferences.load(this)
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
        ) { format ->
            val state = serverState
            if (backend == AudioBackend.HTTP && state is ServerState.Streaming) {
                binding.tvStatus.text = httpStreamStatus(this, format)
            }
        }
        setupTransportButtons()

        restoreLaunchFocus(
            binding.root,
            binding.btnToggle,
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            restoredFocusTarget(savedInstanceState),
        )

        MpdConfigUi.bind(binding, lifecycleScope)
        binding.etPort.doAfterTextChanged { renderToggleLabel() }
        binding.etMpd.doAfterTextChanged { renderToggleLabel() }
        renderToggleLabel()

        bindBufferField(this, binding.etBuffer)

        setupPreferenceControls(savedInstanceState)
        setupBackendControls()
        applyControlStates()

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

        bindToService()
    }

    private fun bindVersionLabel() {
        binding.tvVersion.text = getString(R.string.version_label, BuildConfig.VERSION_NAME)
    }

    private fun bindToService() {
        // Bind to service if already running
        bindService(
            Intent(this, PulseAudioService::class.java),
            connection,
            Context.BIND_AUTO_CREATE
        )
        if (backend == AudioBackend.HTTP) {
            probeHttpSource()
        }
    }

    private fun applyInitialNightMode() {
        if (AppCompatDelegate.getDefaultNightMode() != AppCompatDelegate.MODE_NIGHT_YES) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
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

    private fun resetMpdOutputForCleanStart(savedInstanceState: Bundle?) {
        if (savedInstanceState == null && !ServerRunState.isWanted(this)) {
            MpdOutputPreferences.resetForNewSession(this)
        }
    }

    private fun restoredFocusTarget(savedInstanceState: Bundle?): View? =
        savedInstanceState
            ?.getInt(KEY_FOCUSED_VIEW_ID, View.NO_ID)
            ?.takeIf { it != View.NO_ID }
            ?.let { binding.root.findViewById<View>(it) }
            ?.takeIf { it.isEnabled && it.isFocusable }

    private fun setupPreferenceControls(savedInstanceState: Bundle?) {
        resetMpdOutputForCleanStart(savedInstanceState)
        binding.cbStartAtBoot.isChecked = StartupPreferences.isEnabled(this)
        binding.cbStartAtBoot.setOnCheckedChangeListener { _, enabled ->
            StartupPreferences.setEnabled(this, enabled)
        }

        binding.swMpdOutput.isChecked =
            backend == AudioBackend.PULSEAUDIO && MpdOutputPreferences.isEnabled(this)
        binding.swMpdOutput.setOnCheckedChangeListener { _, enabled ->
            if (updatingMpdOutput) return@setOnCheckedChangeListener
            if (backend != AudioBackend.PULSEAUDIO) {
                syncMpdOutputSwitch()
                return@setOnCheckedChangeListener
            }
            MpdOutputPreferences.setEnabled(this, enabled)
            service?.setMpdOutputEnabled(enabled)
            renderToggleLabel()
        }
        setupRemoteControlRow()
    }

    private fun setupRemoteControlRow() {
        syncRemoteControlRow()
        binding.cbRemoteControl.setOnCheckedChangeListener { _, enabled ->
            if (updatingRemoteControl) return@setOnCheckedChangeListener
            AccessibilitySession.setRemoteControlEnabled(this, enabled)
            if (!enabled) {
                AccessibilitySession.disarm(this)
            } else if (
                AccessibilitySession.canWriteSecureSettings(this) ||
                AccessibilitySession.isServiceEnabled(this)
            ) {
                AccessibilitySession.arm(this)
            } else {
                openAndroidSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
            syncRemoteControlRow()
        }

    }

    private fun openAndroidSettings(action: String) {
        runCatching {
            startActivity(Intent(action))
        }.recoverCatching {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }.onFailure {
            Log.w(TAG, "Could not open Android settings ($action)", it)
        }
    }

    private fun syncRemoteControlRow() {
        val enabled = AccessibilitySession.isRemoteControlEnabled(this)
        if (binding.cbRemoteControl.isChecked != enabled) {
            updatingRemoteControl = true
            binding.cbRemoteControl.isChecked = enabled
            updatingRemoteControl = false
        }
    }

    private fun updateBluetoothStatus() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val enabled = adapter != null && runCatching { adapter.isEnabled }.getOrDefault(false)
        val speakerConnected = enabled && hasBluetoothAudioOutput()
        binding.tvBluetoothStatus.setTextColor(
            ContextCompat.getColor(
                this,
                when {
                    speakerConnected -> R.color.status_ok
                    enabled -> R.color.text_primary
                    else -> R.color.indicator_inactive
                }
            )
        )
    }

    private fun hasBluetoothAudioOutput(): Boolean {
        val audio = getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
                when (device.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
                    else -> false
                }
            }
        }.getOrDefault(false)
    }

    private fun syncMpdOutputSwitch() {
        val pulse = backend == AudioBackend.PULSEAUDIO
        val checked = pulse && MpdOutputPreferences.isEnabled(this)
        if (binding.swMpdOutput.isChecked != checked) {
            updatingMpdOutput = true
            binding.swMpdOutput.isChecked = checked
            updatingMpdOutput = false
        }
        // A connected client already owns the single PulseAudio slot. Enabling
        // MPD output then cannot connect, and MPD's failed attempt would bounce
        // the active tunnel stream. Keep the switch usable only when it is
        // already on so the output can still be turned off.
        val tunnelConnected = serverState is ServerState.ClientConnected
        val canToggle = pulse && (checked || !tunnelConnected)
        setControlState(binding.swMpdOutput, canToggle)
    }

    private fun disconnectMpdOutput() {
        val svc = service
        if (svc != null) {
            svc.setMpdOutputEnabled(false)
        } else {
            MpdOutputController(this).disableKnownOutput()
        }
    }

    // ─── Backend and HTTP source controls ──────────────────────────────────

    private fun setupBackendControls() {
        updatingBackendRadios = true
        binding.rbPulseAudio.isChecked = backend == AudioBackend.PULSEAUDIO
        binding.rbHttp.isChecked = backend == AudioBackend.HTTP
        updatingBackendRadios = false

        setHttpFieldText(HttpSourcePreferences.load(this).display)
        binding.etHttpHost.doAfterTextChanged { text ->
            if (updatingHttpField) return@doAfterTextChanged
            if (!text.isNullOrBlank()) {
                httpSourceFailed = false
                resetHttpHint()
                renderToggleLabel()
            }
        }

        // RadioButtons outside a RadioGroup uncheck themselves when tapped
        // while selected, so restore the current backend in that case.
        binding.rbPulseAudio.setOnCheckedChangeListener { _, checked ->
            if (updatingBackendRadios) return@setOnCheckedChangeListener
            if (checked) selectBackend(AudioBackend.PULSEAUDIO)
            else if (backend == AudioBackend.PULSEAUDIO) syncBackendRadios()
        }
        binding.rbHttp.setOnCheckedChangeListener { _, checked ->
            if (updatingBackendRadios) return@setOnCheckedChangeListener
            if (checked) selectBackend(AudioBackend.HTTP)
            else if (backend == AudioBackend.HTTP) syncBackendRadios()
        }
    }

    private fun selectBackend(selected: AudioBackend) {
        if (backend == selected) {
            syncBackendRadios()
            return
        }
        val hadFailure = httpSourceFailed
        backend = selected
        BackendPreferences.save(this, backend)
        syncBackendRadios()
        httpProbeJob?.cancel()
        httpProbeJob = null
        if (backend == AudioBackend.HTTP) {
            disconnectMpdOutput()
            clearHttpSourceFailure(restoreSource = hadFailure)
            applyControlStates()
            renderToggleLabel()
            probeHttpSource()
        } else {
            clearHttpSourceFailure(restoreSource = hadFailure)
            applyControlStates()
            renderToggleLabel()
        }
    }

    private fun syncBackendRadios() {
        updatingBackendRadios = true
        binding.rbPulseAudio.isChecked = backend == AudioBackend.PULSEAUDIO
        binding.rbHttp.isChecked = backend == AudioBackend.HTTP
        updatingBackendRadios = false
    }

    private fun setHttpFieldText(value: String) {
        updatingHttpField = true
        binding.etHttpHost.setText(value)
        updatingHttpField = false
    }

    private fun resetHttpHint() {
        binding.etHttpHost.hint = HTTP_FIELD_HINT
        binding.etHttpHost.setHintTextColor(
            ContextCompat.getColor(this, R.color.text_secondary)
        )
    }

    private fun showHttpSourceFailure() {
        httpSourceFailed = true
        binding.etHttpHost.hint = HTTP_FAILURE_HINT
        binding.etHttpHost.setHintTextColor(
            ContextCompat.getColor(this, R.color.source_error)
        )
        updatingHttpField = true
        if (!binding.etHttpHost.text.isNullOrEmpty()) {
            binding.etHttpHost.text?.clear()
        }
        updatingHttpField = false
    }

    private fun clearHttpSourceFailure(restoreSource: Boolean) {
        httpSourceFailed = false
        resetHttpHint()
        if (restoreSource && binding.etHttpHost.text.isNullOrBlank()) {
            setHttpFieldText(HttpSourcePreferences.load(this).display)
        }
    }

    private fun probeHttpSource() {
        if (backend != AudioBackend.HTTP) return
        httpProbeJob?.cancel()
        val source = httpSourceFromField() ?: if (httpSourceFailed) {
            HttpSourcePreferences.load(this)
        } else {
            null
        }
        if (source == null) {
            showHttpSourceFailure()
            return
        }
        HttpSourcePreferences.save(this, source)
        httpProbeJob = lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) { HttpSourceProbe.resolve(source) }
            if (!isActive) return@launch
            if (backend != AudioBackend.HTTP || serverState.isServerActive()) return@launch
            if (resolved != null) {
                clearHttpSourceFailure(restoreSource = false)
                renderToggleLabel()
            } else {
                showHttpSourceFailure()
            }
        }
    }

    private fun httpSourceFromField(): HttpSource? =
        HttpSource.parse(binding.etHttpHost.text?.toString())

    private fun saveHttpSourceIfValid() {
        val source = httpSourceFromField() ?: return
        HttpSourcePreferences.save(this, source)
        if (binding.etHttpHost.text?.toString()?.trim() != source.display) {
            setHttpFieldText(source.display)
        }
    }

    private fun httpSourceForStart(): HttpSource? {
        val typed = binding.etHttpHost.text?.toString().orEmpty().trim()
        val source = when {
            typed.isNotEmpty() -> HttpSource.parse(typed)
            httpSourceFailed -> HttpSourcePreferences.load(this)
            else -> null
        } ?: return null
        HttpSourcePreferences.save(this, source)
        setHttpFieldText(source.display)
        clearHttpSourceFailure(restoreSource = false)
        return source
    }

    /** Applies enable/focus rules for both backends and the running state. */
    private fun applyControlStates() {
        val active = serverState.isServerActive()
        val editable = !active
        val http = backend == AudioBackend.HTTP
        val pulse = !http
        binding.tvStatusLabel.text = if (http) "HTTP STREAM STATUS" else "PULSEAUDIO STATUS"
        binding.tvAddressLabel.text = if (http) "REMOTE ADDRESS" else "LOCAL ADDRESS"
        if (serverState is ServerState.Idle) binding.tvStatus.text = stoppedStatusText(http)

        setControlState(binding.rbPulseAudio, editable)
        setControlState(binding.rbHttp, editable)
        setControlState(binding.etHttpHost, editable && http)
        setControlState(binding.etPort, editable && pulse)
        // The parent dims the label and field together; keep the child opaque
        // so its alpha does not compound with the parent's on disabled rows.
        binding.etPort.alpha = 1f
        setControlState(binding.etMpd, editable)
        setControlState(binding.etBuffer, editable)
        syncMpdOutputSwitch()
        binding.layoutPort.alpha = if (pulse && editable) 1f else DIMMED_ALPHA
        binding.tvBufferLabel.alpha = if (editable) 1f else DIMMED_ALPHA
        binding.tvMpdLabel.alpha = if (editable) 1f else DIMMED_ALPHA

        applyControlFocusLinks(http, pulse)
        refocusDisabledSetting(active, http)
    }

    private fun applyControlFocusLinks(http: Boolean, pulse: Boolean) {
        binding.rbPulseAudio.nextFocusRightId = if (pulse) R.id.etPort else View.NO_ID
        binding.rbHttp.nextFocusDownId = if (http) R.id.etMpd else R.id.etPort
        binding.rbHttp.nextFocusRightId = if (http) R.id.etHttpHost else View.NO_ID
        binding.etHttpHost.nextFocusUpId = R.id.rbPulseAudio
        binding.etMpd.nextFocusUpId = if (http) R.id.etHttpHost else R.id.etPort
        binding.etBuffer.nextFocusUpId = if (http) R.id.etHttpHost else R.id.etPort
        val mpdOutputFocusable = pulse && binding.swMpdOutput.isEnabled
        val firstSettingFocus =
            if (mpdOutputFocusable) R.id.swMpdOutput else R.id.cbRemoteControl
        // Start/Stop is the final D-pad selection at the bottom of the page;
        // pressing down there must not wrap back to the settings above.
        binding.btnToggle.nextFocusDownId = View.NO_ID
        binding.rbPulseAudio.nextFocusUpId = firstSettingFocus
        binding.cbRemoteControl.nextFocusLeftId =
            if (mpdOutputFocusable) R.id.swMpdOutput else View.NO_ID
    }

    private fun refocusDisabledSetting(active: Boolean, http: Boolean) {
        val focused = currentFocus ?: binding.root.findFocus()
        if (focused == null || !isSettingsControl(focused) || focused.isEnabled) return
        focused.clearFocus()
        when {
            active -> binding.btnToggle.requestFocus()
            http -> binding.rbHttp.requestFocus()
            else -> binding.rbPulseAudio.requestFocus()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val focused = currentFocus ?: binding.root.findFocus()
        outState.putInt(KEY_FOCUSED_VIEW_ID, focused?.id ?: View.NO_ID)
    }

    override fun onPause() {
        getSystemService(AudioManager::class.java)?.unregisterAudioDeviceCallback(
            bluetoothAudioCallback
        )
        service?.uiVisible = false
        RemoteKeyDispatcher.setUiVisible(false)
        remoteFeedback.clear()
        applyBuffer(this, binding.etBuffer)
        MpdConfigUi.save(this, binding)
        if (backend == AudioBackend.HTTP) saveHttpSourceIfValid()
        nowPlaying.stop()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        getSystemService(AudioManager::class.java)?.registerAudioDeviceCallback(
            bluetoothAudioCallback,
            Handler(Looper.getMainLooper())
        )
        AccessibilitySession.arm(this)
        service?.uiVisible = true
        RemoteKeyDispatcher.setUiVisible(true)
        syncMpdOutputSwitch()
        syncRemoteControlRow()
        updateBluetoothStatus()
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
        if (handleTextNavigation(event, focused)) return true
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

    /**
     * D-pad arrows leave an editable single-line field instead of moving its
     * cursor and trapping focus there, which some remotes (notably Bluetooth
     * keyboard remotes) otherwise do indefinitely.
     */
    private fun handleTextNavigation(event: KeyEvent, focused: View?): Boolean {
        var handled = false
        if (focused is EditText && focused.isEnabled) {
            val direction = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
                else -> null
            }
            if (direction != null) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    moveFocusFromText(focused, direction)
                }
                handled = true
            }
        }
        return handled
    }

    private fun moveFocusFromText(focused: View, direction: Int) {
        val next = focused.focusSearch(direction)
        if (next != null && next !== focused) {
            if (next.isEnabled && next.isFocusable) {
                next.requestFocus(direction)
            }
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
            0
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
        httpProbeJob?.cancel()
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
            service?.usbStateListener = null
            service?.mpdOutputChangedListener = null
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    // ─── Port helpers ─────────────────────────────────────────────────────

    /**
     * Saves the MPD server field and the MPD output field (including an
     * optional `:port` override), then normalizes the output field and
     * returns the resolved local port.
     */
    private fun savePort(): Int {
        val port = MpdConfigUi.save(this, binding)
        val pulse = PulseOutputField.parse(binding.etPort.text?.toString())
        if (pulse.outputName.isNotEmpty()) {
            val formatted = PulseOutputField.format(pulse.outputName, pulse.port)
            if (binding.etPort.text?.toString() != formatted) {
                binding.etPort.setText(formatted)
            }
        }
        return port
    }

    // ─── Server control ───────────────────────────────────────────────────

    private fun toggleServer() {
        val svc = service
        if (svc == null) return

        when (svc.state) {
            is ServerState.Idle, is ServerState.StreamStopped, is ServerState.Error ->
                startServerFromUi()
            else -> svc.stopServer()
        }
    }

    private fun startServerFromUi() {
        if (!hasRequiredPermissions(this)) {
            ActivityCompat.requestPermissions(
                this, requiredPermissions().toTypedArray(), REQUEST_PERMISSIONS
            )
            return
        }
        // Always arm the key filter for an explicit user server start.
        AccessibilitySession.arm(this)
        val port = savePort()
        if (backend == AudioBackend.HTTP) {
            val source = httpSourceForStart()
            if (source == null) {
                showHttpSourceFailure()
                return
            }
            httpProbeJob?.cancel()
            httpProbeJob = null
        } else {
            saveHttpSourceIfValid()
        }
        BackendPreferences.save(this, backend)
        val intent = Intent(this, PulseAudioService::class.java)
            .setAction(PulseAudioService.ACTION_START)
            .putExtra(PulseAudioService.EXTRA_PORT, port)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun onStateChanged(state: ServerState) {
        runOnUiThread {
            serverState = state
            // Settings are editable only while the selected backend is stopped.
            setSettingsEnabled(!state.isServerActive())
            binding.tvStatus.setTextColor(statusColor(this, state))
            binding.tvTitle.setTextColor(titleColor(this, state))
            renderState(state)
            updateUsbIndicator(this, binding, service)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                nowPlaying.update(state)
            }
        }
    }

    private fun renderState(state: ServerState) {
        when (state) {
            is ServerState.Idle -> {
                renderToggleLabel()
                binding.tvStatus.text = stoppedStatusText(backend == AudioBackend.HTTP)
                addressDisplay.showLocal()
            }
            is ServerState.Starting -> {
                renderToggleLabel()
                binding.tvStatus.text = "Starting…"
                addressDisplay.showPending()
                if (backend == AudioBackend.HTTP && httpSourceFailed) {
                    clearHttpSourceFailure(restoreSource = true)
                }
            }
            is ServerState.Running -> {
                renderToggleLabel()
                binding.tvStatus.text = CLIENT_NONE
                addressDisplay.show(state.ip, state.port)
            }
            is ServerState.ClientConnected -> {
                renderToggleLabel()
                val preferredHost = MpdPreferences.load(this).host
                val shownHost = HostNames.cachedHost(state.ip) ?: state.ip
                binding.tvStatus.text = clientStatusText(this, shownHost, state.format)
                addressDisplay.show(state.localIp, state.port)
                HostNames.resolve(lifecycleScope, state.ip, preferredHost) { host ->
                    if (serverState == state) {
                        binding.tvStatus.text = clientStatusText(this, host, state.format)
                    }
                }
            }
            is ServerState.Streaming -> {
                renderToggleLabel()
                binding.tvStatus.text = httpStreamStatus(this, nowPlaying.audioFormat)
                addressDisplay.showText(state.source.url)
                if (backend == AudioBackend.HTTP) {
                    clearHttpSourceFailure(restoreSource = true)
                }
            }
            is ServerState.StreamStopped -> {
                renderToggleLabel()
                binding.tvStatus.text = "stream stopped"
                addressDisplay.showText(state.source.url)
            }
            is ServerState.Error -> {
                renderToggleLabel()
                binding.tvStatus.text = "Error: ${state.message}"
                addressDisplay.showLocal()
                if (backend == AudioBackend.HTTP) {
                    showHttpSourceFailure()
                }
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
        applyControlStates()
    }

    private fun isSettingsControl(view: Any?): Boolean = when (view) {
        binding.rbPulseAudio,
        binding.rbHttp,
        binding.etHttpHost,
        binding.etPort,
        binding.etMpd,
        binding.etBuffer,
        binding.swMpdOutput -> true
        else -> false
    }

    private fun currentMpdConfigured(): Boolean =
        MpdOutputPreferences.isEnabled(this) &&
            MpdConfigUi.configFromFields(binding).isConfigured

    private fun renderToggleLabel() {
        binding.btnToggle.text = toggleButtonLabel(
            isServerActive = serverState is ServerState.Starting ||
                serverState is ServerState.Running ||
                serverState is ServerState.ClientConnected ||
                serverState is ServerState.Streaming,
            mpdConfigured = currentMpdConfigured(),
            backend = backend,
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

internal fun toggleButtonLabel(
    isServerActive: Boolean,
    mpdConfigured: Boolean,
    backend: AudioBackend = AudioBackend.PULSEAUDIO,
): String = when (backend) {
    AudioBackend.HTTP -> if (isServerActive) "Stop HTTP stream" else "Play HTTP stream"
    AudioBackend.PULSEAUDIO -> when {
        isServerActive && mpdConfigured -> "Stop Pulse server and disable MPD output"
        isServerActive -> "Stop Pulse server"
        mpdConfigured -> "Start Pulse server and enable MPD output"
        else -> "Start Pulse server"
    }
}

internal fun stoppedStatusText(http: Boolean): String =
    if (http) "playback stopped" else "Server stopped"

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
