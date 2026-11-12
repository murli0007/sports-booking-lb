package com.example.load_balancer;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@Service
public class RoutingService {
    private final ServerRegistry registry;
    private final HealthMonitor monitor;
    private final MetricsService metrics;
    private final RestClient client;
    private final AtomicLong sequence = new AtomicLong();
    private final Object selectionLock = new Object();
    private volatile String algorithm = "AUTO";
    private volatile String effectiveAlgorithm = "ROUND_ROBIN";
    private volatile String algorithmReason = "Normal load; distributing requests evenly.";

    public RoutingService(ServerRegistry registry, HealthMonitor monitor, MetricsService metrics,
                          @Qualifier("backendRestClient") RestClient client) {
        this.registry = registry;
        this.monitor = monitor;
        this.metrics = metrics;
        this.client = client;
    }

    public Object get(String path) {
        String normalizedPath = path.startsWith("/") ? path : "/" + path;
        List<BackendServer> candidates = selectCandidates(normalizedPath).candidates();
        for (BackendServer server : candidates) {
            server.begin();
            long start = System.nanoTime();
            try {
                Object response = client.get().uri(server.getUrl() + normalizedPath).retrieve().body(Object.class);
                server.recordSuccess();
                metrics.recordSuccess(server, (System.nanoTime() - start) / 1_000_000, normalizedPath);
                return response;
            } catch (HttpClientErrorException e) {
                throw new ResponseStatusException(e.getStatusCode(), e.getStatusText(), e);
            } catch (Exception e) {
                System.err.println("Routing get failed on " + server.getName() + " for path " + normalizedPath + ": " + e.getMessage());
                server.recordFailure();
            } finally {
                server.end();
            }
        }
        metrics.recordFailure(normalizedPath);
        throw new NoHealthyBackendException();
    }

    public Map<String, Object> postBooking(String slotId) {
        return postBooking(slotId, Map.of());
    }

    public Map<String, Object> postBooking(String slotId, Map<String, String> queryParams) {
        String path = "/book";
        Selection selection = selectCandidates(path);
        for (BackendServer server : selection.candidates()) {
            server.begin();
            long start = System.nanoTime();
            try {
                var builder = UriComponentsBuilder.fromUriString(server.getUrl()).path(path)
                        .queryParam("seat", slotId);
                if (queryParams != null) {
                    queryParams.forEach((key, value) -> {
                        if (!"seat".equals(key)) {
                            builder.queryParam(key, value);
                        }
                    });
                }
                var uri = builder.build().encode(StandardCharsets.UTF_8).toUri();
                Map<?, ?> response = client.post().uri(uri).retrieve().body(Map.class);
                long latency = (System.nanoTime() - start) / 1_000_000;
                server.recordSuccess();
                metrics.recordSuccess(server, latency, path);
                Map<String, Object> routed = new HashMap<>();
                if (response != null) {
                    response.forEach((key, value) -> routed.put(String.valueOf(key), value));
                }
                routed.put("serverName", server.getName());
                routed.put("serverUrl", server.getUrl());
                routed.put("latencyMs", latency);
                routed.put("algorithm", selection.effectiveAlgorithm());
                return routed;
            } catch (HttpClientErrorException.Conflict e) {
                throw new BookingService.SlotAlreadyBookedException();
            } catch (HttpClientErrorException e) {
                if (e.getStatusCode() == HttpStatus.BAD_REQUEST) {
                    throw new IllegalArgumentException("Backend rejected booking request: " + e.getStatusText(), e);
                }
                throw new ResponseStatusException(e.getStatusCode(), e.getStatusText(), e);
            } catch (Exception e) {
                System.err.println("Routing postBooking failed on " + server.getName() + ": " + e.getMessage());
                server.recordFailure();
            } finally {
                server.end();
            }
        }
        metrics.recordFailure(path);
        throw new NoHealthyBackendException();
    }

    private Selection selectCandidates(String path) {
        List<BackendServer> all = registry.active();
        List<BackendServer> healthy = new ArrayList<>();
        for (BackendServer server : all) {
            if (server.isHealthy()) {
                healthy.add(server);
            }
        }
        if (healthy.isEmpty()) {
            metrics.recordFailure(path);
            throw new NoHealthyBackendException();
        }
        synchronized (selectionLock) {
            String selectedAlgorithm = chooseAlgorithm(healthy, all);
            return new Selection(orderedCandidates(healthy, all, selectedAlgorithm), selectedAlgorithm);
        }
    }

