package com.example.load_balancer;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class RoutingService {
    private final ServerRegistry registry;
    private final HealthMonitor monitor;
    private final RestClient client = RestClient.builder().build();
    private final AtomicLong sequence = new AtomicLong();
    public RoutingService(ServerRegistry registry, HealthMonitor monitor) { this.registry = registry; this.monitor = monitor; }

    public Object get(String path) {
        List<BackendServer> servers = registry.all();
        int start = (int) Math.floorMod(sequence.getAndIncrement(), servers.size());
        for (int offset = 0; offset < servers.size(); offset++) {
            BackendServer server = servers.get((start + offset) % servers.size());
            if (!server.isHealthy() && !monitor.checkNow(server)) continue;
            server.begin();
            try { return client.get().uri(server.getUrl() + path).retrieve().body(Object.class); }
            catch (Exception ignored) { server.setHealthy(false); }
            finally { server.end(); }
        }
        throw new NoHealthyBackendException();
    }
    public List<BackendServer> servers() { return registry.all(); }
}
