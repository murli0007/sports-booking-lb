package com.example.load_balancer;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ServerRegistry {
    private final List<BackendServer> servers;
    public ServerRegistry(@Value("${balancer.backend-1:http://localhost:8081}") String first,
                          @Value("${balancer.backend-2:http://localhost:8082}") String second,
                          @Value("${balancer.backend-3:http://localhost:8083}") String third) {
        servers = List.of(new BackendServer("Server-1", first), new BackendServer("Server-2", second), new BackendServer("Server-3", third));
    }
    public List<BackendServer> all() { return servers; }
}
