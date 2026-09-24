package com.example.load_balancer;

import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Local PBL autoscaler: starts additional backend-server JVMs when the requested
 * in-flight load exceeds the configured capacity of the healthy pool. */
@Component
public class AutoScaler {
    private final ServerRegistry registry;
    private final HealthMonitor healthMonitor;
    private final boolean enabled;
    private final int requestsPerServer;
    private final int maxServers;
    private final long scaleInIdleMs;
    private final Path backendJar;
    private final Map<BackendServer, Process> managed = new ConcurrentHashMap<>();
    private volatile long lastScaleUpAt;
    private int nextPort = 8084;
    private int nextServerNumber = 4;

    public AutoScaler(ServerRegistry registry, HealthMonitor healthMonitor,
                      @Value("${balancer.autoscale.enabled:true}") boolean enabled,
                      @Value("${balancer.autoscale.requests-per-server:2000}") int requestsPerServer,
                      @Value("${balancer.autoscale.max-servers:10}") int maxServers,
                      @Value("${balancer.autoscale.scale-in-idle-ms:120000}") long scaleInIdleMs,
                      @Value("${balancer.autoscale.backend-jar:}") String configuredJar) {
        this.registry = registry;
        this.healthMonitor = healthMonitor;
        this.enabled = enabled;
        this.requestsPerServer = Math.max(1, requestsPerServer);
        this.maxServers = Math.max(3, maxServers);
        this.scaleInIdleMs = Math.max(10000, scaleInIdleMs);
        this.backendJar = resolveJar(configuredJar);
    }

    public synchronized Map<String, Object> ensureCapacity(int concurrency) {
        List<BackendServer> healthy = new ArrayList<>();
        for (BackendServer server : registry.active()) {
            if (server.isHealthy() || healthMonitor.checkNow(server)) healthy.add(server);
        }
        int desired = Math.min(maxServers, Math.max(3, (int) Math.ceil(concurrency / (double) requestsPerServer)));
        int healthyOrStarting = healthy.size() + (int) managed.entrySet().stream()
                .filter(entry -> entry.getValue().isAlive() && !healthy.contains(entry.getKey())).count();
        int needed = Math.max(0, desired - healthyOrStarting);
        List<BackendServer> starting = new ArrayList<>();
        int startedCount = 0;
        if (enabled && needed > 0) {
            if (backendJar == null || !Files.isRegularFile(backendJar)) {
                return Map.of("enabled", true, "scaled", false, "desiredServers", desired,
                        "activeServers", healthy.size(), "message", "Backend JAR not found; build backend-server first");
            }
            for (int i = 0; i < needed; i++) {
                BackendServer server = startBackend();
                if (server != null) { starting.add(server); startedCount++; }
            }
            lastScaleUpAt = System.currentTimeMillis();
        }
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!starting.isEmpty() && System.nanoTime() < deadline) {
            starting.removeIf(server -> server.isHealthy() || healthMonitor.checkNow(server));
            if (!starting.isEmpty()) {
                try { Thread.sleep(250); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }
        int currentHealthy = (int) registry.active().stream().filter(BackendServer::isHealthy).count();
        String message = currentHealthy >= desired ? "Capacity ready"
                : !enabled ? "Autoscaling is disabled"
                : "Some new backend instances did not become healthy";
        return Map.of("enabled", enabled, "scaled", startedCount > 0,
                "desiredServers", desired, "activeServers", currentHealthy,
                "addedServers", startedCount, "message", message);
    }

    private BackendServer startBackend() {
        int port = nextPort++;
        String name = "Server-" + nextServerNumber++;
        BackendServer server = new BackendServer(name, "http://localhost:" + port, true);
        try {
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Process process = new ProcessBuilder(java, "-Xms32m", "-Xmx160m", "-jar", backendJar.toString(),
                    "--server.port=" + port, "--server.name=" + name)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            registry.add(server);
            managed.put(server, process);
            return server;
        } catch (Exception e) {
            return null;
        }
    }

    @Scheduled(fixedDelayString = "${balancer.autoscale.check-ms:30000}")
    public synchronized void scaleInWhenIdle() {
        if (managed.isEmpty() || System.currentTimeMillis() - lastScaleUpAt < scaleInIdleMs) return;
        for (Map.Entry<BackendServer, Process> entry : new ArrayList<>(managed.entrySet())) {
            BackendServer server = entry.getKey();
            Process process = entry.getValue();
            if (server.getActiveConnections() != 0) continue;
            registry.retire(server);
            managed.remove(server);
            stop(process);
        }
    }

    @PreDestroy
    public void stopManagedBackends() { managed.values().forEach(AutoScaler::stop); }

    private static void stop(Process process) {
        process.destroy();
        try { if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); process.destroyForcibly(); }
    }

    private static Path resolveJar(String configured) {
        if (configured != null && !configured.isBlank()) return Path.of(configured).toAbsolutePath().normalize();
        for (Path candidate : List.of(
                Path.of("../backend-server/target/backend-server-0.0.1-SNAPSHOT.jar"),
                Path.of("backend-server/target/backend-server-0.0.1-SNAPSHOT.jar"))) {
            Path absolute = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(absolute)) return absolute;
        }
        return Path.of("../backend-server/target/backend-server-0.0.1-SNAPSHOT.jar").toAbsolutePath().normalize();
    }
}
