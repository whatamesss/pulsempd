#!/bin/bash

# ============================================================
# MPD OUTPUT MONITOR (passive tunnel check)
# Gentoo OpenRC - runs as user mpd
#
# While MPD is playing, each enabled output named after a host must have an
# ESTABLISHED TCP connection from this machine to that host's PulseMPD port.
# A dead phone often leaves that socket ESTABLISHED until TCP retransmission
# times out, so an active ICMP probe checks that the peer is still reachable.
# A failed check disables the output, except that a newly enabled output whose
# host is reachable gets one interval to establish its tunnel first so a
# boot/restart race cannot immediately disable a healthy device. An unreachable
# host is still disabled immediately to keep MPD from blocking on its socket.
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
MPD_DOWN_LOG_INTERVAL="${MPD_DOWN_LOG_INTERVAL:-60}"
[[ "$MPD_DOWN_LOG_INTERVAL" =~ ^[0-9]+$ ]] || MPD_DOWN_LOG_INTERVAL=60

STATE_DIR="${STATE_DIR:-/var/lib/mpd/.mpd}"
LOCKFILE="$STATE_DIR/mpc-monitor.lock"
PENDING="$STATE_DIR/mpc-monitor.pending"
LOGFILE="${LOGFILE:-/var/log/mpd/mpc-monitor.log}"

VERBOSE=0

fatal() {
    local line
    printf 'mpc-monitor: %s\n' "$*" >&2
    line="$(date '+%F %T') mpc-monitor: $*"
    mkdir -p "$(dirname "$LOGFILE")" 2>/dev/null || true
    printf '%s\n' "$line" >> "$LOGFILE" 2>/dev/null || true
    exit 1
}

for arg in "$@"; do
    case "$arg" in
        -v|--verbose) VERBOSE=1 ;;
        *)
            fatal "unknown option: $arg (use -v/--verbose)"
            ;;
    esac
done

# ============================================================
# Privilege drop
# ============================================================

if [[ ${EUID:-$(id -u)} -eq 0 ]]; then
    if [[ "${MPC_MONITOR_DROPPED:-0}" == "1" ]]; then
        fatal "privilege drop did not take effect; refusing to continue as root"
    fi
    if ! id "$MPD_USER" >/dev/null 2>&1; then
        fatal "user '$MPD_USER' does not exist"
    fi

    MPD_GROUP=$(id -gn "$MPD_USER") || fatal "cannot resolve group for '$MPD_USER'"
    MPD_HOME=$(getent passwd "$MPD_USER" | awk -F: '{ print $6 }')
    [[ -n "$MPD_HOME" ]] || MPD_HOME="/var/lib/mpd"
    SCRIPT_PATH=$(readlink -f -- "$0" 2>/dev/null || printf '%s' "$0")
    if [[ ! -x "$SCRIPT_PATH" ]]; then
        fatal "script is not executable by $MPD_USER: $SCRIPT_PATH"
    fi

    # Repair files left root-owned by an earlier root invocation, then create
    # them as mpd below.
    mkdir -p "$STATE_DIR" "$(dirname "$LOGFILE")" ||
        fatal "cannot create state/log directories"
    chown "$MPD_USER:$MPD_GROUP" "$STATE_DIR" ||
        fatal "cannot chown $STATE_DIR to $MPD_USER"
    for path in "$LOCKFILE" "$PENDING" "$LOGFILE"; do
        touch "$path" || fatal "cannot create $path"
        chown "$MPD_USER:$MPD_GROUP" "$path" ||
            fatal "cannot chown $path to $MPD_USER"
    done
    shopt -s nullglob
    for path in "$STATE_DIR"/mpc-monitor.pending.tmp.*; do
        chown "$MPD_USER:$MPD_GROUP" "$path" ||
            fatal "cannot chown $path to $MPD_USER"
    done
    shopt -u nullglob

    # Prefer setpriv because it replaces this process in place and initializes
    # the target user's groups without leaving a root parent behind. Probe it
    # before exec'ing so a missing/broken option can fall back cleanly.
    if command -v setpriv >/dev/null 2>&1; then
        if setpriv --reuid="$MPD_USER" --regid="$MPD_GROUP" \
            --init-groups -- true >/dev/null 2>&1; then
            exec env MPC_MONITOR_DROPPED=1 HOME="$MPD_HOME" USER="$MPD_USER" \
                LOGNAME="$MPD_USER" setpriv --reuid="$MPD_USER" \
                --regid="$MPD_GROUP" --init-groups -- "$SCRIPT_PATH" "$@"
        fi
        if setpriv --reuid="$MPD_USER" --regid="$MPD_GROUP" \
            --clear-groups -- true >/dev/null 2>&1; then
            exec env MPC_MONITOR_DROPPED=1 HOME="$MPD_HOME" USER="$MPD_USER" \
                LOGNAME="$MPD_USER" setpriv --reuid="$MPD_USER" \
                --regid="$MPD_GROUP" --clear-groups -- "$SCRIPT_PATH" "$@"
        fi
    fi

    if command -v chpst >/dev/null 2>&1 &&
        chpst -u "$MPD_USER" true >/dev/null 2>&1; then
        exec env MPC_MONITOR_DROPPED=1 HOME="$MPD_HOME" USER="$MPD_USER" \
            LOGNAME="$MPD_USER" chpst -u "$MPD_USER" "$SCRIPT_PATH" "$@"
    fi

    if command -v runuser >/dev/null 2>&1 &&
        runuser -u "$MPD_USER" -- true >/dev/null 2>&1; then
        exec env MPC_MONITOR_DROPPED=1 HOME="$MPD_HOME" USER="$MPD_USER" \
            LOGNAME="$MPD_USER" runuser -u "$MPD_USER" -- "$SCRIPT_PATH" "$@"
    fi

    if command -v su >/dev/null 2>&1 &&
        su -s /bin/bash -c true "$MPD_USER" >/dev/null 2>&1; then
        quoted_script=$(printf '%q' "$SCRIPT_PATH")
        quoted_args=""
        for arg in "$@"; do
            printf -v quoted_arg '%q' "$arg"
            quoted_args+=" $quoted_arg"
        done
        printf -v drop_env 'MPC_MONITOR_DROPPED=1 HOME=%q USER=%q LOGNAME=%q' \
            "$MPD_HOME" "$MPD_USER" "$MPD_USER"
        exec su -s /bin/bash -c \
            "exec env $drop_env $quoted_script$quoted_args" "$MPD_USER"
    fi

    fatal "no working privilege-drop tool for '$MPD_USER' (tried setpriv, chpst, runuser, su)"
