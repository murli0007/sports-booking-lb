package com.cn.backend_server;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class BookingController {
    private final SeatRepository repo;
    private final int simulatedDelayMs;
    private final String adminToken;
    private final boolean allowUnauthenticatedAdmin;

    @Value("${server.port}")
    private int port;

    @Value("${server.name:Server}")
    private String serverName;

    public BookingController(SeatRepository repo,
                             @Value("${backend.simulated-delay-ms:2}") int simulatedDelayMs,
                             @Value("${backend.admin.token:}") String adminToken,
                             @Value("${backend.admin.allow-unauthenticated:false}") boolean allowUnauthenticatedAdmin) {
        this.repo = repo;
        this.simulatedDelayMs = Math.max(0, simulatedDelayMs);
        this.adminToken = adminToken == null ? "" : adminToken.trim();
        this.allowUnauthenticatedAdmin = allowUnauthenticatedAdmin;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("server", serverName, "status", "UP");
    }

    @GetMapping("/api/hello")
    public Map<String, String> hello() {
        return Map.of("server", serverName, "message", "Hello from " + serverName);
    }

    @GetMapping("/api/data")
    public Map<String, Object> data() {
        return Map.of("server", serverName, "port", port, "status", "UP", "timestamp", Instant.now().toString());
    }

    @PostMapping("/book")
    public ResponseEntity<Map<String, Object>> book(@RequestParam(required = false) String seat,
                                                    @RequestParam(required = false) String sport,
                                                    @RequestParam(required = false) String date,
                                                    @RequestParam(required = false) String time,
                                                    @RequestParam(required = false) String customerName) throws InterruptedException {
        String normalizedSeat = seat == null ? "" : seat.trim();
        if (normalizedSeat.isEmpty() || normalizedSeat.length() > 120) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", "Seat identifier is required and must be at most 120 characters."
            ));
        }

        String normalizedName = customerName == null ? "Guest" : customerName.trim();
        if (normalizedName.isEmpty()) {
            normalizedName = "Guest";
        }
        if (normalizedName.length() > 60) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "error", "Customer name must be at most 60 characters."
            ));
        }

        if (simulatedDelayMs > 0) {
            Thread.sleep(ThreadLocalRandom.current().nextInt(1, simulatedDelayMs + 1));
        }

        if (!repo.existsById(normalizedSeat)) {
            try {
                repo.saveAndFlush(new Seat(normalizedSeat));
            } catch (DataIntegrityViolationException ignored) {
                // Another concurrent request created this seat record first.
            }
        }

        int updated = repo.book(normalizedSeat);
        if (updated == 0) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "success", false,
                    "error", "Seat " + normalizedSeat + " is already booked on " + serverName + ".",
                    "seat", normalizedSeat,
                    "server", serverName,
                    "port", port
            ));
        }

        Map<String, Object> res = new HashMap<>();
        res.put("success", true);
        res.put("seat", normalizedSeat);
        res.put("sport", sport != null && !sport.isBlank() ? sport.trim() : "General");
        res.put("date", date != null ? date.trim() : "");
        res.put("time", time != null ? time.trim() : "");
        res.put("customerName", normalizedName);
        res.put("server", serverName);
        res.put("port", port);
        res.put("timestamp", Instant.now().toString());
        return ResponseEntity.ok(res);
    }

    @GetMapping("/api/seats")
    public List<Seat> seats() {
        List<Seat> list = new ArrayList<>(repo.findAll());
        list.sort((s1, s2) -> {
            try {
                int n1 = Integer.parseInt(s1.getId().replaceAll("\\D+", ""));
                int n2 = Integer.parseInt(s2.getId().replaceAll("\\D+", ""));
                return Integer.compare(n1, n2);
            } catch (Exception e) {
                return s1.getId().compareTo(s2.getId());
            }
        });
        return list;
    }

    @DeleteMapping("/admin/seat-data")
    public Map<String, Integer> resetSeatData(@RequestHeader(value = "X-Admin-Token", required = false) String providedToken) {
        requireAdminAccess(providedToken);
        int removed = (int) repo.count();
        repo.deleteAllInBatch();
        return Map.of("deleted", removed);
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
                    "Admin endpoints are disabled unless BACKEND_ADMIN_TOKEN is configured.");
        }
    }
}
