# Helper scripts

These scripts are optional host-side helpers for PulseMPD and MPD.

## `pulsempd-tunnel.sh`

Connects the local PulseAudio/PipeWire server to a PulseMPD TCP sink using
`module-tunnel-sink`, makes the tunnel the default sink, and remembers the
previous default so `--disable` can restore it.

```bash
./scripts/pulsempd-tunnel.sh [HOST[:PORT]]
./scripts/pulsempd-tunnel.sh --nodefault [HOST[:PORT]]
./scripts/pulsempd-tunnel.sh --disable
```

It defaults to `hisense:4713`. Override the target with `HOST[:PORT]` or
`PULSEMPD_SERVER`. `--nodefault` creates the sink without changing the current
default sink.

The tunnel buffer defaults to 1000 ms and reconnects every 1000 ms on PipeWire.
On PipeWire it also requests a 96 kHz `float32le` tunnel sink by default so
DAW streams (such as Ardour's `network-send` at 96 kHz float32) are not forced
through a 48 kHz S16 bottleneck. Set the format and rate to match your host
audio graph when needed:

```bash
PULSEMPD_LATENCY_MS=1500 ./scripts/pulsempd-tunnel.sh
PULSEMPD_RECONNECT_MS=2000 ./scripts/pulsempd-tunnel.sh
PULSEMPD_RATE=48000 PULSEMPD_FORMAT=s16le ./scripts/pulsempd-tunnel.sh
```

Rerunning the script reloads the tunnel with the new settings. `--disable`
moves active streams back to the previous default sink and unloads the tunnel.
Requires `pactl` and a running local PulseAudio or PipeWire Pulse-compatible
server.

## `pinger.sh`

Long-running MPD output watchdog for a Gentoo OpenRC host. It tracks enabled
MPD outputs whose names look like hostnames, pings each host every 30 seconds,
and disables an output after two consecutive ping failures. If MPD becomes
unresponsive while disabling an output, it sends `SIGCONT` to the `mpd` process
and retries the disable. Pending disables are persisted across runs.

The script expects to run as the `mpd` user and uses hardcoded paths:

- State: `/var/lib/mpd/.mpd/mpc-monitor.*`
- Log: `/var/log/mpd/mpc-monitor.log`

It requires `mpc`, `ping`, `pgrep`, `flock`, and `timeout`. Only one instance
runs at a time via a lock file.
