package com.example.load_balancer;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.beans.factory.annotation.Qualifier;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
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

    public LoadBalancerController(RoutingService routing, MetricsService metrics, BookingService bookings,
                                  AutoScaler autoScaler, @Qualifier("backendRestClient") RestClient client) {
        this.routing = routing;
        this.metrics = metrics;
        this.bookings = bookings;
        this.autoScaler = autoScaler;
        this.client = client;
    }

    @PostMapping("/book")
    public Map<String, Object> book(
            @RequestParam String seat,
            @RequestParam(required = false) String sport,
            @RequestParam(required = false) String venueId,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String time,
            @RequestParam(required = false) String customerName) {

        String targetVenue = venueId != null ? venueId : sport != null ? sport : "arun-jaitley";
        String normalizedVenue = bookings.normalizeVenue(targetVenue);
        String targetDate = date != null && !date.isBlank() ? date : java.time.LocalDate.now().plusDays(1).toString();
        String targetTime = time != null && !time.isBlank() ? time : "07:00 - 09:00";
        String name = customerName != null && !customerName.isBlank() ? customerName : "Guest User";

        try {
            // Reserve via BookingService which handles atomic seat registration and routes via RoutingService
            BookingService.Booking booking = bookings.reserve(normalizedVenue, targetDate, targetTime, List.of(seat), name);

            Map<String, Object> result = new HashMap<>();
            result.put("success", true);
            result.put("bookingId", booking.bookingId());
            result.put("seat", seat);
            result.put("sport", booking.sport());
            result.put("venue", booking.venue());
            result.put("date", booking.date());
            result.put("time", booking.time());
            result.put("customerName", booking.customerName());
            result.put("server", booking.server());
            result.put("latency", booking.latencyMs() + " ms");
            result.put("algorithm", booking.algorithm());
            return result;

        } catch (BookingService.SlotAlreadyBookedException e) {
            return Map.of(
                    "success", false,
                    "error", e.getMessage(),
                    "seat", seat
            );
        } catch (NoHealthyBackendException e) {
            return Map.of(
                    "success", false,
                    "error", "All backend servers are currently unavailable",
                    "seat", seat
            );
        } catch (Exception e) {
            // Fallback: direct load-balanced routing
            try {
                Map<String, String> params = new HashMap<>();
                if (sport != null) params.put("sport", sport);
                if (date != null) params.put("date", date);
                if (time != null) params.put("time", time);
                if (customerName != null) params.put("customerName", customerName);

                Map<String, Object> routed = routing.postBooking(seat, params);
                boolean success = Boolean.TRUE.equals(routed.get("success"));

                Map<String, Object> result = new HashMap<>();
                result.put("success", success);
                result.put("seat", seat);
                result.put("server", routed.getOrDefault("serverName", "Backend Server"));
                result.put("latency", routed.getOrDefault("latencyMs", 10L) + " ms");
                result.put("algorithm", routed.getOrDefault("algorithm", routing.getEffectiveAlgorithm()));
                return result;
            } catch (Exception ex) {
                return Map.of(
                        "success", false,
                        "error", "Routing error: " + ex.getMessage(),
                        "seat", seat
                );
            }
        }
    }

    @GetMapping("/admin/stats")
    public List<Map<String, Object>> stats() {
        List<Map<String, Object>> result = new ArrayList<>();
        List<BackendServer> all = routing.servers();
        for (BackendServer server : all) {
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
            return java.net.URI.create(url).getPort();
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
                "name", server.getName(), "url", server.getUrl(),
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
        return Map.of("algorithm", routing.getAlgorithm(), "effectiveAlgorithm", routing.getEffectiveAlgorithm(),
                "reason", routing.getAlgorithmReason());
    }

    @PutMapping("/api/config/algorithm")
    public Map<String, Object> configureAlgorithm(@RequestBody Map<String, String> body) {
        String algorithm = body.getOrDefault("algorithm", "");
        try {
            routing.setAlgorithm(algorithm);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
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
            } catch (Exception e) {
                backendResetFailures.add(server.getName());
            }
        }
        metrics.reset();
        return Map.of("bookingsRemoved", bookingsRemoved, "backendRowsRemoved", backendRowsRemoved,
                "backendResetFailures", backendResetFailures, "metricsReset", true);
    }

    @PostMapping("/api/traffic/generate")
    public Map<String, Object> generateTraffic(@RequestBody(required = false) Map<String, Integer> body) {
        int requests = body == null ? 100 : body.getOrDefault("requests", 100);
        int concurrency = body == null ? 20 : body.getOrDefault("concurrency", 20);
        if (requests < 1 || requests > 10000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Request count must be between 1 and 10000");
        if (concurrency < 1 || concurrency > 10000 || concurrency > requests)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Concurrency must be between 1 and the request count (maximum 10000)");

        Map<String, Object> scaling = autoScaler.ensureCapacity(concurrency);
        AtomicInteger succeeded = new AtomicInteger();
        long startedAt = System.nanoTime();

        // Safe burst processing with virtual threads to protect network socket limits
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
        return Map.of("requested", requests, "succeeded", succeeded.get(), "failed", requests - succeeded.get(),
                "concurrency", concurrency, "elapsedMs", elapsedMs,
                "requestsPerSecond", Math.round(requestsPerSecond * 10.0) / 10.0,
                "autoScaling", scaling, "statistics", metrics.summary());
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
    public BookingService.Booking createBooking(@RequestBody Map<String, Object> body) {
        try {
            Object venueObj = body.get("venueId");
            if (venueObj == null) venueObj = body.get("sport");
            String venueId = (venueObj != null && !venueObj.toString().isBlank() && !"null".equalsIgnoreCase(venueObj.toString()))
                    ? venueObj.toString().trim()
                    : "arun-jaitley";

            Object dateObj = body.get("date");
            String date = (dateObj != null && !dateObj.toString().isBlank() && !"null".equalsIgnoreCase(dateObj.toString()))
                    ? dateObj.toString().trim()
                    : java.time.LocalDate.now().plusDays(1).toString();

            Object timeObj = body.get("time");
            String time = (timeObj != null && !timeObj.toString().isBlank() && !"null".equalsIgnoreCase(timeObj.toString()))
                    ? timeObj.toString().trim()
                    : "07:00 - 09:00";

            Object nameObj = body.get("customerName");
            String customerName = (nameObj != null && !nameObj.toString().isBlank() && !"null".equalsIgnoreCase(nameObj.toString()))
                    ? nameObj.toString().trim()
                    : "Guest User";

            List<String> seats = new ArrayList<>();
            Object seatsObj = body.get("seats");
            if (seatsObj instanceof List<?> list) {
                for (Object item : list) {
                    if (item != null) {
                        String s = String.valueOf(item).trim();
                        if (!s.isEmpty()) seats.add(s);
                    }
                }
            } else if (body.containsKey("seat")) {
                String s = String.valueOf(body.get("seat")).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) seats.add(s);
            }

            if (seats.isEmpty()) {
                seats.add("A1");
            }

            return bookings.reserve(venueId, date, time, seats, customerName);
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
        } catch (Exception e) {
            return bookings.generateSeatsTemplate();
        }
    }
}
