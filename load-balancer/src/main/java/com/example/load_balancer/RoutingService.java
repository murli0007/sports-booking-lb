package com.example.load_balancer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class RoutingService {
    private final ServerRegistry registry;
    private final HealthMonitor monitor;
    private final MetricsService metrics;
    private final RestClient client = RestClient.builder().build();
    private final AtomicLong sequence = new AtomicLong();
    private final Object selectionLock = new Object();
    private volatile String algorithm = "ROUND_ROBIN";
    private static final int[] WEIGHTS = {5, 3, 2};

    public RoutingService(ServerRegistry registry, HealthMonitor monitor, MetricsService metrics) {
        this.registry = registry; this.monitor = monitor; this.metrics = metrics;
    }

    public Object get(String path) {
        List<BackendServer> all = registry.all();
        List<BackendServer> healthy = new ArrayList<>();
        for (BackendServer server : all) {
            if (server.isHealthy() || monitor.checkNow(server)) healthy.add(server);
        }
        if (healthy.isEmpty()) { metrics.recordFailure(path); throw new NoHealthyBackendException(); }

        List<BackendServer> candidates;
        synchronized (selectionLock) {
            candidates = orderedCandidates(healthy, all);
            candidates.get(0).begin();
        }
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
