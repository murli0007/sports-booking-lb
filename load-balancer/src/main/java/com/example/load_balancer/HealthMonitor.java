package com.example.load_balancer;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class HealthMonitor {
    private final ServerRegistry registry;
    private final RestClient client = RestClient.builder().build();
    public HealthMonitor(ServerRegistry registry) { this.registry = registry; }

    @Scheduled(fixedDelayString = "${balancer.health-check-ms:3000}")
    public void checkServers() {
        registry.all().forEach(server -> {
            try {
                client.get().uri(server.getUrl() + "/health").retrieve().toBodilessEntity();
                server.setHealthy(true);
            } catch (Exception ignored) { server.setHealthy(false); }
        });
    }

    public boolean checkNow(BackendServer server) {
        try {
            client.get().uri(server.getUrl() + "/health").retrieve().toBodilessEntity();
            server.setHealthy(true); return true;
        } catch (Exception ignored) { server.setHealthy(false); return false; }
    }
}
