#!/usr/bin/env sh
set -eu

ROLE="${SERVICE_ROLE:-load-balancer}"
LISTEN_PORT="${PORT:-8080}"

if [ "$ROLE" = "backend-server" ]; then
  exec java -jar /app/backend-server.jar \
    --server.port="$LISTEN_PORT" \
    --server.address=0.0.0.0
elif [ "$ROLE" = "load-balancer" ]; then
  exec java -jar /app/load-balancer.jar \
    --server.port="$LISTEN_PORT" \
    --server.address=0.0.0.0
else
  echo "Unknown SERVICE_ROLE: $ROLE (expected load-balancer or backend-server)" >&2
  exit 1
fi
