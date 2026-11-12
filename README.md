# Sports Booking Load Balancer (`sports-booking-lb`)

A Java 21 / Spring Boot 4.1.1 sports venue and seat-booking application fronted by a health-aware HTTP load balancer, live operations dashboard, traffic generator, and local JVM autoscaler.

## Live Deployment (Render Free Tier — $0/month)

- **Booking Portal:** https://murli-sports-booking-lb.onrender.com/
- **Operations Dashboard:** https://murli-sports-booking-lb.onrender.com/dashboard.html

> **Free-tier uptime & persistence notice:** These URLs use a stable `onrender.com` hostname, **not** continuous 24/7 uptime. Render's $0 free web services sleep after 15 minutes of inactivity (taking ~30–60 seconds per sleeping service on cold start), share a 750 free instance-hour/month workspace pool across the load balancer and 3 backend services (`BALANCER_AUTOSCALE_ENABLED=false`), and clear all in-memory bookings, metrics, and H2 seat records whenever a service sleeps or restarts.

## Architecture

### Local Development Architecture
- **Load Balancer (`load-balancer/`, default port `8080`)**:
  - Serves the multi-sport booking UI (`/` and `/booking.html`) and live Pulse operations dashboard (`/dashboard.html`).
  - Routes API/booking calls across healthy backends using `AUTO` (round robin under normal load; switches to least connections when any backend is unhealthy or average/peak concurrency rises), `ROUND_ROBIN`, `LEAST_CONNECTIONS`, or `WEIGHTED_ROUND_ROBIN` (`5:3:2` for base nodes, `1` for autoscaled nodes).
  - Performs concurrent `/health` probes every `3000 ms` (`balancer.health-check-ms`), marking a backend unhealthy after 3 consecutive failures and restoring it on 1 successful probe. Fails fast with HTTP `503` when no backend is healthy.
  - Runs an optional local `AutoScaler` that starts additional `backend-server` JVMs when Traffic Lab burst concurrency exceeds `requests-per-server` (default `30`, up to `max-servers` default `6`), reuses retired nodes, scales in after `30000 ms` idle, and shuts down managed child JVMs on exit.
- **Backend Pool (`backend-server/`, default ports `8081`–`8083`)**:
  - Independent Spring Boot + Spring Data JPA + in-memory H2 services exposing `/health`, `/api/hello`, `/api/data`, `POST /book`, `/api/seats`, and protected `DELETE /admin/seat-data`.
  - Uses an atomic conditional SQL update (`SeatRepository.book`) to return `409 Conflict` if the same seat key is booked twice on that node.

### Deployed Cloud Architecture (`render.yaml`)
- On Render's $0 free tier (512 MB RAM / 0.1 CPU per web service), running multiple Spring Boot + Hibernate/H2 JVMs inside a single 512 MB container causes memory exhaustion.
- The deployment configuration runs **1 `load-balancer` service + 3 `backend-server` services as separate Render free web services** connected via `BALANCER_BACKEND_1..3` over HTTPS, with `BALANCER_AUTOSCALE_ENABLED=false`, bounded Traffic Lab burst limits (`500` requests / `50` concurrency), extended read timeouts (`60000 ms`) for free-tier cold starts, and an auto-generated shared `BALANCER_ADMIN_TOKEN` secret.

## Prerequisites

- **Java 21+** (`JAVA_HOME`, `JAVA_BIN`, `PATH`, or a local `jdk21/` directory)
- **Maven 3.9+** or each module's included `./mvnw` wrapper
- **Optional:** `cloudflared` on `PATH` (or `CLOUDFLARED_BIN`) only if you explicitly opt in to a temporary local quick tunnel

## Local Setup & Scripts

### Option 1: Safe Start / Stop Scripts (Recommended)

```bash
./start-all.sh
```

`start-all.sh` builds missing module JARs, discovers Java dynamically, starts `Server-1`–`Server-3` on `127.0.0.1:8081`–`8083` and the load balancer on `127.0.0.1:8080`, verifies `/health` on every process, and records only its own PIDs in `.run/`.

