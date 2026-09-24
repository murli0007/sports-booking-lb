package com.cn.backend_server;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.time.Instant;

@RestController
public class BookingController {
    private final SeatRepository repo;

    @Value("${server.port}")
    private int port;

    @Value("${server.name:Server}")
    private String serverName;

    public BookingController(SeatRepository repo) { this.repo = repo; }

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
    public Map<String, Object> book(@RequestParam String seat) throws InterruptedException {
        Thread.sleep(ThreadLocalRandom.current().nextInt(50, 200));   // simulate processing time
        if (!repo.existsById(seat)) repo.save(new Seat(seat));
        boolean ok = repo.book(seat) == 1;
        return Map.of("success", ok, "seat", seat, "server", port);
    }

    @GetMapping("/api/seats")
    public List<Seat> seats() {
        List<Seat> list = new ArrayList<>(repo.findAll());
        list.sort(Comparator.comparingInt((Seat s) -> Integer.parseInt(s.getId().substring(1))));
        return list;
    }

    @DeleteMapping("/admin/seat-data")
    public Map<String, Integer> resetSeatData() {
        int removed = (int) repo.count();
        repo.deleteAllInBatch();
        return Map.of("deleted", removed);
    }
}
