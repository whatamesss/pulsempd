#!/bin/bash

# ============================================================
# MPD OUTPUT MONITOR (passive tunnel check)
# Gentoo OpenRC - runs as user mpd
#
# While MPD is playing, each enabled output named after a host must have an
# ESTABLISHED TCP connection from this machine to that host's PulseMPD port.
# A dead phone often leaves that socket ESTABLISHED until TCP retransmission
# times out, so an active ICMP probe checks that the peer is still reachable.
# A failed check disables the output immediately.
#
# Root invocations are re-executed as the mpd user so the monitor never leaves
# root-owned state or log files behind. MPD restarts are retried automatically;
# checks wait briefly after MPD starts so its outputs can reconnect.
# ============================================================

INTERVAL="${INTERVAL:-5}"
MPC_TIMEOUT="${MPC_TIMEOUT:-5}"
PING_TIMEOUT="${PING_TIMEOUT:-1}"
PULSE_PORT="${PULSE_PORT:-4713}"
HOME_DOMAIN="${HOME_DOMAIN:-home.arpa}"
MPD_HOST="${MPD_HOST:-mpd}"
MPD_USER="${MPD_USER:-mpd}"
MPD_START_GRACE="${MPD_START_GRACE:-$((INTERVAL * 2))}"
[[ "$MPD_START_GRACE" =~ ^[0-9]+$ ]] || MPD_START_GRACE=$((INTERVAL * 2))

STATE_DIR="${STATE_DIR:-/var/lib/mpd/.mpd}"
LOCKFILE="$STATE_DIR/mpc-monitor.lock"
PENDING="$STATE_DIR/mpc-monitor.pending"
LOGFILE="${LOGFILE:-/var/log/mpd/mpc-monitor.log}"

VERBOSE=0

for arg in "$@"; do
    case "$arg" in
        -v|--verbose) VERBOSE=1 ;;
        *)
            echo "pinger: unknown option: $arg (use -v/--verbose)" >&2
            exit 2
            ;;
    esac
done

# ============================================================
# Privilege drop
# ============================================================

if [[ ${EUID:-$(id -u)} -eq 0 ]]; then
    if ! id "$MPD_USER" >/dev/null 2>&1; then
        echo "pinger: user '$MPD_USER' does not exist" >&2
        exit 1
    fi
    if ! command -v setpriv >/dev/null 2>&1; then
        echo "pinger: setpriv (util-linux) is required when run as root" >&2
        exit 1
    fi

    MPD_GROUP=$(id -gn "$MPD_USER") || exit 1
    MPD_HOME=$(getent passwd "$MPD_USER" | awk -F: '{ print $6 }')
    [[ -n "$MPD_HOME" ]] || MPD_HOME="/var/lib/mpd"
    SCRIPT_PATH=$(readlink -f -- "$0" 2>/dev/null || printf '%s' "$0")

    # Repair files left root-owned by an earlier root invocation, then create
    # them as mpd below.
    mkdir -p "$STATE_DIR" "$(dirname "$LOGFILE")" || exit 1
    chown "$MPD_USER:$MPD_GROUP" "$STATE_DIR" || exit 1
    for path in "$LOCKFILE" "$PENDING" "$LOGFILE"; do
        touch "$path" || exit 1
        chown "$MPD_USER:$MPD_GROUP" "$path" || exit 1
    done
    shopt -s nullglob
    for path in "$STATE_DIR"/mpc-monitor.pending.tmp.*; do
        chown "$MPD_USER:$MPD_GROUP" "$path" || exit 1
    done
    shopt -u nullglob

    exec env HOME="$MPD_HOME" USER="$MPD_USER" LOGNAME="$MPD_USER" \
        setpriv --reuid="$MPD_USER" --regid="$MPD_GROUP" --init-groups -- \
        "$SCRIPT_PATH" "$@"
fi

declare -A IP_CACHE=()
ENABLED_HOSTS=()
TUNNELS=""

# ============================================================
# Initialization
# ============================================================

if ! mkdir -p "$STATE_DIR" 2>/dev/null; then
    echo "pinger: cannot create state directory $STATE_DIR" >&2
    exit 1
fi

if ! touch "$PENDING" 2>/dev/null; then
    echo "pinger: cannot write $PENDING (root-owned from an earlier run? run once as root or chown it to $MPD_USER)" >&2
    exit 1
