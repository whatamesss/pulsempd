# Helper scripts

These scripts are optional host-side helpers for PulseMPD and MPD.

## `pulsempd-tunnel.sh`

Connects the local PulseAudio/PipeWire server to a PulseMPD TCP sink using
`module-tunnel-sink`, makes the tunnel the default sink, and remembers the
previous default so `--disable` can restore it.

```bash
./scripts/pulsempd-tunnel.sh [OPTIONS] [HOST[:PORT]]
./scripts/pulsempd-tunnel.sh --nodefault [OPTIONS] [HOST[:PORT]]
./scripts/pulsempd-tunnel.sh --disable

./scripts/pulsempd-tunnel.sh --rate 24/96
./scripts/pulsempd-tunnel.sh --rate 48 --format s16le
./scripts/pulsempd-tunnel.sh --rate 96k --format s24-32le
```

It defaults to `hisense:4713`. Override the target with `HOST[:PORT]` or
`PULSEMPD_SERVER`. `--nodefault` creates the sink without changing the current
default sink.

The tunnel buffer defaults to 1000 ms and reconnects every 1000 ms on PipeWire.
On PipeWire it requests a 48 kHz `s32le` tunnel sink by default, so PipeWire
resamples sources to that output rate. Pass `--rate` with the source rate to
avoid resampling, for example 96 kHz for a 96 kHz Ardour session. Set the
format and rate with `--format` and `--rate`:

- `--rate 48`, `--rate 48k`, `--rate 96000`, `--rate 96k`
- `--rate 44.1`, `--rate 44.1k`, `--rate 44100` for 44.1 kHz CD rate
- `--format s32le` (default), `s24le`, `s24-32le`, `s16le`, `float32le`
- Big-endian variants: `s16be`, `s24be`, `s24-32be`, `s32be`, `float32be`
- Short format aliases: `16`, `24`, `32`, `float`
- `--rate 16/44.1` sets `s16le` at 44.1 kHz
- `--rate 24/44.1` sets `s24le` at 44.1 kHz
- `--rate 24/96` sets `s24le` at 96 kHz
- `s24_32le` is accepted and passed to PipeWire as `s24-32le`

`float32le` matches PipeWire's internal graph format and avoids a host-side
float-to-integer conversion; `s32le` keeps the tunnel in the same integer
format as the USB DAC path.

```bash
PULSEMPD_LATENCY_MS=1500 ./scripts/pulsempd-tunnel.sh
PULSEMPD_RECONNECT_MS=2000 ./scripts/pulsempd-tunnel.sh
./scripts/pulsempd-tunnel.sh --rate 48 --format s16le
./scripts/pulsempd-tunnel.sh --rate 44.1
./scripts/pulsempd-tunnel.sh --rate 44.1 --format s16le
./scripts/pulsempd-tunnel.sh --rate 16/44.1
./scripts/pulsempd-tunnel.sh --rate 24/44.1
./scripts/pulsempd-tunnel.sh --rate 24/96
```

Rerunning the script reloads the tunnel with the new settings. `--disable`
moves active streams back to the previous default sink and unloads the tunnel.
Requires `pactl` and a running local PulseAudio or PipeWire Pulse-compatible
server.

## `mpc-monitor.sh`

Long-running MPD output watchdog for a Gentoo OpenRC host. While MPD is
playing, every enabled output named after a host must have an ESTABLISHED TCP
connection from the MPD host to that host's PulseMPD port (default `4713`) and
the host must answer an ICMP ping. The socket check runs every 5 seconds; the
ping catches a directly powered-off Android device whose TCP socket would
otherwise remain ESTABLISHED until kernel retransmission timeout. A newly
enabled output whose host is reachable gets one check interval to establish its
tunnel before failures are enforced, so a boot/restart race does not disable a
healthy device. An unreachable host is still disabled immediately, then any
failed check disables the output. Pending disables are persisted across runs
and retried until MPD accepts them.

The monitor reconnects automatically after MPD restarts and allows a short
startup grace period (two check intervals) for outputs to reconnect before
enforcing the tunnel check. If started as root it repairs root-owned monitor
files and then fully replaces itself with the `mpd` user process, preferring
`setpriv` and falling back to `chpst`, `runuser`, or `su`. It refuses to keep
running as root if no drop method works. Startup and runtime failures are
written to the log file as well as standard error, and `SIGHUP` is ignored so a
terminal closing does not stop the monitor.

`MPD_HOST` (default `mpd`), `PULSE_PORT` (default `4713`), and `MPD_USER`
(default `mpd`) can be overridden in the environment. `-v`/`--verbose` also
prints log lines to standard output.

The script defaults to paths under the `mpd` user's state and log directories:

- State: `/var/lib/mpd/.mpd/mpc-monitor.*`
- Log: `/var/log/mpd/mpc-monitor.log`

`STATE_DIR` and `LOGFILE` can override those paths. It requires Bash 4+,
`getent`, `awk`, `mpc`, `ping`, `flock`, and `timeout`; socket inspection uses
`ss` when available, otherwise `netstat` or `/proc/net/tcp`. When invoked as
root, one of `setpriv`, `chpst`, `runuser`, or `su` must be available to drop
privileges. Only one instance runs at a time via a lock file.
