# PulseMPD for Android 1.1.5

Always-dark UI with a clearer compact control row and option highlights.

## New

- **D-pad escapes settings fields** — D-pad arrows move focus out of the
  settings text fields to the neighboring control instead of trapping focus in
  the field.
- **Tighter landscape top inset** — the reference landscape page fits without
  scrolling, so the scrollbar no longer flashes on focus changes.
- **Portrait MPD server and Buffer rows** — in portrait, **MPD server** and
  **Buffer (ms)** each get their own full-width row so the MPD value and Buffer
  field are never clipped.
- **Brighter subtitle** — **network audio on android** is one shade brighter.
- **HTTP source hides default port** — the HTTP field shows `mpd` rather than
  `mpd:8000` when using the default port, matching the MPD output and MPD server
  fields, while still connecting to port 8000.
- **Brushed-aluminum launcher dome** — the speaker icon's center circle now uses
  the same brushed-metal gradient, fine grain, and bright center highlight as
  the transport buttons.
- **Always dark** — the Dark mode toggle and preference are removed; PulseMPD
  stays in its dark theme.
- **Version label** — the app version (for example `v1.1.5`) appears in small
  muted grey text beside the **PulseMPD** title, smaller than the BT/USB
  indicators.
- **PulseAudio status card** — shows the connected client name and stream format
  in green when a client is connected, and stays neutral while listening for a
  client. Only one client is allowed at a time.
- **Compact control row** — above **PulseAudio** / **HTTP source**, a compact muted
  **MPD output** switch, the **Remote service** checkbox (text first, checkbox
  after), and the **Start at boot** checkbox are evenly spaced and centered across
  the row. **Remote service** and **Start at boot** stay usable while a backend is
  active; turning **Remote service** off disarms and removes the optional
  accessibility key filter where permitted.
- **Header BT indicator** — a permission-free, non-clickable **BT** indicator
  sits before **USB** in the header; it is dim when Bluetooth is off/unavailable,
  bright when ready, and green when connected to a Bluetooth speaker/headset.
- **MPD output on the PulseAudio line** — the PulseAudio line's field is now
  **MPD output**, defaulting to just the resolved local hostname. It accepts an
  optional `hostname:port` suffix to override the local port (default `4713`). The
  **MPD server** field takes `host[:port]` (default `mpd`; `mpd:6600` is accepted
  and shown as `mpd`), and **MPD server** and **Buffer (ms)** share one row with
  extra space between them in landscape; portrait gives each its own row.
- **Local address with port** — **LOCAL ADDRESS** shows the verified LAN hostname
  (or the LAN IP address when no name resolves) plus the active local port, for
  example `hisense:4713`.
- **Even dimming for selected settings** — the selected backend field now dims once
  with the rest of the locked settings instead of stacking opacity and appearing
  darker than the unselected backend field.
- **Obvious focus highlights** — checkboxes and the MPD output switch get a
  focus outline/fill so D-pad selection is visible across displays. Selected
  aluminum buttons keep the previous idle brightness while unfocused buttons are
  dimmer, with a bright center highlight that darkens while pressed.
  **Start/Stop** stays the final D-pad selection at the bottom instead of
  wrapping back to the settings, while D-pad up from the top setting row returns
  to it.
- **MPD output switch** — first in the compact row above the backend choice.
  On keeps the normal automatic MPD output enable; off, startup sends
  `disableoutput` to the saved MPD host (including the last known host after
  clearing the field or entering `null`) so another PulseAudio client can
  connect. The choice persists while the server session is alive; a clean app
  start or reboot restores the on default. If the output is disabled remotely
  while the server is running the switch turns off and saves that choice for the
  current session. In HTTP mode it is off, disabled, and greyed out; selecting
  HTTP or starting the HTTP backend sends `disableoutput` to the configured MPD
  output.

## From 1.1.4

- **Simplified, system-native routing** — PulseMPD leaves Android's selected
  audio output and preferred output device untouched on every device. It no
  longer changes the system route or uses host-specific vendor routing. When a
  supported USB DAC is attached, PulseMPD plays directly to it while playing;
  Kodi and Android media continue on whatever output Android selects, such as
  SPDIF when USB audio routing is disabled in the TV's Developer options.
- **Predictable auto-start** — a wanted server survives process kills and app
  updates within the same boot, but not a full reboot. Opening the app after
  reboot stays stopped unless **Start at boot** is enabled, and failed starts
  clear the run state instead of auto-starting on the next launch.
