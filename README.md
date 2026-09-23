# Intelligent Network Traffic Load Balancer

Computer Networks PBL project: a sports venue booking site backed by a health-aware network load balancer and three independently configurable backend instances.

## Current milestone

- Backend endpoints: `GET /health`, `GET /api/hello`, `GET /api/data`.
- Sports venue booking site served at `http://localhost:8080/`: choose a venue, date, and available time slot. A confirmed booking is routed to one backend and shows which node handled it.
- Live network dashboard at `http://localhost:8080/dashboard.html` with server health, traffic distribution, latency, recent requests, and a rolling activity chart.
- Load balancer APIs: `GET /api/proxy/**`, `GET /api/servers`, `GET /api/metrics`, `GET /api/metrics/requests`, `GET /api/config`, `GET /api/bookings/availability`, and `POST /api/bookings`.
- Change strategy with `PUT /api/config/algorithm` and generate real concurrent requests with `POST /api/traffic/generate`.
- Health checks run every 3 seconds by default. Unhealthy nodes are skipped; if every node is unavailable, the proxy returns HTTP 503.
- Existing `/book` and `/api/seats` endpoints remain available. Demo time slot reservations are coordinated in the load balancer process so simultaneous attempts for the same venue/date/time cannot both succeed.
- Time slot reservations and metrics are in memory for this demonstration. Restarting the load balancer clears them; PostgreSQL persistence is a planned milestone.

## Run locally

Requirements: Java 17+ and Maven (or use each module's `./mvnw`). Start each backend in a separate terminal from `backend-server/`:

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

## Next roadmap milestones

Add PostgreSQL persistence for bookings, configuration, and request logs; replace dashboard polling with server-sent events; containerize the services; then compare algorithms with measured load runs. Record results from actual runs rather than estimates.