fi

if ! touch "$LOGFILE" 2>/dev/null; then
    echo "pinger: cannot write $LOGFILE (root-owned from an earlier run? run once as root or chown it to $MPD_USER)" >&2
    exit 1
fi

for cmd in ss getent awk mpc flock timeout ping; do
    if ! command -v "$cmd" >/dev/null 2>&1; then
        echo "pinger: $cmd is required" >&2
        exit 1
    fi
done

if ! exec 9>"$LOCKFILE"; then
    echo "pinger: cannot open lock file $LOCKFILE" >&2
    exit 1
fi

if ! flock -n 9; then
    echo "pinger: another instance is already running (lock $LOCKFILE)" >&2
    exit 1
fi

SLEEP_PID=""
cleanup() {
    trap - TERM INT
    if [[ -n "$SLEEP_PID" ]]; then
        kill "$SLEEP_PID" 2>/dev/null || true
    fi
    exit 0
}
trap cleanup TERM INT

# ============================================================
# Logging
# ============================================================

log() {
    local line
    line="$(date '+%F %T') $*"
    echo "$line" >> "$LOGFILE"
    if [[ "$VERBOSE" -eq 1 ]]; then
        echo "$line"
    fi
}

# ============================================================
# MPD command wrapper
# ============================================================

mpc_cmd() {
    timeout "$MPC_TIMEOUT" mpc -h "$MPD_HOST" -- "$@" 2>&1
}

# ============================================================
# Host validation
# ============================================================

valid_host() {
    [[ "$1" =~ ^[a-zA-Z0-9][a-zA-Z0-9._-]*$ ]]
}

# ============================================================
# Persistent pending disables
# ============================================================

add_pending() {
    local host="$1"

    valid_host "$host" || return 1

    grep -Fxq -- "$host" "$PENDING" && return 0

    printf '%s\n' "$host" >> "$PENDING"
}

remove_pending() {
    local host="$1"
    local tmp="$PENDING.tmp.$$"

    grep -Fvx -- "$host" "$PENDING" > "$tmp" || true
    mv -f "$tmp" "$PENDING"
}

# ============================================================
# Host addresses
# ============================================================

resolve_ipv4() {
    local name="$1"
    local candidate ip
    local candidates=("$name")

    [[ "$name" == *.* ]] || candidates+=("$name.$HOME_DOMAIN")

    for candidate in "${candidates[@]}"; do
        ip=$(getent ahostsv4 "$candidate" 2>/dev/null | awk 'NR == 1 { print $1 }')
        if [ -n "$ip" ]; then
            printf '%s\n' "$ip"
            return 0
        fi
    done
    return 1
}

# A fresh lookup wins. The last good address is used only while the name
# does not resolve, so a DHCP change is picked up as soon as DNS catches up.
host_ip() {
    local host="$1"
    local ip

    if ip=$(resolve_ipv4 "$host"); then
        IP_CACHE["$host"]="$ip"
    fi
    ip="${IP_CACHE[$host]:-}"
    [ -n "$ip" ] || return 1
    printf '%s\n' "$ip"
}

# ============================================================
# Playback and tunnel state
# ============================================================

mpd_playing() {
    mpc_cmd status | grep -q '\[playing\]'
}

