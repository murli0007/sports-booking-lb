# Sports Booking Load Balancer (`sports-booking-lb`)

A Java 21 / Spring Boot sports venue seat-booking application backed by a health-aware HTTP load balancer, live operations dashboard, concurrent traffic generator, and local JVM autoscaler.

## Live Demo


- **Booking Portal:** https://murli-sports-booking-lb.onrender.com/
- **Operations Dashboard:** https://murli-sports-booking-lb.onrender.com/dashboard.html

> **Free-Tier Notice (Stable Hostname, Not Continuous Uptime):** Hosted on Render's $0/month Free tier (4 separate 512 MB / 0.1 CPU web services: 1 load balancer + 3 backends). Services sleep after 15 minutes of inactivity (~30–60s cold start per sleeping service), share 750 workspace hours/month, disable local JVM autoscaling (`BALANCER_AUTOSCALE_ENABLED=false`), and reset all in-memory bookings, metrics, and H2 seat data on sleep or restart.

## Features

- **Multi-Sport Booking Portal (`/`):** Book seats (`A1`–`D10`) across 5 sports venues, dates within 90 days, and 6 daily time intervals, with live cluster status and per-booking routing telemetry.
- **Health-Aware Routing & Failover:** Supports `AUTO` (Round Robin under normal load; switches to Least Connections under high concurrency or degraded nodes), `ROUND_ROBIN`, `LEAST_CONNECTIONS`, and `WEIGHTED_ROUND_ROBIN` (`5:3:2`). Concurrent `/health` probes run every `3000 ms` (3 failures → unhealthy; 1 success → recovered) and fail fast with `503` when all backends are down.
- **Validation & Concurrency Control:** Validates venues, dates, time slots, unique seat IDs, and attendee names (`400 Bad Request`), enforces atomic duplicate-seat conflict checks (`409 Conflict`), and protects admin endpoints with `X-Admin-Token` (`403 Forbidden`).
- **Operations Dashboard (`/dashboard.html`) & Traffic Lab:** Live RPS chart, request distribution donut, recent request log, and configurable burst generator that triggers local JVM autoscaling (`Server-4..N`) when enabled.

## Architecture

```mermaid
flowchart LR
    Client["Browser / Client"] -->|HTTPS| LB["Load Balancer (:8080)"]
    LB -->|"/health · /book · /api/hello"| B1["Backend Server-1 (:8081 · JPA + H2)"]
    LB -->|"/health · /book · /api/hello"| B2["Backend Server-2 (:8082 · JPA + H2)"]
    LB -->|"/health · /book · /api/hello"| B3["Backend Server-3 (:8083 · JPA + H2)"]
    LB -.->|"Local AutoScaler"| B4["Scaled Backends (:8084+)"]
```

| Environment | Topology | Autoscaling | Traffic Lab Caps | Read Timeout |
| --- | --- | --- | --- | --- |
| **Local (`start-all.sh`)** | 1 LB + 3 backend JVMs (`127.0.0.1`) | Enabled (up to 6 JVMs) | `10,000` req / `10,000` conc | `10,000 ms` |
| **Render (`render.yaml`)** | 4 Docker web services (HTTPS) | Disabled (`false`) | `500` req / `50` conc | `60,000 ms` |

## Local Setup

