# PulseMPD Features

PulseMPD turns an Android phone or TV into an MPD audio endpoint with a single
adaptive screen and a foreground service for background playback.

## Interface

- One screen for status, now playing, transport, backend selection, endpoints,
  and settings.
- Adapts to phone, tablet, TV, portrait, and landscape layouts; always dark.
- Shows server status, resolved LAN hostname or IP and local port under local
  address (for example `hisense:4713`), connected client and stream format, MPD
  now playing/status, and an optional USB DAC label with model name. The status
  card is neutral while listening for a client and green with the client name and
  stream format when one is connected; only one client is allowed at a time.
- USB label is green while direct USB is connected or playing and grey while
  Android audio is in use.
- Compact row above the backend choice evenly spaces a muted **MPD output**
  switch, the **Remote service** checkbox (text before checkbox), and the
  **Start at boot** checkbox; in portrait, **MPD output** centers on its own line
  with the two checkboxes below and wraps further if needed. The header **BT**
  indicator before **USB** is dim when off/unavailable, bright when ready, or
  green when connected to a Bluetooth speaker/headset; it opens no settings.
- A small muted version label (for example `v1.1.5`) sits beside the **PulseMPD**
  title in the header, smaller than the BT/USB indicators.
- D-pad arrows move focus out of settings text fields to the neighboring
  control instead of staying trapped in the field.
- Secondary labels, inactive USB/BT, and disabled controls use muted, dim text.
- Checkboxes and the MPD output switch show a focus outline/fill when selected,
  and selected aluminum buttons use the previous idle brightness while unfocused
  buttons are dimmer. A bright center highlight darkens while a button is pressed.
  **Start/Stop** is the final D-pad selection at the bottom
  and does not wrap back to the settings; D-pad up from the top setting row
  returns to it.
- Settings are editable while stopped and locked while the selected backend is
  active; **Remote service**, **Start at boot**, and **MPD output** stay available
  while active. D-pad/focus order is remote-friendly.

## Zero-config defaults

- MPD server field is `host[:port]`, defaulting to `mpd` (retried as
  `mpd.home.arpa` when needed); the default port `6600` is accepted but hidden
  so `mpd:6600` displays as `mpd`. MPD server and Buffer share one row in
  landscape with extra space between them; in portrait each gets its own
  full-width row.
- The PulseAudio line holds the **MPD output** field: it defaults to just the
  resolved device hostname from reverse DNS. An optional `:port` suffix
  (`hostname:port`) overrides the local PulseAudio port, which otherwise defaults
  to `4713`. HTTP defaults to `mpd` (port 8000, hidden in the field).
- Clearing the MPD server field or entering `null` disables MPD integration while
  keeping the output name; a blank output name also disables it.
- Status prefers verified LAN hostnames over raw IPs and caches them; the local
  address shows the hostname or IP with the active local port.

## Backends

- **PulseAudio:** native PulseAudio protocol server for
  `module-tunnel-sink`; Start/Stop opens/closes the listener and automatically
  enables/disables the configured MPD output.
- **MPD output** switch controls automatic MPD output switching; off, startup
  disables MPD output so another client can claim the single slot. The switch state
  persists for the current app/server session and switches itself off when the
  output is disabled remotely while the server is running. In HTTP mode it is off,
  disabled, and greyed out, and the configured MPD output is disconnected.
- **HTTP source:** plays MPD’s `httpd` stream with Android `MediaPlayer` and platform
  codecs; reports unreachable hosts, timeouts, and stopped streams.
- One PulseAudio client at a time; an external client can play even while MPD
  is stopped.
- HTTP mode leaves PulseAudio/USB direct output unused.

## Playback and buffering

- Bounded incoming PCM queue decouples network reads from audio output;
  **Buffer (ms)** is tunable from 0–3000 ms (default 2000).
- Network reads never wait on the audio writer; oldest queued audio is dropped
  if output falls behind.