    private String chooseAlgorithm(List<BackendServer> healthy, List<BackendServer> all) {
        if (!"AUTO".equals(algorithm)) {
            effectiveAlgorithm = algorithm;
            algorithmReason = "Manual override selected.";
            return algorithm;
        }
        if (healthy.size() < all.size()) {
            effectiveAlgorithm = "LEAST_CONNECTIONS";
            algorithmReason = "A backend is unhealthy; routing to the least busy healthy server.";
        } else {
            int busiest = healthy.stream().mapToInt(BackendServer::getActiveConnections).max().orElse(0);
            double average = healthy.stream().mapToInt(BackendServer::getActiveConnections).average().orElse(0);
            if (busiest >= 50 || average >= 10) {
                effectiveAlgorithm = "LEAST_CONNECTIONS";
                algorithmReason = "High concurrent load; routing to the least busy server.";
            } else {
                effectiveAlgorithm = "ROUND_ROBIN";
                algorithmReason = "Normal load; distributing requests evenly.";
            }
        }
        return effectiveAlgorithm;
    }

    private List<BackendServer> orderedCandidates(List<BackendServer> healthy, List<BackendServer> all, String selectedAlgorithm) {
        return switch (selectedAlgorithm) {
            case "LEAST_CONNECTIONS" -> leastConnectionsOrder(healthy);
            case "WEIGHTED_ROUND_ROBIN" -> weightedOrder(healthy, all);
            default -> roundRobinOrder(healthy);
        };
    }

    private List<BackendServer> leastConnectionsOrder(List<BackendServer> healthy) {
        int offset = (int) Math.floorMod(sequence.getAndIncrement(), healthy.size());
        List<BackendServer> rotated = new ArrayList<>(healthy.size());
        for (int i = 0; i < healthy.size(); i++) {
            rotated.add(healthy.get((offset + i) % healthy.size()));
        }
        rotated.sort(Comparator.comparingInt(BackendServer::getActiveConnections));
        return rotated;
    }

    private List<BackendServer> roundRobinOrder(List<BackendServer> healthy) {
        int start = (int) Math.floorMod(sequence.getAndIncrement(), healthy.size());
        List<BackendServer> order = new ArrayList<>();
        for (int i = 0; i < healthy.size(); i++) {
            order.add(healthy.get((start + i) % healthy.size()));
        }
        return order;
    }

    private List<BackendServer> weightedOrder(List<BackendServer> healthy, List<BackendServer> all) {
        List<BackendServer> schedule = new ArrayList<>();
        for (int index = 0; index < all.size(); index++) {
            BackendServer server = all.get(index);
            if (!healthy.contains(server)) continue;
            int weight = index < 3 ? new int[]{5, 3, 2}[index] : 1;
            for (int slot = 0; slot < weight; slot++) {
                schedule.add(server);
            }
        }
        if (schedule.isEmpty()) return healthy;
        BackendServer selected = schedule.get((int) Math.floorMod(sequence.getAndIncrement(), schedule.size()));
        List<BackendServer> order = new ArrayList<>();
        order.add(selected);
        for (BackendServer server : healthy) {
            if (!order.contains(server)) {
                order.add(server);
            }
        }
        return order;
    }

    public List<BackendServer> servers() { return registry.all(); }
    public List<BackendServer> activeServers() { return registry.active(); }
    public List<Map<String, String>> serverEvents() { return registry.events(); }
    public String getAlgorithm() { return algorithm; }
    public String getEffectiveAlgorithm() { return effectiveAlgorithm; }
    public String getAlgorithmReason() { return algorithmReason; }

    public void setAlgorithm(String requested) {
        String normalized = requested == null ? "" : requested.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        if (!List.of("AUTO", "ROUND_ROBIN", "LEAST_CONNECTIONS", "WEIGHTED_ROUND_ROBIN").contains(normalized)) {
            throw new IllegalArgumentException("Algorithm must be AUTO, ROUND_ROBIN, LEAST_CONNECTIONS, or WEIGHTED_ROUND_ROBIN");
        }
        algorithm = normalized;
    }

    private record Selection(List<BackendServer> candidates, String effectiveAlgorithm) {}
}