- **Direct USB DAC output** — in PulseAudio mode, a supported USB Audio Class 2
  stereo DAC is opened directly through `usbfs` isochronous transfers, bypassing
  Android's 48 kHz mixer and resampling. The source sample rate is preserved when
  the DAC advertises it, and S16/S24/S24_32/S32 input is expanded losslessly to the
  DAC's 32-bit PCM; Float32 is converted with clamping. Unsupported low rates are
  resampled to a DAC-supported rate with a compact polyphase FIR (24 kHz to 48 kHz,
  32 kHz to 48 kHz on the SMSL DAC) instead of being sent raw. The **USB** indicator,
  including the connected DAC name, turns red while the resampler is active. Volume
  and mute are not applied on the direct path. A 500 ms direct USB ring buffer and audio-priority
  refill writer keep the stream from starving while Kodi decodes video or audio.
- **Focus bypass and DAC release** — direct USB playback releases Android audio
  focus and ignores focus losses, so Kodi or TV UI sounds cannot pause MPD, close
  the DAC stream, or disable MPD's output; their audio remains on Android's
  selected output. Stopping or pausing MPD closes the direct USB sink even if
  its PulseAudio stream remains connected, so the kernel `snd-usb-audio` driver
  is restored while the PulseMPD server and MPD connection stay up. No system
  audio route is saved or restored. A stalled local output drops oldest buffered
  PCM with wall-clock credit so it cannot backpressure the tunnel or affect MPD's
  other outputs.
- **Automatic switching** — the DAC is used when it attaches and permission is
  granted, and playback falls back to the existing `AudioTrack` path when the DAC
  is absent, disconnected, or cannot handle the stream. Mono streams are expanded
  to both stereo channels. The DAC's UAC2 sample-rate ranges are queried when it is
  inspected; unsupported rates are resampled to a supported rate rather than sent
  raw, which previously produced noise on low-rate radio streams. Stopping playback
  or exiting closes direct USB sinks immediately so the kernel `snd-usb-audio`
  driver is restored for Android audio.
- **HTTP buffer reset on transport changes** — a transport Stop immediately
  releases the HTTP `MediaPlayer` instead of letting its buffer drain after MPD
  stops. Prev/Next drop the HTTP connection before sending the MPD skip and
  reconnect fresh afterward, purging the buffer and renegotiating the stream sample
  rate. The HTTP stream mode does not use the direct USB path.
- **External PulseAudio clients** — a connected client can play even while MPD is
  stopped; the server requests audio focus for the client stream instead of dropping
  its audio until MPD plays.
- **MPD output switch** — the old **MPD output** checkbox is now a switch in the
  compact row above the backend choice, first before **Remote service**.
- **HTTP stream status** — shows the stream format and sample rate gleaned from MPD,
  including MPD's `f`-marked floating-point format (for example `32:32k`). If the HTTP
  stream player stops while MPD continues playing, the source is kept and the status
  reads `stream stopped` in amber.
- **UI updates** — the **NOW PLAYING** line dims as a whole when the stream shown
  cannot be heard on this device right now: MPD playing while the connected
  PulseAudio client's address does not match the configured or resolved MPD host
  or HTTP stream host, or a starting/stopped/errored backend including HTTP when
  not streaming. A
  **USB** label sits at the right of
  the header and shows the attached DAC model after a colon (for example
  `USB: SMSL USB AUDIO`), while **network audio on android** is centered. It is green while direct USB is
  connected or playing and grey while Android audio plays. The **Backend**
  heading is gone, the buffer label reads **Buffer (ms)**, the title is smaller,
  and the title turns green while the service is running.

## From 1.1.2

