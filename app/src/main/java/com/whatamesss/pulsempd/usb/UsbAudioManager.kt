package com.whatamesss.pulsempd.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.audio.DirectAudioOutput
import com.whatamesss.pulsempd.audio.DirectAudioSink
import com.whatamesss.pulsempd.audio.pcmBytesPerFrame
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Finds a supported USB Audio Class 2 DAC, obtains permission to open it, and
 * opens direct PCM sinks for playback. Permission is requested once per
 * attachment while the PulseAudio server is active; after that the sink is
 * selected automatically whenever the DAC is present and the stream format is
 * supported.
 */
@Suppress("TooManyFunctions")
class UsbAudioManager(context: Context) : DirectAudioOutput {
    private data class ReadyDevice(val device: UsbDevice, val topology: UsbAudioTopology)

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(UsbManager::class.java)
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "UsbAudioManager").apply { isDaemon = true }
    }
    private val versionCounter = AtomicLong(0)
    private val activeSinkCount = AtomicInteger(0)
    private val activeSinks = ConcurrentHashMap.newKeySet<UsbAudioSink>()
    private val permissionAction = "${appContext.packageName}.USB_AUDIO_PERMISSION"

    @Volatile
    private var ready: ReadyDevice? = null

    @Volatile
    private var requestedDeviceName: String? = null

    private var registered = false
    @Volatile
    private var active = false

    /** Invoked when DAC readiness or direct-sink activity changes. */
    var stateListener: (() -> Unit)? = null

    override val version: Long
        get() = versionCounter.get()

    val isReady: Boolean
        get() = ready != null

    val isDirectActive: Boolean
        get() = activeSinkCount.get() > 0

    /** True while the active direct sink is resampling to a DAC-supported rate. */
    val isResampling: Boolean
        get() = activeSinks.any { it.isResampling }

    val dacModel: String?
        get() = ready?.device?.let(::deviceModel)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                permissionAction -> onPermissionResult(intent)
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = deviceFrom(intent) ?: return
                    onDeviceAttached(device)
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = deviceFrom(intent) ?: return
                    onDeviceDetached(device)
                }
            }
        }
    }

    fun register() {
        if (registered || usbManager == null) return
        val filter = IntentFilter().apply {
            addAction(permissionAction)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            registered = true
        }.onFailure { Log.w(TAG, "Could not register USB receiver", it) }
        refresh()
    }

    fun unregister() {
        active = false
        if (registered) {
            runCatching { appContext.unregisterReceiver(receiver) }
            registered = false
        }
        requestedDeviceName = null
        clearReady()
        closeActiveSinks()
        executor.shutdownNow()
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        if (active) {
            refresh()
        } else {
            requestedDeviceName = null
            clearReady()
            closeActiveSinks()
        }
    }

    /**
     * Releases direct USB sinks when MPD stops or pauses while its PulseAudio
     * stream may stay connected. Bumping the version makes AudioPlayer reopen
     * the direct path if playback resumes on that same stream.
     */
    fun releaseDirectSinks() {
        if (activeSinkCount.get() == 0) return
        versionCounter.incrementAndGet()
        closeActiveSinks()
    }

    /**
     * Closes any direct sinks left open by a stopping stream so the native
     * layer releases the USB interfaces and reattaches `snd-usb-audio` before
     * Android audio is expected to use the DAC again.
     */
    private fun closeActiveSinks() {
        activeSinks.toList().forEach { sink ->
            runCatching { sink.close() }
                .onFailure { Log.w(TAG, "Could not close USB audio sink", it) }
        }
    }

    override fun isAvailable(): Boolean = ready != null

    override fun open(sampleRate: Int, channels: Int, format: Int): DirectAudioSink? {
        if (!UsbPcmConverter.supports(format, channels)) return null
        val manager = usbManager
        val current = ready
        return if (manager != null && current != null) {
            openSink(manager, current, sampleRate, channels, format)
        } else {
            null
        }
    }

    private fun openSink(
        manager: UsbManager,
        readyDevice: ReadyDevice,
        sampleRate: Int,
        channels: Int,
        format: Int,
    ): DirectAudioSink? {
        val outputRate = UsbAudioRates.chooseOutputRate(
            sampleRate,
            readyDevice.topology.sampleRates,
        ) ?: return null
        val device = readyDevice.device
        val connection = if (manager.hasPermission(device)) {
            runCatching { manager.openDevice(device) }.getOrNull()
        } else {
            null
        }
        val handle = if (connection != null) {
            openNative(connection, readyDevice.topology, outputRate)
        } else {
            0L
        }
        val sink = if (connection != null && handle != 0L) {
            UsbAudioSink(connection, handle, format, channels, sampleRate, outputRate)
        } else {
            null
        }
        if (connection != null && handle == 0L) {
            runCatching { connection.close() }
        }
        if (sink != null) {
            activeSinks.add(sink)
            activeSinkCount.incrementAndGet()
            stateListener?.invoke()
            if (sampleRate == outputRate) {
                Log.i(TAG, "Direct USB audio opened at $outputRate Hz")
            } else {
                Log.i(
                    TAG,
                    "Direct USB audio opened at $outputRate Hz (resampled from $sampleRate Hz)",
                )
            }
        }
        return sink
    }

    @Suppress("TooGenericExceptionCaught")
    private fun openNative(
        connection: UsbDeviceConnection,
        topology: UsbAudioTopology,
        sampleRate: Int,
    ): Long = try {
        UsbAudioNative.open(
            fd = connection.fileDescriptor,
            controlIface = topology.controlInterface,
            streamIface = topology.format.interfaceId,
            alt = topology.format.altSetting,
            outEndpoint = topology.format.outEndpoint,
            feedbackEndpoint = topology.format.feedbackEndpoint,
            clockId = topology.clockSourceId,
            maxPacketSize = topology.format.maxPacketSize,
            rate = sampleRate,
        )
    } catch (t: Throwable) {
        Log.w(TAG, "Could not open USB audio", t)
        0L
    }

    private fun refresh() {
        val manager = usbManager ?: return
        val devices = runCatching { manager.deviceList.values.toList() }.getOrDefault(emptyList())
        val candidate = devices.firstOrNull(::isAudioDevice)
        if (candidate == null) {
            clearReady()
            return
        }
        if (manager.hasPermission(candidate)) {
            inspect(candidate)
        } else if (active) {
            requestPermission(candidate)
        } else {
            clearReady()
        }
    }

    private fun onDeviceAttached(device: UsbDevice) {
        if (!isAudioDevice(device)) return
        requestedDeviceName = null
        val manager = usbManager ?: return
        if (manager.hasPermission(device)) {
            inspect(device)
        } else if (active) {
            requestPermission(device)
        }
    }

    private fun onDeviceDetached(device: UsbDevice) {
        clearReady(device.deviceName)
        if (requestedDeviceName == device.deviceName) {
            requestedDeviceName = null
        }
        if (ready == null && active) refresh()
    }

    private fun onPermissionResult(intent: Intent) {
        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
        val device = deviceFrom(intent)
        if (device == null || requestedDeviceName == device.deviceName) {
            requestedDeviceName = null
        }
        if (granted && device != null && isAudioDevice(device)) {
            inspect(device)
        } else if (!granted) {
            clearReady(device?.deviceName)
        }
    }

    private fun requestPermission(device: UsbDevice) {
        if (requestedDeviceName == device.deviceName) return
        val manager = usbManager ?: return
        requestedDeviceName = device.deviceName
        val intent = Intent(permissionAction).setPackage(appContext.packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pendingIntent = PendingIntent.getBroadcast(appContext, 0, intent, flags)
        runCatching { manager.requestPermission(device, pendingIntent) }
            .onFailure {
                requestedDeviceName = null
                Log.w(TAG, "Could not request USB permission", it)
            }
    }

    private fun inspect(device: UsbDevice) {
        val manager = usbManager ?: return
        runCatching {
            executor.execute { inspectDevice(manager, device) }
        }.onFailure {
            clearReady(device.deviceName)
            Log.w(TAG, "Could not inspect USB device", it)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun inspectDevice(manager: UsbManager, device: UsbDevice) {
        try {
            val connection = runCatching { manager.openDevice(device) }.getOrNull()
            if (connection == null) {
                clearReady(device.deviceName)
                return
            }
            try {
                val parsed = readTopology(connection)
                val topology = parsed?.let {
                    it.copy(sampleRates = readSampleRates(connection, device, it))
                }
                if (topology == null) {
                    clearReady(device.deviceName)
                } else {
                    // If a previous process died while holding the interfaces,
                    // reconnect the kernel driver before this stream claims them.
                    runCatching {
                        UsbAudioNative.ensureDriver(
                            connection.fileDescriptor,
                            topology.controlInterface,
                            topology.format.interfaceId,
                        )
                    }
                    updateReady(manager, device, topology)
                }
            } finally {
                runCatching { connection.close() }
            }
        } catch (t: Throwable) {
            clearReady(device.deviceName)
            Log.w(TAG, "Could not inspect USB device", t)
        }
    }

    private fun readTopology(connection: UsbDeviceConnection): UsbAudioTopology? {
        val descriptor = ByteArray(4096)
        val length = connection.controlTransfer(
            0x80, 6, 0x0200, 0, descriptor, descriptor.size, 2000
        )
        return if (length > 0) UsbAudioDescriptor.parse(descriptor, length) else null
    }

    private fun readSampleRates(
        connection: UsbDeviceConnection,
        device: UsbDevice,
        topology: UsbAudioTopology,
    ): List<UsbSampleRateRange> = runCatching {
        val iface = (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull {
                it.id == topology.controlInterface && it.alternateSetting == 0
            }
        val claimed = iface != null && connection.claimInterface(iface, true)
        try {
            val buffer = ByteArray(RANGE_RESPONSE_BYTES)
            val index = (topology.clockSourceId shl 8) or topology.controlInterface
            val length = connection.controlTransfer(
                RANGE_REQUEST_TYPE,
                RANGE_REQUEST,
                RANGE_VALUE,
                index,
                buffer,
                buffer.size,
                CONTROL_TIMEOUT_MS,
            )
            if (length >= 2) {
                UsbAudioDescriptor.parseSampleRateRanges(buffer, length)
            } else {
                emptyList()
            }
        } finally {
            if (claimed && iface != null) {
                runCatching { connection.releaseInterface(iface) }
            }
        }
    }.getOrDefault(emptyList())

    private fun updateReady(
        manager: UsbManager,
        device: UsbDevice,
        topology: UsbAudioTopology,
    ) {
        var changed = false
        synchronized(this) {
            val stillAttached = runCatching {
                manager.deviceList.values.any {
                    it.deviceName == device.deviceName
                }
            }.getOrDefault(false)
            if (!stillAttached) {
                if (ready?.device?.deviceName == device.deviceName) {
                    ready = null
                    versionCounter.incrementAndGet()
                    changed = true
                }
            } else {
                val current = ready
                if (current?.device?.deviceName != device.deviceName ||
                    current.topology != topology
                ) {
                    ready = ReadyDevice(device, topology)
                    versionCounter.incrementAndGet()
                    changed = true
                }
            }
        }
        if (changed) stateListener?.invoke()
    }

    private fun clearReady(deviceName: String? = null) {
        var changed = false
        synchronized(this) {
            val current = ready ?: return
            if (deviceName != null && current.device.deviceName != deviceName) return
            ready = null
            versionCounter.incrementAndGet()
            changed = true
        }
        if (changed) stateListener?.invoke()
    }

    private fun deviceModel(device: UsbDevice): String? =
        device.productName?.trim()?.takeIf { it.isNotEmpty() }
            ?: device.manufacturerName?.trim()?.takeIf { it.isNotEmpty() }

    private fun isAudioDevice(device: UsbDevice): Boolean {
        for (index in 0 until device.interfaceCount) {
            if (device.getInterface(index).interfaceClass == UsbConstants.USB_CLASS_AUDIO) {
                return true
            }
        }
        return false
    }

    private fun deviceFrom(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    private inner class UsbAudioSink(
        private val connection: UsbDeviceConnection,
        handle: Long,
        private val format: Int,
        private val channels: Int,
        private val sourceRate: Int,
        private val outputRate: Int,
    ) : DirectAudioSink {
        private val lock = Any()
        private var nativeHandle = handle
        private var closed = false
        val isResampling: Boolean = sourceRate != outputRate
        private val resampler = if (sourceRate == outputRate) {
            null
        } else {
            UsbPcmResampler(sourceRate, outputRate)
        }
        private var pendingOutput: ByteArray? = null
        private var pendingOffset = 0

        override fun write(data: ByteArray, offset: Int, length: Int): Int {
            val sourceFrameBytes = pcmBytesPerFrame(format, channels)
            val frames = length / sourceFrameBytes
            val sourceBytes = frames * sourceFrameBytes
            val converted = UsbPcmConverter.toS32LE(
                data, format, channels, offset, sourceBytes
            )
            return when {
                frames == 0 -> 0
                converted == null -> -1
                else -> synchronized(lock) {
                    writeConvertedLocked(converted, sourceBytes, sourceFrameBytes)
                }
            }
        }

        private fun writeConvertedLocked(
            converted: ByteArray,
            sourceBytes: Int,
            sourceFrameBytes: Int,
        ): Int = if (closed || nativeHandle == 0L) {
            -1
        } else if (resampler == null) {
            writeDirectLocked(converted, sourceFrameBytes)
        } else {
            writeResampledLocked(converted, sourceBytes)
        }

        private fun writeDirectLocked(
            converted: ByteArray,
            sourceFrameBytes: Int,
        ): Int {
            val accepted = UsbAudioNative.write(
                nativeHandle, converted, 0, converted.size
            )
            return if (accepted < 0) -1
            else (accepted / OUTPUT_FRAME_BYTES) * sourceFrameBytes
        }

        private fun writeResampledLocked(converted: ByteArray, sourceBytes: Int): Int {
            val pending = flushPendingLocked()
            return when {
                pending < 0 -> -1
                pending == 0 -> 0
                else -> {
                    pendingOutput = resampler?.process(converted)
                    pendingOffset = 0
                    if (flushPendingLocked() < 0) -1 else sourceBytes
                }
            }
        }

        /** Returns 1 when drained, 0 when the native ring is full, or -1 on error. */
        private fun flushPendingLocked(): Int {
            val data = pendingOutput
            if (data == null) {
                pendingOffset = 0
                return 1
            }
            val remaining = data.size - pendingOffset
            val accepted = if (remaining <= 0) {
                0
            } else {
                UsbAudioNative.write(nativeHandle, data, pendingOffset, remaining)
            }
            return when {
                accepted < 0 -> -1
                pendingOffset + accepted >= data.size -> {
                    pendingOutput = null
                    pendingOffset = 0
                    1
                }
                else -> {
                    pendingOffset += accepted
                    0
                }
            }
        }

        override fun flush() {
            synchronized(lock) {
                resampler?.reset()
                pendingOutput = null
                pendingOffset = 0
                if (!closed && nativeHandle != 0L) {
                    UsbAudioNative.flush(nativeHandle)
                }
            }
        }

        override fun pendingSourceBytes(): Long = synchronized(lock) {
            if (closed || nativeHandle == 0L) return@synchronized 0L
            val nativeFrames = UsbAudioNative.pendingFrames(nativeHandle)
            val bufferedFrames = ((pendingOutput?.size ?: 0) - pendingOffset) /
                OUTPUT_FRAME_BYTES
            val outputFrames = nativeFrames + bufferedFrames
            if (outputFrames <= 0L) return@synchronized 0L
            val sourceFrames = if (sourceRate == outputRate) {
                outputFrames
            } else {
                outputFrames * sourceRate / outputRate
            }
            if (sourceFrames <= 0L) 0L else sourceFrames * pcmBytesPerFrame(format, channels)
        }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                closed = true
                pendingOutput = null
                pendingOffset = 0
                val handle = nativeHandle
                nativeHandle = 0
                if (handle != 0L) {
                    runCatching { UsbAudioNative.close(handle) }
                }
            }
            runCatching { connection.close() }
            activeSinks.remove(this)
            activeSinkCount.decrementAndGet()
            stateListener?.invoke()
        }
    }

    private companion object {
        const val TAG = "UsbAudioManager"
        const val OUTPUT_FRAME_BYTES = 8
        const val RANGE_RESPONSE_BYTES = 256
        const val RANGE_REQUEST_TYPE = 0xA1
        const val RANGE_REQUEST = 0x02
        const val RANGE_VALUE = 0x0100
        const val CONTROL_TIMEOUT_MS = 2000
    }
}
