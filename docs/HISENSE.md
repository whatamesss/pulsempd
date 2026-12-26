# PulseMPD on Hisense TVs

These notes cover the Hisense-specific behavior encountered while running
PulseMPD on a Hisense **65U67KUA** ("SmartTV 4K FFM", Android 12, build
`STT2.230310.002`, user build, no root). The TV-side changes described here are
optional ADB adjustments, not requirements for PulseMPD itself. They were
observed on 2026-12-26.

All commands use:

```sh
adb -s hisense:5555 shell ...
```

## The TV kills backgrounded apps after about 60 seconds

On this Hisense model, leaving PulseMPD (pausing its activity) starts a
firmware countdown. About 60–61 seconds later the process is killed with
`SIGKILL`, even though PulseMPD is a foreground media service with a wake lock
and active audio. This looks like a memory kill, but it is not:

- `dumpsys activity exit-info com.whatamesss.pulsempd` records `SIGNALED`,
  status `9`, importance `125`.
- Android's low-memory killer reports zero kills.
- There is no normal ActivityManager `am_kill` event.

The kill is implemented in Hisense's modified `services.jar` inside
`system_server`. When an activity pauses, a background control thread runs a
one-second countdown and calls `Process.killProcess(pid)` after roughly 60
seconds. It does not check foreground-service status, wake locks, audio focus,
or battery optimization.

The condition it checks is `persist.sys.hi_perf_mode=1`, which is the flag
behind the TV's **Turbo Mode** setting. Changing it to `0` disables this kill
path without root:

```sh
adb -s hisense:5555 shell setprop persist.sys.hi_perf_mode 0
adb -s hisense:5555 shell getprop persist.sys.hi_perf_mode
```

The property persisted across a reboot, and PulseMPD continued playing in the
background past the old 60-second kill point. To re-enable this Turbo Mode kill
behavior:

```sh
adb -s hisense:5555 shell setprop persist.sys.hi_perf_mode 1
```

This only turns off the specific background-app kill path. Other Hisense
process-management features may still kill apps.

## Turbo Mode and Device Assistant

`com.vt.tv.protector` is Hisense's privileged **Device Assistant** app
(`/system_ext/app/DeviceAssistant/DeviceAssistant.apk`). It is a toolbox rather
than a core TV component. Its features include App Manager/uninstall, Autorun
management, permission management, hardware tests, memory/storage cleaning, a
file manager, network/Wi-Fi tests, and **Turbo Mode**.

Two things happen if the app is enabled:

- At boot, its `BootReceiver` starts a short-lived foreground service with a
  "TVP" notification and applies its saved app-autorun black/white lists to
  other packages' boot receivers. This boot path does not use the network.
- Turbo Mode is controlled by this app. It sets `persist.sys.hi_perf_mode` and
  also adjusts logging, process limits, animation scales, and app enabled
  states. Since the kill flag can be set directly, the app is not needed just
  to disable the 60-second kill.

The app is currently disabled. This also means the **Settings → Turbo Mode**
submenu exits when opened, because that screen belongs to Device Assistant.

### Network/privacy findings

Static inspection found no analytics or tracking SDK (no Firebase, Adjust,
Umeng, etc.) in Device Assistant. The boot path and main launcher screen have no
network calls.

The network tools do use the network when opened. Network Speed Test contacts
Hisense's `base-auth.intsmarthub.com` and `layout-ui.intsmarthub.com` services
and sends device metadata (device ID, model, brand, locale, app version, and
feature codes) to obtain a speed-test URL. Related references include
`fast.com`, `file-dl.intsmarthub.com`, and Google's `generate_204` connectivity
check.

To keep processor/memory use and network activity minimal, leave Device
Assistant disabled. If its UI is needed temporarily:

```sh
adb -s hisense:5555 shell pm enable --user 0 com.vt.tv.protector
# use the app/settings, then:
adb -s hisense:5555 shell pm disable-user --user 0 com.vt.tv.protector
```

