# Intelligent Network Traffic Load Balancer

Computer Networks PBL project: a sports venue booking site backed by a health-aware network load balancer and an autoscaling pool of backend instances.

## Current milestone

- Backend endpoints: `GET /health`, `GET /api/hello`, `GET /api/data`.
- Sports venue booking site served at `http://localhost:8080/`: choose a venue, date, and available time slot. A confirmed booking is routed to one backend and shows which node handled it.
- Live network dashboard at `http://localhost:8080/dashboard.html` with server health, traffic distribution, latency, recent requests, and a rolling activity chart.
- Load balancer APIs: `GET /api/proxy/**`, `GET /api/servers`, `GET /api/servers/events`, `GET /api/metrics`, `GET /api/metrics/requests`, `GET /api/config`, `GET /api/bookings/availability`, `POST /api/bookings`, and `POST /api/admin/reset`.
- Routing defaults to `AUTO`: it uses round robin at normal load and least connections when concurrency rises or a backend is unhealthy. Round robin, least connections, and weighted round robin remain available as manual overrides with `PUT /api/config/algorithm`.
- Generate concurrent traffic with `POST /api/traffic/generate`; the dashboard lets you set total requests and in-flight concurrency independently.
- The traffic generator automatically scales the local backend pool when in-flight demand exceeds 2,000 requests per healthy server (configurable). New backend JVMs join health checks and routing; after two idle minutes their processes stop, while retired nodes, request totals, and scale events remain visible in the dashboard.
- Health checks run every 3 seconds by default. Unhealthy nodes are skipped; if every node is unavailable, the proxy returns HTTP 503.
- Existing `/book` and `/api/seats` endpoints remain available. Demo time slot reservations are coordinated in the load balancer process so simultaneous attempts for the same venue/date/time cannot both succeed.
- Time slot reservations and metrics are in memory for this demonstration. Use **Reset demo data** in the dashboard to clear reservations, backend seat records, and traffic metrics without restarting services; PostgreSQL persistence is a planned milestone.

## Run locally

Requirements: Java 21+ and Maven (or use each module's `./mvnw`). Build the backend JAR first so the local autoscaler can launch replicas:

```bash
cd backend-server && ./mvnw -DskipTests package
```

Start the initial backend pool in separate terminals from `backend-server/`:

```bash
PORT=8081 SERVER_NAME=Server-1 ./mvnw spring-boot:run
PORT=8082 SERVER_NAME=Server-2 ./mvnw spring-boot:run
PORT=8083 SERVER_NAME=Server-3 ./mvnw spring-boot:run
```

Start the load balancer from `load-balancer/`:

```bash
./mvnw spring-boot:run
```

Try these requests:

```bash
curl http://localhost:8080/api/proxy/api/hello
curl http://localhost:8080/api/proxy/api/data
curl http://localhost:8080/api/servers
```

Stop one backend to see the balancer skip it, then restart it to see it rejoin after a successful health check. Backend URLs can be overridden with `BALANCER_BACKEND_1`, `BALANCER_BACKEND_2`, and `BALANCER_BACKEND_3` via Spring properties `balancer.backend-1`, `balancer.backend-2`, and `balancer.backend-3` (for example using `--balancer.backend-1=http://host:8081`).

## Publish a public demo URL

The root `Dockerfile` and `render.yaml` define a single Docker web service that runs the load balancer and its three base backends. To publish it, connect this private GitHub repository to Render, create a Blueprint from `render.yaml`, and deploy branch `codex/phase-one`. Render assigns the service a public `onrender.com` URL. Its free service can sleep after 15 minutes without traffic and loses in-memory demo bookings and metrics when it restarts; the first request after sleeping can take about a minute to wake it. The local project data is intentionally a demo and not durable storage.

Autoscaling can be configured with `balancer.autoscale.enabled`, `balancer.autoscale.requests-per-server` (default `2000`), `balancer.autoscale.max-servers` (default `10`), `balancer.autoscale.scale-in-idle-ms` (default `30000`), and `balancer.autoscale.backend-jar` if the backend JAR is outside the default module path. The local scaler reuses previously scaled-down node names and ports before creating new ones. After 30 seconds without generated traffic, it returns the pool to the three base backends; retired rows stay visible as lifecycle history. This local PBL demo starts backend JVM processes; production deployments should use an orchestrator such as Kubernetes to add service replicas.

## Next roadmap milestones

Add PostgreSQL persistence for bookings, configuration, and request logs; replace dashboard polling with server-sent events; containerize the services; then compare algorithms with measured load runs. Record results from actual runs rather than estimates.