- **Selectable audio backend** — choose **PulseAudio** (the built-in local
  PulseAudio server) or **HTTP source** (play an MPD `httpd` stream directly with
  Android's `MediaPlayer` and platform codecs). The choice is saved for sticky
  restarts, boot starts, and app updates; existing installs default to
  PulseAudio.
- **HTTP stream mode** — the HTTP host field sits beside the **HTTP source** radio,
  defaults to `mpd:8000`, and is greyed while PulseAudio is selected. FLAC is
  decoded natively on Android 8+; other formats use platform codecs. If the
  source cannot be reached before playback starts, the field clears and shows
  `set host:port` in amber. If MPD is not playing and sends no stream data, the
  status reads `HTTP stream timed out`. While playing, `HTTP STREAM STATUS` reads
  `playing` plus the stream format (for example `playing 16:44.1k` or
  `playing 32:32k`) and the address section is titled **REMOTE ADDRESS**. When
  stopped, HTTP mode shows `playback stopped` and the button reads **Play HTTP
  stream**. If the HTTP stream player stops during playback, the source is kept and
  the status reads `stream stopped` in amber instead of reporting a configuration
  error. Plain LAN HTTP is enabled in the manifest.
- **Combined MPD field** — one **MPD server:output** field stores
  `host[:port]:output` (for example `mpd:hisense` or
  `mpd:6601:hisense`), replacing the separate MPD server and output rows.
- **Local port** — **Port** is now **Local port** and sits on the **PulseAudio**
  radio line; it stays visible but greyed and disabled in HTTP mode.
- **Compact settings row** — **Dark**, **Start at boot**, and **Audio buffer
  (ms)** share one horizontal row that fits portrait, landscape, and TV
  layouts.
- **Settings lock** — backend radios, HTTP host, Local port, MPD field,
  buffer, and toggles are locked and skipped by the D-pad while the selected
  backend is active, and editable while it is stopped. Text fields regain
  touch focus and the soft keyboard when the backend stops.

## From 1.1.1

- **New launcher icon** — replaces the microphone with a speaker face and
  sound waves, matching the playback-only app. The artwork is still being
  refined.
- **Zero-config MPD defaults** — the MPD server defaults to `mpd` (retried as
  `mpd.home.arpa` when needed), and the MPD output defaults to just the host
  part of the device's reverse-DNS name, with the domain dropped. The defaults
  are offered on first launch; saved values are kept, and clearing a field
  afterwards turns MPD integration off.
- **Host names in the status card** — the server address and connected-client
  line show the host-only reverse-DNS name when forward DNS resolves it back
  to that address; the configured MPD server name (`mpd`) is preferred when it
  matches. The IP remains the fallback when there is no verified name.
- **Remote-friendly focus** — the directional pad starts on Start/Stop, up moves
  to Next, and the Dark and Start at boot toggles are touch-only so up/down no
  longer stops on them.
- **Local address at a glance** — the status card is labelled **PULSEAUDIO STATUS**
  and **LOCAL ADDRESS** now shows the device address and port even while the
  server is stopped or a client is already connected, instead of a dash.
- **Portrait layout** — phones in portrait stack the status, transport, Start/Stop,
  and settings instead of squeezing them into a fixed-width column. Landscape
  and TV use the same side-by-side layout as before.
- **Dark by default** — new installs start in dark mode; an existing saved
  choice is kept.

## From 1.1.0

- **New name and package** — the app is now PulseMPD (`com.whatamesss.pulsempd`).
  It installs alongside the old `us.foxtek.pulseserver` build rather than
  updating it; uninstall the old one after moving over.
- **Touch transport buttons** — a large combined Play/Stop button and Prev/Next
  buttons fill a blocky panel to the left of the settings. They control the
  same MPD player as the TV remote and work with a touch screen, mouse, or the
  remote's directional pad. The settings column (port, MPD server, MPD output,
  and buffer) sits to the right and compresses as the window narrows.
- **Buffer as a config line** — the audio buffer is a one-line millisecond
  field with the other settings, defaulting to 2000 ms for new installs.
  Existing saved values are kept and input is clamped to 0–3000 ms. Dark and
  Start at boot sit on the line below and stay inside the screen.

## From 1.0.6

- **Now playing** — while the server is listening, the main screen polls MPD
  and shows the current track, artist, elapsed/total time, and whether it is
  playing, paused, or stopped.
- **Clean stream labels** — pasted artist names are not repeated, stream
  titles are cut at `#`, HTML-ish tags are stripped, and live streams no longer
  show a bogus `0:00` duration.
- **Station** — internet streams show the station from MPD's `Name` tag, the
  URL `#` fragment, or the stream host.
- **Remote control** — the TV remote's transport buttons control MPD: play,
  pause, stop, and next/previous via fast-forward, rewind, skip, or the channel
  buttons. Remotes that send a single play/pause key toggle between playing and
  stopped. The main screen handles the keys directly, with an Android media
  session as the background and Bluetooth fallback.
- **Background friendly** — leaving the app or dismissing it from recents does
  not stop the server or MPD; only the explicit Stop button does.

## Kept from 1.0.5

- 24-bit and float32 streams are converted and played at the stream's own
  rate; the status line and notification show the real stream format.
- Source switching, flush, drain, and teardown no longer stall the protocol
  thread, and stale audio is dropped within milliseconds.
- The advertised sink uses the device's native output rate.

## Known limits

- Direct USB output supports UAC2 stereo PCM devices with an explicit feedback
  endpoint; other DACs use the Android fallback. Mono streams are sent as dual-mono
  stereo.
- The fallback path plays through a 16-bit `AudioTrack`; float32 and 24-bit input
  are converted there, not passed through bit-exact.
- `adb reboot` and power loss bypass the Android framework, so the shutdown
  receiver never runs. The boot receiver disables a stale MPD output when the
  device starts, or the next app start does it when broadcasts stay blocked
  (for example after a force-stop).
- **Start at boot** needs the TV firmware to deliver `BOOT_COMPLETED`. Some
  Hisense/Android TV builds suppress it for sideloaded apps; PulseMPD must
  also be allowed in the TV's auto-start/startup manager.

## Install

Download `pulsempd-1.1.5-release.apk` and sideload it. The app requires
Android 8.0 (API 26) or later.
