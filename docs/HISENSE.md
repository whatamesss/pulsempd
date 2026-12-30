# PulseMPD on Hisense TVs

Notes from a Hisense **65U67KUA** ("SmartTV 4K FFM", Android 12, no root), tested
December 2026. These are optional TV-side ADB changes, not PulseMPD
requirements. Commands use `adb -s hisense:5555 shell ...`.

## Background kill after 60 seconds

This TV kills a backgrounded app about 60–61 seconds after its activity pauses,
even while it is a foreground media service with a wake lock and active audio.
It is not Android's low-memory killer (`exit-info` shows `SIGNALED`/status `9`;
`dumpsys activity lmk` reports zero kills).

The cause is Hisense's modified `services.jar` in `system_server`: a background
control thread counts down 60 seconds from the activity pause and calls
`Process.killProcess(pid)` when `persist.sys.hi_perf_mode=1`. That property is
the flag behind **Turbo Mode**; the kill ignores foreground-service state, wake
locks, audio focus, and battery optimization.

Disable this kill path without root:

```sh
adb -s hisense:5555 shell setprop persist.sys.hi_perf_mode 0
adb -s hisense:5555 shell getprop persist.sys.hi_perf_mode
```

The value persisted across reboot, and PulseMPD stayed alive past the old
60-second point. Set it to `1` to re-enable this kill path. Other vendor kill
paths may still exist.

## Turbo Mode and Device Assistant

`com.vt.tv.protector` is Hisense's **Device Assistant**
(`/system_ext/app/DeviceAssistant/DeviceAssistant.apk`): optional tools (app
manager, autorun, permissions, hardware tests, cleaners, network tests) plus
the **Turbo Mode** UI. Turbo Mode sets `persist.sys.hi_perf_mode` and logging,
process limits, animation scales, and app enabled states. Since the property
can be set directly, the app is not needed to stop the 60-second kill.

The app is currently disabled, so **Settings → Turbo Mode** exits because that
screen belongs to it. Its boot service applies saved autorun lists; no network
calls were found there or in the main UI. No analytics SDK was found. Network
Speed Test contacts Hisense (`base-auth.intsmarthub.com`,
`layout-ui.intsmarthub.com`) with device metadata; related references include
`fast.com` and Google's `generate_204`. Keep it disabled for minimal overhead
and network activity. If needed:

```sh
adb -s hisense:5555 shell pm enable --user 0 com.vt.tv.protector
adb -s hisense:5555 shell pm disable-user --user 0 com.vt.tv.protector
```

## Streaming bloatware and app states

YouTube, Prime Video, Disney+, Play Store, Google Mobile Services, Netflix
components, stock launchers/browser, and other Hisense preloads are disabled;
none were enabled or running. Enabled packages are core TV, audio, network, and
Android system services, plus user apps such as Kodi, PulseMPD, Neutron, mpv,
MPD, the remote keyboard, and Launcher Manager.

TV Settings' **Force stop** button does not mean an app is running: it is shown
while the package's `stopped`/`FLAG_STOPPED` state is clear, which remains true
after launch even when no process exists. The row hides only after a force-stop.
Use `ps` or `dumpsys activity processes` to check.

## AirPlay and System Update

AirPlay (`com.mediatek.partner.airplay_sys`, `com.mediatek.AirplayAPK`,
`com.mediatek.airplaydaemon`; `com.vt.tv.airplaykeycheck` was already disabled)
and System Update (`com.vt.tv.ota`, `com.vt.tv.usbota`) are currently disabled.
This does not affect HDMI, tuner, audio, or normal TV playback.

AirPlay packages are `persistent=true`, so their running processes survive
`pm disable-user` and even `pm uninstall --user 0` until reboot; normal
force-stop does not kill them. Uninstall for user 0 plus reboot should stop
them, but that reboot case is unverified. The separate native AirPlay proxy
service remains. Packages were left installed-but-disabled.

Restore their original enabled states:

```sh
adb -s hisense:5555 shell pm default-state --user 0 com.mediatek.partner.airplay_sys
adb -s hisense:5555 shell pm enable --user 0 com.mediatek.AirplayAPK
adb -s hisense:5555 shell pm default-state --user 0 com.vt.tv.ota
adb -s hisense:5555 shell pm default-state --user 0 com.vt.tv.usbota
```

## Bluetooth settings page

Hisense's TV Settings does not expose an activity for the standard
`android.settings.BLUETOOTH_SETTINGS` intent (`cmd package resolve-activity`
returns no activity). PulseMPD's header **BT** indicator is therefore
informational only: it is dim when Bluetooth is off, bright when ready, and
green when connected to a Bluetooth speaker or headset, with no click action.
The TV exposes accessory pairing under **Remotes & Accessories** / the
`com.google.android.intent.action.CONNECT_INPUT` screen instead.

## Accessibility does not bind after reboot

PulseMPD's remote-key accessibility service can appear enabled in Settings but
be stuck in `Binding services` (with `Bound services` and `Crashed services`
empty). A stale boot entry remains in AccessibilityManagerService's
`mBindingServices`; toggling the setting, or stopping the service and exiting
the app, does not clear it.

Force-stop PulseMPD and launch it again:

```sh
adb -s hisense:5555 shell am force-stop com.whatamesss.pulsempd
```

This briefly interrupts playback, then relaunching restores a clean binding.
Alternatively stop the service, exit the app so the setting is removed, and
reboot before launching. PulseMPD intentionally never arms the accessibility
filter at boot.
