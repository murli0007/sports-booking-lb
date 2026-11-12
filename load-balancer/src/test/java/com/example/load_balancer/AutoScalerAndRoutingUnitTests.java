package com.example.load_balancer;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.*;

class AutoScalerAndRoutingUnitTests {

    @Test
    void serverRegistryNormalizesTrailingSlashesAndIgnoresBlankUrls() {
        ServerRegistry registry = new ServerRegistry("https://b1.example.com///", "  ", "http://localhost:8083/");
        assertEquals(2, registry.active().size());
        assertEquals(2, registry.baseCount());
        assertEquals("https://b1.example.com", registry.active().get(0).getUrl());
        assertEquals("http://localhost:8083", registry.active().get(1).getUrl());
    }

    @Test
    void autoScalerReportsDisabledAndMissingJarCleanly() {
        ServerRegistry registry = new ServerRegistry("http://127.0.0.1:18081", "http://127.0.0.1:18082", "http://127.0.0.1:18083");
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        HealthMonitor monitor = new HealthMonitor(registry, RestClient.create(), executor);

        AutoScaler disabledScaler = new AutoScaler(registry, monitor, false, 30, 6, 30000, "", "", false);
        Map<String, Object> disabledResult = disabledScaler.ensureCapacity(120);
        assertEquals(false, disabledResult.get("enabled"));
        assertEquals(false, disabledResult.get("scaled"));
        assertEquals(false, disabledScaler.getConfigSummary().get("enabled"));

        AutoScaler missingJarScaler = new AutoScaler(registry, monitor, true, 30, 6, 30000, "/nonexistent/backend.jar", "", false);
        Map<String, Object> missingJarResult = missingJarScaler.ensureCapacity(120);
        assertEquals(true, missingJarResult.get("enabled"));
        assertEquals(false, missingJarResult.get("scaled"));
        assertEquals(4, missingJarResult.get("desiredServers"));
        assertTrue(String.valueOf(missingJarResult.get("message")).contains("Backend JAR not found"));

        disabledScaler.stopManagedBackends();
        missingJarScaler.stopManagedBackends();
        executor.shutdown();
    }

    @Test
    void routingServiceSelectsAlgorithmsAndFailsFastWhenAllUnhealthy() {
        ServerRegistry registry = new ServerRegistry("http://b1:8081", "http://b2:8082", "http://b3:8083");
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        HealthMonitor monitor = new HealthMonitor(registry, RestClient.create(), executor);
        MetricsService metrics = new MetricsService();
        RoutingService routing = new RoutingService(registry, monitor, metrics, RestClient.create());

        assertEquals("AUTO", routing.getAlgorithm());
        routing.setAlgorithm("least-connections");
        assertEquals("LEAST_CONNECTIONS", routing.getAlgorithm());
        routing.setAlgorithm("weighted_round_robin");
        assertEquals("WEIGHTED_ROUND_ROBIN", routing.getAlgorithm());
        assertThrows(IllegalArgumentException.class, () -> routing.setAlgorithm("bogus"));

        registry.active().forEach(s -> s.setHealthy(false));
        assertThrows(NoHealthyBackendException.class, () -> routing.get("/api/hello"));
        assertEquals(1L, metrics.summary().get("failedRequests"));
        executor.shutdown();
    }

    @Test
    void backendServerHealthStateTransitionsRequireThreeFailuresAndRecoverOnOneSuccess() {
        BackendServer base = new BackendServer("Server-1", "http://localhost:8081");
        assertTrue(base.isHealthy());

        base.recordFailure();
        base.recordFailure();
        assertTrue(base.isHealthy());
        base.recordFailure();
        assertFalse(base.isHealthy());

        base.recordSuccess();
        assertTrue(base.isHealthy());

        BackendServer scaled = new BackendServer("Server-4", "http://localhost:8084", true);
        assertFalse(scaled.isHealthy());
        scaled.recordSuccess();
        assertTrue(scaled.isHealthy());
        scaled.retire();
        assertTrue(scaled.isRetired());
        assertFalse(scaled.isHealthy());
        scaled.reactivate();
        assertFalse(scaled.isRetired());
        assertFalse(scaled.isHealthy());
    }
}