## Preinstalled streaming apps and app states

The factory streaming and store apps on this TV are disabled; none of these
were enabled or running when checked:

- YouTube (`com.google.android.youtube.tv`)
- Prime Video (`com.amazon.amazonvideo.livingroom`)
- Disney+ (`com.disney.disneyplus`)
- Netflix components (`com.mstar.netflixobserver`,
  `com.netflix.tokenmanager`); the Netflix app itself is not installed
- Play Store (`com.android.vending`)
- Google Mobile Services / Google Services Framework
  (`com.google.android.gms`, `com.google.android.gsf`)
- Google TV launcher, Hisense launcher, Odin browser, `storemode`,
  `tvplayer`, `mediacenter`, `tv.mopa.ginga`, `hishow`, and `b2b` packages

The remaining enabled packages are TV, audio, network, and Android system
services, such as Live TV (`com.vt.tv.tvcenter`), `com.vt.tvservice`, tuner and
input services, Dolby audio, MediaTek TV services, and system WebView/package
installer/permission controller. User-installed apps include Kodi, PulseMPD,
Neutron, mpv, MPD, the remote keyboard, and Launcher Manager.

Current package lists can be checked with:

```sh
adb -s hisense:5555 shell pm list packages -e
adb -s hisense:5555 shell pm list packages -d
adb -s hisense:5555 shell ps -A -o PID,UID,ELAPSED,NAME
```

### Why TV Settings shows "Force stop"

The TV Settings app shows its **Force stop** row based on the package manager's
`FLAG_STOPPED` flag, not on whether a process exists. An app can have no running
process and still show the button because `stopped=false` means only that the
app has been launched since its last force-stop. Pressing **Force stop** sets
`stopped=true` and hides the row until the app is launched again.

To check whether an app is really running, use `ps` or
`dumpsys activity processes`; the presence of the Force stop button by itself is
not proof of a running process.

## AirPlay

AirPlay is provided by these packages:

| Package | Purpose | Current state |
| --- | --- | --- |
| `com.mediatek.partner.airplay_sys` | AirPlay system service; persistent, starts at boot | installed, disabled (`enabled=3`) |
| `com.mediatek.AirplayAPK` | AirPlay TV input (`AirPlayTvInputService`), shared UID with daemon | installed, disabled (`enabled=3`) |
| `com.mediatek.airplaydaemon` | AirPlay daemon/boot service | installed, disabled (`enabled=3`) |
| `com.vt.tv.airplaykeycheck` | Hisense AirPlay key checking | installed, disabled (`enabled=3`) |

Disabling AirPlay removes AirPlay casting and its TV input but does not affect
HDMI, the tuner, audio, or normal TV playback. The native
`vendor.mediatek.hardware.airplay_proxy-service` is a separate vendor service
and continues to run regardless of these package states.

There is an important caveat: AirPlay packages are declared `persistent=true`.
After `pm disable-user` (or even `pm uninstall --user 0`), their already-running
processes stayed alive until reboot. Normal `am force-stop` does not kill
persistent system apps, and shell `kill` is not permitted. The packages were
restored to the installed-but-disabled state after testing.

To fully remove them for the current user, uninstall them and reboot:

```sh
adb -s hisense:5555 shell pm uninstall --user 0 com.mediatek.partner.airplay_sys
adb -s hisense:5555 shell pm uninstall --user 0 com.mediatek.AirplayAPK
adb -s hisense:5555 shell pm uninstall --user 0 com.mediatek.airplaydaemon
```

On boot, Android's persistent-app startup skips packages that are not installed
for the user, so this should prevent them from starting. This reboot case has
not yet been verified on this TV.

To restore AirPlay after an uninstall test:

```sh
adb -s hisense:5555 shell pm install-existing --user 0 com.mediatek.partner.airplay_sys
adb -s hisense:5555 shell pm install-existing --user 0 com.mediatek.AirplayAPK
adb -s hisense:5555 shell pm install-existing --user 0 com.mediatek.airplaydaemon
adb -s hisense:5555 shell pm default-state --user 0 com.mediatek.partner.airplay_sys
adb -s hisense:5555 shell pm enable --user 0 com.mediatek.AirplayAPK
adb -s hisense:5555 shell pm disable-user --user 0 com.mediatek.airplaydaemon
```

