package com.whatamesss.pulsempd.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import java.lang.ref.WeakReference

private const val PREFS_NAME = "pulsempd_accessibility"
private const val KEY_ARMED = "armed"
private const val KEY_BOOT_COUNT = "boot_count"
private const val KEY_UPDATE_TIME = "update_time"
private const val KEY_BOOT_OBSERVED = "boot_observed"
private const val KEY_BOOT_OBSERVED_AT = "boot_observed_at"
private const val KEY_STALE_AT_BOOT = "stale_at_boot"
private const val KEY_AUTO_DISABLED_BOOT = "auto_disabled_boot"
private const val KEY_REMOTE_CONTROL_ENABLED = "remote_control_enabled"

/**
 * The system binds enabled accessibility services during boot. A bind this
 * soon after boot (or before the boot/update receiver has run) is the stale
 * entry, not a manual enable from the TV settings.
 */
private const val BOOT_BIND_WINDOW_MS = 120_000L

/**
 * After the boot/update receiver ran with an entry it could not remove, a
 * bind within this short grace period is still the system catching up. A
 * later bind is the user enabling the service from settings.
 */
private const val BOOT_BIND_GRACE_MS = 10_000L

/**
 * Long enough for the accessibility manager to observe the removal before the
 * service is re-added. Two immediate writes are coalesced into the original
 * value, so the system never sees a change and keeps a dead binding.
 */
private const val REBIND_DELAY_MS = 300L

/**
 * Give the system time to bind an already-enabled service after a process
 * restart before rewriting the setting. Removing and re-adding the component
 * while a bind is still in flight can leave some TV firmwares stuck with a
 * dead accessibility binding.
 */
private const val CONNECTION_CHECK_DELAY_MS = 3_000L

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
@Suppress("TooManyFunctions")
internal object AccessibilitySession {

    @Volatile
    private var connected = WeakReference<RemoteKeyAccessibilityService>(null)

    @Volatile
    private var recoveryCheck: Runnable? = null

    @Volatile
    private var statusListener: (() -> Unit)? = null

    fun arm(context: Context) {
        val app = context.applicationContext
        if (!isRemoteControlEnabled(app)) return
        AccessibilityState.saveState(
            app,
            armed = true,
            bootCount = AccessibilityState.currentBootCount(app),
        )
        val service = connected.get()
        service?.armKeyFilter()
        AccessibilitySettings.addSelf(app)
        if (service != null) cancelConnectionRecovery() else scheduleConnectionRecovery(app)
        notifyStatusChanged()
    }

    /**
     * Restores the key filter after the process is recreated while the session
     * is still armed (for example after the system kills the process). At boot
     * the boot receiver clears the session first, so this never arms at boot.
     * An entry the system already knows about is left alone while it binds.
     */
    fun restore(context: Context) {
        val app = context.applicationContext
        if (!isRemoteControlEnabled(app) || !isArmed(app)) return
        val service = connected.get()
        service?.armKeyFilter()
        AccessibilitySettings.addSelf(app)
        if (service != null) cancelConnectionRecovery() else scheduleConnectionRecovery(app)
    }

    fun disarm(context: Context) {
        val app = context.applicationContext
        cancelConnectionRecovery()
        AccessibilityState.saveState(app, armed = false, bootCount = null)
        connected.get()?.disarmKeyFilter()
        if (!AccessibilitySettings.removeSelf(app) &&
            AccessibilitySettings.canWriteSecureSettings(app)
        ) {
            // With the grant, disableSelf is a fallback when the setting write
            // fails. Without it the service was enabled manually: leave it
            // listed so the next launch or server start can arm it again.
            connected.get()?.disableSelf()
        }
        notifyStatusChanged()
    }

    private fun scheduleConnectionRecovery(context: Context) {
        val app = context.applicationContext
        cancelConnectionRecovery()
        val check = Runnable {
            recoveryCheck = null
            if (!isArmed(app) || connected.get() != null) return@Runnable
            AccessibilitySettings.addSelf(app, forceRebind = true)
        }
        recoveryCheck = check
        Handler(Looper.getMainLooper()).postDelayed(check, CONNECTION_CHECK_DELAY_MS)
    }