fi

if [[ $(id -u) -eq 0 ]]; then
    fatal "refusing to continue as root"
fi

declare -A IP_CACHE=()
declare -A PREVIOUS_HOSTS=()
ENABLED_HOSTS=()
TUNNELS=""

# ============================================================
# Initialization
# ============================================================

if ! mkdir -p "$STATE_DIR" 2>/dev/null; then
    fatal "cannot create state directory $STATE_DIR"
fi

if ! touch "$PENDING" 2>/dev/null; then
    fatal "cannot write $PENDING (root-owned from an earlier run? run once as root or chown it to $MPD_USER)"
fi

if ! touch "$LOGFILE" 2>/dev/null; then
    fatal "cannot write $LOGFILE (root-owned from an earlier run? run once as root or chown it to $MPD_USER)"
fi

for cmd in getent awk mpc flock timeout ping; do
    if ! command -v "$cmd" >/dev/null 2>&1; then
        fatal "$cmd is required"
    fi
done

if ! command -v ss >/dev/null 2>&1 &&
    ! command -v netstat >/dev/null 2>&1 &&
    [ ! -r /proc/net/tcp ]; then
    fatal "ss, netstat, or readable /proc/net/tcp is required"
fi

if ! exec 9>"$LOCKFILE"; then
    fatal "cannot open lock file $LOCKFILE"
fi

if ! flock -n 9; then
    fatal "another instance is already running (lock $LOCKFILE)"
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
trap '' HUP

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
    # Do not put `--` before the mpc command: this mpc version treats it as
    # part of a following command argument and `disable <output>` then fails.
    # Host names are validated to start with an alphanumeric character.
    timeout -k 2 "$MPC_TIMEOUT" mpc -h "$MPD_HOST" "$@" 2>&1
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
    local output
    output=$(mpc_cmd status) || return 2
    [[ "$output" == *"[playing]"* ]]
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

