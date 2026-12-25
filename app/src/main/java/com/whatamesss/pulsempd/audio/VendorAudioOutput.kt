package com.whatamesss.pulsempd.audio

import android.os.IBinder
import android.os.Parcel
import android.util.Log

/** Android audio output selection used while direct USB owns the DAC. */
internal interface SystemAudioOutput {
    /** False on devices without the vendor audio-output service. */
    val isSupported: Boolean get() = true

    fun currentSink(): Int?
    fun isAvailable(device: Int): Boolean
    fun setSink(device: Int): Boolean
}

/** `HS_DEVICE_OUT_SPDIF` from Hisense's audio output manager. */
internal const val HS_DEVICE_OUT_SPDIF = -2147483644 // 0x80000004

/** `HS_DEVICE_OUT_USB` from Hisense's audio output manager. */
internal const val HS_DEVICE_OUT_USB = -2147483584 // 0x80000040

/**
 * Controls Hisense's runtime Android audio sink through the vendor
 * `media.audio_output` binder service (the same service TV Settings uses).
 * Other devices, including Android versions without `libbinder_ndk`, simply
 * report no service.
 */
internal class VendorAudioOutput(
    private val serviceName: String = SERVICE_NAME,
) : SystemAudioOutput {
    private val service: IBinder? by lazy { BinderServiceNative.getService(serviceName) }

    override val isSupported: Boolean
        get() = service != null

    @Suppress("TooGenericExceptionCaught")
    override fun currentSink(): Int? {
        val binder = service ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        var result: Int? = null
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            if (binder.transact(TX_GET_SINK, data, reply, 0)) {
                val status = reply.readInt()
                if (status == 0) result = reply.readInt()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read Android audio output", e)
        } finally {
            reply.recycle()
            data.recycle()
        }
        return result
    }

    @Suppress("TooGenericExceptionCaught")
    override fun isAvailable(device: Int): Boolean {
        val binder = service ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(device)
            binder.transact(TX_IS_DEVICE_AVAILABLE, data, reply, 0) && reply.readInt() != 0
        } catch (e: Exception) {
            Log.w(TAG, "Could not query Android audio output availability", e)
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun setSink(device: Int): Boolean {
        val binder = service ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeInt(device)
            binder.transact(TX_SET_SINK, data, reply, 0) && reply.readInt() == 0
        } catch (e: Exception) {
            Log.w(TAG, "Could not set Android audio output", e)
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private companion object {
        const val TAG = "VendorAudioOutput"
        const val SERVICE_NAME = "media.audio_output"
        const val DESCRIPTOR = "android.IAudioOutputManagerService"
        const val TX_SET_SINK = 2
        const val TX_GET_SINK = 3
        const val TX_IS_DEVICE_AVAILABLE = 6
    }
}