If the packages are only disabled, restore AirPlay with:

```sh
adb -s hisense:5555 shell pm default-state --user 0 com.mediatek.partner.airplay_sys
adb -s hisense:5555 shell pm enable --user 0 com.mediatek.AirplayAPK
```

## System Update

Both Hisense update packages are currently disabled:

| Package | Purpose | Current state |
| --- | --- | --- |
| `com.vt.tv.ota` | OTA **System Update** app; includes upgrade and event-upload services | installed, disabled (`enabled=3`) |
| `com.vt.tv.usbota` | USB **System Update** app | installed, disabled (`enabled=3`) |

Disabling them stops the user-facing firmware update screens and background
update/event-upload services. Normal TV use and playback are unaffected. While
disabled, firmware updates are not offered or installed through these apps.
`com.vt.remoteupgrade` is already disabled separately.

To restore System Update:

```sh
adb -s hisense:5555 shell pm default-state --user 0 com.vt.tv.ota
adb -s hisense:5555 shell pm default-state --user 0 com.vt.tv.usbota
```

## Accessibility service stuck in "Binding services"

After a reboot, PulseMPD's `RemoteKeyAccessibilityService` can appear enabled
in Settings while not actually working. The PulseMPD process may still be
running, but `dumpsys accessibility` shows:

```text
Bound services:{}
Enabled services:{{com.whatamesss.pulsempd/com.whatamesss.pulsempd.service.RemoteKeyAccessibilityService}}
Binding services:{{com.whatamesss.pulsempd/com.whatamesss.pulsempd.service.RemoteKeyAccessibilityService}}
Crashed services:{}
```

This is a Hisense boot-binding issue. A stale accessibility entry is picked up
during boot and placed in AccessibilityManagerService's
`mBindingServices` set. While the component remains in that set, the system
skips it during subsequent service updates. Stopping the PulseMPD server and
exiting the app removes the setting, but does not clear the stuck binding; a
normal relaunch can therefore remain stuck.

The recovery that worked was to force-stop PulseMPD and launch it again.
Force-stop clears the package from the accessibility binding state, and the
next launch re-arms the service cleanly:

```sh
adb -s hisense:5555 shell am force-stop com.whatamesss.pulsempd
```

This briefly interrupts playback. After relaunching, a healthy state shows
`Bound services:` containing `PulseMPD remote control` with `capabilities=8`,
and empty `Binding services` and `Crashed services`.

An alternative without force-stop is to stop the server, exit the app so the
setting is removed, and reboot before launching again. PulseMPD intentionally
does not arm the accessibility filter at boot: its boot receiver removes stale
entries, and the filter is armed only when the user launches the app or starts
the server.

Check the state with:

```sh
adb -s hisense:5555 shell dumpsys accessibility | grep -E \
  'Bound services|Enabled services|Binding services|Crashed services'
```

## Useful diagnostic commands

```sh
# Turbo Mode / background-kill flag
adb -s hisense:5555 shell getprop persist.sys.hi_perf_mode

# Process exit records and low-memory-killer stats
adb -s hisense:5555 shell dumpsys activity exit-info com.whatamesss.pulsempd
adb -s hisense:5555 shell dumpsys activity lmk

# Accessibility service state
adb -s hisense:5555 shell dumpsys accessibility | grep -E \
  'Bound services|Enabled services|Binding services|Crashed services'

# Package enabled state (default=0, enabled=1, disabled-user=3)
adb -s hisense:5555 shell dumpsys package <package> | grep -E \
  'User 0: ceDataInode|enabled='

# Running processes and processes by UID
adb -s hisense:5555 shell ps -A -o PID,UID,ELAPSED,NAME
```
