#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_DIR="$ROOT_DIR/.run"

stop_pid_file() {
  local pid_file="$1"
  [[ -f "$pid_file" ]] || return 0

  local pid
  pid="$(tr -d '[:space:]' < "$pid_file")"
  if [[ ! "$pid" =~ ^[0-9]+$ ]]; then
    rm -f "$pid_file"
    return 0
  fi

  if ! kill -0 "$pid" 2>/dev/null; then
    rm -f "$pid_file"
    return 0
  fi

  local cmdline=""
  cmdline="$(ps -p "$pid" -o command= 2>/dev/null || true)"
  if [[ -n "$cmdline" && "$cmdline" != *"load-balancer"* && "$cmdline" != *"backend-server"* && "$cmdline" != *"cloudflared"* ]]; then
    echo "Skipping PID $pid ($pid_file): command does not match project process ($cmdline)." >&2
    rm -f "$pid_file"
    return 0
  fi

  echo "Stopping $(basename "$pid_file" .pid) (PID $pid)..."
  kill "$pid" 2>/dev/null || true

  for _ in $(seq 1 10); do
    if ! kill -0 "$pid" 2>/dev/null; then
      rm -f "$pid_file"
      return 0
    fi
    sleep 0.5
  done

  echo "Force-stopping $(basename "$pid_file" .pid) (PID $pid)..."
  kill -9 "$pid" 2>/dev/null || true
  rm -f "$pid_file"
}

if [[ ! -d "$RUN_DIR" ]]; then
  echo "No project PID files found in $RUN_DIR."
  exit 0
fi

# Stop tunnel and load balancer first so @PreDestroy cleans up any auto-scaled child JVMs.
stop_pid_file "$RUN_DIR/tunnel.pid"
stop_pid_file "$RUN_DIR/load-balancer.pid"

for pid_file in "$RUN_DIR"/backend-*.pid "$RUN_DIR"/*.pid; do
  [[ -e "$pid_file" ]] || continue
  stop_pid_file "$pid_file"
done

echo "All tracked project services stopped."