Stop all processes started by this project cleanly (graceful `SIGTERM` to the load balancer first so `@PreDestroy` terminates any autoscaled child JVMs):

```bash
./stop-all.sh
```

Opt-in temporary public tunnel (never modifies `README.md` or Git):

```bash
./start-all.sh --tunnel
# or against an already-running cluster:
./start-public-tunnel.sh
```

### Option 2: Manual Multi-Terminal Run

Build both JARs first (required for local autoscaling):

```bash
cd backend-server && ./mvnw -DskipTests package
cd ../load-balancer && ./mvnw -DskipTests package
```

Start 3 backend instances in separate terminals from `backend-server/` (setting `BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true` or a shared `BACKEND_ADMIN_TOKEN` if using demo reset locally):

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
- Booking portal: `http://127.0.0.1:8080/`
- Operations dashboard: `http://127.0.0.1:8080/dashboard.html`

## API Reference

### Load Balancer Endpoints (`:8080`)
- `GET /health` — Load balancer liveness text (`Load Balancer is running`) and `/actuator/health`.
- `GET /api/sports` — Supported sports and venue metadata.
- `GET /api/bookings/availability?venueId=...&date=YYYY-MM-DD` — Slot-level seat counts across the 6 daily time intervals.
- `GET /api/bookings/seats?venueId=...&date=YYYY-MM-DD&time=...` — 40-seat arena map (`A1`–`D10`) with availability.
- `POST /api/bookings` — Validates `venueId`/`sport`, `date`, `time`, `seats` (`A1`–`D10`, unique), and `customerName` (required, `<= 60` chars). Returns `200 OK` with routed backend telemetry, `400 Bad Request` on invalid input, `409 Conflict` on duplicate seats, or `503 Service Unavailable` when no backend is healthy.
- `POST /book` — Legacy/compat single-seat form/query endpoint (`seat` required; returns `200`, `400`, `409`, or `503`).
- `GET /api/proxy/{path}` — Forwards `GET` requests to a healthy backend (`503` if none healthy; preserves backend `4xx` responses without marking nodes unhealthy).
- `GET /api/servers`, `GET /api/servers/events` — Active and retired backend statuses, active connections, request totals, and scaling events.
- `GET /api/metrics`, `GET /api/metrics/requests` — Aggregate request totals, failure counts, average latency, rolling RPS, and recent requests.
- `GET /api/config`, `PUT /api/config/algorithm` — Current routing strategy, effective algorithm, autoscaler configuration, and traffic burst caps.
- `POST /api/traffic/generate` — Generates concurrent `GET /api/hello` load (`requests`, `concurrency`) and triggers `AutoScaler` when enabled.
- `POST /api/admin/reset`, `GET /admin/stats` — Protected admin endpoints. Require `X-Admin-Token` matching `BALANCER_ADMIN_TOKEN` (returns `403 Forbidden` if missing/invalid or disabled when no token is configured unless `BALANCER_ADMIN_ALLOW_UNAUTHENTICATED=true` for local dev).

### Backend Endpoints (`:8081`–`:8083`)
- `GET /health`, `GET /api/hello`, `GET /api/data`, `GET /api/seats`
- `POST /book` — Atomically marks seat booked in H2 (`200 OK`, `400 Bad Request`, or `409 Conflict` if already booked).
- `DELETE /admin/seat-data` — Clears H2 seat records; requires `X-Admin-Token` when `BACKEND_ADMIN_TOKEN` is set (disabled with `403` otherwise unless `BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true`).

## Configuration

