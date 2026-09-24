package com.example.load_balancer;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.beans.factory.annotation.Qualifier;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@CrossOrigin(origins = "*")
public class LoadBalancerController {

    private final RestClient client;
    private final RoutingService routing;
    private final MetricsService metrics;
    private final BookingService bookings;
    private final AutoScaler autoScaler;
    private final int maxBurstConcurrency;

    public LoadBalancerController(RoutingService routing, MetricsService metrics, BookingService bookings,
                                  AutoScaler autoScaler, @Qualifier("backendRestClient") RestClient client,
                                  @Value("${balancer.traffic.max-concurrency:64}") int maxBurstConcurrency) {
        this.routing = routing; this.metrics = metrics; this.bookings = bookings; this.autoScaler = autoScaler;
        this.client = client; this.maxBurstConcurrency = Math.max(1, maxBurstConcurrency);
    }

    private final List<String> servers = List.of(
            "http://127.0.0.1:8081",
            "http://127.0.0.1:8082",
            "http://127.0.0.1:8083"
    );

    private final int[] requestCount = new int[3];
    private final int[] activeRequests = new int[3];
    private final int[] successCount = new int[3];
    private final int[] failedCount = new int[3];

    @PostMapping("/book")
    public synchronized Map<String, Object> book(
            @RequestParam String seat) {

        int serverIndex = getLeastLoadedServer();

        activeRequests[serverIndex]++;
        requestCount[serverIndex]++;

        long start = System.currentTimeMillis();

        try {
            Map response = client.post()
                    .uri(servers.get(serverIndex) + "/book?seat=" + seat)
                    .retrieve()
                    .body(Map.class);

            long latency = System.currentTimeMillis() - start;

            boolean success = Boolean.TRUE.equals(response.get("success"));

            if (success) {
                successCount[serverIndex]++;
            } else {
                failedCount[serverIndex]++;
            }

            Map<String, Object> result = new HashMap<>();

            result.put("success", success);
            result.put("seat", seat);
            result.put("server", 8081 + serverIndex);
            result.put("latency", latency + " ms");

            return result;

        } catch (Exception e) {

            failedCount[serverIndex]++;

            return Map.of(
                    "success", false,
                    "error", "Server unavailable",
                    "server", 8081 + serverIndex
            );

        } finally {
            activeRequests[serverIndex]--;
        }
    }

    private int getLeastLoadedServer() {

        int index = 0;

        for (int i = 1; i < activeRequests.length; i++) {

            if (activeRequests[i] < activeRequests[index]) {
                index = i;
            }
        }

        return index;
    }

    @GetMapping("/admin/stats")
    public synchronized List<Map<String, Object>> stats() {

        List<Map<String, Object>> result = new ArrayList<>();

        for (int i = 0; i < 3; i++) {

            result.add(Map.of(
                    "server", "Server " + (i + 1),
                    "port", 8081 + i,
                    "requests", requestCount[i],
                    "active", activeRequests[i],
                    "success", successCount[i],
                    "failed", failedCount[i]
            ));
        }

        return result;
    }

    @GetMapping("/health")
    public String health() {
        return "Load Balancer is running";
    }

