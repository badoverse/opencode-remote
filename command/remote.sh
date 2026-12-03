#!/usr/bin/env bash
# opencode /remote — start opencode's web server on the LAN (Linux/macOS).
#
# Usage: opencode-remote [start|pair|stop|status]
#   start (default)  launch a detached `opencode serve` on 0.0.0.0 and print its URL/password
#   pair             print a fresh one-time phone link (and QR image) for the running server
#   stop             stop the server started by this script
#   status           show whether it is running, and its URL/password
#
# Env: OPENCODE_REMOTE_PORT (default 4096), OPENCODE_SERVER_PASSWORD (fixed password)
set -euo pipefail

PORT="${OPENCODE_REMOTE_PORT:-4096}"
STATE_DIR="${XDG_RUNTIME_DIR:-/tmp}/opencode-remote"
CONFIG_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/opencode"
PW_FILE="$STATE_DIR/password"
SAVED_PW_FILE="$CONFIG_DIR/remote-password"
PID_FILE="$STATE_DIR/pid"
LOG_FILE="$STATE_DIR/server.log"
QR_FILE="$STATE_DIR/pair.png"
MDNS_PID_FILE="$STATE_DIR/mdns.pid"
MDNS_LOG="$STATE_DIR/mdns.log"
mkdir -p "$STATE_DIR"
chmod 700 "$STATE_DIR"

is_listening() {
  # Works without ss/netstat by falling back to bash /dev/tcp.
  if command -v ss >/dev/null 2>&1; then
    ss -ltn "sport = :$PORT" 2>/dev/null | grep -q LISTEN
  elif command -v netstat >/dev/null 2>&1; then
    netstat -ltn 2>/dev/null | grep -q ":$PORT "
  else
    (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null
  fi
}

server_responds() {
  local code
  code=$(curl -s -o /dev/null -m 2 -w '%{http_code}' "http://127.0.0.1:$PORT/" 2>/dev/null || true)
  [ "$code" = "200" ]
}

wait_for_port_free() {
  local i
  for i in $(seq 1 20); do
    is_listening || return 0
    sleep 0.25
  done
  return 1
}

stop_mdns() {
  local pid=""
  [ -f "$MDNS_PID_FILE" ] && pid=$(cat "$MDNS_PID_FILE" 2>/dev/null || true)
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
    kill "$pid" 2>/dev/null || true
  fi
  rm -f "$MDNS_PID_FILE"
}

start_mdns() {
  # Advertise _opencode._tcp so the companion app can find this server.
  command -v avahi-publish >/dev/null 2>&1 || return 0
  command -v avahi-browse >/dev/null 2>&1 || return 0
  stop_mdns
  local name ip
  name="opencode on $(hostname -s 2>/dev/null || hostname)"
  ip=$(lan_ip)
  : >"$MDNS_LOG"
  setsid nohup avahi-publish -s "$name" _opencode._tcp "$PORT" \
    "version=1" "tls=0" "ip=$ip" >>"$MDNS_LOG" 2>&1 </dev/null &
  echo $! >"$MDNS_PID_FILE"
  sleep 0.5
  if ! kill -0 "$(cat "$MDNS_PID_FILE")" 2>/dev/null; then
    rm -f "$MDNS_PID_FILE"
    echo "note: mDNS advertisement failed (see $MDNS_LOG)" >&2
  fi
}

server_password() {
  local pw=""
  [ -f "$PW_FILE" ] && pw=$(cat "$PW_FILE" 2>/dev/null || true)
  if [ -z "$pw" ] && [ -f "$SAVED_PW_FILE" ]; then
    pw=$(cat "$SAVED_PW_FILE" 2>/dev/null || true)
  fi
  echo "${pw:-${OPENCODE_SERVER_PASSWORD:-}}"
}

lan_ip() {
  local ip=""
  # Source address of the default route is the real adapter, not a virtual switch.
  if command -v ip >/dev/null 2>&1; then
    ip=$(ip -4 route get 1.1.1.1 2>/dev/null | awk '{for (i = 1; i < NF; i++) if ($i == "src") { print $(i + 1); exit }}')
  fi
  if [ -z "$ip" ] || [[ "$ip" == 127.* || "$ip" == 169.254.* ]]; then
    if command -v ip >/dev/null 2>&1; then
      ip=$(ip -4 -o addr show scope global 2>/dev/null |
        awk '{split($4, a, "/"); print $2, a[1]}' |
        grep -Ev '^(docker|veth|br-|virbr|vmnet|vboxnet|tun|tap|wg|tailscale|zt|podman|cni|lxc)' |
        awk 'NR == 1 { print $2 }')
    elif command -v ifconfig >/dev/null 2>&1; then
      ip=$(ifconfig 2>/dev/null | awk '/inet / && $2 != "127.0.0.1" { print $2; exit }')
    fi
  fi
  echo "${ip:-127.0.0.1}"
}

make_qr() {
  local url="$1"
  if command -v qrencode >/dev/null 2>&1; then
    qrencode -o "$QR_FILE" -s 6 -m 2 "$url" >/dev/null 2>&1 && return 0
  fi
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$url" "$QR_FILE" <<'PY' >/dev/null 2>&1 && return 0
import sys, qrcode
qr = qrcode.QRCode(border=2)
qr.add_data(sys.argv[1])
qr.make()
qr.make_image(fill_color="black", back_color="white").save(sys.argv[2])
PY
  fi
  return 1
}

pair() {
  local open_image="false"
  [ "${1:-}" = "--open" ] && open_image="true"

  if ! is_listening; then
    echo "error: server is not running; start it with: $(basename "$0")" >&2
    exit 1
  fi

  local password json code url i
  password=$(server_password)
  if [ -z "$password" ]; then
    echo "error: no server password known (run: $(basename "$0") status)" >&2
    exit 1
  fi

  for i in 1 2 3 4 5; do
    json=$(curl -fsS -m 5 -X POST -u "opencode:$password" "http://127.0.0.1:$PORT/api/pair" 2>/dev/null || true)
    code=$(printf '%s' "$json" | sed -n 's/.*"code"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')
    [ -n "$code" ] && break
    sleep 0.5
  done
  if [ -z "$code" ]; then
    echo "error: could not get a pairing code from the server" >&2
    exit 1
  fi

  url="http://$(lan_ip):$PORT/auth/connect/$code"
  echo "Phone link:  $url"
  echo "             (single use, valid 5 minutes; signs the phone in for 30 days)"
  if make_qr "$url"; then
    echo "QR image:    $QR_FILE"
    if [ "$open_image" = "true" ]; then
      if [ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ] && command -v xdg-open >/dev/null 2>&1; then
        xdg-open "$QR_FILE" >/dev/null 2>&1 &
      else
        echo "             (no graphical session detected; open the file on a screen you can scan)"
      fi
    fi
  fi
}

start() {
  local ip password
  # A server can still be listening for a moment while shutting down; only treat
  # it as reusable once it actually answers requests.
  if is_listening && ! server_responds; then
    wait_for_port_free || true
  fi

  if is_listening && server_responds; then
    password=$(server_password)
    [ -n "$password" ] || password="(unknown - a server was already running)"
  else
    password="${OPENCODE_SERVER_PASSWORD:-}"
    if [ -z "$password" ]; then
      password=$(server_password)
    fi
    if [ -z "$password" ]; then
      password=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 16)
    fi
    printf '%s' "$password" >"$PW_FILE"
    chmod 600 "$PW_FILE"
    mkdir -p "$CONFIG_DIR"
    chmod 700 "$CONFIG_DIR"
    printf '%s' "$password" >"$SAVED_PW_FILE"
    chmod 600 "$SAVED_PW_FILE"

    local exe
    exe=$(command -v opencode || true)
    [ -n "$exe" ] || { echo "error: opencode not found in PATH" >&2; exit 1; }

    : >"$LOG_FILE"
    if command -v setsid >/dev/null 2>&1; then
      OPENCODE_SERVER_PASSWORD="$password" setsid nohup "$exe" serve \
        --hostname 0.0.0.0 --port "$PORT" >>"$LOG_FILE" 2>&1 </dev/null &
    else
      OPENCODE_SERVER_PASSWORD="$password" nohup "$exe" serve \
        --hostname 0.0.0.0 --port "$PORT" >>"$LOG_FILE" 2>&1 </dev/null &
    fi
    echo $! >"$PID_FILE"

    local i
    for i in $(seq 1 40); do
      is_listening && server_responds && break
      sleep 0.25
    done
    if ! is_listening; then
      echo "error: server did not start; last log lines:" >&2
      tail -n 20 "$LOG_FILE" >&2 || true
      exit 1
    fi
  fi

  start_mdns
  ip=$(lan_ip)
  echo "Local URL:   http://127.0.0.1:$PORT"
  echo "LAN URL:     http://$ip:$PORT"
  echo "Username:    opencode"
  echo "Password:    $password"
  echo "Saved as:    $SAVED_PW_FILE (reused on future starts)"
  if [ -f "$MDNS_PID_FILE" ]; then
    echo "Discovery:   advertised as _opencode._tcp (\"opencode on $(hostname -s 2>/dev/null || hostname)\")"
  fi
  echo
  pair "$@"
}

