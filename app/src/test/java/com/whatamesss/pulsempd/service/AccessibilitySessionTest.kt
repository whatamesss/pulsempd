package com.whatamesss.pulsempd.service

import android.Manifest
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import android.accessibilityservice.AccessibilityServiceInfo
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import com.whatamesss.pulsempd.R
import org.xmlpull.v1.XmlPullParser
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class AccessibilitySessionTest {

    private val app: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun resetState() {
        AccessibilitySession.resetForTests()
        app.getSharedPreferences("pulsempd_accessibility", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )
        Settings.Secure.putInt(
            app.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0
        )
        Settings.Global.putInt(
            app.contentResolver,
            Settings.Global.BOOT_COUNT,
            100
        )
        shadowOf(app as android.app.Application)
            .grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
    }

    @After
    fun clearState() {
        AccessibilitySession.resetForTests()
    }

    @Test
    fun accessibilityConfigRequestsKeyFilteringAtBind() {
        val parser = app.resources.getXml(R.xml.accessibility_service_config)
        var flags = 0
        var canFilter = false
        try {
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    flags = parser.getAttributeIntValue(ANDROID_NS, "accessibilityFlags", 0)
                    canFilter = parser.getAttributeBooleanValue(
                        ANDROID_NS,
                        "canRequestFilterKeyEvents",
                        false
                    )
                }
                event = parser.next()
            }
        } finally {
            parser.close()
        }
        val filterFlag = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        assertEquals("flags=$flags", filterFlag, flags and filterFlag)
        assertTrue(canFilter)
    }

    @Test
    fun armAddsSelfAndPreservesOtherServices() {
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.other/.TalkBack"
        )

        AccessibilitySession.arm(app)

        assertEquals(
            "com.other/.TalkBack:$SELF",
            enabledServices()
        )
        assertEquals(1, accessibilityEnabled())
        assertTrue(AccessibilitySession.isArmed(app))
    }

    @Test
    fun armDoesNotDuplicateItsComponent() {
        AccessibilitySession.arm(app)
        AccessibilitySession.arm(app)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

        assertEquals(SELF, enabledServices())
    }

    @Test
    fun armLeavesExistingEntryAloneWhileSystemBinds() {
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.other/.TalkBack:$SELF"
        )
        val observed = mutableListOf<String>()
        val observer = observeEnabledServices(observed)
        try {
            AccessibilitySession.arm(app)
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
            assertEquals(emptyList<String>(), observed)

            val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)
            AccessibilitySession.onServiceConnected(service, app)
            shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)

            assertEquals(emptyList<String>(), observed)
            verify(exactly = 1) { service.armKeyFilter() }
            assertEquals("com.other/.TalkBack:$SELF", enabledServices())
        } finally {
            app.contentResolver.unregisterContentObserver(observer)
        }
    }

    @Test
    fun armRebindsExistingEntryWhenServiceNeverConnects() {
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.other/.TalkBack:$SELF"
        )
        val observed = mutableListOf<String>()
        val observer = observeEnabledServices(observed)
        try {
            AccessibilitySession.arm(app)
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
            assertEquals(emptyList<String>(), observed)

            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        } finally {
            app.contentResolver.unregisterContentObserver(observer)
        }

        assertEquals(
            "Expected remove-then-add writes to force a fresh bind, saw $observed",
            2,
            observed.size
        )
        assertEquals("com.other/.TalkBack:$SELF", enabledServices())
    }

    @Test
    fun restoreWaitsForSystemToBindBeforeForcingRebind() {
        AccessibilitySession.arm(app)
        AccessibilitySession.resetForTests()
        val observed = mutableListOf<String>()
        val observer = observeEnabledServices(observed)
        try {
            AccessibilitySession.restore(app)
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)
            AccessibilitySession.onServiceConnected(service, app)
            shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)

            assertEquals(emptyList<String>(), observed)
            verify(exactly = 1) { service.armKeyFilter() }
        } finally {
            app.contentResolver.unregisterContentObserver(observer)
        }
    }

    @Test
    fun disarmCancelsPendingConnectionRecovery() {
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            SELF
        )

        AccessibilitySession.arm(app)
        AccessibilitySession.disarm(app)
        shadowOf(Looper.getMainLooper()).idleFor(5, TimeUnit.SECONDS)

        assertEquals("", enabledServices())
    }

    @Test
    fun serviceDestructionWhileArmedSchedulesFreshBinding() {
        AccessibilitySession.arm(app)
        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)
        AccessibilitySession.onServiceConnected(service, app)
        val observed = mutableListOf<String>()
        val observer = observeEnabledServices(observed)
        try {
            AccessibilitySession.onServiceDestroyed(service, app)
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
            assertEquals(emptyList<String>(), observed)

            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
        } finally {
            app.contentResolver.unregisterContentObserver(observer)
        }

        assertEquals(2, observed.size)
        assertEquals(SELF, enabledServices())
        assertTrue(AccessibilitySession.isArmed(app))
    }

    @Test
    fun restoreRearmsAnArmedSessionAfterProcessRestart() {
        AccessibilitySession.arm(app)
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ""
        )

        AccessibilitySession.restore(app)

        assertEquals(SELF, enabledServices())
        assertTrue(AccessibilitySession.isArmed(app))
    }

    @Test
    fun restoreLeavesAStaleSessionDisarmed() {
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            SELF
        )

        AccessibilitySession.restore(app)

        assertEquals(SELF, enabledServices())
        assertFalse(AccessibilitySession.isArmed(app))
    }

    @Test
    fun disarmRemovesOnlySelfAndKeepsOthersEnabled() {
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "com.first/.A:$SELF:com.last/.B"
        )
        Settings.Secure.putInt(
            app.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            1
        )

        AccessibilitySession.disarm(app)

        assertEquals("com.first/.A:com.last/.B", enabledServices())
        assertEquals(1, accessibilityEnabled())
        assertFalse(AccessibilitySession.isArmed(app))
    }

    @Test
    fun disarmLastServiceTurnsAccessibilityOff() {
        AccessibilitySession.arm(app)

        AccessibilitySession.disarm(app)

        assertEquals("", enabledServices())
        assertEquals(0, accessibilityEnabled())
        assertFalse(AccessibilitySession.isArmed(app))
    }

    @Test
    fun staleSessionIsNotArmedAfterReboot() {
        AccessibilitySession.arm(app)
        Settings.Global.putInt(
            app.contentResolver,
            Settings.Global.BOOT_COUNT,
            101
        )

        assertFalse(AccessibilitySession.isArmed(app))
    }

    @Test
    fun manualBindingWithoutPermissionIsAcceptedAndNotDisabled() {
        shadowOf(app as android.app.Application)
            .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)

        AccessibilitySession.onServiceConnected(service, app)

        assertTrue(AccessibilitySession.isArmed(app))
        verify(exactly = 1) { service.armKeyFilter() }
        verify(exactly = 0) { service.disarmKeyFilter() }
        verify(exactly = 0) { service.disableSelf() }
    }

    @Test
    fun manualEnableAfterBootIsAcceptedWhenNoStaleEntryExists() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 20)
        AccessibilitySession.onBoot(app)
        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)

        AccessibilitySession.onServiceConnected(service, app)

        assertTrue(AccessibilitySession.isArmed(app))
        verify(exactly = 1) { service.armKeyFilter() }
        verify(exactly = 0) { service.disableSelf() }
    }

    @Test
    fun disarmWithoutPermissionKeepsManualServiceForNextArm() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 21)
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            SELF
        )
        Settings.Secure.putInt(
            app.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            1
        )
        shadowOf(app as android.app.Application)
            .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        AccessibilitySession.onBoot(app)

        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)
        AccessibilitySession.onServiceConnected(service, app)
        assertTrue(AccessibilitySession.isArmed(app))
        verify(exactly = 1) { service.armKeyFilter() }

        AccessibilitySession.disarm(app)
        verify(exactly = 1) { service.disarmKeyFilter() }
        verify(exactly = 0) { service.disableSelf() }
        assertEquals(SELF, enabledServices())

        AccessibilitySession.arm(app)
        assertTrue(AccessibilitySession.isArmed(app))
        verify(exactly = 2) { service.armKeyFilter() }
    }

    @Test
    fun manualEnableLongAfterBootIsAcceptedWithoutBootReceiver() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 22)
        ShadowSystemClock.advanceBy(10, TimeUnit.MINUTES)
        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)

        AccessibilitySession.onServiceConnected(service, app)

        assertTrue(AccessibilitySession.isArmed(app))
        verify(exactly = 1) { service.armKeyFilter() }
        verify(exactly = 0) { service.disableSelf() }
    }

    @Test
    fun manualEnableAfterBootGraceIsAcceptedEvenWithStaleEntry() {
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, 23)
        Settings.Secure.putString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            SELF
        )
        shadowOf(app as android.app.Application)
            .denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        AccessibilitySession.onBoot(app)
        ShadowSystemClock.advanceBy(30, TimeUnit.SECONDS)
        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)

        AccessibilitySession.onServiceConnected(service, app)

        assertTrue(AccessibilitySession.isArmed(app))
        verify(exactly = 1) { service.armKeyFilter() }
        verify(exactly = 0) { service.disableSelf() }
    }

    @Test
    fun armedBindingRequestsKeyFilter() {
        AccessibilitySession.arm(app)
        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)

        AccessibilitySession.onServiceConnected(service, app)

        verify(exactly = 1) { service.armKeyFilter() }
        verify(exactly = 0) { service.disableSelf() }
    }

    @Test
    fun remoteControlActiveTracksBindingAndArmedState() {
        AccessibilitySession.arm(app)
        assertFalse(AccessibilitySession.isRemoteControlActive(app))

        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)
        AccessibilitySession.onServiceConnected(service, app)
        assertTrue(AccessibilitySession.isRemoteControlActive(app))

        AccessibilitySession.onServiceDestroyed(service, app)
        assertFalse(AccessibilitySession.isRemoteControlActive(app))

        AccessibilitySession.onServiceConnected(service, app)
        AccessibilitySession.disarm(app)
        assertFalse(AccessibilitySession.isRemoteControlActive(app))
    }

    @Test
    fun disabledRemoteControlDoesNotArmOrFilterKeys() {
        AccessibilitySession.setRemoteControlEnabled(app, false)
        val service = mockk<RemoteKeyAccessibilityService>(relaxed = true)

        AccessibilitySession.arm(app)
        AccessibilitySession.onServiceConnected(service, app)

        assertFalse(AccessibilitySession.isArmed(app))
        assertFalse(AccessibilitySession.isRemoteControlActive(app))
        assertEquals("", enabledServices())
        verify(exactly = 0) { service.armKeyFilter() }
        verify(exactly = 1) { service.disarmKeyFilter() }
    }

    private fun observeEnabledServices(observed: MutableList<String>): ContentObserver {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                observed.add(enabledServices())
            }
        }
        app.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            false,
            observer
        )
        return observer
    }

    private fun enabledServices(): String =
        Settings.Secure.getString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()

    private fun accessibilityEnabled(): Int =
        Settings.Secure.getInt(
            app.contentResolver,
            Settings.Secure.ACCESSIBILITY_ENABLED,
            0
        )

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        const val SELF =
            "com.whatamesss.pulsempd/com.whatamesss.pulsempd.service.RemoteKeyAccessibilityService"
    }
}
