# Intelligent Network Traffic Load Balancer

Computer Networks PBL project. The repository began as a seat booking/load balancing demo; the current milestone preserves that demo and adds independently configurable backend instances, health checks, failover, and a generic round-robin proxy.

## Current milestone

- Backend endpoints: `GET /health`, `GET /api/hello`, `GET /api/data`.
- Live dashboard served at `http://localhost:8080/` with server health, traffic distribution, latency, recent requests, and a rolling activity chart.
- Load balancer APIs: `GET /api/proxy/**`, `GET /api/servers`, `GET /api/metrics`, `GET /api/metrics/requests`, and `GET /api/config`.
- Change strategy with `PUT /api/config/algorithm` and generate real concurrent requests with `POST /api/traffic/generate`.
- Health checks run every 3 seconds by default. Unhealthy nodes are skipped; if every node is unavailable, the proxy returns HTTP 503.
- The booking demo remains available at `http://localhost:8080/booking.html`; existing `/book` and `/api/seats` endpoints remain available.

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

Add strategy implementations for least connections and weighted round robin, then request metrics, PostgreSQL persistence, traffic generation, the dashboard's real-time data, containerization, and measured algorithm comparisons. Performance results should come from actual runs.
