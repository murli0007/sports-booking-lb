package com.example.load_balancer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class LoadBalancerController {

    private final RestClient client;
    private final RoutingService routing;
    private final MetricsService metrics;
    private final BookingService bookings;
    private final AutoScaler autoScaler;
    private final int maxTrafficRequests;
    private final int maxTrafficConcurrency;
    private final String adminToken;
    private final boolean allowUnauthenticatedAdmin;

    public LoadBalancerController(RoutingService routing,
                                  MetricsService metrics,
                                  BookingService bookings,
                                  AutoScaler autoScaler,
                                  @Qualifier("backendRestClient") RestClient client,
                                  @Value("${balancer.traffic.max-requests:10000}") int maxTrafficRequests,
                                  @Value("${balancer.traffic.max-concurrency:10000}") int maxTrafficConcurrency,
                                  @Value("${balancer.admin.token:}") String adminToken,
                                  @Value("${balancer.admin.allow-unauthenticated:false}") boolean allowUnauthenticatedAdmin) {
        this.routing = routing;
        this.metrics = metrics;
        this.bookings = bookings;
        this.autoScaler = autoScaler;
        this.client = client;
        this.maxTrafficRequests = Math.max(1, maxTrafficRequests);
        this.maxTrafficConcurrency = Math.max(1, maxTrafficConcurrency);
        this.adminToken = adminToken == null ? "" : adminToken.trim();
        this.allowUnauthenticatedAdmin = allowUnauthenticatedAdmin;
    }

    @PostMapping("/book")
    public ResponseEntity<Map<String, Object>> book(
            @RequestParam(required = false) String seat,
            @RequestParam(required = false) String sport,
            @RequestParam(required = false) String venueId,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String time,
            @RequestParam(required = false) String customerName) {

        if (seat == null || seat.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", "Seat parameter is required (e.g. A1)."
            ));
        }
        String normalizedSeat = seat.trim().toUpperCase(Locale.ROOT);
        String targetVenue = venueId != null && !venueId.isBlank() ? venueId
                : (sport != null && !sport.isBlank() ? sport : "arun-jaitley");
        String targetDate = date != null && !date.isBlank() ? date : java.time.LocalDate.now().plusDays(1).toString();
        String targetTime = time != null && !time.isBlank() ? time : BookingService.TIMES.get(0);

        try {
            BookingService.Booking booking = bookings.reserve(
                    targetVenue, targetDate, targetTime, List.of(normalizedSeat), customerName, true);

            Map<String, Object> result = new HashMap<>();
            result.put("success", true);
            result.put("bookingId", booking.bookingId());
            result.put("seat", normalizedSeat);
            result.put("sport", booking.sport());
            result.put("venue", booking.venue());
            result.put("date", booking.date());
            result.put("time", booking.time());
            result.put("customerName", booking.customerName());
            result.put("server", booking.server());
            result.put("latency", booking.latencyMs() + " ms");
            result.put("algorithm", booking.algorithm());
            return ResponseEntity.ok(result);

        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", e.getMessage(),
                    "seat", normalizedSeat
            ));
        } catch (BookingService.SlotAlreadyBookedException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "success", false,
                    "error", e.getMessage(),
                    "seat", normalizedSeat
            ));
        } catch (NoHealthyBackendException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                    "success", false,
                    "error", "All backend servers are currently unavailable",
                    "seat", normalizedSeat
            ));
        }
    }

    @GetMapping("/admin/stats")
    public List<Map<String, Object>> stats(@RequestHeader(value = "X-Admin-Token", required = false) String providedToken) {
        requireAdminAccess(providedToken);
        List<Map<String, Object>> result = new ArrayList<>();
        for (BackendServer server : routing.servers()) {
            int port = extractPort(server.getUrl());
            long reqs = metrics.requestsFor(server.getName());
            result.add(Map.of(
                    "server", server.getName(),
                    "port", port,
                    "requests", reqs,
                    "active", server.getActiveConnections(),
                    "status", server.isRetired() ? "SCALED_DOWN" : server.isHealthy() ? "HEALTHY" : "UNHEALTHY",
                    "healthy", server.isHealthy()
            ));
        }
        return result;
    }

    private int extractPort(String url) {
        try {
            int port = java.net.URI.create(url).getPort();
            return port > 0 ? port : (url.startsWith("https://") ? 443 : 80);
        } catch (Exception e) {
            return 8080;
        }
    }

    @GetMapping("/health")
    public String health() {
        return "Load Balancer is running";
    }

    @GetMapping("/api/sports")
    public List<Map<String, Object>> sports() {
        return bookings.sportsList();
    }

    @GetMapping("/api/proxy/{*path}")
    public Object proxy(@PathVariable String path) {
        try {
            return routing.get(path);
        } catch (NoHealthyBackendException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    @GetMapping("/api/servers")
    public List<Map<String, Object>> serverStatus() {
        return routing.servers().stream().map(server -> Map.<String, Object>of(
                "name", server.getName(),
                "url", server.getUrl(),
                "status", server.isRetired() ? "SCALED_DOWN" : server.isHealthy() ? "HEALTHY" : "UNHEALTHY",
                "autoScaled", server.isAutoScaled(),
                "activeConnections", server.getActiveConnections(),
                "requests", metrics.requestsFor(server.getName()))).toList();
    }

    @GetMapping("/api/metrics")
    public Map<String, Object> metrics() {
        return metrics.summary();
    }

    @GetMapping("/api/metrics/requests")
    public List<Map<String, Object>> recentRequests() {
        return metrics.recent();
    }

    @GetMapping("/api/metrics/servers")
    public List<Map<String, Object>> serverMetrics() {
        return serverStatus();
    }

    @GetMapping("/api/servers/events")
    public List<Map<String, String>> serverEvents() {
        return routing.serverEvents();
    }

    @GetMapping("/api/config")
    public Map<String, Object> config() {
        return Map.of(
                "algorithm", routing.getAlgorithm(),
                "effectiveAlgorithm", routing.getEffectiveAlgorithm(),
                "reason", routing.getAlgorithmReason(),
                "autoscale", autoScaler.getConfigSummary(),
                "traffic", Map.of("maxRequests", maxTrafficRequests, "maxConcurrency", maxTrafficConcurrency),
                "adminProtected", isAdminProtected()
        );
    }

    @PutMapping("/api/config/algorithm")
    public Map<String, Object> configureAlgorithm(@RequestBody(required = false) Map<String, String> body) {
        String algorithm = body == null ? "" : body.getOrDefault("algorithm", "");
        try {
            routing.setAlgorithm(algorithm);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        return config();
    }

    @PostMapping("/api/admin/reset")
    public Map<String, Object> resetDemoData(@RequestHeader(value = "X-Admin-Token", required = false) String providedToken) {
        requireAdminAccess(providedToken);
        int bookingsRemoved = bookings.reset();
        int backendRowsRemoved = 0;
        List<String> backendResetFailures = new ArrayList<>();
        for (BackendServer server : routing.activeServers()) {
            try {
                var request = client.delete().uri(server.getUrl() + "/admin/seat-data");
                if (!adminToken.isEmpty()) {
                    request = request.header("X-Admin-Token", adminToken);
                }
                Map<?, ?> response = request.retrieve().body(Map.class);
                if (response != null && response.get("deleted") instanceof Number count) {
                    backendRowsRemoved += count.intValue();
                }
            } catch (Exception e) {
                backendResetFailures.add(server.getName());
            }
        }
        metrics.reset();
        return Map.of(
                "bookingsRemoved", bookingsRemoved,
                "backendRowsRemoved", backendRowsRemoved,
                "backendResetFailures", backendResetFailures,
                "metricsReset", true
        );
    }

    @PostMapping("/api/traffic/generate")
    public Map<String, Object> generateTraffic(@RequestBody(required = false) Map<String, Object> body) {
        int requests = extractInt(body, "requests", 100);
        int concurrency = extractInt(body, "concurrency", 20);
        if (requests < 1 || requests > maxTrafficRequests) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Request count must be between 1 and " + maxTrafficRequests);
        }
        if (concurrency < 1 || concurrency > maxTrafficConcurrency || concurrency > requests) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Concurrency must be between 1 and " + Math.min(requests, maxTrafficConcurrency));
        }

        Map<String, Object> scaling = autoScaler.ensureCapacity(concurrency);
        AtomicInteger succeeded = new AtomicInteger();
        long startedAt = System.nanoTime();

        // Bound active burst socket concurrency while preserving total requests and autoscaler demand signal
        int maxBatchConcurrency = Math.min(concurrency, 100);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int offset = 0; offset < requests; offset += maxBatchConcurrency) {
                int waveSize = Math.min(maxBatchConcurrency, requests - offset);
                List<Future<?>> futures = new ArrayList<>(waveSize);
                for (int i = 0; i < waveSize; i++) {
                    futures.add(executor.submit(() -> {
                        try {
                            routing.get("/api/hello");
                            succeeded.incrementAndGet();
                        } catch (Exception ignored) {
                            // Count failed request
                        }
                    }));
                }
                for (Future<?> future : futures) {
                    future.get();
                }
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
        return Map.of(
                "requested", requests,
                "succeeded", succeeded.get(),
                "failed", requests - succeeded.get(),
                "concurrency", concurrency,
                "elapsedMs", elapsedMs,
                "requestsPerSecond", Math.round(requestsPerSecond * 10.0) / 10.0,
                "autoScaling", scaling,
                "statistics", metrics.summary()
        );
    }

    @GetMapping("/api/bookings/availability")
    public List<Map<String, Object>> bookingAvailability(@RequestParam String venueId, @RequestParam String date) {
        try {
            return bookings.availability(venueId, date);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/api/bookings/seats")
    public Map<String, Object> seatAvailability(@RequestParam String venueId,
                                                @RequestParam String date,
                                                @RequestParam String time) {
        try {
            return bookings.seatAvailability(venueId, date, time);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/api/bookings")
    public BookingService.Booking createBooking(@RequestBody(required = false) Map<String, Object> body) {
        if (body == null || body.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Booking payload is required.");
        }
        try {
            String venueId = readOptionalString(body.get("venueId"));
            if (venueId == null) {
                venueId = readOptionalString(body.get("sport"));
            }
            String date = readOptionalString(body.get("date"));
            String time = readOptionalString(body.get("time"));
            String customerName = readOptionalString(body.get("customerName"));

            List<String> seats = new ArrayList<>();
            Object seatsObj = body.get("seats");
            if (seatsObj instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null) {
                        String s = String.valueOf(item).trim();
                        if (!s.isEmpty()) seats.add(s);
                    }
                }
            } else if (body.get("seat") != null) {
                String s = readOptionalString(body.get("seat"));
                if (s != null) seats.add(s);
            }

            return bookings.reserve(venueId, date, time, seats, customerName, false);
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
        try {
            return routing.get("/api/seats");
        } catch (NoHealthyBackendException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    private boolean isAdminProtected() {
        return !adminToken.isEmpty() || !allowUnauthenticatedAdmin;
    }

    private void requireAdminAccess(String providedToken) {
        if (!adminToken.isEmpty()) {
            String candidate = providedToken == null ? "" : providedToken.trim();
            if (!MessageDigest.isEqual(
                    adminToken.getBytes(StandardCharsets.UTF_8),
                    candidate.getBytes(StandardCharsets.UTF_8))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Valid X-Admin-Token header is required.");
            }
            return;
        }
        if (!allowUnauthenticatedAdmin) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Admin endpoints are disabled unless BALANCER_ADMIN_TOKEN is configured.");
        }
    }

    private static String readOptionalString(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equalsIgnoreCase(text) ? null : text;
    }

    private static int extractInt(Map<String, Object> body, String key, int defaultValue) {
        if (body == null || !body.containsKey(key) || body.get(key) == null) return defaultValue;
        Object raw = body.get(key);
        if (raw instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Field '" + key + "' must be an integer.");
        }
    }
}
