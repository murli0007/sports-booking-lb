package com.example.load_balancer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.beans.factory.annotation.Qualifier;

@Service
public class RoutingService {
    private final ServerRegistry registry;
    private final HealthMonitor monitor;
    private final MetricsService metrics;
    private final RestClient client;
    private final AtomicLong sequence = new AtomicLong();
    private final Object selectionLock = new Object();
    private volatile String algorithm = "ROUND_ROBIN";

    public RoutingService(ServerRegistry registry, HealthMonitor monitor, MetricsService metrics,
                          @Qualifier("backendRestClient") RestClient client) {
        this.registry = registry; this.monitor = monitor; this.metrics = metrics; this.client = client;
    }

    public Object get(String path) {
        List<BackendServer> candidates = selectCandidates(path);
        for (int index = 0; index < candidates.size(); index++) {
            BackendServer server = candidates.get(index);
            if (index > 0) server.begin();
            long start = System.nanoTime();
            try {
                Object response = client.get().uri(server.getUrl() + path).retrieve().body(Object.class);
                metrics.recordSuccess(server, (System.nanoTime() - start) / 1_000_000, path);
                return response;
            } catch (Exception ignored) {
                server.setHealthy(false);
            } finally { server.end(); }
        }
        metrics.recordFailure(path);
        throw new NoHealthyBackendException();
    }

    public Map<String, Object> postBooking(String slotId) {
        String path = "/book";
        List<BackendServer> candidates = selectCandidates(path);
        for (int index = 0; index < candidates.size(); index++) {
            BackendServer server = candidates.get(index);
            if (index > 0) server.begin();
            long start = System.nanoTime();
            try {
                var uri = UriComponentsBuilder.fromUriString(server.getUrl()).path(path)
                        .queryParam("seat", slotId).build().encode(StandardCharsets.UTF_8).toUri();
                Map<?, ?> response = client.post().uri(uri).retrieve().body(Map.class);
                long latency = (System.nanoTime() - start) / 1_000_000;
                metrics.recordSuccess(server, latency, path);
                Map<String, Object> routed = new java.util.HashMap<>();
                if (response != null) response.forEach((key, value) -> routed.put(String.valueOf(key), value));
                routed.put("serverName", server.getName());
                routed.put("latencyMs", latency);
                return routed;
            } catch (Exception ignored) {
                server.setHealthy(false);
            } finally { server.end(); }
        }
        metrics.recordFailure(path);
        throw new NoHealthyBackendException();
    }

    private List<BackendServer> selectCandidates(String path) {
        List<BackendServer> all = registry.all();
        List<BackendServer> healthy = new ArrayList<>();
        for (BackendServer server : all) {
            if (server.isHealthy() || monitor.checkNow(server)) healthy.add(server);
        }
        if (healthy.isEmpty()) { metrics.recordFailure(path); throw new NoHealthyBackendException(); }
        synchronized (selectionLock) {
            List<BackendServer> candidates = orderedCandidates(healthy, all);
            candidates.get(0).begin();
            return candidates;
        }
    }

    private List<BackendServer> orderedCandidates(List<BackendServer> healthy, List<BackendServer> all) {
        return switch (algorithm) {
            case "LEAST_CONNECTIONS" -> healthy.stream().sorted(Comparator.comparingInt(BackendServer::getActiveConnections)).toList();
            case "WEIGHTED_ROUND_ROBIN" -> weightedOrder(healthy, all);
            default -> roundRobinOrder(healthy);
        };
    }

    private List<BackendServer> roundRobinOrder(List<BackendServer> healthy) {
        int start = (int) Math.floorMod(sequence.getAndIncrement(), healthy.size());
        List<BackendServer> order = new ArrayList<>();
        for (int i = 0; i < healthy.size(); i++) order.add(healthy.get((start + i) % healthy.size()));
        return order;
    }

    private List<BackendServer> weightedOrder(List<BackendServer> healthy, List<BackendServer> all) {
        List<BackendServer> order = new ArrayList<>();
        long position = Math.floorMod(sequence.getAndIncrement(), 10);
        for (int offset = 0; offset < 10; offset++) {
            int slot = (int) ((position + offset) % 10);
            int selected = slot < 5 ? 0 : slot < 8 ? 1 : 2;
            BackendServer server = all.get(selected);
            if (healthy.contains(server) && !order.contains(server)) order.add(server);
        }
        for (BackendServer server : healthy) if (!order.contains(server)) order.add(server);
        return order;
    }

    public List<BackendServer> servers() { return registry.all(); }
    public String getAlgorithm() { return algorithm; }
    public void setAlgorithm(String requested) {
        String normalized = requested.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (!List.of("ROUND_ROBIN", "LEAST_CONNECTIONS", "WEIGHTED_ROUND_ROBIN").contains(normalized))
            throw new IllegalArgumentException("Algorithm must be ROUND_ROBIN, LEAST_CONNECTIONS, or WEIGHTED_ROUND_ROBIN");
        algorithm = normalized;
    }
}
