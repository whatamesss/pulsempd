#!/usr/bin/env bash
#
# Connect the local PulseAudio server to a PulseMPD TCP tunnel sink and make
# it the default output. Use --disable to unload the tunnel and restore the
# previous default sink.
#
# Usage:
#   ./pulsempd-tunnel.sh [OPTIONS] [HOST[:PORT]]
#   ./pulsempd-tunnel.sh --disable
#
# The default target is hisense:4713; override it with PULSEMPD_SERVER or pass
# HOST[:PORT] explicitly.

set -euo pipefail

DEFAULT_PORT=4713
DEFAULT_SERVER="${PULSEMPD_SERVER:-hisense:$DEFAULT_PORT}"
SINK_NAME="pulsempd_tunnel"
LATENCY_MS="${PULSEMPD_LATENCY_MS:-1000}"
RECONNECT_MS="${PULSEMPD_RECONNECT_MS:-1000}"
# Default to the host's 48 kHz output rate so PipeWire resamples sources to it.
# Pass --rate (for example --rate 24/96) to match a higher-rate source and let
# PipeWire avoid resampling. S32LE keeps an integer path into the USB DAC by
# default; float32le is available when a floating-point tunnel is preferred.
SINK_RATE="${PULSEMPD_RATE:-48000}"
SINK_FORMAT="${PULSEMPD_FORMAT:-s32le}"
STATE_DIR="${XDG_RUNTIME_DIR:-${TMPDIR:-/tmp}}"
STATE_FILE="$STATE_DIR/pulsempd-tunnel.$UID.state"

info() { printf '%s\n' "$*"; }
die()  { printf 'error: %s\n' "$*" >&2; exit 1; }

usage() {
    cat <<EOF
Usage: ${0##*/} [OPTIONS] [HOST[:PORT]]
       ${0##*/} --disable

Connects the local PulseAudio server to PulseMPD at HOST:PORT (default
hisense:$DEFAULT_PORT) with module-tunnel-sink and makes it the default sink.

Options:
  --rate RATE       PipeWire tunnel sample rate. Accepts 48 or 48k for 48000 Hz,
                    44.1, 44.1k, or 44100 for 44100 Hz, or a full rate such as
                    96000. PipeWire resamples to this output rate unless it
                    matches the source rate. A slash form sets both format and
                    rate, for example 16/44.1, 24/44.1, or 24/96.
  --format FORMAT   PipeWire tunnel sample format, using s24le-style names:
                    s32le (default), s24le, s24-32le, s16le, or float32le.
                    Big-endian variants are accepted too. Short aliases such
                    as 16, 24, 32, and float are also accepted.
  --nodefault       Create the tunnel sink without changing the default sink.
  --disable         Unload the tunnel and restore the previous default sink.
  -h, --help        Show this help.

Environment:
  PULSEMPD_LATENCY_MS    tunnel buffer in ms (default: $LATENCY_MS)
  PULSEMPD_RECONNECT_MS  PipeWire reconnect interval in ms (default: $RECONNECT_MS)
  PULSEMPD_RATE          PipeWire tunnel rate (default: $SINK_RATE)
  PULSEMPD_FORMAT        PipeWire tunnel format (default: $SINK_FORMAT)
EOF
}

normalize_format() {
    local raw
    raw=$(printf '%s' "$1" | tr 'A-Z' 'a-z')
    case "$raw" in
        s16|s16le|16) echo s16le ;;
        s16be) echo s16be ;;
        s24|s24le|24) echo s24le ;;
        s24be) echo s24be ;;
        s24_32|s24-32|s24_32le|s24-32le|24_32|24-32) echo s24-32le ;;
        s24_32be|s24-32be) echo s24-32be ;;
        s32|s32le|32) echo s32le ;;
        s32be) echo s32be ;;
        f32|f32le|float|float32|float32le) echo float32le ;;
        f32be|float32be) echo float32be ;;
        *) return 1 ;;
    esac
}

normalize_rate() {
    local raw last hz
    raw=$(printf '%s' "$1" | tr 'A-Z' 'a-z')
    last=0
    if [[ "$raw" == *k ]]; then
        raw="${raw%k}"
        last=1
    fi
    [[ "$raw" =~ ^[0-9]+([.][0-9]+)?$ ]] || return 1
    hz=$(awk -v s="$raw" -v k="$last" 'BEGIN {
        v = s + 0;
        if (k || index(s, ".") > 0 || v < 1000) v *= 1000;
        printf "%.0f", v;
    }')
    [[ "$hz" =~ ^[0-9]+$ ]] || return 1
    (( hz >= 8000 && hz <= 384000 )) || return 1
    echo "$hz"
}

apply_rate() {
    local value="$1"
    if [[ "$value" == */* ]]; then
        SINK_FORMAT="${value%%/*}"
        SINK_RATE="${value#*/}"
    else
        SINK_RATE="$value"
    fi
}

require_pactl() {
    command -v pactl >/dev/null 2>&1 || die "pactl is not installed"
    pactl info >/dev/null 2>&1 || die "cannot connect to the local PulseAudio server"
}

read_state() {
    MODULE_ID=""
    PREVIOUS_SINK=""
    [[ -f "$STATE_FILE" ]] || return 0
    while IFS='=' read -r key value; do
        case "$key" in
            module_id) MODULE_ID="$value" ;;
            previous_sink) PREVIOUS_SINK="$value" ;;
        esac
    done < "$STATE_FILE"
}