| Property | Env Variable | Default | Description |
| --- | --- | --- | --- |
| `server.port` | `PORT` | `8080` (`8081` backend) | HTTP listen port |
| `balancer.backend-1..3` | `BALANCER_BACKEND_1..3` | `http://localhost:8081..8083` | Base backend URLs |
| `balancer.health-check-ms` | `HEALTH_CHECK_INTERVAL_MS` | `3000` | Interval between parallel `/health` checks |
| `balancer.http.connect-timeout-ms` | `BALANCER_CONNECT_TIMEOUT_MS` | `3000` | Backend HTTP connect timeout |
| `balancer.http.read-timeout-ms` | `BALANCER_READ_TIMEOUT_MS` | `10000` | Backend HTTP read timeout |
| `balancer.autoscale.enabled` | `BALANCER_AUTOSCALE_ENABLED` | `true` | Enable local JVM autoscaling |
| `balancer.autoscale.requests-per-server` | `BALANCER_AUTOSCALE_REQUESTS_PER_SERVER` | `30` | Concurrency threshold per backend node |
| `balancer.autoscale.max-servers` | `BALANCER_AUTOSCALE_MAX_SERVERS` | `6` | Maximum active backend nodes |
| `balancer.autoscale.scale-in-idle-ms` | `BALANCER_AUTOSCALE_SCALE_IN_IDLE_MS` | `30000` | Idle time before scaling down extra nodes |
| `balancer.traffic.max-requests` | `BALANCER_MAX_TRAFFIC_REQUESTS` | `10000` | Max requests per Traffic Lab burst |
| `balancer.traffic.max-concurrency` | `BALANCER_MAX_TRAFFIC_CONCURRENCY` | `10000` | Max concurrency per Traffic Lab burst |
| `balancer.admin.token` | `BALANCER_ADMIN_TOKEN` | _(empty)_ | Shared secret required in `X-Admin-Token` |
| `balancer.admin.allow-unauthenticated` | `BALANCER_ADMIN_ALLOW_UNAUTHENTICATED` | `false` | Local-only opt-in when no token is configured |

## Tests & CI

Run both module test suites and package builds:

```bash
cd backend-server && ./mvnw -B test package
cd ../load-balancer && ./mvnw -B test package
```

GitHub Actions CI is configured in [.github/workflows/ci.yml](.github/workflows/ci.yml) to test and package both modules on JDK 21.

## Cloud Deployment (Render Free Tier)

Render offers **$0/month** free web services without a credit card:
- **Limits & Behavior:** Each free web service receives **512 MB RAM**, **0.1 shared CPU**, and shares **750 free instance-hours/month** across the workspace. Free web services **sleep after 15 minutes of inactivity** and take ~30–60 seconds to cold-start on the next request; local disk and in-memory state reset on sleep or restart.
- **How to Deploy at $0:**
  1. Push the feature branch to `murli0007/sports-booking-lb` and open/merge into `main` on GitHub.
  2. Sign in to [Render](https://dashboard.render.com/) (free account, no payment method required), select **New → Blueprint**, connect `murli0007/sports-booking-lb`, and apply [render.yaml](render.yaml).
  3. Confirm `BALANCER_BACKEND_1`, `BALANCER_BACKEND_2`, and `BALANCER_BACKEND_3` on `murli-sports-booking-lb` match the exact `https://<service>.onrender.com` URLs Render assigns to the 3 backend services.
  4. Wait for all 4 services to pass `/health`, then open the `murli-sports-booking-lb` URL (`/` and `/dashboard.html`).

## Current Limitations

- **In-memory state (not persistent):** Load-balancer reservations, traffic metrics, and backend H2 seat records live in memory and reset on restart or cloud sleep.
- **Cross-process duplicate boundary:** Simultaneous duplicate reservations are prevented atomically inside the single load-balancer JVM (`BookingService`) and inside each individual backend's H2 `SeatRepository`. Independent backend processes do **not** share a database with each other—clients bypassing the load balancer across separate backends or running multiple load-balancer replicas would require shared external persistence (e.g., PostgreSQL).
- **Multi-seat backend propagation:** Multi-seat reservations route one `/book` call per seat without distributed two-phase commit; if a backend fails mid-request, `BookingService` rolls back its reservation and returns `503` without compensating earlier seat writes on H2.
- **Not production-ready:** Intended as a Computer Networks demonstration project; production scaling should use shared external persistence and container orchestration (e.g., Kubernetes) rather than spawning child JVMs.
