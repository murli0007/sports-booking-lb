#!/bin/sh
set -eu

BACKEND_JAR=/app/backend-server/target/backend-server-0.0.1-SNAPSHOT.jar
BACKEND_HEAP=${BALANCER_BACKEND_HEAP:-96m}
BASE_SERVERS=${BALANCER_BASE_SERVERS:-3}
JAVA=${JAVA_HOME:+$JAVA_HOME/bin/}java
PIDS=""
APP_PID=""

start_backend() {
  port="$1"
  name="$2"
  java -Xms16m -Xmx"$BACKEND_HEAP" -jar "$BACKEND_JAR" \
    --server.port="$port" --server.address=127.0.0.1 --server.name="$name" &
  PIDS="$PIDS $!"
}

stop_children() {
  if [ -n "$APP_PID" ]; then kill "$APP_PID" 2>/dev/null || true; fi
  for pid in $PIDS; do kill "$pid" 2>/dev/null || true; done
  if [ -n "$APP_PID" ]; then wait "$APP_PID" 2>/dev/null || true; fi
  for pid in $PIDS; do wait "$pid" 2>/dev/null || true; done
}
trap stop_children EXIT INT TERM

index=1
while [ "$index" -le "$BASE_SERVERS" ]; do
  port=$((8080 + index))
  start_backend "$port" "Server-$index"
  index=$((index + 1))
done

"$JAVA" -Xms32m -Xmx128m -jar /app/load-balancer/target/load-balancer-0.0.1-SNAPSHOT.jar \
  --server.port="${PORT:-8080}" --server.address=0.0.0.0 &
APP_PID=$!
wait "$APP_PID"