    private fun cancelConnectionRecovery() {
        recoveryCheck?.let { Handler(Looper.getMainLooper()).removeCallbacks(it) }
        recoveryCheck = null
    }

    /**
     * Called at boot and after an app update. A stale enabled entry from an
     * unclean shutdown is removed so the service never starts filtering keys
     * by itself. The boot marker lets a later explicit enable from the TV's
     * accessibility settings stick instead of being mistaken for that stale
     * entry and immediately disabled again.
     */
    fun onBoot(context: Context) {
        val app = context.applicationContext
        val boot = AccessibilityState.currentBootCount(app)
        val observedAt = SystemClock.elapsedRealtime()
        disarm(app)
        // Check after the cleanup attempt: with WRITE_SECURE_SETTINGS the
        // stale entry is already gone and a later connection is a manual
        // enable. Without it, the entry survives and the first connection is
        // still treated as stale.
        val stale = AccessibilitySettings.isSelfEnabled(app)
        AccessibilityState.recordBoot(app, boot, observedAt, stale)
    }

    fun isRemoteControlEnabled(context: Context): Boolean =
        AccessibilityState.prefs(context.applicationContext)
            .getBoolean(KEY_REMOTE_CONTROL_ENABLED, true)

    @SuppressLint("ApplySharedPref")
    fun setRemoteControlEnabled(context: Context, enabled: Boolean) {
        AccessibilityState.prefs(context.applicationContext)
            .edit()
            .putBoolean(KEY_REMOTE_CONTROL_ENABLED, enabled)
            .commit()
    }

    fun isServiceEnabled(context: Context): Boolean =
        AccessibilitySettings.isSelfEnabled(context.applicationContext)

    fun isRemoteControlConnected(context: Context): Boolean =
        isRemoteControlEnabled(context) &&
            isArmed(context) &&
            connected.get() != null

    fun canWriteSecureSettings(context: Context): Boolean =
        AccessibilitySettings.canWriteSecureSettings(context.applicationContext)

    fun setStatusListener(listener: (() -> Unit)?) {
        statusListener = listener
    }

    private fun notifyStatusChanged() {
        statusListener?.invoke()
    }

    fun isArmed(context: Context): Boolean {
        val app = context.applicationContext
        val prefs = AccessibilityState.prefs(app)
        return prefs.getBoolean(KEY_ARMED, false) &&
            prefs.getInt(KEY_BOOT_COUNT, Int.MIN_VALUE) ==
            AccessibilityState.currentBootCount(app) &&
            prefs.getLong(KEY_UPDATE_TIME, -1L) ==
            AccessibilityState.currentUpdateTime(app)
    }

    fun onServiceConnected(
        service: RemoteKeyAccessibilityService,
        context: Context = service.applicationContext,
    ) {
        connected = WeakReference(service)
        cancelConnectionRecovery()
        val app = context.applicationContext
        when {
            !isRemoteControlEnabled(app) -> service.disarmKeyFilter()
            isArmed(context) -> service.armKeyFilter()
            else -> bindUnarmedService(service, app)
        }
        notifyStatusChanged()
    }

    private fun bindUnarmedService(
        service: RemoteKeyAccessibilityService,
        app: Context,
    ) {
        val boot = AccessibilityState.currentBootCount(app)
        val state = AccessibilityState.prefs(app)
        val autoDisabled = state.contains(KEY_AUTO_DISABLED_BOOT) &&
            state.getInt(KEY_AUTO_DISABLED_BOOT, Int.MIN_VALUE) == boot
        if (AccessibilitySettings.canWriteSecureSettings(app) &&
            !autoDisabled && AccessibilityState.isBootBinding(app, boot)
        ) {
            // The system bound the service from an enabled entry that survived
            // an unclean shutdown, app update, or before the receiver could
            // inspect it. Disable it once; a second connection in the same boot
            // is the user explicitly turning it back on, which must be allowed.
            // Without the grant the entry was enabled by hand, so keep it.
            AccessibilityState.markAutoDisabled(app, boot)
            disarm(app)
        } else {
            // The user enabled the service from Settings after boot/update (or
            // retried after the stale binding was disabled). Treat that as the
            // armed session so the toggle does not immediately snap back off.
            AccessibilityState.saveState(app, armed = true, bootCount = boot)
            service.armKeyFilter()
        }
    }

