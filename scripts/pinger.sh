#!/bin/bash

INTERVAL=60
PING_TIMEOUT=2
VERBOSE=0
LOCKFILE=/var/lib/mpd/.mpd/mpc-monitor.lock

if [ -z "${MPD_HOST:-}" ]; then
    echo "MPD_HOST is not set; trying default 'mpd'" >&2
    MPD_HOST=mpd
fi

# Verbose mode (manual execution)
case "$1" in
    -v|--verbose) VERBOSE=1 ;;
esac

log() {
    [ "$VERBOSE" -eq 1 ] && echo "$(date '+%F %T') $*"
}

# Prevent multiple instances
exec 9>"$LOCKFILE"

if ! flock -n 9; then
    log "Another monitor instance is already running. Exiting."
    exit 1
fi

# Clean shutdown
trap 'log "MPD output monitor stopped"; exit 0' TERM INT
trap 'exit 0' EXIT

log "MPD output monitor started (interval: ${INTERVAL}s)"

while true; do

    log "Querying MPD outputs..."

    output=$(mpc -h "$MPD_HOST" outputs 2>&1)
    mpc_status=$?

    if [ "$mpc_status" -ne 0 ]; then
        log "ERROR: Unable to query MPD: $output"
        sleep "$INTERVAL"
        continue
    fi

    enabled_count=$(grep -c 'enabled' <<< "$output")
    log "MPD returned ${enabled_count} enabled outputs"

    while IFS= read -r line; do

        [[ "$line" == *enabled* ]] || continue

        log "Processing: $line"

        # Accept exactly one pair of parentheses
        if [[ "$line" =~ (^|[[:space:]])\(([^()]*)\)([[:space:]]|$) ]]; then
            host="${BASH_REMATCH[2]}"
        else
            log "Ignoring: no valid single-parenthesis hostname"
            continue
        fi

        # Validate hostname
        if [[ ! "$host" =~ ^[a-zA-Z0-9._-]+$ ]]; then
            log "INVALID hostname ignored: $host"
            continue
        fi

        log "Checking host: $host"

        # First ping
        if ping -c 1 -W "$PING_TIMEOUT" "$host" >/dev/null 2>&1; then
            log "OK: $host responds"
            continue
        fi

        log "WARNING: First ping failed for $host. Retrying immediately..."

        # Immediate second ping
        if ping -c 1 -W "$PING_TIMEOUT" "$host" >/dev/null 2>&1; then
            log "OK: $host responded on second ping. Keeping enabled."
            continue
        fi

        log "FAILED: Two consecutive pings failed for $host."

        # Disable output
        if mpc -h "$MPD_HOST" disable "$host"; then
            log "DISABLED: $host"
        else
            log "ERROR: Could not disable $host"
        fi

    done <<< "$output"

    log "Cycle complete. Sleeping ${INTERVAL} seconds..."

    sleep "$INTERVAL"

done

