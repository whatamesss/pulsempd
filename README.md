# PulseMPD for Android

PulseMPD is a fork of [PulseServer for Android](https://github.com/ModdingFox/pulseaudio-android),
maintained at [whatamesss/pulsempd](https://github.com/whatamesss/pulsempd). It can run a
PulseAudio native-protocol server on Android so Linux machines can play audio through
the phone or TV — no root and no PulseAudio installed on Android — or play MPD's HTTP
stream directly with Android's media player. PulseAudio mode also includes a small JNI
helper that can send PCM straight to a supported USB DAC.

Device-specific findings and workarounds for Hisense TVs (vendor background killer,
Turbo Mode, package states, and accessibility binding recovery) are in
[docs/HISENSE.md](docs/HISENSE.md).

## Screenshots

<p align="center">
  <a href="docs/screenshots/hisense-playing.png"><img src="docs/screenshots/hisense-playing.png?v=1.1.5-3" width="1200" alt="PulseMPD 1.1.5 main screen on Hisense TV while playing over the USB DAC, with the version label beside the title"></a>
</p>

<p align="center">
  <a href="docs/screenshots/pulsempd.png"><img src="docs/screenshots/pulsempd.png?v=1.1.5-3" width="1200" alt="Annotated PulseMPD 1.1.5 main screen on Hisense while playing: version label beside the title, PULSEAUDIO STATUS, LOCAL ADDRESS, NOW PLAYING, transport controls, MPD output switch, Remote service, Start at boot, PulseAudio and HTTP source radios, MPD output field, MPD server and Buffer, BT and USB DAC indicators"></a>
</p>

<table align="center">
  <tr>
    <td valign="top" align="center">
      <img src="docs/screenshots/key2-portrait.png?v=1.1.5-3" width="280" alt="Raw portrait viewport on key2 showing the top of the PulseMPD screen as it appears without scrolling, including the version label beside the title"><br>
      <sub>Raw viewport (as displayed)</sub>
    </td>
    <td valign="top" align="center">
      <img src="docs/screenshots/key2-portrait-full.png?v=1.1.5-3" width="280" alt="Full scroll-captured portrait layout on key2: MPD output on its own centered line, with Remote service and Start at boot below, followed by backend settings, MPD output, and separate MPD server and Buffer rows"><br>
      <sub>Full scroll capture</sub>
    </td>
  </tr>
</table>

<p align="center">
  <img src="docs/screenshots/key2-landscape.png?v=1.1.5-3" width="720" alt="Landscape layout on key2 as displayed: title and subtitle share the top row, Now Playing spans the screen, transport buttons sit left, settings sit right with MPD server and Buffer sharing a row, and Start/Stop is pinned to the bottom"><br>
  <sub>Landscape (as displayed)</sub>
</p>

The first image is the main screen captured on the Hisense TV while playing over
the USB DAC, with the app version shown in small muted text beside **PulseMPD**.
Below it is an annotated overview of the 1.1.5 layout.
The three images above show the key2 layouts: the two portrait captures are the
raw viewport as it appears on screen and the full scroll-captured layout where
**MPD output** takes the first centered line, **Remote service** and **Start at
boot** sit below it, and **MPD server** and **Buffer (ms)** each get their own full
row, alongside the currently-displayed landscape layout.

Compared with upstream:

- **Selectable audio backend** — use the built-in PulseAudio server, or play an MPD
  HTTP stream with Android's `MediaPlayer` and platform codecs. The choice persists
  across restarts, boot starts, and app updates.
- **Playback only** — microphone capture and the `RECORD_AUDIO` permission are gone;
  record/source commands are rejected.
- **Buffered playback** — a bounded PCM queue (0–3000 ms, default 2000 ms) decouples
  network reads from output writes.
- **Direct USB DAC output** — in PulseAudio mode, a compatible USB Audio Class 2
  stereo DAC is driven directly through `usbfs` isochronous transfers at the source
  sample rate and precision, bypassing Android's audio mixer
  and resampling. Mono streams are duplicated to both stereo channels. Streams at
  a rate the DAC does not advertise (for example 24 kHz or 32 kHz on a DAC that only
  supports 44.1/48 kHz and multiples) are resampled to a DAC-supported rate with a
  compact polyphase FIR instead of being sent raw or handed to Android. The normal
  `AudioTrack` path takes over automatically only when the DAC is absent,
  disconnected, rejects the stream, or advertises no usable output rate.
- **One client at a time** — extra PulseAudio connections are refused.
- **MPD control** — starting/stopping the server enables/disables a configured MPD
  output, the **MPD output** switch can turn that automatic enable off so other
  clients can claim the single PulseAudio slot, and the main screen shows what MPD is
  playing.
- **Remote and touch controls** — the TV remote's transport buttons and the on-screen
  Play/Stop, Prev, and Next buttons control MPD even while the server is stopped.
- **Release-only builds** — the debug variant is disabled; versioned APKs are published
  under [Releases](https://github.com/whatamesss/pulsempd/releases).

## How it works

PulseMPD implements PulseAudio's native binary wire protocol (tagstruct framing,
protocol version 16) in Kotlin and accepts connections using the standard
`module-tunnel-sink` module.

- Incoming PCM is queued into a bounded buffer and drained by a separate writer
  coroutine, so slow audio writes do not stall network reads. With a supported USB
  DAC attached, the writer sends the stream directly to the DAC at the source rate
  and converts integer formats losslessly to the DAC's 32-bit PCM; mono streams are
  duplicated to both stereo channels. If the DAC does not advertise the source rate,
  the stream is resampled to a supported rate (for example 24 kHz to 48 kHz or
  32 kHz to 48 kHz) before conversion; the **USB** indicator, including the DAC
  name, turns red while that is happening. Otherwise it falls back to Android
  `AudioTrack` using Android's normal output selection. The **USB** label at the right of the
  header (with the title and subtitle sharing the row in landscape) appends the
  attached DAC model (for example `USB: SMSL USB AUDIO`). It is green while direct
  USB is connected or playing, and grey while Android audio plays. PulseMPD leaves
  Android's audio routing and preferred output untouched on every device. While
  direct USB owns the DAC, Kodi and Android media continue on whatever output
  Android selects, such as SPDIF when USB audio routing is disabled in the TV's
  Developer options. Stopping playback or exiting closes any open direct USB sink
  immediately so the kernel `snd-usb-audio` driver is restored for Android audio. A
  larger direct USB ring buffer and audio-priority refill thread keep direct
  playback stable while Kodi decodes media.
- Volume and mute commands update the Android `AudioTrack` fallback in real time;
  the direct USB path ignores app volume and mute so the stream stays bit-perfect.
  Direct USB playback does not hold Android audio focus, so Kodi or TV UI sounds
  can start without pausing MPD or interrupting the DAC stream; their audio stays
  on Android's selected output, and MPD's output stays enabled until direct USB
  ends. Stopping or pausing MPD explicitly closes the direct USB sink even if its
  PulseAudio stream stays connected, so the kernel driver is restored while the
  PulseMPD server and MPD connection remain alive. PulseMPD does not save or
  restore system audio routes. USB permission is requested once per attachment
  while the PulseAudio server is active, and switching to HTTP leaves the USB path
  unused. Incoming audio is bounded by the configured buffer and the oldest queued
  PCM is evicted if the local output stalls, while PulseAudio write credit refills
  from wall-clock stream time, so a stuck, muted, or disabled TV output never
  backpressures the tunnel or stalls MPD's other endpoints.
- Only one connection is served at a time. While listening with no client, the
  status card reads `Client: None` in neutral text; when a client connects it shows
  the client name and stream format in green. A connected client plays even while
  MPD is stopped; audio focus is requested for its stream and released when the
  stream ends.
- Because PulseMPD connects to the configured MPD server by default and accepts
  only one PulseAudio client, the easiest way to connect another client directly
  to the Pulse server is to disable MPD's Pulse output from another MPD endpoint
  (or stop MPD); otherwise that output keeps the single client slot occupied.
- With the HTTP backend selected, a foreground service pauses/resumes a framework
  `MediaPlayer` reading MPD's HTTP stream instead of opening the PulseAudio socket.

The **Buffer (ms)** field sets the PulseAudio queue size (default 2000 ms). Raise
it if playback hiccups; lower it to reduce latency. The queue drops the oldest audio if
it fills. Above the **PulseAudio** / **HTTP source** selection, a compact row has a muted
**MPD output** switch, the **Remote service** checkbox
(text first, checkbox after), and the **Start at boot** checkbox, all evenly spaced
and centered across the row. In portrait, **MPD output** takes the first centered line
and **Remote service** and **Start at boot** share the next centered line, wrapping
further if the screen is still too narrow. The **BT** indicator sits in the header
before **USB**; it is dim when Bluetooth is off/unavailable, bright when ready, and
green when connected to a Bluetooth speaker or headset, and it has no click action.
Turning **Remote service** off disarms the accessibility key filter and removes its
service entry where permitted; turning it on restores it. Checkboxes and the MPD
output switch show a focus outline/fill when selected with the D-pad. Selected
aluminum transport buttons use the previous idle metal brightness while unfocused
buttons sit dimmer, with the focus ring marking the selection. Buttons normally
highlight toward the center; pressing one darkens that center again. **Start/Stop**
is the final D-pad selection at the bottom of the page; pressing down there stays
on it instead of wrapping back to the settings, while D-pad up from the top setting
row returns to **Start/Stop**. Secondary labels, inactive
USB/BT, disabled controls, and the dimmed Now Playing state use deliberately muted
text colours.

The **MPD output** field sits on the **PulseAudio** radio line, and the HTTP host sits
beside the **HTTP source** radio, with extra space separating the toggle row above from the
backend settings. It holds the MPD output name and defaults to the resolved
local hostname (for example `hisense`). To override the local PulseAudio port (default
`4713`), append `:port` as `hostname:port` (for example `hisense:4714`); the default
port is omitted from the field. Below the backend selector, **MPD server** and
**Buffer (ms)** share one row in landscape; in portrait each gets its own full-width
row so the Buffer field is not clipped. Settings, including the
backend radios, HTTP host, MPD output, MPD server, and buffer, are editable with touch
or the remote D-pad while the selected backend is stopped and are disabled and skipped
by the D-pad while it is active; **Remote service**, **Start at boot**, and **MPD
output** stay usable while active. Restart the server to apply a new buffer size.
Text fields return to normal touch editing, including the soft keyboard, as soon as the
backend stops again.

Choose the backend:

- **PulseAudio** (default) — the local PulseAudio server tunnel described below.
- **HTTP source** — PulseMPD plays the stream served by MPD's `httpd` output using Android's
  framework `MediaPlayer` and the device's built-in decoders (FLAC is supported on
  Android 8+; other formats depend on platform codecs). No bundled decoder or tag
  parser is used; track metadata still comes from MPD's now-playing info.

The HTTP host field sits beside the **HTTP source** radio and is greyed and disabled in
PulseAudio mode. Its default source is `mpd` (port 8000 when omitted, and hidden
from the field just like the other default service ports). A
single-label host is first tried as written and only retried as `host.home.arpa` when
the bare name does not resolve; a resolved host that refuses the connection is not
retried under `home.arpa`. If the default or entered source cannot be reached before
playback starts, the field clears and shows `set host:port` in amber/yellow until you
enter a new source. If MPD accepts the connection but does not send stream data (for
example, MPD is running but not playing), the status reads `HTTP stream timed out`. If
MPD stops or the HTTP stream player stops while streaming, the configured source is
kept and the status reads `stream stopped` in amber/yellow. Plain LAN HTTP is allowed via
the manifest's cleartext setting.

In HTTP mode the **MPD output** field on the PulseAudio line stays visible but is
greyed and disabled, and Start/Stop plays or stops the HTTP stream rather than
opening the PulseAudio tunnel. Pressing a transport Stop releases the
`MediaPlayer` immediately so buffered audio cannot keep playing after MPD stops.
Prev/Next release the HTTP connection before sending the MPD skip command and
open a fresh stream connection after it, purging buffered audio and renegotiating
the stream sample rate.
The configured MPD Pulse output is disconnected: selecting HTTP mode or starting the
HTTP stream sends `disableoutput` to it, and the **MPD output** switch is unchecked,
disabled, and greyed out in HTTP mode. On screen the status card shows
`HTTP STREAM STATUS` as `playing` plus the stream format and sample rate gleaned from
MPD (for example `playing 16:44.1k` or `playing 32:32k`), and the active stream URL
under **REMOTE ADDRESS** while playing. When stopped in HTTP mode, the status reads
`playback stopped` and the button reads **Play HTTP stream**.

PulseMPD always uses its dark theme. The **Start at boot** checkbox starts the server
automatically after a full reboot; some TV firmware blocks auto-start for sideloaded
apps, in which case enable PulseMPD in the TV's auto-start/startup manager as well.
**MPD output** is switched on by default on a clean app start or reboot and keeps the
normal automatic MPD output enable behavior; switched off, it leaves the MPD
server/output settings and transport controls alone but makes every startup send
`disableoutput` to the saved MPD host (including the last known host after the MPD field
is cleared or set to `null`) so another PulseAudio client can connect.

## Background behavior

The active backend runs in a foreground service with an ongoing notification, a
partial wake lock, and a Wi-Fi lock while active, so playback continues while the app
is not on screen or the display is off and Wi-Fi power saving does not add latency to
network audio. The Wi-Fi lock is released when the server stops and does not enable
Wi-Fi if it is off. If Android kills the process, the sticky service restarts and resumes the saved backend
(PulseAudio server or HTTP stream) within the same boot; the backend choice is also
kept for Start at boot and after an app update. A full reboot discards the wanted
server, so opening the app stays stopped unless **Start at boot** is enabled, and a
failed start clears the run state. When the optional accessibility key filter is
enabled, its system binding also resumes a wanted server immediately instead of
waiting for the sticky-service restart. Existing installs without a saved choice
default to PulseAudio.

Pressing **Back** with the server running leaves the server in the background. With the
server stopped, **Back** exits the app and removes its task.

If MPD is configured in PulseAudio mode and **MPD output** is switched on, its output is
enabled immediately once the server is listening, retrying for up to five minutes after
boot. With **MPD output** switched off, or with the MPD field cleared/`null`, startup sends
`disableoutput` to the saved MPD host so any output MPD still has enabled is
disconnected and another PulseAudio client can claim the single client slot. The output
is disabled whenever the server stops (including error, service destruction, shutdown,
or a force-stop recovered on the next start/update), so MPD never keeps writing to a dead
tunnel. In HTTP mode PulseMPD consumes the stream instead of enabling that Pulse output.
The switch choice persists while the server session is alive; a clean app start or
reboot restores the on default. If the configured output is disabled remotely while
the PulseAudio server is running, PulseMPD switches it off and saves that choice
for the current session; temporary focus-loss suppression does not change it. In HTTP
mode the switch is off, disabled, and greyed out; selecting HTTP or starting the
HTTP backend sends `disableoutput` to the configured MPD output.

On Android TV, also allow PulseMPD under **Settings → Apps → Special app access →
Energy optimization** (wording varies by vendor) and disable the TV's auto power-off if
the server must keep running.

## Setup

### Android

1. Install the app.
2. Grant the **Notification** permission when prompted (Android 13+).
3. Choose **PulseAudio** or **HTTP source**. For HTTP, enter the MPD HTTP
   stream as `host[:port]` (default `mpd`, which uses port 8000, for example
   `mpd` or `mpd.home.arpa:8000`).
4. For PulseAudio mode, set **MPD output** if needed. It defaults to the resolved
   local hostname. The local port defaults to `4713`; to override it, append `:port`
   as `hostname:port` (for example `hisense:4714`).
5. Select **Start Pulse server** (or **Start Pulse server and enable MPD output** when
   MPD is configured and **MPD output** is switched on) or **Play HTTP stream**.
6. With a supported USB DAC attached in PulseAudio mode, approve the system USB
   permission prompt once. Playback uses the DAC directly while it is connected and
   falls back to Android audio automatically otherwise.
7. Note the resolved local hostname or LAN IP address and port under **LOCAL
   ADDRESS** (PulseAudio mode), for example `hisense:4713`, or the stream URL under
   **REMOTE ADDRESS** while playing (HTTP mode).

### Linux

Add to `/etc/pulse/default.pa`, replacing `<ip>` and `<port>` with the host and port
shown under **LOCAL ADDRESS** (for example `hisense` and `4713`; the default port is
`4713`):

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

For a scripted setup that also manages the default sink, see
[`scripts/README.md`](scripts/README.md).

### MPD

Set the **MPD server** field as `host[:port]` (default `mpd`, falling back to
`mpd.home.arpa` when needed; default MPD port 6600, which is accepted as
`mpd:6600` but omitted from the field so it shows just `mpd`), and set the
**MPD output** field on the PulseAudio line to the output name, for example
`hisense`. To override the
default local PulseAudio port (`4713`), append `:port` as `hostname:port`, for example
`hisense:4714`. On first launch the server defaults to `mpd`, the output name defaults
to the host part of this device's reverse-DNS name (falling back to the device name or
`android`), and the local port defaults to `4713`. Clearing the server field or
entering `null` (case-insensitive) turns MPD integration off while keeping the output
name, and leaves a grey `null` hint in the box; leaving the output name blank has the
same effect. MPD integration stays off until both a server and an output name are
entered.