- PulseAudio write credit refills from wall-clock time, so a stalled, muted, or
  disabled output never backpressures the tunnel or affects MPD’s other
  endpoints.
- Volume/mute apply to the Android `AudioTrack` fallback; direct USB ignores
  them to stay bit-perfect.

## Direct USB DAC

- Compatible UAC2 stereo DACs play directly over `usbfs` isochronous transfers
  at the source sample rate, bypassing Android’s mixer and resampling.
- Integer formats are converted to 32-bit PCM; mono is duplicated to stereo.
- Direct USB is used for streams at 44.1 kHz and above when supported.
- Direct USB uses a 500 ms ring buffer and an audio-priority refill thread so
  heavy Kodi video/audio decoding does not starve the DAC stream.
- Android audio routing is left untouched on every device. PulseMPD does not
  change the selected system output, set a preferred fallback device, or use
  vendor-specific routing. Sub-44.1 kHz and otherwise ineligible streams use
  Android’s media stack with Android’s normal output selection.
- Stopping playback or exiting closes direct USB sinks so the kernel
  `snd-usb-audio` driver is restored.
- While direct USB owns the DAC, Android/Kodi audio remains on whatever output
  Android selects, such as SPDIF when USB audio routing is disabled in Android
  Developer options.
- Direct USB playback releases Android audio focus and ignores focus losses, so
  Kodi or TV UI sounds cannot interrupt the DAC stream or disable MPD's output.
  Their audio remains on Android’s selected output while direct USB plays.
- Stopping or pausing MPD closes the direct USB sink even if the PulseAudio
  stream stays connected; the PulseMPD server and MPD connection stay alive,
  and no system audio route is saved or restored.

## MPD and audio focus

- Play/Stop, Prev, and Next work whenever MPD is configured, even with the
  PulseAudio server stopped.
- Audio focus is held while MPD or a PulseAudio client plays through Android
  `AudioTrack`, and released while direct USB owns the DAC.
- If another app (for example Kodi) takes focus during `AudioTrack` playback,
  PulseMPD disables the MPD output, keeps the server listening, and releases
  local playback.
- When focus returns and audio is quiet, PulseMPD re-enables MPD output,
  restores focus, and resumes playback if MPD paused.
- Direct USB playback is uninterrupted: Kodi/TV UI audio remains on Android’s
  selected output and MPD's output stays enabled while direct USB plays.

## Controls

- Touch, mouse, and D-pad: on-screen Play/Stop, Prev, Next.
- TV remote and media buttons: play/pause, stop, next/previous.
- Keyboard: Space toggles the server; P/N previous/next; S play/stop.
- Android media session plus media-button receiver provide background and
  Bluetooth fallbacks.
- Optional accessibility key filter retains transport keys while another app
  is in front; with `WRITE_SECURE_SETTINGS` it arms/disarms automatically and
  preserves other accessibility services.
- Back with the server running leaves server and remote control active; Back
  with the server stopped exits and releases them.

## Background and recovery

- Foreground service with ongoing notification, partial wake lock, and Wi-Fi lock
  while active.
- A wanted server survives a process kill or app update within the same boot via
  sticky service restart or the optional accessibility binding. A full reboot clears
  the wanted state, so the server starts after boot only when **Start at boot** is
  enabled.
- Start at boot restores the saved backend where TV firmware allows it.
- Saved MPD-output state disables stale outputs after an unclean exit.
- Shutdown/reboot broadcasts disable MPD and release the accessibility filter.
- Settings and backend choice persist across restarts and app updates.

## Limits

- Android 8.0 (API 26) or newer.
- Direct USB requires UAC2 stereo PCM with a 32-bit subslot, isochronous OUT
  endpoint, explicit feedback endpoint, and writable sample rate.
- Android fallback uses 16-bit `AudioTrack`; float32/24-bit are converted there.
- HTTP playback uses platform codecs (FLAC supported on Android 8+).
- Some TV firmware blocks boot delivery or auto-start for sideloaded apps.
