package com.example.load_balancer;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@RestController
@CrossOrigin(origins = "*")
public class LoadBalancerController {

    private final RestClient client = RestClient.create();
    private final RoutingService routing;
    private final MetricsService metrics;
    private final BookingService bookings;

    public LoadBalancerController(RoutingService routing, MetricsService metrics, BookingService bookings) {
        this.routing = routing; this.metrics = metrics; this.bookings = bookings;
    }

    private final List<String> servers = List.of(
            "http://localhost:8081",
            "http://localhost:8082",
            "http://localhost:8083"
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
                "status", server.isHealthy() ? "HEALTHY" : "UNHEALTHY",
                "activeConnections", server.getActiveConnections(),
                "requests", metrics.requestsFor(server.getName()))).toList();
    }

    @GetMapping("/api/metrics")
    public Map<String, Object> metrics() { return metrics.summary(); }

    @GetMapping("/api/metrics/requests")
    public List<Map<String, Object>> recentRequests() { return metrics.recent(); }

    @GetMapping("/api/metrics/servers")
    public List<Map<String, Object>> serverMetrics() { return serverStatus(); }

    @GetMapping("/api/config")
    public Map<String, String> config() { return Map.of("algorithm", routing.getAlgorithm()); }

    @PutMapping("/api/config/algorithm")
    public Map<String, String> configureAlgorithm(@RequestBody Map<String, String> body) {
        String algorithm = body.getOrDefault("algorithm", "");
        try { routing.setAlgorithm(algorithm); }
        catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); }
        return config();
    }

    @PostMapping("/api/traffic/generate")
    public Map<String, Object> generateTraffic(@RequestBody(required = false) Map<String, Integer> body) {
        int requests = body == null ? 100 : body.getOrDefault("requests", 100);
        if (requests < 1 || requests > 5000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Request count must be between 1 and 5000");
        AtomicInteger succeeded = new AtomicInteger();
        IntStream.range(0, requests).parallel().forEach(i -> {
            try { routing.get("/api/hello"); succeeded.incrementAndGet(); }
            catch (NoHealthyBackendException ignored) { }
        });
        return Map.of("requested", requests, "succeeded", succeeded.get(), "failed", requests - succeeded.get(),
                "statistics", metrics.summary());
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
                .uri("http://localhost:8081/api/seats")
                .retrieve()
                .body(Object.class);
    }
}