write_state() {
    local module_id="$1"
    local previous_sink="$2"
    local target="$3"
    local tmp="$STATE_FILE.tmp.$$"
    umask 077
    printf 'module_id=%s\nprevious_sink=%s\ntarget=%s\n' \
        "$module_id" "$previous_sink" "$target" > "$tmp"
    mv -f "$tmp" "$STATE_FILE"
}

remove_state() {
    rm -f "$STATE_FILE"
}

module_exists() {
    local id="$1"
    [[ -n "$id" ]] || return 1
    pactl list short modules 2>/dev/null |
        awk -v id="$id" '$1 == id { found = 1 } END { exit !found }'
}

find_tunnel_modules() {
    pactl list short modules 2>/dev/null |
        awk -v sink="sink_name=$SINK_NAME" '
            $2 == "module-tunnel-sink" && index($0, sink) { print $1 }
        '
}

sink_index() {
    local name="$1"
    [[ -n "$name" ]] || return 0
    pactl list short sinks 2>/dev/null |
        awk -v name="$name" '$2 == name { print $1; exit }'
}

sink_exists() {
    [[ -n "$(sink_index "$1")" ]]
}

move_streams_off_tunnel() {
    local destination="$1"
    local tunnel_index destination_index id input_sink
    tunnel_index=$(sink_index "$SINK_NAME")
    destination_index=$(sink_index "$destination")
    [[ -n "$tunnel_index" && -n "$destination_index" ]] || return 0
    while IFS=$'\t' read -r id input_sink _; do
        [[ "$input_sink" == "$tunnel_index" ]] || continue
        pactl move-sink-input "$id" "$destination_index" >/dev/null 2>&1 || true
    done < <(pactl list short sink-inputs 2>/dev/null || true)
}

