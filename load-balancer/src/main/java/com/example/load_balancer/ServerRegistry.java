package com.example.load_balancer;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ServerRegistry {
    private final CopyOnWriteArrayList<BackendServer> servers;
    private final ArrayDeque<Map<String, String>> lifecycleEvents = new ArrayDeque<>();
    public ServerRegistry(@Value("${balancer.backend-1:http://localhost:8081}") String first,
                          @Value("${balancer.backend-2:http://localhost:8082}") String second,
                          @Value("${balancer.backend-3:http://localhost:8083}") String third,
                          @Value("${balancer.base-servers:3}") int baseServers) {
        List<BackendServer> initial = new ArrayList<>();
        List<String> configured = List.of(first, second, third);
        for (int i = 0; i < Math.max(1, baseServers); i++) {
            String url = i < configured.size() ? configured.get(i) : "http://localhost:" + (8081 + i);
            initial.add(new BackendServer("Server-" + (i + 1), url));
        }
        servers = new CopyOnWriteArrayList<>(initial);
    }
    public List<BackendServer> all() { return List.copyOf(servers); }
    public List<BackendServer> active() { return servers.stream().filter(server -> !server.isRetired()).toList(); }
    public synchronized void add(BackendServer server) {
        if (servers.addIfAbsent(server)) addEvent(server.getName() + " added to the backend pool", "SCALE_OUT");
    }
    public synchronized void retire(BackendServer server) {
        if (servers.contains(server) && !server.isRetired()) {
            server.retire();
            addEvent(server.getName() + " scaled down after idle", "SCALE_IN");
        }
    }
    public synchronized void reactivate(BackendServer server) {
        if (servers.contains(server) && server.isRetired()) {
            server.reactivate();
            addEvent(server.getName() + " returned to the backend pool", "SCALE_OUT");
        }
    }
    public synchronized List<Map<String, String>> events() { return new ArrayList<>(lifecycleEvents); }
    private void addEvent(String message, String type) {
        lifecycleEvents.addFirst(Map.of("message", message, "type", type, "time", Instant.now().toString()));
        while (lifecycleEvents.size() > 20) lifecycleEvents.removeLast();
    }
}
