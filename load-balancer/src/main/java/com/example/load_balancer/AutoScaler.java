package com.example.load_balancer;

import jakarta.annotation.PreDestroy;
import java.io.File;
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
    private volatile long lastDemandAt;

    public AutoScaler(ServerRegistry registry, HealthMonitor healthMonitor,
                      @Value("${balancer.autoscale.enabled:true}") boolean enabled,
                      @Value("${balancer.autoscale.requests-per-server:30}") int requestsPerServer,
                      @Value("${balancer.autoscale.max-servers:6}") int maxServers,
                      @Value("${balancer.autoscale.scale-in-idle-ms:30000}") long scaleInIdleMs,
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
        lastDemandAt = System.currentTimeMillis();
        List<BackendServer> healthy = new ArrayList<>();
        for (BackendServer server : registry.active()) {
            if (server.isHealthy() || healthMonitor.probe(server)) healthy.add(server);
        }
        int desired = Math.min(maxServers, Math.max(3, (int) Math.ceil(concurrency / (double) requestsPerServer)));
        if (enabled) retireExcess(desired);

        java.util.Set<BackendServer> initiallyHealthy = java.util.Set.copyOf(healthy);
        healthy = new ArrayList<>();
        for (BackendServer server : registry.active()) {
            if (server.isHealthy() || healthMonitor.probe(server)) healthy.add(server);
        }
        int healthyOrStarting = healthy.size() + (int) managed.entrySet().stream()
                .filter(entry -> !entry.getKey().isRetired() && entry.getValue().isAlive() && !initiallyHealthy.contains(entry.getKey())).count();
        int needed = Math.max(0, desired - healthyOrStarting);
        List<BackendServer> starting = new ArrayList<>();
        int startedCount = 0;
        int reusedCount = 0;

        if (enabled && needed > 0) {
            if (backendJar == null || !Files.isRegularFile(backendJar)) {
                return Map.of("enabled", true, "scaled", false, "desiredServers", desired,
                        "activeServers", healthy.size(), "message", "Backend JAR not found; build backend-server first");
            }
            List<BackendServer> reusable = registry.all().stream()
                    .filter(server -> server.isAutoScaled() && server.isRetired())
                    .sorted(java.util.Comparator.comparingInt(this::port))
                    .toList();
            for (BackendServer server : reusable) {
                if (needed == 0) break;
                Process oldProc = managed.get(server);
                boolean processAlive = oldProc != null && oldProc.isAlive();
                if (processAlive && healthMonitor.probe(server)) {
                    registry.reactivate(server);
                    server.recordSuccess();
                    reusedCount++;
                    needed--;
                } else if (startBackendProcess(server)) {
                    registry.reactivate(server);
                    server.setHealthy(false);
                    starting.add(server);
                    startedCount++;
                    reusedCount++;
                    needed--;
                }
            }
            for (int i = 0; i < needed && registry.all().size() < maxServers; i++) {
                BackendServer server = startBackend();
                if (server != null) { starting.add(server); startedCount++; }
            }
        }

        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!starting.isEmpty() && System.nanoTime() < deadline) {
            starting.removeIf(server -> healthMonitor.probe(server));
            if (!starting.isEmpty()) {
                try { Thread.sleep(250); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
            }
        }

        int currentHealthy = (int) registry.active().stream().filter(BackendServer::isHealthy).count();
        String message = currentHealthy >= desired ? "Capacity ready (" + currentHealthy + " servers active)"
                : !enabled ? "Autoscaling is disabled"
                : "Some new backend instances did not become healthy in time";
        return Map.of("enabled", enabled, "scaled", startedCount > 0 || reusedCount > 0,
                "desiredServers", desired, "activeServers", currentHealthy,
                "addedServers", startedCount, "reusedServers", reusedCount, "message", message);
    }

    private BackendServer startBackend() {
        int port = registry.all().stream().mapToInt(this::port).max().orElse(8083) + 1;
        int number = registry.all().stream().mapToInt(server -> serverNumber(server.getName())).max().orElse(3) + 1;
        BackendServer server = new BackendServer("Server-" + number, "http://localhost:" + port, true);
        server.setHealthy(false);
        if (!startBackendProcess(server)) return null;
        registry.add(server);
        return server;
    }

    private boolean startBackendProcess(BackendServer server) {
        int port = port(server);
        try {
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            ProcessBuilder pb = new ProcessBuilder(java, "-Xms32m", "-Xmx160m", "-jar", backendJar.toString(),
                    "--server.port=" + port, "--server.name=" + server.getName());
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = pb.start();
            managed.put(server, process);
            return true;
        } catch (Exception e) {
            System.err.println("Failed to launch auto-scaled backend " + server.getName() + ": " + e.getMessage());
            return false;
        }
    }

    @Scheduled(fixedDelayString = "${balancer.autoscale.check-ms:5000}")
    public synchronized void scaleInWhenIdle() {
        if (managed.isEmpty() || lastDemandAt == 0 || System.currentTimeMillis() - lastDemandAt < scaleInIdleMs) return;
        if (registry.active().stream().anyMatch(server -> server.getActiveConnections() != 0)) return;
        retireExcess(3);
    }

    public synchronized void recordDemand() {
        lastDemandAt = System.currentTimeMillis();
    }

    private void retireExcess(int desiredActive) {
        List<BackendServer> active = registry.active();
        int target = Math.max(3, desiredActive);
        if (active.size() <= target) return;
        active.stream().filter(BackendServer::isAutoScaled).filter(server -> server.getActiveConnections() == 0)
                .sorted(java.util.Comparator.comparingInt(this::port).reversed())
                .limit(Math.max(0, active.size() - target)).forEach(server -> {
                    registry.retire(server);
                    Process process = managed.get(server);
                    if (process != null && process.isAlive()) stop(process);
                });
    }

    private int port(BackendServer server) {
        try { return java.net.URI.create(server.getUrl()).getPort(); }
        catch (RuntimeException e) { return -1; }
    }

    private static int serverNumber(String name) {
        try { return Integer.parseInt(name.substring(name.lastIndexOf('-') + 1)); }
        catch (RuntimeException e) { return 0; }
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
