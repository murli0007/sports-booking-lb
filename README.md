# Sports Booking Load Balancer (`sports-booking-lb`)

![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.1-brightgreen)
![Architecture](https://img.shields.io/badge/Architecture-Load%20Balancer%20%2B%203%20Backends-blue)
![Hosting](https://img.shields.io/badge/Render%20Free%20Tier-%240%2Fmo-46E3B7)

A distributed **Java 21 / Spring Boot** sports venue seat-booking platform backed by a custom **health-aware HTTP load balancer**, live operations telemetry dashboard, concurrent Traffic Lab generator, and local JVM autoscaler.

---

## Live Demo

- **Booking Portal:** https://murli-sports-booking-lb.onrender.com/
- **Operations Dashboard:** https://murli-sports-booking-lb.onrender.com/dashboard.html

> **Important Free-Tier Notice (Stable Hostname, Not 24/7 Uptime):**
> Deployed on Render's **$0/month Free Web Service tier** (4 separate 512 MB / 0.1 CPU services: 1 load balancer + 3 backend instances). Services **sleep after 15 minutes of inactivity** and take **~30–60 seconds per sleeping service** to wake on the next request, share a **750 free instance-hours/month** workspace allowance, run with local JVM autoscaling disabled (`BALANCER_AUTOSCALE_ENABLED=false`), and clear all in-memory bookings, metrics, and H2 seat records whenever a service sleeps or restarts.

---

## Key Features

- **Multi-Sport Arena Booking Portal (`/`)**:
  - Browse 5 sports/venues (Cricket, Football, Tennis, Basketball, Badminton), choose dates within a 90-day booking window, pick from 6 daily time intervals, and select seats on an interactive 40-seat (`A1`–`D10`) tier map.
  - Displays live node health, active routing strategy, and confirmation telemetry showing which backend node handled the booking and measured latency.
- **Health-Aware HTTP Load Balancing**:
  - Supports **`AUTO`** (rotates evenly via Round Robin under normal load; switches to Least Connections when concurrency rises or a backend is unhealthy), **`ROUND_ROBIN`**, **`LEAST_CONNECTIONS`**, and **`WEIGHTED_ROUND_ROBIN`** (`5:3:2` for base nodes, `1` for auto-scaled nodes).
  - Concurrent `/health` probes run every `3000 ms` by default: 3 consecutive failures mark a backend `UNHEALTHY` and remove it from routing; 1 successful probe restores it. Fails fast with **HTTP `503`** when no backend is healthy, and preserves backend `4xx` responses without penalizing node health.
- **Strict Validation & Duplicate Protection**:
  - Validates venue, date (`YYYY-MM-DD`), supported time slot, unique valid seat IDs (`A1`–`D10`), and attendee name (`<= 60` chars), returning structured `400 Bad Request` errors on invalid input.
  - Enforces atomic duplicate-seat reservation protection (`409 Conflict`) in [`BookingService`](load-balancer/src/main/java/com/example/load_balancer/BookingService.java) and per-backend atomic SQL updates in [`SeatRepository`](backend-server/src/main/java/com/cn/backend_server/SeatRepository.java).
- **Live Pulse Dashboard (`/dashboard.html`) & Traffic Lab**:
  - Displays cluster health, rolling 10-second RPS throughput chart, per-server request distribution donut, active connections, recent requests, and lifecycle scaling events with loading, offline/error, and empty states.
  - **Local JVM AutoScaler**: When enabled locally, launches additional `backend-server` JVMs when Traffic Lab concurrency exceeds `requests-per-server` (default `30`, up to `max-servers` default `6`), reuses retired nodes, scales in after `30000 ms` idle, and shuts down managed child processes via `@PreDestroy`.
- **Protected Admin Controls & Safe Local Tooling**:
  - Admin endpoints (`/api/admin/reset`, `/admin/stats`, backend `/admin/seat-data`) require a matching `X-Admin-Token` header (`403 Forbidden` otherwise unless explicitly opted in for local development), Actuator exposure is restricted to `health`, and H2 console is disabled.
  - Portable `start-all.sh`, `stop-all.sh`, and opt-in `start-public-tunnel.sh` track project-owned PIDs in `.run/` without hard-coded machine paths, blind port killing, or automatic Git mutations.

---

## Architecture

```mermaid
flowchart LR
    Client["Browser / API Client"] -->|HTTPS| LB["Load Balancer (:8080)<br/>RoutingService · HealthMonitor · BookingService"]
    LB -->|"/health · /book · /api/hello"| B1["Backend Server-1 (:8081)<br/>Spring Data JPA + H2"]
    LB -->|"/health · /book · /api/hello"| B2["Backend Server-2 (:8082)<br/>Spring Data JPA + H2"]
    LB -->|"/health · /book · /api/hello"| B3["Backend Server-3 (:8083)<br/>Spring Data JPA + H2"]
    LB -.->|"Local AutoScaler (when enabled)"| B4["Dynamic Server-4..N (:8084+)<br/>Managed Child JVMs"]
```

### Local vs. Cloud Deployment

| Aspect | Local Development (`start-all.sh`) | Render Free Tier (`render.yaml`) |
| --- | --- | --- |
| **Topology** | 1 LB + 3 base backend JVMs on `127.0.0.1` | 4 separate Docker web services over HTTPS |
| **Autoscaling** | `BALANCER_AUTOSCALE_ENABLED=true` (spawns up to 6 JVMs) | `BALANCER_AUTOSCALE_ENABLED=false` (fixed 3-node pool) |
| **Traffic Lab Caps** | `10,000` requests / `10,000` concurrency | `500` requests / `50` concurrency (protects 512 MB RAM) |
| **Backend Read Timeout** | `10,000 ms` | `60,000 ms` (tolerates sleeping backend cold starts) |
| **Admin Auth** | Local opt-in or `BALANCER_ADMIN_TOKEN` | Auto-generated `BALANCER_ADMIN_TOKEN` shared via `fromService` |

---

## Project Structure

```text
.
├── backend-server/                # Spring Boot + JPA + H2 backend service module
│   ├── src/main/java/com/cn/backend_server/
│   │   ├── BackendServerApplication.java
│   │   ├── BookingController.java # /health, /api/hello, /api/data, /book, /api/seats, /admin/seat-data
│   │   ├── DataLoader.java        # Seeds initial 500 seats (A1..A500) in H2
│   │   ├── Seat.java
│   │   └── SeatRepository.java    # Atomic UPDATE ... WHERE booked = false
│   └── src/test/java/com/cn/backend_server/BackendServerApplicationTests.java
├── load-balancer/                 # Spring Boot load balancer, dashboard & booking UI module
│   ├── src/main/java/com/example/load_balancer/
│   │   ├── AutoScaler.java
│   │   ├── BackendHttpClientConfiguration.java
│   │   ├── BackendServer.java
│   │   ├── BookingService.java
│   │   ├── HealthMonitor.java
│   │   ├── LoadBalancerController.java
│   │   ├── MetricsService.java
│   │   ├── NoHealthyBackendException.java
│   │   ├── RoutingService.java
│   │   └── ServerRegistry.java
│   ├── src/main/resources/static/ # Booking UI (index.html, booking.js) & Dashboard (dashboard.html, dashboard.js, style.css)
│   └── src/test/java/com/example/load_balancer/
│       ├── LoadBalancerApplicationTests.java
│       └── AutoScalerAndRoutingUnitTests.java
├── deploy/container-entrypoint.sh # Role-based Docker entrypoint (load-balancer | backend-server)
├── .github/workflows/ci.yml       # GitHub Actions CI for both Maven modules
├── Dockerfile                     # Multi-stage Maven + Temurin 21 JRE image
├── render.yaml                    # 4-service Render Free Tier Blueprint
├── start-all.sh                   # Portable local cluster launcher (PID-tracked in .run/)
├── stop-all.sh                    # Graceful stop script targeting only .run/*.pid
└── start-public-tunnel.sh         # Opt-in ephemeral Cloudflare quick tunnel helper
```

---

## Local Setup

### Prerequisites
- **Java 21+** (`JAVA_HOME`, `JAVA_BIN`, `PATH`, or a local `jdk21/` directory)
- **Maven 3.9+** or each module's included `./mvnw` wrapper
- **Optional:** `cloudflared` (only if opting in to a temporary local tunnel)

### Option 1: Automated Start & Stop Scripts (Recommended)

```bash
./start-all.sh
```

This builds missing module JARs, discovers Java 21, starts `Server-1`–`Server-3` on `127.0.0.1:8081`–`8083` and the load balancer on `127.0.0.1:8080`, verifies `/health` on every process, and stores project PIDs in `.run/`.

Stop only the processes started by this project (stops the load balancer first with `SIGTERM` so `@PreDestroy` terminates any auto-scaled child JVMs):

```bash
./stop-all.sh
```

Opt-in temporary quick tunnel (never modifies `README.md` or Git):

```bash
./start-all.sh --tunnel
# or against an already-running local cluster:
./start-public-tunnel.sh
```

### Option 2: Manual Multi-Terminal Setup

Package both modules first (required so the local autoscaler can locate `backend-server`'s JAR):

```bash
cd backend-server && ./mvnw -DskipTests package
cd ../load-balancer && ./mvnw -DskipTests package
```

Start 3 backend instances in separate terminals from `backend-server/`:

```bash
PORT=8081 SERVER_NAME=Server-1 BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
PORT=8082 SERVER_NAME=Server-2 BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
PORT=8083 SERVER_NAME=Server-3 BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
```

Start the load balancer from `load-balancer/`:

```bash
BALANCER_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
```

Open:
- Booking Portal: `http://127.0.0.1:8080/`
- Operations Dashboard: `http://127.0.0.1:8080/dashboard.html`

---

## API Reference

### Load Balancer (`:8080`)

| Method & Path | Purpose | Responses |
| --- | --- | --- |
| `GET /health`, `GET /actuator/health` | Liveness and health status | `200` |
| `GET /api/sports` | Supported sports and venue metadata | `200` |
| `GET /api/bookings/availability?venueId=...&date=YYYY-MM-DD` | Available seat counts across the 6 daily slots | `200`, `400` |
| `GET /api/bookings/seats?venueId=...&date=YYYY-MM-DD&time=...` | 40-seat (`A1`–`D10`) availability map | `200`, `400` |
| `POST /api/bookings` | Reserves validated seats and routes to backends | `200`, `400`, `409`, `503` |
| `POST /book` | Legacy single-seat reservation endpoint (`seat` required) | `200`, `400`, `409`, `503` |
| `GET /api/proxy/{path}` | Health-aware HTTP `GET` proxy to backends | `200`, `4xx`, `503` |
| `GET /api/servers`, `GET /api/servers/events` | Backend pool status and scaling event history | `200` |
| `GET /api/metrics`, `GET /api/metrics/requests` | Aggregate metrics, rolling RPS, and recent requests | `200` |
| `GET /api/config`, `PUT /api/config/algorithm` | Routing strategy, autoscale config, and burst limits | `200`, `400` |
| `POST /api/traffic/generate` | Generates concurrent `/api/hello` load and triggers scaling | `200`, `400` |
| `POST /api/admin/reset`, `GET /admin/stats` | Protected admin reset/stats (`X-Admin-Token` required) | `200`, `403` |

### Backend Server (`:8081`–`:8083`)

| Method & Path | Purpose | Responses |
| --- | --- | --- |
| `GET /health`, `GET /actuator/health` | Backend health probe | `200` |
| `GET /api/hello`, `GET /api/data`, `GET /api/seats` | Sample routed endpoints and H2 seat list | `200` |
| `POST /book` | Atomically reserves seat in H2 | `200`, `400`, `409` |
| `DELETE /admin/seat-data` | Clears H2 seat rows (`X-Admin-Token` required) | `200`, `403` |

---

## Configuration Reference

| Spring Property | Environment Variable | Default | Description |
| --- | --- | --- | --- |
| `server.port` | `PORT` | `8080` (`8081` backend) | HTTP listen port |
| `balancer.backend-1..3` | `BALANCER_BACKEND_1..3` | `http://localhost:8081..8083` | Base backend URLs |
| `balancer.health-check-ms` | `HEALTH_CHECK_INTERVAL_MS` | `3000` | Parallel health check interval |
| `balancer.http.connect-timeout-ms` | `BALANCER_CONNECT_TIMEOUT_MS` | `3000` | Backend HTTP connect timeout |
| `balancer.http.read-timeout-ms` | `BALANCER_READ_TIMEOUT_MS` | `10000` | Backend HTTP read timeout |
| `balancer.autoscale.enabled` | `BALANCER_AUTOSCALE_ENABLED` | `true` | Enable local JVM autoscaling |
| `balancer.autoscale.requests-per-server` | `BALANCER_AUTOSCALE_REQUESTS_PER_SERVER` | `30` | Concurrency threshold per node |
| `balancer.autoscale.max-servers` | `BALANCER_AUTOSCALE_MAX_SERVERS` | `6` | Maximum active nodes |
| `balancer.autoscale.scale-in-idle-ms` | `BALANCER_AUTOSCALE_SCALE_IN_IDLE_MS` | `30000` | Idle period before scale-in |
| `balancer.traffic.max-requests` | `BALANCER_MAX_TRAFFIC_REQUESTS` | `10000` | Max requests per Traffic Lab burst |
| `balancer.traffic.max-concurrency` | `BALANCER_MAX_TRAFFIC_CONCURRENCY` | `10000` | Max concurrency per Traffic Lab burst |
| `balancer.admin.token` | `BALANCER_ADMIN_TOKEN` / `BACKEND_ADMIN_TOKEN` | _(empty)_ | Shared secret for `X-Admin-Token` |
| `balancer.admin.allow-unauthenticated` | `BALANCER_ADMIN_ALLOW_UNAUTHENTICATED` / `BACKEND_ADMIN_ALLOW_UNAUTHENTICATED` | `false` | Local-only opt-in when no token is set |

---

## Testing & CI

Run both module test suites and package builds:

```bash
cd backend-server && ./mvnw -B test package
cd ../load-balancer && ./mvnw -B test package
```

- **`backend-server` (`4` tests):** Health/info endpoints, `/book` validation (`400`) and duplicate conflict (`409`), 8-thread concurrent reservation race test, and `X-Admin-Token` enforcement (`403` vs `200`).
- **`load-balancer` (`13` tests):** Input validation, 8-thread concurrent booking conflicts, unhealthy-backend skipping and `503` fail-fast/recovery, 4xx non-tripping behavior, routing algorithms (`ROUND_ROBIN`, `WEIGHTED_ROUND_ROBIN`, `AUTO`), admin token protection, and `AutoScaler` unit checks using in-process `MockClientHttpRequest` backend stubs.
- **CI:** [`.github/workflows/ci.yml`](.github/workflows/ci.yml) runs `./mvnw -B test package` for both modules on JDK 21 on pushes and pull requests.

---

## Cloud Deployment (Render Free Tier)

[render.yaml](render.yaml) defines a 4-service Docker Blueprint (`murli-sports-booking-lb` + `murli-sports-backend-1`–`3`) using [Dockerfile](Dockerfile) and [deploy/container-entrypoint.sh](deploy/container-entrypoint.sh):
- Each service runs a single Spring Boot JVM inside its own 512 MB free container with `-XX:+UseContainerSupport -XX:MaxRAMPercentage=65.0 -XX:+UseSerialGC -Xss256k`.
- Render auto-generates `BALANCER_ADMIN_TOKEN` (`generateValue: true`) and injects it into `murli-sports-backend-1`–`3` via `fromService` so admin endpoints stay protected without storing secrets in Git.

---

## Known Limitations

- **In-memory state:** Load-balancer bookings, metrics, and per-backend H2 databases are non-persistent and reset on restart or Render idle sleep.
- **Cross-process duplicate boundary:** Simultaneous duplicate bookings are prevented atomically inside the single load-balancer JVM (`BookingService`) and per individual backend H2 instance (`SeatRepository`), **not** across separate backend H2 databases if requests bypass the load balancer or run across multiple load-balancer instances without shared external storage (e.g., PostgreSQL).
- **Multi-seat backend propagation:** Multi-seat reservations send one `/book` request per seat without distributed two-phase commit; if a backend call fails mid-booking, `BookingService` rolls back its reservation and returns `503` without compensating earlier H2 writes.
- **Demo scope:** Intended as a Computer Networks portfolio/PBL project rather than a production deployment; production autoscaling should use container orchestration (e.g., Kubernetes) and an external database.
