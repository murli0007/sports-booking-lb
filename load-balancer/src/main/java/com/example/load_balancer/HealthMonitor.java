package com.example.load_balancer;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HealthMonitor {
    private final ServerRegistry registry;
    private final RestClient client;
    private final ExecutorService executor;

    public HealthMonitor(ServerRegistry registry,
                         @Qualifier("backendRestClient") RestClient client,
                         @Qualifier("backendHttpExecutor") ExecutorService executor) {
        this.registry = registry;
        this.client = client;
        this.executor = executor;
    }

    @Scheduled(fixedDelayString = "${balancer.health-check-ms:3000}")
    public void checkServers() {
        List<BackendServer> active = registry.active();
        if (active.isEmpty()) return;
        List<CompletableFuture<Void>> checks = active.stream()
                .map(server -> CompletableFuture.runAsync(() -> checkNow(server), executor))
                .toList();
        CompletableFuture.allOf(checks.toArray(CompletableFuture[]::new)).join();
    }

    public boolean checkNow(BackendServer server) {
        boolean wasHealthy = server.isHealthy();
        try {
            client.get().uri(server.getUrl() + "/health").retrieve().toBodilessEntity();
            server.recordSuccess();
            return true;
        } catch (Exception e) {
            server.recordFailure();
            if (wasHealthy && !server.isHealthy()) {
                System.err.println("Marked " + server.getName() + " (" + server.getUrl() + ") unhealthy: " + e.getMessage());
            }
            return false;
        }
    }

    /** Non-mutating readiness probe for newly launched or reactivated instances. */
    public boolean probe(BackendServer server) {
        try {
            client.get().uri(server.getUrl() + "/health").retrieve().toBodilessEntity();
            server.recordSuccess();
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }
}