stop() {
  stop_mdns
  local pid=""
  [ -f "$PID_FILE" ] && pid=$(cat "$PID_FILE")
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
    kill "$pid" && echo "stopped opencode remote server (pid $pid)"
    rm -f "$PID_FILE"
    wait_for_port_free || true
  elif is_listening; then
    echo "port $PORT is in use but not by this script; not touching it" >&2
    exit 1
  else
    echo "no opencode remote server running"
  fi
}

status() {
  if is_listening; then
    echo "running on 0.0.0.0:$PORT"
    echo "Local URL:   http://127.0.0.1:$PORT"
    echo "LAN URL:     http://$(lan_ip):$PORT"
    echo "Password:    $(server_password || echo unknown)"
    if [ -n "$(cat "$MDNS_PID_FILE" 2>/dev/null || true)" ]; then
      echo "Discovery:   _opencode._tcp advertised"
    fi
  else
    echo "not running"
  fi
}

case "${1:-start}" in
  start)
    shift || true
    open_flag="--open"
    case "${1:-}" in
      --no-open) open_flag="" ;;
    esac
    start $open_flag
    ;;
  --no-open) start ;;  # default action, but without opening the QR window
  --open) start --open ;;
  pair) shift || true; pair "$@" ;;
  stop) stop ;;
  status) status ;;
  *) echo "usage: $(basename "$0") [start [--no-open]|pair [--open]|stop|status]" >&2; exit 2 ;;
esac