    @GetMapping("/api/proxy/{*path}")
    public Object proxy(@PathVariable String path) {
        try { return routing.get(path); }
        catch (NoHealthyBackendException e) { throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage()); }
    }

    @GetMapping("/api/servers")
    public List<Map<String, Object>> serverStatus() {
        return routing.servers().stream().map(server -> Map.<String, Object>of(
                "name", server.getName(), "url", server.getUrl(),
                "status", server.isRetired() ? "SCALED_DOWN" : server.isHealthy() ? "HEALTHY" : "UNHEALTHY",
                "autoScaled", server.isAutoScaled(),
                "activeConnections", server.getActiveConnections(),
                "requests", metrics.requestsFor(server.getName()))).toList();
    }

    @GetMapping("/api/metrics")
    public Map<String, Object> metrics() { return metrics.summary(); }

    @GetMapping("/api/metrics/requests")
    public List<Map<String, Object>> recentRequests() { return metrics.recent(); }

    @GetMapping("/api/metrics/servers")
    public List<Map<String, Object>> serverMetrics() { return serverStatus(); }

    @GetMapping("/api/servers/events")
    public List<Map<String, String>> serverEvents() { return routing.serverEvents(); }

    @GetMapping("/api/config")
    public Map<String, Object> config() {
        return Map.of("algorithm", routing.getAlgorithm(), "effectiveAlgorithm", routing.getEffectiveAlgorithm(),
                "reason", routing.getAlgorithmReason());
    }

    @PutMapping("/api/config/algorithm")
    public Map<String, Object> configureAlgorithm(@RequestBody Map<String, String> body) {
        String algorithm = body.getOrDefault("algorithm", "");
        try { routing.setAlgorithm(algorithm); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); }
        return config();
    }

    @PostMapping("/api/admin/reset")
    public Map<String, Object> resetDemoData() {
        int bookingsRemoved = bookings.reset();
        int backendRowsRemoved = 0;
        List<String> backendResetFailures = new ArrayList<>();
        for (BackendServer server : routing.activeServers()) {
            try {
                Map<?, ?> response = client.delete().uri(server.getUrl() + "/admin/seat-data")
                        .retrieve().body(Map.class);
                if (response != null && response.get("deleted") instanceof Number count)
                    backendRowsRemoved += count.intValue();
            } catch (Exception e) { backendResetFailures.add(server.getName()); }
        }
        metrics.reset();
        return Map.of("bookingsRemoved", bookingsRemoved, "backendRowsRemoved", backendRowsRemoved,
                "backendResetFailures", backendResetFailures, "metricsReset", true);
    }

    @PostMapping("/api/traffic/generate")
    public Map<String, Object> generateTraffic(@RequestBody(required = false) Map<String, Integer> body) {
        int requests = body == null ? 100 : body.getOrDefault("requests", 100);
        int concurrency = body == null ? requests : body.getOrDefault("concurrency", requests);
        if (requests < 1 || requests > 10000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Request count must be between 1 and 10000");
        if (concurrency < 1 || concurrency > maxBurstConcurrency || concurrency > requests)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "In-flight concurrency must be between 1 and the request count (maximum " + maxBurstConcurrency + "). Total requests can still be up to 10000.");
        Map<String, Object> scaling = autoScaler.ensureCapacity(concurrency);
        AtomicInteger succeeded = new AtomicInteger();
        long startedAt = System.nanoTime();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int offset = 0; offset < requests; offset += concurrency) {
                int waveSize = Math.min(concurrency, requests - offset);
                CountDownLatch ready = new CountDownLatch(waveSize);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<?>> futures = new ArrayList<>(waveSize);
                for (int i = 0; i < waveSize; i++) {
                    futures.add(executor.submit(() -> {
                        ready.countDown();
                        try {
                            if (!start.await(15, TimeUnit.SECONDS)) return;
                            routing.get("/api/hello");
                            succeeded.incrementAndGet();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } catch (RuntimeException ignored) {
                            // Count the failed request in the response below.
                        }
                    }));
                }
                if (!ready.await(15, TimeUnit.SECONDS)) {
                    start.countDown();
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Timed out preparing the concurrent request burst");
                }
                start.countDown();
                for (Future<?> future : futures) future.get();
                autoScaler.recordDemand();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Traffic generation was interrupted");
        } catch (ExecutionException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "A generated request could not be completed");
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        double requestsPerSecond = elapsedMs == 0 ? succeeded.get() : succeeded.get() * 1000.0 / elapsedMs;
        return Map.of("requested", requests, "succeeded", succeeded.get(), "failed", requests - succeeded.get(),
                "concurrency", concurrency, "elapsedMs", elapsedMs,
                "requestsPerSecond", Math.round(requestsPerSecond * 10.0) / 10.0,
                "autoScaling", scaling, "statistics", metrics.summary());
    }

    @GetMapping("/api/bookings/availability")
    public List<Map<String, Object>> bookingAvailability(@RequestParam String venueId, @RequestParam String date) {
        try { return bookings.availability(venueId, date); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); }
    }

    @PostMapping("/api/bookings")
    public BookingService.Booking createBooking(@RequestBody Map<String, String> body) {
        try {
            return bookings.reserve(body.get("venueId"), body.get("date"), body.get("time"), body.get("customerName"));
        } catch (BookingService.SlotAlreadyBookedException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getMessage());
        } catch (NoHealthyBackendException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/api/seats")
    public Object seats() {

        return client.get()
                .uri("http://127.0.0.1:8081/api/seats")
                .retrieve()
                .body(Object.class);
    }
}
