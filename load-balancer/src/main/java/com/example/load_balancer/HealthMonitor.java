package com.example.load_balancer;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.beans.factory.annotation.Qualifier;

@Component
public class HealthMonitor {
    private final ServerRegistry registry;
    private final RestClient client;
    public HealthMonitor(ServerRegistry registry, @Qualifier("backendRestClient") RestClient client) {
        this.registry = registry; this.client = client;
    }

    @Scheduled(fixedDelayString = "${balancer.health-check-ms:3000}")
    public void checkServers() {
        registry.active().forEach(server -> {
            try {
                client.get().uri(server.getUrl() + "/health").retrieve().toBodilessEntity();
                server.recordSuccess();
            } catch (Exception e) {
                System.err.println("Health check failed for " + server.getName() + " (" + server.getUrl() + "): " + e.getClass().getName() + " - " + e.getMessage());
                server.recordFailure();
            }
        });
    }

    public boolean checkNow(BackendServer server) {
        try {
            client.get().uri(server.getUrl() + "/health").retrieve().toBodilessEntity();
            server.recordSuccess();
            return true;
        } catch (Exception e) {
            System.err.println("checkNow failed for " + server.getName() + " (" + server.getUrl() + "): " + e.getClass().getName() + " - " + e.getMessage());
            server.recordFailure();
            return false;
        }
    }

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
