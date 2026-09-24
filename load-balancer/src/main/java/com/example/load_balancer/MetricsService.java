package com.example.load_balancer;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;

@Service
public class MetricsService {
    private final AtomicLong total = new AtomicLong();
    private final AtomicLong successful = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong totalLatencyMs = new AtomicLong();
    private final ConcurrentHashMap<String, AtomicLong> serverRequests = new ConcurrentHashMap<>();
    private final ArrayDeque<Map<String, Object>> recent = new ArrayDeque<>();
    private final ArrayDeque<Long> recentTimes = new ArrayDeque<>();

    public void recordSuccess(BackendServer server, long latencyMs, String path) {
        total.incrementAndGet(); successful.incrementAndGet(); totalLatencyMs.addAndGet(latencyMs);
        serverRequests.computeIfAbsent(server.getName(), ignored -> new AtomicLong()).incrementAndGet();
        recordEventTime();
        synchronized (recent) {
            recent.addFirst(Map.of("time", Instant.now().toString(), "server", server.getName(), "path", path,
                    "status", "SUCCESS", "latencyMs", latencyMs));
            while (recent.size() > 12) recent.removeLast();
        }
    }

    public void recordFailure(String path) {
        total.incrementAndGet(); failed.incrementAndGet();
        recordEventTime();
        synchronized (recent) {
            recent.addFirst(Map.of("time", Instant.now().toString(), "server", "—", "path", path,
                    "status", "FAILED", "latencyMs", 0));
            while (recent.size() > 12) recent.removeLast();
        }
    }

    public long requestsFor(String name) { return serverRequests.getOrDefault(name, new AtomicLong()).get(); }
    private void recordEventTime() {
        long now = System.currentTimeMillis();
        synchronized (recentTimes) {
            recentTimes.addLast(now);
            while (!recentTimes.isEmpty() && recentTimes.peekFirst() < now - 10_000) recentTimes.removeFirst();
        }
    }
    public Map<String, Object> summary() {
        long count = successful.get();
        long rps;
        synchronized (recentTimes) { rps = Math.round((double) recentTimes.size() / 10); }
        return Map.of("totalRequests", total.get(), "successfulRequests", count, "failedRequests", failed.get(),
                "averageLatencyMs", count == 0 ? 0 : Math.round((double) totalLatencyMs.get() / count),
                "requestsPerSecond", rps);
    }
    public List<Map<String, Object>> recent() { synchronized (recent) { return new ArrayList<>(recent); } }

    public void reset() {
        total.set(0); successful.set(0); failed.set(0); totalLatencyMs.set(0);
        serverRequests.clear();
        synchronized (recent) { recent.clear(); }
        synchronized (recentTimes) { recentTimes.clear(); }
    }
}
