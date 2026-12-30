package com.whatamesss.pulsempd.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.EditText
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.whatamesss.pulsempd.R
import com.whatamesss.pulsempd.service.ServerState

private const val TAG = "UiHelpers"

internal fun requiredPermissions(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

internal fun hasRequiredPermissions(context: Context): Boolean =
    requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

internal fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

/**
 * Ask the system to exempt this app from battery optimization. Falls back to
 * the general battery optimization settings screen if the direct request is
 * unavailable. Returns false when neither screen could be opened.
 */
internal fun requestIgnoreBatteryOptimizations(activity: Activity): Boolean {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${activity.packageName}"))
    return runCatching { activity.startActivity(direct) }
        .recoverCatching { error ->
            Log.w(TAG, "Direct battery exemption request unavailable", error)
            activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
        .isSuccess
}

/**
 * Back leaves a running server in the background, but exits and removes the
 * task when the server is stopped so the app does not linger in the recents.
 */
internal fun installBackBehavior(
    activity: AppCompatActivity,
    serverActive: () -> Boolean,
) {
    activity.onBackPressedDispatcher.addCallback(
        activity,
        object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (serverActive()) {
                    activity.moveTaskToBack(true)
                } else {
                    activity.finishAndRemoveTask()
                }
            }
        },
    )
}

internal fun ServerState.isServerActive(): Boolean =
    this is ServerState.Starting ||
        this is ServerState.Running ||
        this is ServerState.ClientConnected ||
        this is ServerState.Streaming

// Readable across the room: neutral when stopped or listening with no
// client, primary while starting, green for a healthy connection/stream,
// amber when MPD stops, red on error.
internal fun statusColor(context: Context, state: ServerState): Int = when (state) {
    is ServerState.Idle,
    is ServerState.Running -> context.getColor(R.color.text_primary)
    is ServerState.Starting -> context.getColor(R.color.colorPrimary)
    is ServerState.ClientConnected,
    is ServerState.Streaming -> context.getColor(R.color.status_ok)
    is ServerState.StreamStopped -> context.getColor(R.color.source_error)
    is ServerState.Error -> context.getColor(R.color.colorError)
}

internal fun titleColor(context: Context, state: ServerState): Int =
    if (state.isServerActive()) {
        context.getColor(R.color.status_ok)
    } else {
        context.getColor(R.color.text_primary)
    }

internal const val DIMMED_ALPHA = 0.32f

internal fun setControlState(view: View, enabled: Boolean) {
    view.isEnabled = enabled
    view.isFocusable = enabled
    // Changing isFocusable clears touch-mode focus on an EditText, so the
    // soft keyboard would never open again after a server run. Restore it
    // explicitly when the field becomes editable again.
    if (view is EditText) view.isFocusableInTouchMode = enabled
    view.alpha = if (enabled) 1f else DIMMED_ALPHA
}