For PulseAudio mode, the output name must match MPD's Pulse config. Start/Stop enables
or disables that output, losing focus does not stop the PulseAudio server (it disables
and later restores the output), and the status card shows `PULSEAUDIO STATUS`:

```
audio_output {
    type       "pulse"
    name       "android"
    server     "android.home.arpa:4713"
    always_on  "no"
    mixer_type "none"
}
```

For HTTP mode, configure MPD's HTTP stream output:

```
audio_output {
    type     "httpd"
    name     "HTTP Stream"
    port     "8000"
    encoder  "flac"
    format   "44100:16:2"
    always_on "yes"
}
```

Point the app's HTTP host at that port (default `mpd:8000`). The app does not enable
this output; it consumes the stream with `MediaPlayer`. While the server is listening
(PulseAudio) or streaming (HTTP), a **now playing** line shows the current track,
artist, elapsed/total time, and playback state, read from MPD every few seconds. The
whole line dims when the displayed stream cannot be heard on this device right now:
when MPD reports playing while the connected PulseAudio client does not match the
configured or resolved MPD host or HTTP stream host, or while the backend is starting,
stopped, or errored, including HTTP mode when its stream is not playing. The line is
hidden when MPD is not configured, and the app never contacts MPD while the backend
is stopped.

The optional [`scripts/mpc-monitor.sh`](scripts/mpc-monitor.sh) monitors enabled outputs whose
name is a hostname. While MPD is playing, it checks every 5 seconds for an
established PulseMPD TCP tunnel and a reachable host. A newly enabled output
whose host is reachable gets one interval to connect before a failed check
disables it; an unreachable host is still disabled immediately. It can be run as
root or as `mpd`; root invocations drop to the `mpd` user. `-v` logs to standard
output as well as the log file:

```bash
MPD_HOST=mpd ./scripts/mpc-monitor.sh -v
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
media-button receiver as background and Bluetooth fallbacks. While MPD plays over
Android `AudioTrack`, the media session holds audio focus so the TV silences or
pauses Kodi rather than mixing Kodi's sounds with the music; focus is released when
MPD stops or pauses. If another app such as Kodi takes over the TV's audio while MPD
is playing over `AudioTrack`, PulseMPD disables the configured MPD output without
stopping the PulseAudio server, then re-enables it and resumes MPD playback once
focus returns. While direct USB is playing, the media session releases focus
instead, keeping the DAC stream and MPD output running and leaving Kodi/UI sounds
on Android's selected output, such as SPDIF. Commands work whenever MPD is configured, even with
the PulseAudio server stopped. Leaving the app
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

The main screen's **Remote service** checkbox turns this filter on or off. It disarms
and removes the optional accessibility key filter where permitted, and remains usable
while a backend is active. Checking it enables the service silently when possible;
only when the app cannot do so (no `WRITE_SECURE_SETTINGS` grant and the service is not
already enabled) does it open Android Accessibility settings so it can be enabled
manually.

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
- PulseAudio backend: Linux with PulseAudio (tested with PulseAudio 15/16) on the same
  local network
- Direct USB output (optional): a UAC2 stereo PCM DAC with an explicit feedback
  endpoint, such as the SMSL USB AUDIO tested on the Hisense TV. Other DACs fall back
  to Android audio.
- HTTP backend: MPD with its `httpd` output enabled on the same local network; FLAC is
  decoded by Android on 8.0+, while other formats need a platform codec

### Direct USB DAC compatibility

Not all Android-supported DACs — direct USB is limited to DACs that match what the
parser currently supports. The SMSL USB AUDIO tested on the Hisense happens to match.

For direct USB, the DAC must expose:

- USB Audio Class 2 (`UAC2`), not UAC1
- A stereo PCM streaming alternate setting with **32-bit samples in a 4-byte subslot**
- An isochronous OUT endpoint with `bInterval = 1`
- An **explicit feedback IN endpoint** with a 4-byte feedback packet
- A UAC2 clock source/selector with writable sample-rate control

Other DACs that don’t meet all of those — for example UAC1 DACs, implicit-feedback
DACs, 24-bit-only alternate settings, fixed-rate DACs, full-speed DACs, or multichannel
devices — will fall back to Android’s normal USB audio path through `AudioTrack`. So
they should still play (at Android’s mixer rate), just not bit-perfect direct. The SMSL
is currently the only DAC the direct path is known to work with.

## Building

Requires the Android SDK with NDK `26.1.10909125` and CMake `3.22.1` for the small
USB audio JNI library.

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