**Prerequisites:** Java 21+ and Maven 3.9+ (or each module's `./mvnw`).

### Quick Start (Recommended)

```bash
./start-all.sh   # Builds missing JARs, starts Server-1..3 (:8081-8083) + LB (:8080), tracks PIDs in .run/
./stop-all.sh    # Gracefully stops only project-tracked processes (and auto-scaled children)
```

- Booking Portal: `http://127.0.0.1:8080/`
- Operations Dashboard: `http://127.0.0.1:8080/dashboard.html`

### Manual Start

```bash
cd backend-server && ./mvnw -DskipTests package
cd ../load-balancer && ./mvnw -DskipTests package
```

Run 3 backends from `backend-server/` (in separate terminals):

```bash
PORT=8081 SERVER_NAME=Server-1 BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
PORT=8082 SERVER_NAME=Server-2 BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
PORT=8083 SERVER_NAME=Server-3 BACKEND_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
```

Run the load balancer from `load-balancer/`:

```bash
BALANCER_ADMIN_ALLOW_UNAUTHENTICATED=true ./mvnw spring-boot:run
```

## API Endpoints

### Load Balancer (`:8080`)

| Endpoint | Description | Status Codes |
| --- | --- | --- |
| `GET /health`, `GET /actuator/health` | Liveness and health status | `200` |
| `GET /api/sports` | Supported sports and venue metadata | `200` |
| `GET /api/bookings/availability` | Open seat counts across 6 time slots (`venueId`, `date`) | `200`, `400` |
| `GET /api/bookings/seats` | 40-seat availability map (`venueId`, `date`, `time`) | `200`, `400` |
| `POST /api/bookings` | Validates and routes seat reservations | `200`, `400`, `409`, `503` |
| `POST /book` | Legacy single-seat reservation endpoint | `200`, `400`, `409`, `503` |
| `GET /api/proxy/{path}` | Health-aware `GET` proxy to backends | `200`, `4xx`, `503` |
| `GET /api/servers`, `/api/servers/events` | Backend health states, connections, and scale events | `200` |
| `GET /api/metrics`, `/api/metrics/requests` | Aggregate metrics, RPS, and recent requests | `200` |
| `GET /api/config`, `PUT /api/config/algorithm` | Routing algorithm, autoscale config, and burst limits | `200`, `400` |
| `POST /api/traffic/generate` | Concurrent `/api/hello` load generator | `200`, `400` |
| `POST /api/admin/reset`, `GET /admin/stats` | Admin reset/stats (`X-Admin-Token` required) | `200`, `403` |

### Backend Server (`:8081`–`:8083`)

| Endpoint | Description | Status Codes |
| --- | --- | --- |
| `GET /health`, `GET /actuator/health` | Backend health probe | `200` |
| `GET /api/hello`, `/api/data`, `/api/seats` | Sample backend APIs and H2 seat list | `200` |
| `POST /book` | Atomically marks seat booked in H2 | `200`, `400`, `409` |
| `DELETE /admin/seat-data` | Clears H2 seat records (`X-Admin-Token` required) | `200`, `403` |

## Configuration

| Property | Env Variable | Default |
| --- | --- | --- |
| `server.port` | `PORT` | `8080` (`8081` backend) |
| `balancer.backend-1..3` | `BALANCER_BACKEND_1..3` | `http://localhost:8081..8083` |
| `balancer.health-check-ms` | `HEALTH_CHECK_INTERVAL_MS` | `3000` |
| `balancer.http.connect-timeout-ms` | `BALANCER_CONNECT_TIMEOUT_MS` | `3000` |
| `balancer.http.read-timeout-ms` | `BALANCER_READ_TIMEOUT_MS` | `10000` |
| `balancer.autoscale.enabled` | `BALANCER_AUTOSCALE_ENABLED` | `true` |
| `balancer.autoscale.requests-per-server` | `BALANCER_AUTOSCALE_REQUESTS_PER_SERVER` | `30` |
| `balancer.autoscale.max-servers` | `BALANCER_AUTOSCALE_MAX_SERVERS` | `6` |
| `balancer.autoscale.scale-in-idle-ms` | `BALANCER_AUTOSCALE_SCALE_IN_IDLE_MS` | `30000` |
| `balancer.traffic.max-requests` | `BALANCER_MAX_TRAFFIC_REQUESTS` | `10000` |
| `balancer.traffic.max-concurrency` | `BALANCER_MAX_TRAFFIC_CONCURRENCY` | `10000` |
| `balancer.admin.token` | `BALANCER_ADMIN_TOKEN` / `BACKEND_ADMIN_TOKEN` | _(empty)_ |
| `balancer.admin.allow-unauthenticated` | `BALANCER_ADMIN_ALLOW_UNAUTHENTICATED` / `BACKEND_ADMIN_ALLOW_UNAUTHENTICATED` | `false` |

## Tests, CI & Deployment

```bash
cd backend-server && ./mvnw -B test package
cd ../load-balancer && ./mvnw -B test package
```

- **Automated Tests & CI:** `backend-server` runs 4 tests and `load-balancer` runs 13 tests; [`.github/workflows/ci.yml`](.github/workflows/ci.yml) runs both modules on JDK 21.
- **Render Blueprint:** [`render.yaml`](render.yaml) deploys 4 Docker services using [`Dockerfile`](Dockerfile) and [`deploy/container-entrypoint.sh`](deploy/container-entrypoint.sh), with Render auto-generating and sharing `BALANCER_ADMIN_TOKEN`.

## Limitations

- **In-memory state:** Bookings, traffic metrics, and per-backend H2 records reset on restart or Render idle sleep.
- **Cross-process boundary:** Duplicate bookings are prevented atomically inside the single load-balancer JVM and per individual backend H2 instance, not across separate backend databases if requests bypass the load balancer or span multiple load-balancer replicas without a shared database (e.g., PostgreSQL).
- **Multi-seat writes:** Multi-seat reservations send one `/book` call per seat without distributed two-phase commit; if a backend fails mid-booking, the load balancer rolls back its reservation and returns `503`.
- **Portfolio / PBL scope:** Designed as a Computer Networks demonstration project rather than a production deployment.
