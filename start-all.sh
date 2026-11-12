#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUN_DIR="$ROOT_DIR/.run"
LOG_DIR="$ROOT_DIR/logs"

LB_PORT="${LB_PORT:-8080}"
LB_HOST="${LB_HOST:-127.0.0.1}"
BACKEND_HOST="${BACKEND_HOST:-127.0.0.1}"
BACKEND_PORTS=(8081 8082 8083)
ENABLE_TUNNEL="${ENABLE_TUNNEL:-false}"
BUILD_IF_MISSING="${BUILD_IF_MISSING:-true}"
ADMIN_ALLOW_UNAUTHENTICATED="${BALANCER_ADMIN_ALLOW_UNAUTHENTICATED:-true}"
ADMIN_TOKEN="${BALANCER_ADMIN_TOKEN:-}"

for arg in "$@"; do
  case "$arg" in
    --tunnel)
      ENABLE_TUNNEL="true"
      ;;
    --no-build)
      BUILD_IF_MISSING="false"
      ;;
    -h|--help)
      cat <<'EOF'
Usage: ./start-all.sh [--tunnel] [--no-build]

Starts 3 local backend-server instances (ports 8081-8083) and the load-balancer (port 8080).
Tracks only project-started PIDs in .run/ so ./stop-all.sh stops them cleanly.

Options:
  --tunnel    Opt in to starting a temporary Cloudflare quick tunnel (requires cloudflared).
  --no-build  Skip automatic Maven packaging if target JARs are missing.

Environment overrides:
  JAVA_BIN, LB_HOST, LB_PORT, BALANCER_ADMIN_TOKEN, BALANCER_ADMIN_ALLOW_UNAUTHENTICATED,
  ENABLE_TUNNEL=true
EOF
      exit 0
      ;;
    *)
      echo "Unknown argument: $arg" >&2
      exit 1
      ;;
  esac
done

discover_java() {
  local candidates=()
  if [[ -n "${JAVA_BIN:-}" ]]; then
    candidates+=("$JAVA_BIN")
  fi
  if [[ -n "${JAVA_HOME:-}" ]]; then
    candidates+=("$JAVA_HOME/bin/java")
  fi
  candidates+=(
    "$ROOT_DIR/jdk21/Contents/Home/bin/java"
    "$ROOT_DIR/jdk21/bin/java"
  )
  if command -v java >/dev/null 2>&1; then
    candidates+=("$(command -v java)")
  fi

  for candidate in "${candidates[@]}"; do
    if [[ -x "$candidate" ]] && "$candidate" -version >/dev/null 2>&1; then
      echo "$candidate"
      return 0
    fi
  done
  return 1
}

JAVA_EXE="$(discover_java || true)"
if [[ -z "$JAVA_EXE" ]]; then
  echo "Error: Java 21 runtime not found. Set JAVA_HOME or JAVA_BIN, or install Java 21." >&2
  exit 1
fi

JAVA_HOME_DERIVED="$(cd "$(dirname "$JAVA_EXE")/.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-$JAVA_HOME_DERIVED}"

BACKEND_JAR="$ROOT_DIR/backend-server/target/backend-server-0.0.1-SNAPSHOT.jar"
LB_JAR="$ROOT_DIR/load-balancer/target/load-balancer-0.0.1-SNAPSHOT.jar"

build_module_if_missing() {
  local module_dir="$1"
  local jar_path="$2"
  if [[ -f "$jar_path" ]]; then
    return 0
  fi
  if [[ "$BUILD_IF_MISSING" != "true" ]]; then
    echo "Error: Missing JAR at $jar_path (and --no-build was passed)." >&2
    exit 1
  fi
  echo "Building $(basename "$module_dir") JAR..."
  if [[ -x "$module_dir/mvnw" ]]; then
    (cd "$module_dir" && ./mvnw -B -DskipTests package)
  elif command -v mvn >/dev/null 2>&1; then
    mvn -B -DskipTests -f "$module_dir/pom.xml" package
  else
    echo "Error: Maven not found and $jar_path does not exist." >&2
    exit 1
  fi
}

