# PulseMPD for Android

PulseMPD is a fork of [PulseServer for Android](https://github.com/ModdingFox/pulseaudio-android),
maintained at [whatamesss/pulsempd](https://github.com/whatamesss/pulsempd). It runs a
PulseAudio native-protocol server on Android so Linux machines can play audio through
the phone or TV — no root, no native libraries, and no PulseAudio installed on Android.

## Screenshot

<img src="docs/screenshots/pulsempd.png" width="720" alt="The main screen on Android TV: PULSEAUDIO STATUS showing Client: mpd 16:44.1k and LOCAL ADDRESS, NOW PLAYING line, MPD Control Play/Stop, Prev/Next, port, MPD server and output fields, audio buffer field, Dark switch, Start at boot checkbox, and the Stop button">

Compared with upstream:

- **Playback only** — microphone capture and the `RECORD_AUDIO` permission are gone;
  record/source commands are rejected.
- **Buffered playback** — a bounded PCM queue (0–3000 ms, default 2000 ms) decouples
  network reads from `AudioTrack` writes.
- **One client at a time** — extra PulseAudio connections are refused.
- **MPD control** — starting/stopping the server enables/disables a configured MPD
  output, and the main screen shows what MPD is playing.
- **Remote and touch controls** — the TV remote's transport buttons and the on-screen
  Play/Stop, Prev, and Next buttons control MPD even while the server is stopped.
- **Release-only builds** — the debug variant is disabled; versioned APKs are published
  under [Releases](https://github.com/whatamesss/pulsempd/releases).

## How it works

PulseMPD implements PulseAudio's native binary wire protocol (tagstruct framing,
protocol version 16) in Kotlin and accepts connections using the standard
`module-tunnel-sink` module.

- Incoming PCM is queued into a bounded buffer and drained to `AudioTrack` by a
  separate writer coroutine, so slow audio writes do not stall network reads.
- Volume and mute commands update the Android stream in real time.
- Only one connection is served at a time.

The **Audio buffer (ms)** field sets the queue size (default 2000 ms). Raise it if
playback hiccups; lower it to reduce latency. The queue drops the oldest audio if it
fills. Settings, including the buffer, the Dark switch, and the Start at boot box, are
editable with touch or the remote D-pad while the server is stopped and are disabled
and skipped by the D-pad while it runs; restart the server to apply a new buffer size.

The **Dark** switch uses a black background with grey text and controls, and remembers
its choice. The **Start at boot** checkbox starts the server automatically after a full
reboot; some TV firmware blocks auto-start for sideloaded apps, in which case enable
PulseMPD in the TV's auto-start/startup manager as well.

## Background behavior

The server runs in a foreground service with an ongoing notification and a partial wake
lock, so playback continues while the app is not on screen or the display is off. It
does not hold Wi-Fi. If Android kills the process, the sticky service restarts and
resumes listening.

Pressing **Back** with the server running leaves the server in the background. With the
server stopped, **Back** exits the app and removes its task.

If MPD is configured, its output is enabled once the server is listening, retrying for
up to five minutes after boot. The output is disabled whenever the server stops
(including error, service destruction, shutdown, or a force-stop recovered on the next
start/update), so MPD never keeps writing to a dead tunnel.

On Android TV, also allow PulseMPD under **Settings → Apps → Special app access →
Energy optimization** (wording varies by vendor) and disable the TV's auto power-off if
the server must keep running.

## Setup

### Android

1. Install the app.
2. Grant the **Notification** permission when prompted (Android 13+).
3. Set the port if needed (default `4713`).
4. Select **Start Pulse server** (or **Start Pulse server and enable MPD output** when MPD is configured).
5. Note the address under **LOCAL ADDRESS**.

### Linux

Add to `/etc/pulse/default.pa`, replacing `<ip>` and `<port>` with the values shown in
the app:

```
load-module module-tunnel-sink server=tcp:<ip>:<port>
```

Then restart PulseAudio:

```bash
pulseaudio --kill && pulseaudio --start
```

Or connect for a single command:

```bash
PULSE_SERVER=tcp:<ip>:<port> paplay /path/to/file.wav
```

### MPD

Set **MPD server** (`host` or `host:port`, default port 6600) and **MPD output** in the
app. On first launch both are prefilled: the server defaults to `mpd` (falling back to
`mpd.home.arpa`), and the output defaults to the host part of this device's reverse-DNS
name. Clearing either field turns that part of MPD integration off.

The output name must match MPD's config:

```
audio_output {
    type       "pulse"
    name       "android"
    server     "android.home.arpa:4713"
    always_on  "no"
    mixer_type "none"
}
```

The output is enabled when the server starts and disabled when it stops or another app
takes audio focus; losing focus does not stop the PulseAudio server. While the server is
listening, a **now playing** line shows the current track, artist, elapsed/total time,
and playback state, read from MPD every few seconds. The line is hidden when MPD is not
configured, and the app never contacts MPD while the server is stopped.

The optional [`scripts/pinger.sh`](scripts/pinger.sh) monitors enabled outputs whose
name is a hostname, pinging twice and disabling an output if both fail. Set `MPD_HOST`
to the MPD server; `-v` enables logging:

```bash
MPD_HOST=mpd ./scripts/pinger.sh -v
```

## Remote control

The TV remote's transport buttons control MPD whether or not the PulseAudio server is
running:

| Remote button | MPD command |
| --- | --- |
| Play / Play-pause | toggles between `play` and `stop` |
| Pause | `pause 1` |
| Stop | `stop` |
| Fast-forward / Next / Channel + | `next` |
| Rewind / Previous / Channel − | `previous` |

Skip, step, fast-forward/rewind, and channel/page aliases all map to next/previous.
Play/play-pause toggles between playing and stopped based on MPD's real state.

Transport keys go to the focused window, with an Android media session and
media-button receiver as background and Bluetooth fallbacks. While MPD plays, the media
session holds audio focus so the TV silences or pauses Kodi rather than mixing Kodi's
sounds with the music; focus is released when MPD stops or pauses. If another app such
as Kodi takes over the TV's audio while MPD is playing, PulseMPD disables the configured
MPD output without stopping the PulseAudio server, then re-enables it and resumes MPD
playback once focus returns. Commands work whenever MPD is configured, even with the
PulseAudio server stopped. Leaving the app
with **Home** keeps remote control active in the background. Backing out with the
server running keeps the server and remote control running; backing out with the server
stopped fully exits and releases remote control.

To take transport keys while another full-screen app like Kodi is in front, PulseMPD
uses an optional accessibility key filter. Grant it over adb:

```bash
adb shell pm grant com.whatamesss.pulsempd android.permission.WRITE_SECURE_SETTINGS
```

With that grant, launching the app enables the **PulseMPD remote control**
accessibility service, even with the PulseAudio server stopped. It stays active while
the app is backgrounded or the server runs, consumes only transport media keys while
MPD is configured, and preserves other enabled accessibility services. It is never
armed at boot: shutdown releases it, and after an unclean shutdown or an app update a
stale entry is removed or disabled instead of being armed. Backing out with the
server stopped releases the service so the app fully exits. Re-run the `pm grant`
command after uninstalling and reinstalling. Some devices clear the grant on reboot;
if background control stops after a reboot, re-run the grant before launching PulseMPD,
or enable the service manually as below.

Without the grant, launching the app cannot enable the service by itself, but you can
enable **PulseMPD remote control** manually in **Settings → Accessibility** (on Google
TV it may be under **System → Accessibility**). Without the secure-settings grant the
app cannot remove that entry either, so it stays listed across launches and updates
while the app only arms and disarms its key filter for the session. On Android
13/14, a sideloaded APK may also need restricted settings allowed (**App info → Allow
restricted settings**, or
`adb shell appops set com.whatamesss.pulsempd ACCESS_RESTRICTED_SETTINGS allow`).

### On-screen controls

The main screen has a **Play / Stop** button above **Prev** and **Next**. Play / Stop
stops active playback and otherwise starts it. Use a touch screen, mouse, or the remote
D-pad and OK; the buttons send the same MPD commands as the remote and work while the
PulseAudio server is stopped, as long as MPD is configured. With a keyboard, **Space**
toggles the server, **P** and **N** go to the previous/next track, and **S** plays or
stops; these shortcuts are ignored while typing in a text field.

## Requirements

- Android 8.0 (API 26) or later
- Linux with PulseAudio (tested with PulseAudio 15/16)
- Both devices on the same local network

## Building

```bash
./gradlew assembleRelease
```

The APK lands at `app/build/outputs/apk/release/pulsempd-<version>-release.apk`.
Signing uses a local `keystore.properties` and `keystore/release.jks` (both gitignored);
without them the APK is unsigned. Install on a connected device with
`./gradlew installRelease`.

Run tests with `./gradlew testReleaseUnitTest` and lint/detekt/coverage with
`./gradlew qualityCheck`.

## License

MIT — see [LICENSE](LICENSE).