# MPD's human-readable uptime is "D days, H:MM:SS".
mpd_uptime_seconds() {
    local seconds
    seconds=$(mpc_cmd stats | awk -F'[ :,]+' '
        /^Uptime:/ {
            printf "%d\n", $2 * 86400 + $4 * 3600 + $5 * 60 + $6
            exit
        }
    ')
    [[ "$seconds" =~ ^[0-9]+$ ]] || return 1
    printf '%s\n' "$seconds"
}

# True when the captured ss output has a connection whose peer is ip:PULSE_PORT.
# The state-filtered `ss -Htn` output has no State column, so match any field
# rather than assuming a fixed column index.
tunnel_up() {
    local ip="$1"

    awk -v peer="$ip:$PULSE_PORT" '
        {
            for (i = 1; i <= NF; i++) {
                if ($i == peer) {
                    found = 1
                    break
                }
            }
        }
        END { exit !found }
    ' <<< "$TUNNELS"
}

# A powered-off device can leave the TCP tunnel ESTABLISHED until retransmission
# gives up. An active probe makes the kernel resolve/refresh ARP and detects the
# dead peer in about PING_TIMEOUT seconds. The short timeout bounds each check.
host_reachable() {
    local ip="$1"

    ping -n -q -c 1 -W "$PING_TIMEOUT" "$ip" >/dev/null 2>&1
}

# ============================================================
# Enabled outputs
# ============================================================

read_enabled_hosts() {
    local output line host
    local hosts=()

    output=$(mpc_cmd outputs) || return 1

    while IFS= read -r line; do

        [[ "$line" == *enabled* ]] || continue

        # Accept exactly ONE pair of parentheses.
        if [[ "$line" =~ ^Output[[:space:]]+[0-9]+[[:space:]]+\(([a-zA-Z0-9][a-zA-Z0-9._-]*)\)[[:space:]]+is[[:space:]]+enabled$ ]]; then
            host="${BASH_REMATCH[1]}"
        else
            # Ignore malformed output names.
            continue
        fi

        # Avoid duplicate hosts.
        if [[ " ${hosts[*]} " != *" ${host} "* ]]; then
            hosts+=("$host")
        fi

    done <<< "$output"

    ENABLED_HOSTS=("${hosts[@]}")
}

host_enabled() {
    local host

    for host in "${ENABLED_HOSTS[@]}"; do
        [[ "$host" == "$1" ]] && return 0
    done
    return 1
}

# ============================================================
# Disable
# ============================================================

disable_host() {
    local host="$1"
    local result

    if result=$(mpc_cmd disable "$host"); then
        log "DISABLED: $host"
        remove_pending "$host"
    else
        log "ERROR: disable failed for $host; will retry: $result"
        return 1
    fi
}

# Retries disables that failed while MPD was unreachable. Entries whose output
# has since been disabled or removed are dropped.
process_pending() {
    local host
    local hosts=()

    mapfile -t hosts < "$PENDING"

    for host in "${hosts[@]}"; do
        if ! valid_host "$host" || ! host_enabled "$host"; then
            remove_pending "$host"
            continue
        fi
        disable_host "$host"
    done
}

# ============================================================
# Tunnel check
# ============================================================

check_tunnels() {
    local host ip reason

    if ! mpd_playing; then
        return 0
    fi

    if ! TUNNELS=$(ss -Htn state established "( dport = :$PULSE_PORT )" 2>/dev/null); then
        log "ERROR: ss failed; tunnel check skipped"
        return 1
    fi

    for host in "${ENABLED_HOSTS[@]}"; do
        valid_host "$host" || continue

        ip=$(host_ip "$host")
        if [ -z "$ip" ]; then
            reason="unresolved host"
        elif ! tunnel_up "$ip"; then
            reason="no PulseMPD TCP tunnel"
        elif ! host_reachable "$ip"; then
            reason="host unreachable (powered off or off network)"
        else
            continue
        fi

        log "NO TUNNEL: $host unavailable ($reason)"
        if grep -Fxq -- "$host" "$PENDING"; then
            disable_host "$host"
        else
            add_pending "$host" && disable_host "$host"
        fi
    done
}

# ============================================================
# Main monitoring loop
# ============================================================

MPD_DOWN=0
GRACE_LOGGED=0

log "MPD output monitor started (MPD $MPD_HOST, interval ${INTERVAL}s)"

while true; do

    if read_enabled_hosts; then
        if [[ "$MPD_DOWN" -eq 1 ]]; then
            log "MPD reachable again"
            MPD_DOWN=0
        fi

        process_pending

        uptime=$(mpd_uptime_seconds) || uptime=""
        if [[ -n "$uptime" && "$uptime" -lt "$MPD_START_GRACE" ]]; then
            if [[ "$GRACE_LOGGED" -eq 0 ]]; then
                log "MPD started ${uptime}s ago; waiting ${MPD_START_GRACE}s for outputs to reconnect"
                GRACE_LOGGED=1
            fi
        else
            GRACE_LOGGED=0
            check_tunnels
        fi
    elif [[ "$MPD_DOWN" -eq 0 ]]; then
        log "MPD unavailable; retrying"
        MPD_DOWN=1
    fi

    sleep "$INTERVAL" &
    SLEEP_PID=$!
    wait "$SLEEP_PID"
    SLEEP_PID=""

done
