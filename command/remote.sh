#!/usr/bin/env bash
# opencode /remote — start opencode's web server on the LAN (Linux/macOS).
#
# Usage: opencode-remote [start|stop|status]
#   start (default)  launch a detached `opencode serve` on 0.0.0.0 and print its URL/password
#   stop             stop the server started by this script
#   status           show whether it is running, and its URL/password
#
# Env: OPENCODE_REMOTE_PORT (default 4096), OPENCODE_SERVER_PASSWORD (fixed password)
set -euo pipefail

PORT="${OPENCODE_REMOTE_PORT:-4096}"
STATE_DIR="${XDG_RUNTIME_DIR:-/tmp}/opencode-remote"
PW_FILE="$STATE_DIR/password"
PID_FILE="$STATE_DIR/pid"
LOG_FILE="$STATE_DIR/server.log"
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

start() {
  local ip password
  if is_listening; then
    password=$(cat "$PW_FILE" 2>/dev/null || echo "(unknown - a server was already running)")
  else
    password="${OPENCODE_SERVER_PASSWORD:-}"
    if [ -z "$password" ]; then
      password=$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 16)
    fi
    printf '%s' "$password" >"$PW_FILE"
    chmod 600 "$PW_FILE"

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
      is_listening && break
      sleep 0.25
    done
    if ! is_listening; then
      echo "error: server did not start; last log lines:" >&2
      tail -n 20 "$LOG_FILE" >&2 || true
      exit 1
    fi
  fi

  ip=$(lan_ip)
  echo "Local URL:  http://127.0.0.1:$PORT"
  echo "LAN URL:    http://$ip:$PORT"
  echo "Username:   opencode"
  echo "Password:   $password"
}

stop() {
  local pid=""
  [ -f "$PID_FILE" ] && pid=$(cat "$PID_FILE")
  if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
    kill "$pid" && echo "stopped opencode remote server (pid $pid)"
  elif is_listening; then
    echo "port $PORT is in use but not by this script; not touching it" >&2
    exit 1
  else
    echo "no opencode remote server running"
  fi
  rm -f "$PID_FILE"
}

status() {
  if is_listening; then
    echo "running on 0.0.0.0:$PORT"
    echo "Local URL:  http://127.0.0.1:$PORT"
    echo "LAN URL:    http://$(lan_ip):$PORT"
    echo "Password:   $(cat "$PW_FILE" 2>/dev/null || echo unknown)"
  else
    echo "not running"
  fi
}

case "${1:-start}" in
  start) start ;;
  stop) stop ;;
  status) status ;;
  *) echo "usage: $(basename "$0") [start|stop|status]" >&2; exit 2 ;;
esac
