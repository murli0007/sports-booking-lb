#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_DIR="$ROOT_DIR/.run"
LOG_DIR="$ROOT_DIR/logs"
LB_HOST="${LB_HOST:-127.0.0.1}"
LB_PORT="${LB_PORT:-8080}"
BACKGROUND="false"

if [[ "${1:-}" == "--background" ]]; then
  BACKGROUND="true"
elif [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
  cat <<'EOF'
Usage: ./start-public-tunnel.sh [--background]

Opt-in helper to expose the local load balancer via a temporary Cloudflare quick tunnel.
Quick tunnel URLs are ephemeral, stop when the tunnel process exits, and are NOT persisted.

Set CLOUDFLARED_BIN if cloudflared is not on PATH.
EOF
  exit 0
fi

discover_cloudflared() {
  if [[ -n "${CLOUDFLARED_BIN:-}" && -x "${CLOUDFLARED_BIN:-}" ]]; then
    echo "$CLOUDFLARED_BIN"
    return 0
  fi
  if command -v cloudflared >/dev/null 2>&1; then
    command -v cloudflared
    return 0
  fi
  return 1
}

TOOL_BIN="$(discover_cloudflared || true)"
if [[ -z "$TOOL_BIN" ]]; then
  echo "Error: cloudflared not found on PATH. Install cloudflared or set CLOUDFLARED_BIN." >&2
  exit 1
fi

if ! curl -fsS -m 2 "http://$LB_HOST:$LB_PORT/health" >/dev/null 2>&1; then
  echo "Warning: Load balancer does not appear healthy at http://$LB_HOST:$LB_PORT/health yet." >&2
fi

mkdir -p "$RUN_DIR" "$LOG_DIR"

if [[ "$BACKGROUND" == "true" ]]; then
  LOG_FILE="$LOG_DIR/tunnel.log"
  : > "$LOG_FILE"
  nohup "$TOOL_BIN" tunnel --url "http://$LB_HOST:$LB_PORT" --http2-origin=false > "$LOG_FILE" 2>&1 &
  echo "$!" > "$RUN_DIR/tunnel.pid"

  TUNNEL_URL=""
  for _ in $(seq 1 20); do
    TUNNEL_URL="$(grep -o 'https://[-a-z0-9.]*\.trycloudflare\.com' "$LOG_FILE" 2>/dev/null | tail -n 1 || true)"
    if [[ -n "$TUNNEL_URL" ]]; then
      break
    fi
    sleep 1
  done

  if [[ -n "$TUNNEL_URL" ]]; then
    echo "Temporary quick tunnel ready (ephemeral; stops with ./stop-all.sh):"
    echo "  Booking Portal:  $TUNNEL_URL/"
    echo "  Admin Dashboard: $TUNNEL_URL/dashboard.html"
  else
    echo "Tunnel started (PID $(cat "$RUN_DIR/tunnel.pid")), URL pending in $LOG_FILE."
  fi
else
  echo "Starting temporary Cloudflare quick tunnel for http://$LB_HOST:$LB_PORT (Ctrl+C to stop)..."
  exec "$TOOL_BIN" tunnel --url "http://$LB_HOST:$LB_PORT" --http2-origin=false
fi
