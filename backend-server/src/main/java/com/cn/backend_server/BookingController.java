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
    public synchronized Map<String, Object> book(@RequestParam String seat,
                                                 @RequestParam(required = false) String sport,
                                                 @RequestParam(required = false) String date,
                                                 @RequestParam(required = false) String time,
                                                 @RequestParam(required = false) String customerName) throws InterruptedException {
        Thread.sleep(ThreadLocalRandom.current().nextInt(2, 10)); // minimal delay
        if (!repo.existsById(seat)) {
            repo.save(new Seat(seat));
        }
        repo.book(seat);
        Map<String, Object> res = new HashMap<>();
        res.put("success", true);
        res.put("seat", seat);
        res.put("sport", sport != null ? sport : "General");
        res.put("date", date != null ? date : "");
        res.put("time", time != null ? time : "");
        res.put("customerName", customerName != null ? customerName : "Guest");
        res.put("server", serverName);
        res.put("port", port);
        res.put("timestamp", Instant.now().toString());
        return res;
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
    public Map<String, Integer> resetSeatData() {
        int removed = (int) repo.count();
        repo.deleteAllInBatch();
        return Map.of("deleted", removed);
    }
}
