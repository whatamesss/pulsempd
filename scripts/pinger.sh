#!/bin/bash

# ============================================================
# MPD OUTPUT MONITOR
# Gentoo OpenRC - runs as user mpd
# ============================================================

INTERVAL=30
PING_TIMEOUT=2
MPC_TIMEOUT=5
RECOVERY_WAIT=2

MPD_HOST="mpd"
MPD_USER="mpd"

STATE_DIR="/var/lib/mpd/.mpd"
LOCKFILE="$STATE_DIR/mpc-monitor.lock"
STATEFILE="$STATE_DIR/mpc-monitor.hosts"
PENDING="$STATE_DIR/mpc-monitor.pending"
LOGFILE="/var/log/mpd/mpc-monitor.log"

# ============================================================
# Initialization
# ============================================================

mkdir -p "$STATE_DIR" || exit 1

touch "$STATEFILE" "$PENDING" || exit 1

# Log only significant events.
if ! touch "$LOGFILE" 2>/dev/null; then
    exit 1
fi

exec 9>"$LOCKFILE" || exit 1

if ! flock -n 9; then
    exit 1
fi

# Clean shutdown.
trap 'exit 0' TERM INT

# ============================================================
# Logging
# ============================================================

log() {
    echo "$(date '+%F %T') $*" >> "$LOGFILE"
}

# ============================================================
# MPD command wrapper
# ============================================================

mpc_cmd() {
    timeout "$MPC_TIMEOUT" mpc -h "$MPD_HOST" "$@" 2>&1
}

# ============================================================
# Host validation
# ============================================================

valid_host() {
    [[ "$1" =~ ^[a-zA-Z0-9._-]+$ ]]
}

# ============================================================
# Persistent host operations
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

remove_host() {
    local host="$1"
    local tmp="$STATEFILE.tmp.$$"

    grep -Fvx -- "$host" "$STATEFILE" > "$tmp" || true
    mv -f "$tmp" "$STATEFILE"
}

# ============================================================
# MPD responsiveness
# ============================================================

mpd_responding() {
    mpc_cmd outputs >/dev/null 2>&1
}

# ============================================================
# Recover unresponsive MPD connection
# ============================================================

recover_mpd_connection() {
    local pid

    pid=$(pgrep -u "$MPD_USER" -x mpd | head -n 1)

    if [ -z "$pid" ]; then
        log "ERROR: MPD process not found."
        return 1
    fi

    log "MPD unresponsive. Sending SIGCONT to PID $pid."

    if ! kill -CONT "$pid" 2>/dev/null; then
        log "ERROR: Unable to signal MPD."
        return 1
    fi

    sleep "$RECOVERY_WAIT"

    if mpd_responding; then
        log "MPD responding after SIGCONT."
        return 0
    fi

    log "ERROR: MPD remains unresponsive."
    return 1
}

# ============================================================
# Disable failed output
# ============================================================

disable_host() {
    local host="$1"
    local result
    local status

    result=$(mpc_cmd disable "$host")
    status=$?

    if [ "$status" -eq 0 ]; then
        log "DISABLED: $host"
        remove_host "$host"
        remove_pending "$host"
        return 0
    fi

    # Determine whether MPD itself is responsive.
    if mpd_responding; then
        log "ERROR: Disable failed for $host; MPD is responding: $result"
        return 1
    fi

    log "MPD unresponsive while disabling $host."

    if ! recover_mpd_connection; then
        log "ERROR: Recovery failed for $host. Keeping pending entry."
        return 1
    fi

    # Retry after recovery.
    result=$(mpc_cmd disable "$host")
    status=$?

    if [ "$status" -eq 0 ]; then
        log "DISABLED after recovery: $host"
        remove_host "$host"
        remove_pending "$host"
        return 0
    fi

    log "ERROR: Second disable attempt failed for $host: $result"
    return 1
}

# ============================================================
# Process pending disables
# ============================================================

process_pending() {
    local host
    local hosts=()

    mapfile -t hosts < "$PENDING"

    for host in "${hosts[@]}"; do
        valid_host "$host" || continue
        disable_host "$host"
    done
}

# ============================================================
# Refresh enabled host tally
# ============================================================

refresh_hosts() {
    local output
    local status
    local line
    local host
    local tmp
    local hosts=()

    output=$(mpc_cmd outputs)
    status=$?

    if [ "$status" -ne 0 ]; then
        return 1
    fi

    while IFS= read -r line; do

        [[ "$line" == *enabled* ]] || continue

        # Accept exactly ONE pair of parentheses.
        if [[ "$line" =~ ^Output[[:space:]]+[0-9]+[[:space:]]+\(([a-zA-Z0-9._-]+)\)[[:space:]]+is[[:space:]]+enabled$ ]]; then
            host="${BASH_REMATCH[1]}"
        else
            # Ignore malformed output names.
            continue
        fi

        # Avoid duplicate hosts.
        if [[ ! " ${hosts[*]} " =~ " ${host} " ]]; then
            hosts+=("$host")
        fi

    done <<< "$output"

    tmp="$STATEFILE.tmp.$$"

    printf '%s\n' "${hosts[@]}" > "$tmp" || return 1

    if ! mv -f "$tmp" "$STATEFILE"; then
        rm -f "$tmp"
        return 1
    fi

    return 0
}

# ============================================================
# Main monitoring loop
# ============================================================

while true; do

    # Process previously failed disables.
    process_pending

    # Refresh tally when MPD responds.
    if ! refresh_hosts; then
        # Keep previous tally untouched.
        :
    fi

    # Load saved enabled hosts.
    HOSTS=()
    mapfile -t HOSTS < "$STATEFILE"

    for host in "${HOSTS[@]}"; do

        valid_host "$host" || continue

        # Skip hosts already awaiting disable.
        if grep -Fxq -- "$host" "$PENDING"; then
            continue
        fi

        # First ping.
        if ping -c 1 -W "$PING_TIMEOUT" "$host" >/dev/null 2>&1; then
            continue
        fi

        # Immediate second ping.
        if ping -c 1 -W "$PING_TIMEOUT" "$host" >/dev/null 2>&1; then
            continue
        fi

        # Two consecutive failures.
        log "HOST UNREACHABLE: $host (two consecutive ping failures)"

        # Persist pending entry before disabling.
        if ! add_pending "$host"; then
            log "ERROR: Cannot save pending disable for $host"
            continue
        fi

        disable_host "$host"

    done

    sleep "$INTERVAL"

done