check_port_free() {
  local port="$1"
  if command -v lsof >/dev/null 2>&1 && lsof -nP -iTCP:"$port" -sTCP:LISTEN >/dev/null 2>&1; then
    echo "Error: Port $port is already in use by another process. Stop it or override ports before running start-all.sh." >&2
    exit 1
  fi
}

mkdir -p "$RUN_DIR" "$LOG_DIR"

# Cleanly stop any previously tracked project processes first.
if [[ -x "$ROOT_DIR/stop-all.sh" ]]; then
  "$ROOT_DIR/stop-all.sh" >/dev/null 2>&1 || true
fi

build_module_if_missing "$ROOT_DIR/backend-server" "$BACKEND_JAR"
build_module_if_missing "$ROOT_DIR/load-balancer" "$LB_JAR"

for port in "${BACKEND_PORTS[@]}" "$LB_PORT"; do
  check_port_free "$port"
done

echo "Using Java: $JAVA_EXE"
echo "=== Starting Backend Servers ==="
index=1
for port in "${BACKEND_PORTS[@]}"; do
  name="Server-$index"
  log_file="$LOG_DIR/server-$port.log"
  pid_file="$RUN_DIR/backend-$port.pid"
  nohup "$JAVA_EXE" -Xms32m -Xmx192m -jar "$BACKEND_JAR" \
    --server.port="$port" \
    --server.address="$BACKEND_HOST" \
    --server.name="$name" \
    --backend.admin.token="$ADMIN_TOKEN" \
    --backend.admin.allow-unauthenticated="$ADMIN_ALLOW_UNAUTHENTICATED" \
    > "$log_file" 2>&1 &
  echo "$!" > "$pid_file"
  echo "Started $name on http://$BACKEND_HOST:$port (PID $(cat "$pid_file"))"
  index=$((index + 1))
done

echo "Waiting for backend servers to become healthy..."
for port in "${BACKEND_PORTS[@]}"; do
  ready="false"
  for _ in $(seq 1 30); do
    if curl -fsS -m 2 "http://$BACKEND_HOST:$port/health" >/dev/null 2>&1; then
      ready="true"
      break
    fi
    sleep 1
  done
  if [[ "$ready" != "true" ]]; then
    echo "Error: Backend on port $port did not pass /health check. See $LOG_DIR/server-$port.log" >&2
    "$ROOT_DIR/stop-all.sh" || true
    exit 1
  fi
done

echo "=== Starting Load Balancer ==="
nohup "$JAVA_EXE" -Xms32m -Xmx256m -jar "$LB_JAR" \
  --server.port="$LB_PORT" \
  --server.address="$LB_HOST" \
  --balancer.backend-1="http://$BACKEND_HOST:${BACKEND_PORTS[0]}" \
  --balancer.backend-2="http://$BACKEND_HOST:${BACKEND_PORTS[1]}" \
  --balancer.backend-3="http://$BACKEND_HOST:${BACKEND_PORTS[2]}" \
  --balancer.admin.token="$ADMIN_TOKEN" \
  --balancer.admin.allow-unauthenticated="$ADMIN_ALLOW_UNAUTHENTICATED" \
  > "$LOG_DIR/load-balancer.log" 2>&1 &
echo "$!" > "$RUN_DIR/load-balancer.pid"

lb_ready="false"
for _ in $(seq 1 30); do
  if curl -fsS -m 2 "http://$LB_HOST:$LB_PORT/health" 2>/dev/null | grep -q "running"; then
    lb_ready="true"
    break
  fi
  sleep 1
done

if [[ "$lb_ready" != "true" ]]; then
  echo "Error: Load Balancer did not pass /health check. See $LOG_DIR/load-balancer.log" >&2
  "$ROOT_DIR/stop-all.sh" || true
  exit 1
fi

echo ""
echo "Cluster is running locally:"
echo "  Booking Portal:  http://$LB_HOST:$LB_PORT/"
echo "  Admin Dashboard: http://$LB_HOST:$LB_PORT/dashboard.html"
echo "  Logs:            $LOG_DIR"
echo "  Stop command:    ./stop-all.sh"

if [[ "$ENABLE_TUNNEL" == "true" ]]; then
  echo ""
  echo "Opt-in tunnel enabled; launching temporary Cloudflare quick tunnel..."
  "$ROOT_DIR/start-public-tunnel.sh" --background
fi
