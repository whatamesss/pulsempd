# PulseMPD for Android

> **This is a fork** of
> [ModdingFox/pulseaudio-android](https://github.com/ModdingFox/pulseaudio-android),
> maintained at
> [whatamesss/pulsempd](https://github.com/whatamesss/pulsempd).
>
> What this fork changes:
>
> - **Buffered audio playback (main improvement)** — a bounded PCM queue
>   (adjustable from 0–3000 ms, 2000 ms by default) decouples socket reads from
>   `AudioTrack` writes, so slow audio writes no longer stall the network
>   receive path.
> - **Playback only** — microphone capture and the `RECORD_AUDIO` permission
>   are gone; record/source protocol commands are rejected.
> - **One client at a time** — extra PulseAudio connections are refused so two
>   devices cannot fight over playback.
> - **MPD output control** — starting/stopping the server enables/disables a
>   configured MPD output, and the main screen shows what MPD is playing while
>   the server runs.
> - **Remote and touch controls** — the TV remote's transport buttons and the
>   on-screen Play/Stop/Prev/Next buttons control MPD even when the server is
>   stopped; remote control is released when the app exits with the server off.
> - **Release-only builds** — the debug variant is disabled, releases are
>   signed with a local keystore, and versioned APKs are published under
>   [Releases](https://github.com/whatamesss/pulsempd/releases).
>
> - **Renamed** — the app is now **PulseMPD** (`com.whatamesss.pulsempd`),
>   published separately from the upstream `us.foxtek.pulseserver` app. The
>   upstream copyright and MIT licence are unchanged.
>
> The [original upstream README](#original-upstream-readme) is preserved
> verbatim at the bottom. Some of it (microphone capture, debug builds,
> multiple clients) no longer describes this fork.

An Android app that runs a PulseAudio native protocol server on your phone or tablet. Linux machines can connect over the local network and use the Android device as a remote speaker — no root, no native libraries, no PulseAudio installed on Android.

## Screenshot

<img src="docs/screenshots/pulsempd.png" width="720" alt="The main screen on Android TV: PULSEAUDIO STATUS showing Client: mpd 16:44.1k and LOCAL ADDRESS, NOW PLAYING line, MPD Control Play/Stop, Prev/Next, port, MPD server and output fields, audio buffer field, Dark switch, Start at boot checkbox, and the Stop button">

## How it works

PulseMPD implements the PulseAudio native binary wire protocol (tagstruct framing, protocol version 16) entirely in Kotlin. It opens a TCP socket and accepts connections from a Linux PulseAudio daemon using the standard `module-tunnel-sink` module.

- **Playback** — received PCM audio is written to `AudioTrack` (Android speaker)
- **Buffered receive path** — incoming PCM goes through a bounded queue instead of being written to `AudioTrack` from the socket read loop
- **Volume/mute** — PA volume and mute commands update the Android stream in real time
- **Single client** — only one PulseAudio connection is accepted at a time; extra connections are refused so two devices cannot fight over playback
- **Playback only** — record/source commands are rejected; no microphone permission is needed

### Audio buffering

The main fork improvement is the playback path. Incoming PCM used to be written
to `AudioTrack` directly from the socket read loop, so a slow or blocking write
could stall network reads and cause the PulseAudio client to back up.

Now the socket loop only enqueues PCM into a bounded queue. A dedicated writer
coroutine drains it into `AudioTrack`, so network reception stays responsive
even when the speaker path is busy or paused.

The **Audio buffer (ms)** field sets the queue size from 0 ms to 3000 ms
(default 2000 ms). It sits with the other configuration lines, with **Dark** and
**Start at boot** on the line below. The saved value is restored on launch and
is also advertised to the PulseAudio client as the stream `tlength`, so the
client does not send a larger burst than the queue can hold. All settings,
including the buffer, are editable while the server is stopped and lock while
it runs. Raise the buffer if playback hiccups; lower it to reduce latency.
The setting is applied to new playback streams, so stop and restart the server
after changing it. If the queue still fills, the oldest audio is dropped rather than delaying
playback. Pause/cork, flush, and drain are handled explicitly, and shutdown
waits for the writer without releasing `AudioTrack` underneath a native write.

The **Dark** switch uses a black background with grey text and controls, which
is easier to read on a TV. It is on by default for new installs, and the choice
is remembered.

### Background operation

The server runs in a foreground service with an ongoing notification, so it
keeps listening when the app is not on screen. While it is running it holds a
partial wake lock, which keeps the CPU awake with the display off. It does not
turn on or hold Wi-Fi. If Android kills the process anyway, the sticky service
restarts and resumes listening on the saved port.

Pressing Back while the server runs leaves the task in the background so
playback continues. When the server is stopped, Back exits the app and removes
its task instead of leaving it running in the background.

Android TV adds its own energy saver and app killer on top of Android's battery
optimisation. On Google TV, open **Settings → Apps → Special app access →
Energy optimization** (wording varies by vendor), choose PulseMPD, and allow it
to run unrestricted. Also disable the TV's auto power-off if the server must
keep running with the display off. An app cannot override a vendor force-stop.

If MPD is configured, its output is enabled only after the server socket is
listening, and the app keeps retrying for up to five minutes because the
network and the MPD host are often not reachable yet right after a boot. The
output is disabled again whenever the server stops listening — pressing
**Stop**, a server error, the service being destroyed, or the device shutting
down — so MPD never keeps writing into a tunnel that is gone. A later start
re-enables it.

A process that is killed before it can clean up is covered as well: the app
records that it enabled the output, and the next service start disables it
again before listening. That also happens automatically after an app update,
which resumes the server if it was running before the update. When **Start at
boot** is off, the boot receiver still sends the disable command for a stale
output without starting the server.

A force-stop from Android settings is the one case nothing can catch: the
process is killed without callbacks and its broadcasts stay blocked until the
app is opened again. The stale-output marker then clears on that next launch.


The **Start at boot** checkbox starts the server automatically after a reboot.
Some TV firmware blocks auto-start for sideloaded apps; if the server does not
come back after a reboot, enable PulseMPD in the TV's auto-start or startup
manager as well. A full reboot is required — TVs that use a fast-boot/standby
mode may not send the boot broadcast.

## Setup

### Android

1. Install the app
2. Grant the **Notification** permission when prompted (Android 13+)
3. Set the port if needed (default: `4713`)
4. Select **Start Server** — it is focused at launch, so a TV remote can start
   it with OK
5. Note the address under **LOCAL ADDRESS** — it shows even before the server
   starts: the host-only name when forward DNS resolves it, otherwise the IP
   address

### Linux

Add to `/etc/pulse/default.pa`, replacing `<ip>` and `<port>` with the values shown in the app:

```
load-module module-tunnel-sink server=tcp:<ip>:<port>
```

Then restart PulseAudio:

```bash
pulseaudio --kill && pulseaudio --start
```

Or connect for a single command without modifying the config:

```bash
PULSE_SERVER=tcp:<ip>:<port> paplay /path/to/file.wav
```

### MPD

If MPD feeds this server through a named output, set **MPD server** (`host` or
`host:port`, default port 6600) and **MPD output** in the app. The output is
enabled when the server starts and disabled when it stops, so MPD does not keep
writing into a tunnel that is gone.

On first launch both fields are filled in for you. **MPD server** defaults to
`mpd`; if that plain name does not resolve, the app also tries
`mpd.home.arpa`. **MPD output** defaults to just the host part of this device's
reverse-DNS name — for example `pixel` when reverse DNS returns
`pixel.home.arpa` — falling back to the device name. Saved values are kept on
upgrade, and the defaults are offered only once — after that, clearing either
field turns that part of MPD integration off.

While the server is listening, a **now playing** line under the status card
shows the current track (title, artist, and elapsed/total time when MPD reports
a length) and whether it is playing, paused, or stopped. It is read from MPD's `status` and `currentsong`
commands every few seconds; the line is hidden when MPD is not configured, and
the app never contacts MPD while the server is stopped. An artist already named
in the title is not repeated, stream titles are cut at `#` (many radios append
encoder noise there), HTML-ish formatting tags such as `<b>`/`</i>` are
stripped, and internet streams get their station appended at the
end — MPD's `Name`, or the station id in the stream URL's `#` fragment when
the entry has no name, or the stream host as a last resort. Long lines run off
the edge instead of being ellipsized.

The output name must match MPD's config. The app's default is just the host
part of this device's reverse-DNS name, so the example below uses `android`:

```
audio_output {
    type       "pulse"
    name       "android"
    server     "android.home.arpa:4713"
    always_on  "no"
    mixer_type "none"
}
```

#### Dead-endpoint monitor

[`scripts/pinger.sh`](scripts/pinger.sh) is an optional host-side companion
script for MPD servers that feed PulseMPD (or another PulseAudio tunnel) over
the network. Every 60 seconds it reads `mpc -h "$MPD_HOST" outputs`; for each
enabled output whose name is a hostname (the default PulseMPD output name), it
pings twice and runs `mpc -h "$MPD_HOST" disable <name>` if both pings fail. Set
`MPD_HOST` to the MPD server name or address; if it is unset the script warns
and tries `mpd`. A lock file at `/var/lib/mpd/.mpd/mpc-monitor.lock` prevents
duplicate instances, and `-v` enables timestamped logging for manual runs:

```bash
MPD_HOST=mpd ./scripts/pinger.sh -v
```

It can be launched by an init service or scheduled to start at boot; the
process stays in the foreground and stops cleanly on `TERM`/`INT`.

### Remote control

The TV remote's transport buttons control MPD whether or not the PulseAudio
server is running:

| Remote button | MPD command |
| --- | --- |
| Play / Play-pause | toggles between `play` and `stop` |
| Pause | `pause 1` |
| Stop | `stop` |
| Fast-forward / Next / Channel + | `next` |
| Rewind / Previous / Channel − | `previous` |

Remotes report these buttons under different keycodes, so several aliases are
accepted: skip, step, fast-forward/rewind, and the channel/page buttons all
map to next/previous. Many remotes send the same play/pause or play key for
their single Play/Stop button; that key toggles between playing and stopped,
using MPD's own state. TV remotes
deliver the buttons as ordinary key events to the focused window, so the main
screen handles them directly; an Android media session and a media-button
broadcast receiver are kept active as the background and Bluetooth fallback.
While MPD is playing, the media session holds media audio focus so the TV
silences or pauses Kodi instead of mixing Kodi's navigation sounds with the
music; focus is released when MPD stops or pauses. Each press is forwarded once
even if more than one of these paths sees it. Commands are sent whenever MPD is
configured, even while the PulseAudio server is stopped. Exiting the app while
the server is stopped releases the media session and remote control; when the
server is running it stays in the background and keeps remote control active.

A full-screen app like Kodi receives remote transport keys first and may
consume them itself. To make PulseMPD take those keys while it is in the
background, enable the **PulseMPD remote control** accessibility service
(**Settings → Accessibility**, wording varies by vendor; on Google TV it may be
under **System → Accessibility**). While enabled, it consumes only transport
media keys, and only while PulseMPD is in the background and MPD is configured,
whether or not the server is running; all other keys pass through to other
apps. The accessibility service does not start the server on its own, and
exiting the app with the server stopped releases remote control. If the service is still listed as
enabled on the TV but keys continue to reach the foreground app after an app
update, turn the service off and on again (or reboot the TV) so the system
rebinds it. On Android 13/14, a sideloaded APK may
also need restricted settings allowed before the accessibility toggle can be
used (**App info → Allow restricted settings**, or
`adb shell appops set com.whatamesss.pulsempd ACCESS_RESTRICTED_SETTINGS allow`).

#### Debugging remote keycodes

To find what a remote actually sends, temporarily log every `KeyEvent` at the
activity, media session, media-button receiver, and accessibility service
(keycode name/number from `KeyEvent.keyCodeToString`, action, and repeat count)
and render the last few events in a non-touchable `TYPE_APPLICATION_OVERLAY`
window. This works over Kodi and when logcat does not (common on TV firmware).
Test each button with PulseMPD foregrounded and backgrounded; remove the
diagnostics afterwards. Hisense's Play button was found this way: it sends
`KEYCODE_MEDIA_PLAY_PAUSE` to the foreground activity and vendor
`KEYCODE_TIMESHIFT` (298) to the background filter. Vendor keys absent from the
public SDK are matched by the name reported by `KeyEvent.keyCodeToString()`
(or resolved with `KeyEvent.keyCodeFromString()` where the firmware supports it).

If a sideloaded build hides or restricts that toggle, the service can also be
enabled over adb:

```bash
adb shell settings put secure enabled_accessibility_services \
  com.whatamesss.pulsempd/com.whatamesss.pulsempd.service.RemoteKeyAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

That command replaces any other enabled accessibility services. Check
`adb shell settings get secure enabled_accessibility_services` first and
preserve existing entries, which are colon-separated.

The accessibility toggle is owned by Android Settings; PulseMPD never writes or
locks that setting. If the TV's Settings switch will not turn it back off after
an adb update or reboot, the service can be removed over adb too. Check the
current value first and preserve any other enabled services; if PulseMPD is the
only one, clear it with:

```bash
adb shell settings delete secure enabled_accessibility_services
adb shell settings put secure accessibility_enabled 0
```

### On-screen controls

The main screen also has a large transport panel on the left: a combined
**Play / Stop** button above **Prev** and **Next**. Play / Stop follows MPD's
real state — it stops active playback and otherwise starts it. Tap the buttons
with a touch screen or mouse, or select them with the remote's directional pad
and press OK. They send the same MPD commands as the remote buttons and work
even while the PulseAudio server is stopped, as long as MPD is configured. The
port, MPD server, MPD output, and buffer settings sit to the right of the panel
and take the remaining width, so they compress on narrow screens.

## Requirements

- Android 8.0 (API 26) or later
- Linux with PulseAudio (tested with PulseAudio 15/16)
- Both devices on the same local network

## Building

```bash
./gradlew assembleRelease
```

The versioned APK lands at
`app/build/outputs/apk/release/pulsempd-<version>-release.apk`.

Release signing uses a local keystore that is **not** committed. Create
`keystore.properties` in the repo root (it is gitignored):

```properties
storeFile=keystore/release.jks
storePassword=…
keyAlias=pulseserver
keyPassword=…
```

and put the keystore at `keystore/release.jks`. Keep both safe — losing them
means you can't update an installed copy without uninstalling it first. If
`keystore.properties` is missing, `assembleRelease` still works but produces an
unsigned APK.

Install it on a connected device:

```bash
./gradlew installRelease
```

Run tests:

```bash
./gradlew testReleaseUnitTest
```

Run all quality checks (lint, detekt, coverage):

```bash
./gradlew qualityCheck
```

## Branches

All development happens on `main`.

## Releases

Pushing a `v*` tag runs `.github/workflows/release.yml`, which builds, tests,
and publishes a GitHub Release with the signed APK attached.

Only the newest patch release of each `major.minor` line should remain
published: for example, when publishing `1.1.2`, remove `1.1.1`, while `1.0.6`
remains the newest release on the `1.0` line. Superseded releases can be deleted
from GitHub Releases.

To cut a release:

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`.
2. Update `RELEASE_NOTES.md` for the new version.
3. Commit the changes.
4. Tag and push:

   ```bash
   git tag -a v1.1.1 -m "PulseMPD 1.1.1"
   git push origin main v1.1.1
   ```

The tag must match `appVersionName`; the workflow only publishes the release
and does not prune old ones.

The workflow needs these repository secrets:

| Secret | Value |
| --- | --- |
| `KEYSTORE_BASE64` | `base64 -w0 keystore/release.jks` |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias (`pulseserver`) |
| `KEY_PASSWORD` | key password |

## Project structure

```
app/src/main/java/com/whatamesss/pulsempd/
├── proto/
│   ├── PATag.kt               # PA protocol constants and opcodes
│   ├── PulseFrame.kt          # Wire framing (20-byte header + payload)
│   ├── TagStructReader.kt     # PA tagstruct deserialisation
│   ├── TagStructWriter.kt     # PA tagstruct serialisation
│   ├── PulseClientHandler.kt  # Per-connection protocol state machine
│   ├── ServerState.kt         # Shared volume/mute state (atomic)
├── audio/
│   ├── AudioBuffer.kt         # Buffer duration/byte conversions and limits
│   ├── AudioPlayer.kt         # AudioTrack wrapper (PCM playback)
│   └── PcmAudioQueue.kt       # Bounded buffer between network and AudioTrack
├── service/
│   └── PulseAudioService.kt   # Foreground service, ServerSocket lifecycle
├── ui/
│   ├── AppearancePreferences.kt  # SharedPreferences helper for dark mode
│   ├── BufferPreferences.kt      # SharedPreferences helper for buffer size
│   ├── MainActivity.kt           # Single-screen UI
│   ├── PortPreferences.kt        # SharedPreferences helper for port setting
│   └── UiHelpers.kt              # Permissions and battery-exemption helpers
```

## License

MIT — see [LICENSE](LICENSE).

---

## Original upstream README

The following is the upstream project README at the point this fork started,
preserved verbatim for reference.

# PulseServer for Android

An Android app that runs a PulseAudio native protocol server on your phone or tablet. Linux machines can connect over the local network and use the Android device as a remote speaker and microphone — no root, no native libraries, no PulseAudio installed on Android.

## How it works

PulseServer implements the PulseAudio native binary wire protocol (tagstruct framing, protocol version 16) entirely in Kotlin. It opens a TCP socket and accepts connections from a Linux PulseAudio daemon using the standard `module-tunnel-sink` and `module-tunnel-source` modules.

- **Playback** — received PCM audio is written to `AudioTrack` (Android speaker)
- **Capture** — microphone audio from `AudioRecord` is streamed back to the client
- **Volume/mute** — PA volume and mute commands update the Android stream in real time
- **Multiple clients** — each TCP connection runs in its own coroutine; only one client can hold the microphone at a time

## Setup

### Android

1. Install the app
2. Grant the **Microphone** permission when prompted
3. Set the port if needed (default: `4713`)
4. Tap **Start Server**
5. Note the IP address shown on screen

### Linux

Add to `/etc/pulse/default.pa`, replacing `<ip>` and `<port>` with the values shown in the app:

```
load-module module-tunnel-sink   server=tcp:<ip>:<port>
load-module module-tunnel-source server=tcp:<ip>:<port>
```

Then restart PulseAudio:

```bash
pulseaudio --kill && pulseaudio --start
```

Or connect for a single command without modifying the config:

```bash
PULSE_SERVER=tcp:<ip>:<port> paplay /path/to/file.wav
```

## Requirements

- Android 8.0 (API 26) or later
- Linux with PulseAudio (tested with PulseAudio 15/16)
- Both devices on the same local network

## Building

```bash
./gradlew assembleDebug
```

Run tests:

```bash
./gradlew testDebugUnitTest
```

Run all quality checks (lint, detekt, coverage):

```bash
./gradlew qualityCheck
```

## Project structure

```
app/src/main/java/us/foxtek/pulseserver/
├── proto/
│   ├── PATag.kt               # PA protocol constants and opcodes
│   ├── PulseFrame.kt          # Wire framing (20-byte header + payload)
│   ├── TagStructReader.kt     # PA tagstruct deserialisation
│   ├── TagStructWriter.kt     # PA tagstruct serialisation
│   ├── PulseClientHandler.kt  # Per-connection protocol state machine
│   └── ServerState.kt         # Shared volume/mute state (atomic)
├── audio/
│   ├── AudioPlayer.kt         # AudioTrack wrapper (PCM playback)
│   └── AudioRecorder.kt       # AudioRecord wrapper (mic capture)
├── service/
│   └── PulseAudioService.kt   # Foreground service, ServerSocket lifecycle
├── ui/
│   ├── MainActivity.kt        # Single-screen UI
│   └── PortPreferences.kt     # SharedPreferences helper for port setting
└── assistant/
    └── AssistantVoiceInteractionService.kt  # VoiceInteractionService skeleton
```

## License

MIT — see [LICENSE](LICENSE).