read_tunnels() {
    local output
    if command -v ss >/dev/null 2>&1; then
        if ss -Htn state established "( dport = :$PULSE_PORT )" 2>/dev/null; then
            return 0
        fi
    fi
    if command -v netstat >/dev/null 2>&1 && output=$(netstat -tn 2>/dev/null); then
        awk -v port="$PULSE_PORT" '
            $6 == "ESTABLISHED" {
                split($5, peer, ":")
                if (peer[length(peer)] == port) print $5
            }
        ' <<< "$output"
        return 0
    fi
    if [ -r /proc/net/tcp ]; then
        while read -r _ _ remote state _; do
            [ "$state" = "01" ] || continue
            port_hex=${remote#*:}
            hex=${remote%:*}
            [ "${#hex}" -eq 8 ] || continue
            port=$((16#$port_hex))
            [ "$port" -eq "$PULSE_PORT" ] || continue
            printf '%d.%d.%d.%d:%d\n' \
                "$((16#${hex:6:2}))" "$((16#${hex:4:2}))" \
                "$((16#${hex:2:2}))" "$((16#${hex:0:2}))" "$port"
        done < /proc/net/tcp
        return 0
    fi
    return 1
}

# True when captured tunnel output has a connection whose peer is ip:PULSE_PORT.
# `ss -Htn` has no State column, so match any field rather than a fixed column.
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
    local result line disabled=0 outputs=""

    result=$(mpc_cmd disable "$host")
    # mpc exits 0 even for MPD errors such as "no such output", so confirm the
    # output state from MPD before treating the disable as successful.
    if outputs=$(mpc_cmd outputs); then
        while IFS= read -r line; do
            if [[ "$line" =~ ^Output[[:space:]]+[0-9]+[[:space:]]+\(([^()]+)\)[[:space:]]+is[[:space:]]+disabled$ ]] &&
                [[ "${BASH_REMATCH[1]}" == "$host" ]]; then
                disabled=1
                break
            fi
        done <<< "$outputs"
    fi

    if [ "$disabled" -eq 1 ]; then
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
    local host ip reason playing_status
    local -a newly_enabled=("$@")

    mpd_playing
    playing_status=$?
    if [ "$playing_status" -eq 2 ]; then
        if [ "$MPD_STATUS_DOWN" -eq 0 ]; then
            log "ERROR: MPD status unavailable; checking tunnels while MPD is unhealthy"
            MPD_STATUS_DOWN=1
        fi
    else
        MPD_STATUS_DOWN=0
        if [ "$playing_status" -ne 0 ]; then
            return 0
        fi
    fi

    if ! TUNNELS=$(read_tunnels); then
        log "ERROR: tunnel table read failed; check skipped"
        return 1
    fi

    for host in "${ENABLED_HOSTS[@]}"; do
        valid_host "$host" || continue

        ip=$(host_ip "$host")
        if [ -z "$ip" ]; then
            reason="unresolved host"
        elif ! host_reachable "$ip"; then
            reason="host unreachable (powered off or off network)"
        elif ! tunnel_up "$ip"; then
            if [[ " ${newly_enabled[*]} " == *" $host "* ]]; then
                log "GRACE: $host newly enabled; waiting ${INTERVAL}s for its tunnel"
                continue
            fi
            reason="no PulseMPD TCP tunnel"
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
MPD_DOWN_SINCE=0
MPD_STATUS_DOWN=0
GRACE_LOGGED=0
HAVE_HOST_SNAPSHOT=0

log "MPD output monitor started (MPD $MPD_HOST, interval ${INTERVAL}s)"

while true; do

    if read_enabled_hosts; then
        if [[ "$MPD_DOWN" -eq 1 ]]; then
            log "MPD reachable again"
            MPD_DOWN=0
            MPD_DOWN_SINCE=0
        fi

        NEWLY_ENABLED_HOSTS=()
        if [[ "$HAVE_HOST_SNAPSHOT" -eq 1 ]]; then
            for host in "${ENABLED_HOSTS[@]}"; do
                if [[ -z "${PREVIOUS_HOSTS[$host]:-}" ]]; then
                    NEWLY_ENABLED_HOSTS+=("$host")
                fi
            done
        fi
        HAVE_HOST_SNAPSHOT=1
        PREVIOUS_HOSTS=()
        for host in "${ENABLED_HOSTS[@]}"; do
            PREVIOUS_HOSTS["$host"]=1
        done

        process_pending

        uptime=$(mpd_uptime_seconds) || uptime=""
        if [[ -n "$uptime" && "$uptime" -lt "$MPD_START_GRACE" ]]; then
            if [[ "$GRACE_LOGGED" -eq 0 ]]; then
                log "MPD started ${uptime}s ago; waiting ${MPD_START_GRACE}s for outputs to reconnect"
                GRACE_LOGGED=1
            fi
        else
            GRACE_LOGGED=0
            check_tunnels "${NEWLY_ENABLED_HOSTS[@]}"
        fi
    else
        if [[ "$MPD_DOWN" -eq 0 ]]; then
            log "MPD unavailable; retrying"
            MPD_DOWN=1
            MPD_DOWN_SINCE=$(date +%s)
        else
            now=$(date +%s)
            if (( now - MPD_DOWN_SINCE >= MPD_DOWN_LOG_INTERVAL )); then
                log "MPD still unavailable; waiting to retry"
                MPD_DOWN_SINCE=$now
            fi
        fi
    fi

    sleep "$INTERVAL" &
    SLEEP_PID=$!
    wait "$SLEEP_PID"
    SLEEP_PID=""

done
