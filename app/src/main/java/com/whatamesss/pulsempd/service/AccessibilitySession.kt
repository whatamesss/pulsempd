package com.whatamesss.pulsempd.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

private const val PREFS_NAME = "pulsempd_accessibility"
private const val KEY_ARMED = "armed"
private const val KEY_BOOT_COUNT = "boot_count"

/**
 * Long enough for the accessibility manager to observe the removal before the
 * service is re-added. Two immediate writes are coalesced into the original
 * value, so the system never sees a change and keeps a dead binding.
 */
private const val REBIND_DELAY_MS = 300L

/**
 * Owns the optional accessibility key filter for the current app session.
 *
 * Launching the app or starting the server arms the service by adding its own
 * component to `enabled_accessibility_services`; other enabled services are
 * preserved. The filter is never armed at boot: the session remembers the boot
 * count, and a stale entry left by an unclean shutdown is removed instead of
 * bound. Backing out with the server stopped, removing the task, and shutdown
 * all disarm the service so the app can exit and the remote returns to other
 * apps.
 */
internal object AccessibilitySession {

    @Volatile
    private var connected = WeakReference<RemoteKeyAccessibilityService>(null)

    fun arm(context: Context) {
        val app = context.applicationContext
        saveState(app, armed = true, bootCount = currentBootCount(app))
        val service = connected.get()
        service?.armKeyFilter()
        AccessibilitySettings.addSelf(app, forceRebind = service == null)
    }

    /**
     * Restores the key filter after the process is recreated while the session
     * is still armed (for example after the system kills the process). At boot
     * the boot receiver clears the session first, so this never arms at boot.
     */
    fun restore(context: Context) {
        val app = context.applicationContext
        if (!isArmed(app)) return
        val service = connected.get()
        service?.armKeyFilter()
        AccessibilitySettings.addSelf(app, forceRebind = service == null)
    }

    fun disarm(context: Context) {
        val app = context.applicationContext
        saveState(app, armed = false, bootCount = null)
        connected.get()?.disarmKeyFilter()
        if (!AccessibilitySettings.removeSelf(app)) {
            // Without WRITE_SECURE_SETTINGS the service can still remove its
            // own component from the system's enabled list.
            connected.get()?.disableSelf()
        }
    }

    fun isArmed(context: Context): Boolean {
        val app = context.applicationContext
        val prefs = prefs(app)
        return prefs.getBoolean(KEY_ARMED, false) &&
            prefs.getInt(KEY_BOOT_COUNT, Int.MIN_VALUE) == currentBootCount(app)
    }

    fun onServiceConnected(
        service: RemoteKeyAccessibilityService,
        context: Context = service.applicationContext,
    ) {
        connected = WeakReference(service)
        if (isArmed(context)) {
            service.armKeyFilter()
        } else {
            // The enabled setting survived an unclean shutdown or was toggled
            // manually before the app launched: never filter keys from boot.
            disarm(context)
        }
    }

    fun onServiceDestroyed(service: RemoteKeyAccessibilityService) {
        if (connected.get() === service) connected.clear()
    }

    internal fun resetForTests() {
        connected.clear()
    }

    @SuppressLint("ApplySharedPref")
    private fun saveState(context: Context, armed: Boolean, bootCount: Int?) {
        val editor = prefs(context).edit()
            .putBoolean(KEY_ARMED, armed)
        if (bootCount == null) {
            editor.remove(KEY_BOOT_COUNT)
        } else {
            editor.putInt(KEY_BOOT_COUNT, bootCount)
        }
        editor.commit()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun currentBootCount(context: Context): Int =
        runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.BOOT_COUNT,
                Int.MIN_VALUE
            )
        }.getOrDefault(Int.MIN_VALUE)
}

private object AccessibilitySettings {
    private const val TAG = "AccessibilitySession"
    private const val COMPONENT_SEPARATOR = ":"

    fun addSelf(context: Context, forceRebind: Boolean = false) {
        if (!canWriteSecureSettings(context)) return
        val resolver = context.contentResolver
        runCatching {
            val entries = entriesOf(
                Settings.Secure.getString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            )
            if (Settings.Secure.getInt(
                    resolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    0
                ) != 1
            ) {
                Settings.Secure.putInt(
                    resolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    1
                )
            }
            val hasSelf = entries.any { isSelf(context, it) }
            val withoutSelf = entries.filterNot { isSelf(context, it) }
            if (hasSelf && forceRebind) {
                // A previous process can leave the system's binding dead while
                // the setting still lists the service. Remove self, let the
                // accessibility manager observe that change, then add self
                // again so the system binds a fresh connection.
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    withoutSelf.joinToString(COMPONENT_SEPARATOR)
                )
                Handler(Looper.getMainLooper()).postDelayed({
                    if (AccessibilitySession.isArmed(context)) {
                        addSelf(context)
                    }
                }, REBIND_DELAY_MS)
            } else if (!hasSelf) {
                val updated = withoutSelf + targetComponent(context).flattenToString()
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    updated.joinToString(COMPONENT_SEPARATOR)
                )
            }
            Unit
        }.onFailure {
            Log.w(TAG, "Could not enable the accessibility key filter", it)
        }
    }

    fun removeSelf(context: Context): Boolean {
        if (!canWriteSecureSettings(context)) return false
        val resolver = context.contentResolver
        return runCatching {
            val entries = entriesOf(
                Settings.Secure.getString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            )
            val kept = entries.filterNot { isSelf(context, it) }
            if (kept.size != entries.size) {
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    kept.joinToString(COMPONENT_SEPARATOR)
                )
                if (kept.isEmpty()) {
                    Settings.Secure.putInt(
                        resolver,
                        Settings.Secure.ACCESSIBILITY_ENABLED,
                        0
                    )
                }
            }
            true
        }.getOrElse {
            Log.w(TAG, "Could not release the accessibility key filter", it)
            false
        }
    }

    private fun entriesOf(setting: String?): List<String> =
        setting.orEmpty()
            .split(COMPONENT_SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    private fun isSelf(context: Context, entry: String): Boolean {
        val component = ComponentName.unflattenFromString(entry) ?: return false
        return component.packageName == context.packageName &&
            component.className == RemoteKeyAccessibilityService::class.java.name
    }

    private fun targetComponent(context: Context): ComponentName =
        ComponentName(context, RemoteKeyAccessibilityService::class.java)

    private fun canWriteSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
}