    fun onServiceDestroyed(
        service: RemoteKeyAccessibilityService,
        context: Context = service.applicationContext,
    ) {
        if (connected.get() === service) {
            connected.clear()
            if (isArmed(context)) scheduleConnectionRecovery(context)
            notifyStatusChanged()
        }
    }

    internal fun resetForTests() {
        cancelConnectionRecovery()
        connected.clear()
        statusListener = null
    }
}

private object AccessibilityState {
    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun currentBootCount(context: Context): Int =
        runCatching {
            Settings.Global.getInt(
                context.contentResolver,
                Settings.Global.BOOT_COUNT,
                Int.MIN_VALUE
            )
        }.getOrDefault(Int.MIN_VALUE)

    fun currentUpdateTime(context: Context): Long =
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(Long.MIN_VALUE)

    @SuppressLint("ApplySharedPref")
    fun saveState(context: Context, armed: Boolean, bootCount: Int?) {
        val editor = prefs(context).edit()
            .putBoolean(KEY_ARMED, armed)
        if (bootCount == null) {
            editor.remove(KEY_BOOT_COUNT)
        } else {
            editor.putInt(KEY_BOOT_COUNT, bootCount)
            editor.putLong(KEY_UPDATE_TIME, currentUpdateTime(context))
        }
        editor.commit()
    }

    @SuppressLint("ApplySharedPref")
    fun recordBoot(context: Context, boot: Int, observedAt: Long, stale: Boolean) {
        prefs(context).edit()
            .putInt(KEY_BOOT_OBSERVED, boot)
            .putLong(KEY_BOOT_OBSERVED_AT, observedAt)
            .putBoolean(KEY_STALE_AT_BOOT, stale)
            .putLong(KEY_UPDATE_TIME, currentUpdateTime(context))
            .commit()
    }

    @SuppressLint("ApplySharedPref")
    fun markAutoDisabled(context: Context, boot: Int) {
        prefs(context).edit()
            .putInt(KEY_AUTO_DISABLED_BOOT, boot)
            .commit()
    }

    fun isBootBinding(context: Context, boot: Int): Boolean {
        val state = prefs(context)
        val elapsed = SystemClock.elapsedRealtime()
        val observed = state.contains(KEY_BOOT_OBSERVED) &&
            state.getInt(KEY_BOOT_OBSERVED, Int.MIN_VALUE) == boot
        val stale = state.getBoolean(KEY_STALE_AT_BOOT, false)
        val observedAt = state.getLong(KEY_BOOT_OBSERVED_AT, -1L)
        val withinGrace = observedAt >= 0 &&
            elapsed - observedAt in 0..BOOT_BIND_GRACE_MS
        val updatePending =
            state.getLong(KEY_UPDATE_TIME, Long.MIN_VALUE) != currentUpdateTime(context)
        val updateAge = System.currentTimeMillis() - currentUpdateTime(context)
        val updateBinding = updatePending && updateAge in 0..BOOT_BIND_WINDOW_MS
        return updateBinding || if (observed) {
            stale && withinGrace
        } else {
            elapsed < BOOT_BIND_WINDOW_MS
        }
    }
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

    /** Whether this service is still listed as an enabled accessibility service. */
    fun isSelfEnabled(context: Context): Boolean = runCatching {
        entriesOf(
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        ).any { isSelf(context, it) }
    }.getOrDefault(true)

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

    fun canWriteSecureSettings(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED
}