disable_tunnel() {
    require_pactl
    read_state

    local current_default
    current_default=$(pactl get-default-sink 2>/dev/null || true)

    local -a ids=()
    if module_exists "$MODULE_ID"; then
        ids+=("$MODULE_ID")
    fi
    local id
    while IFS= read -r id; do
        [[ -n "$id" ]] || continue
        if [[ " ${ids[*]-} " != *" $id "* ]]; then
            ids+=("$id")
        fi
    done < <(find_tunnel_modules)

    if ((${#ids[@]} == 0)); then
        info "PulseMPD tunnel is not active."
        remove_state
        return 0
    fi

    local restore_sink="$PREVIOUS_SINK"
    if [[ -z "$restore_sink" || "$restore_sink" == "$SINK_NAME" ]] ||
        ! sink_exists "$restore_sink"; then
        restore_sink=""
        while IFS=$'\t' read -r _ name _; do
            if [[ "$name" != "$SINK_NAME" ]]; then
                restore_sink="$name"
                break
            fi
        done < <(pactl list short sinks 2>/dev/null || true)
    fi

    if [[ "$current_default" == "$SINK_NAME" && -n "$restore_sink" ]]; then
        pactl set-default-sink "$restore_sink" >/dev/null
    fi
    if [[ -n "$restore_sink" ]]; then
        move_streams_off_tunnel "$restore_sink"
    fi

    for id in "${ids[@]}"; do
        pactl unload-module "$id" >/dev/null
    done
    remove_state

    if [[ "$current_default" == "$SINK_NAME" && -n "$restore_sink" ]]; then
        info "Disconnected PulseMPD tunnel; default sink restored to $restore_sink"
    else
        info "Disconnected PulseMPD tunnel"
    fi
}

enable_tunnel() {
    require_pactl

    local input="$1"
    local nodefault="${2:-false}"
    input="${input#tcp:}"
    local target

    if [[ "$input" =~ ^\[[0-9A-Fa-f:]+\]:[0-9]+$ ]] ||
        [[ "$input" =~ ^[A-Za-z0-9._-]+:[0-9]+$ ]]; then
        target="$input"
    elif [[ "$input" =~ ^[A-Za-z0-9._-]+$ ]]; then
        target="$input:$DEFAULT_PORT"
    else
        die "invalid server '$input' (use HOST or HOST:PORT)"
    fi

    if [[ ! "$LATENCY_MS" =~ ^[0-9]+$ ]] || ((10#$LATENCY_MS < 1)); then
        die "PULSEMPD_LATENCY_MS must be a positive integer"
    fi
    if [[ ! "$RECONNECT_MS" =~ ^[0-9]+$ ]] || ((10#$RECONNECT_MS < 0)); then
        die "PULSEMPD_RECONNECT_MS must be a non-negative integer"
    fi
    read_state
    local keep_previous="$PREVIOUS_SINK"
    local current_default
    current_default=$(pactl get-default-sink 2>/dev/null || true)

    # Remove an existing tunnel first, keeping the original default sink.
    if module_exists "$MODULE_ID"; then
        if [[ "$current_default" == "$SINK_NAME" &&
            -n "$keep_previous" && "$keep_previous" != "$SINK_NAME" ]]; then
            pactl set-default-sink "$keep_previous" >/dev/null 2>&1 || true
        fi
        pactl unload-module "$MODULE_ID" >/dev/null 2>&1 || true
    fi
    local id
    while IFS= read -r id; do
        [[ -n "$id" ]] || continue
        pactl unload-module "$id" >/dev/null 2>&1 || true
    done < <(find_tunnel_modules)
    remove_state

    if [[ -z "$keep_previous" || "$keep_previous" == "$SINK_NAME" ]] ||
        ! sink_exists "$keep_previous"; then
        keep_previous="$current_default"
    fi
    if [[ "$keep_previous" == "$SINK_NAME" || -z "$keep_previous" ]]; then
        keep_previous=""
        while IFS=$'\t' read -r _ name _; do
            if [[ "$name" != "$SINK_NAME" ]]; then
                keep_previous="$name"
                break
            fi
        done < <(pactl list short sinks 2>/dev/null || true)
    fi

    local module_args="server=tcp:$target sink_name=$SINK_NAME latency_msec=$LATENCY_MS"
    local is_pipewire=false
    if pactl info 2>/dev/null | grep -qi 'pipewire'; then
        is_pipewire=true
        module_args+=" reconnect_interval_ms=$RECONNECT_MS"
        module_args+=" format=$SINK_FORMAT rate=$SINK_RATE"
    fi

    local module_id=""
    for _attempt in 1 2 3; do
        module_id=$(pactl load-module module-tunnel-sink "$module_args") ||
            die "could not load module-tunnel-sink for $target"
        if [[ ! "$module_id" =~ ^[0-9]+$ ]]; then
            die "unexpected response from pactl load-module: $module_id"
        fi
        local _wait
        for _wait in {1..30}; do
            sink_exists "$SINK_NAME" && break
            sleep 0.1
        done
        if sink_exists "$SINK_NAME"; then
            break
        fi
        pactl unload-module "$module_id" >/dev/null 2>&1 || true
        module_id=""
        sleep 0.2
    done
    if [[ -z "$module_id" ]] || ! sink_exists "$SINK_NAME"; then
        die "tunnel sink '$SINK_NAME' did not appear"
    fi
    write_state "$module_id" "$keep_previous" "$target"

    if [[ "$nodefault" == "true" ]]; then
        info "Connected PulseMPD at $target; default sink left unchanged"
    else
        pactl set-default-sink "$SINK_NAME" >/dev/null
        info "Connected PulseMPD at $target; default sink is now $SINK_NAME"
        if [[ -n "$keep_previous" ]]; then
            info "Previous default sink: $keep_previous"
        fi
    fi
    if [[ "$is_pipewire" == "true" ]]; then
        info "Tunnel sink rate: $SINK_RATE Hz; format: $SINK_FORMAT"
        info "Change them with --rate <rate> (48, 44.1, 96, ...) or PULSEMPD_RATE and --format <name> (s32le, s24le, float32le, ...) or PULSEMPD_FORMAT."
    fi
}

DISABLE=false
NODEFAULT=false
SERVER=""

while (($# > 0)); do
    case "$1" in
        --disable|-d)
            DISABLE=true
            ;;
        --nodefault)
            NODEFAULT=true
            ;;
        --rate|-r)
            (($# >= 2)) || die "$1 requires a value"
            apply_rate "$2"
            shift
            ;;
        --rate=*)
            apply_rate "${1#--rate=}"
            ;;
        --format|-f)
            (($# >= 2)) || die "$1 requires a value"
            SINK_FORMAT="$2"
            shift
            ;;
        --format=*)
            SINK_FORMAT="${1#--format=}"
            ;;
        --help|-h)
            usage
            exit 0
            ;;
        -*)
            printf 'error: unknown option: %s\n' "$1" >&2
            usage >&2
            exit 1
            ;;
        *)
            if [[ -n "$SERVER" ]]; then
                printf 'error: unexpected argument: %s\n' "$1" >&2
                usage >&2
                exit 1
            fi
            SERVER="$1"
            ;;
    esac
    shift
done

if [[ "$DISABLE" == "true" ]]; then
    if [[ "$NODEFAULT" == "true" || -n "$SERVER" ]]; then
        usage >&2
        exit 1
    fi
    disable_tunnel
else
    raw_format="$SINK_FORMAT"
    SINK_FORMAT=$(normalize_format "$raw_format") ||
        die "invalid format '$raw_format' (try float32le, s32le, s24le, s24-32le, s16le, 16, 24, 32, or float)"
    raw_rate="$SINK_RATE"
    SINK_RATE=$(normalize_rate "$raw_rate") ||
        die "invalid sample rate '$raw_rate' (try 48, 96k, 48000, or 24/96)"
    enable_tunnel "${SERVER:-$DEFAULT_SERVER}" "$NODEFAULT"
fi
