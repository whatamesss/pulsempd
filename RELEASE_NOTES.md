# PulseServer for Android 1.0.6

Adds a now-playing line and TV remote control for MPD.

## New

- **Now playing** — while the server is listening, the main screen polls MPD
  and shows the current track, artist, elapsed/total time, and whether it is
  playing, paused, or stopped. The line is hidden unless MPD is configured and
  stays idle while the server is stopped.
- **Clean stream labels** — an artist already named in the title is not
  repeated, stream titles are cut at `#`, HTML-ish tags such as `<b>` are
  stripped, and live streams no longer show a bogus `0:00` duration.
- **Station** — internet streams get their station appended at the end: MPD's
  `Name` tag first, then the station id in the URL `#` fragment, then the
  stream host. Long lines run off the screen edge instead of being ellipsized.
- **Remote control** — the TV remote's transport buttons control MPD: play,
  pause, stop, and next/previous via fast-forward, rewind, skip, or the channel
  buttons. Play never pauses. The main screen handles the keys directly, with
  an Android media session as the background and Bluetooth fallback. The
  commands are active while the server runs.

## Kept from 1.0.5

- 24-bit and float32 streams are converted and played at the stream's own
  rate; the status line and notification show the real stream format.
- Source switching, flush, drain, and teardown no longer stall the protocol
  thread, and stale audio is dropped within milliseconds.
- The advertised sink uses the device's native output rate.

## Known limits

- Audio is played back through a 16-bit `AudioTrack`; float32 and 24-bit
  input are converted, not passed through bit-exact.
- `adb reboot` and power loss bypass the Android framework, so the shutdown
  receiver never runs. MPD is cleaned up on the next app start instead.
- **Start at boot** needs the TV firmware to deliver `BOOT_COMPLETED`. Some
  Hisense/Android TV builds suppress it for sideloaded apps; PulseServer must
  also be allowed in the TV's auto-start/startup manager.

## Install

Download `pulseserver-1.0.6-release.apk` and sideload it. The app requires
Android 8.0 (API 26) or later.
