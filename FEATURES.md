# PulseMPD Features

PulseMPD turns an Android phone or TV into an MPD audio endpoint with a single
adaptive screen and a background foreground service.

## Interface

- One screen for status, now playing, transport, backend selection, endpoints,
  and settings.
- Adapts to phone, tablet, TV, portrait, and landscape layouts; dark by default.
- Shows server status, local address, connected client and stream format, MPD
  now playing/status, and an optional USB DAC label with model name.
- USB label is green while direct USB is connected or playing and grey while
  Android audio is in use.
- Settings are editable while stopped and locked while the selected backend is
  active; D-pad/focus order is remote-friendly.

## Zero-config defaults

- MPD host defaults to `mpd`, retried as `mpd.home.arpa` when needed.
- Default MPD output name comes from the device’s reverse-DNS hostname.
- PulseAudio port defaults to `4713`; HTTP defaults to `mpd:8000`.
- Combined `host[:port]:output` MPD field configures endpoint and output
  together; clearing it or entering `null` disables MPD integration.
- Status prefers verified hostnames over raw IPs and caches them.

## Backends

- **PulseAudio:** native PulseAudio protocol server for
  `module-tunnel-sink`; Start/Stop opens/closes the listener and automatically
  enables/disables the configured MPD output.
- **MPD output** checkbox controls automatic MPD output switching; unchecked,
  startup disables MPD output so another client can claim the single slot.
- **HTTP:** plays MPD’s `httpd` stream with Android `MediaPlayer` and platform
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
- On Hisense TVs with the vendor audio-output service, Android audio-route
  changes run on a separate worker thread, never on the protocol or USB playback
  thread.
- Volume/mute apply to the Android `AudioTrack` fallback; direct USB ignores
  them to stay bit-perfect.

## Direct USB DAC

- Compatible UAC2 stereo DACs play directly over `usbfs` isochronous transfers
  at the source sample rate, bypassing Android’s mixer and resampling.
- Integer formats are converted to 32-bit PCM; mono is duplicated to stereo.
- Direct USB is used for streams at 44.1 kHz and above when supported.
- Direct USB uses a 500 ms ring buffer and an audio-priority refill thread so
  heavy Kodi video/audio decoding does not starve the DAC stream.
- On Hisense TVs with the vendor audio-output service, the Android fallback
  order is attached USB DAC, SPDIF, then TV speaker. Sub-44.1 kHz streams use
  Android’s media stack. Other devices leave Android’s native routing alone,
  preserving HDMI/SPDIF mirroring and Bluetooth A2DP.
- Stopping playback or exiting closes direct USB sinks so the kernel
  `snd-usb-audio` driver is restored.
- On Hisense TVs, while direct USB owns the DAC, Android output switches to
  SPDIF so Kodi/Android media (including AC-3 passthrough) stays audible without
  muting or a mute icon.
- Direct USB playback releases Android audio focus and ignores focus losses, so
  Kodi or TV UI sounds cannot interrupt the DAC stream or disable MPD's output.
  Their audio stays on SPDIF until direct USB ends.
- Stopping or pausing MPD closes the direct USB sink and restores the previous
  Android route even if the PulseAudio stream stays connected; the PulseMPD
  server and MPD connection stay alive, and Kodi can take the DAC/focus.
- Previous Android output is restored when direct USB ends, the DAC
  disconnects, or the server stops; a persisted route is recovered after a
  process kill. If USB is selected when the DAC powers off, audio switches to
  SPDIF.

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
- Direct USB playback is uninterrupted: Kodi/TV UI sounds remain on SPDIF and
  MPD's output stays enabled until direct USB ends.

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

- Foreground service with ongoing notification and partial wake lock.
- Start at boot restores the saved backend where TV firmware allows it.
- Sticky service restart resumes the saved backend after a process kill.
- Optional accessibility binding resumes a wanted server immediately after a
  kill.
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
