package com.example.load_balancer;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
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
    private final String adminToken;
    private final boolean allowUnauthenticatedAdmin;
    private final Map<BackendServer, Process> managed = new ConcurrentHashMap<>();
    private volatile long lastDemandAt;

    public AutoScaler(ServerRegistry registry, HealthMonitor healthMonitor,
                      @Value("${balancer.autoscale.enabled:true}") boolean enabled,
                      @Value("${balancer.autoscale.requests-per-server:30}") int requestsPerServer,
                      @Value("${balancer.autoscale.max-servers:6}") int maxServers,
                      @Value("${balancer.autoscale.scale-in-idle-ms:30000}") long scaleInIdleMs,
                      @Value("${balancer.autoscale.backend-jar:}") String configuredJar,
                      @Value("${balancer.admin.token:}") String adminToken,
                      @Value("${balancer.admin.allow-unauthenticated:false}") boolean allowUnauthenticatedAdmin) {
        this.registry = registry;
        this.healthMonitor = healthMonitor;
        this.enabled = enabled;
        this.requestsPerServer = Math.max(1, requestsPerServer);
        int minBase = Math.max(1, registry.baseCount());
        this.maxServers = Math.max(minBase, maxServers);
        this.scaleInIdleMs = Math.max(10_000L, scaleInIdleMs);
        this.backendJar = resolveJar(configuredJar);
        this.adminToken = adminToken == null ? "" : adminToken.trim();
        this.allowUnauthenticatedAdmin = allowUnauthenticatedAdmin;
    }

    public Map<String, Object> getConfigSummary() {
        return Map.of(
                "enabled", enabled,
                "requestsPerServer", requestsPerServer,
                "maxServers", maxServers,
                "scaleInIdleMs", scaleInIdleMs,
                "backendJarAvailable", backendJar != null && Files.isRegularFile(backendJar)
        );
    }

    public synchronized Map<String, Object> ensureCapacity(int concurrency) {
        lastDemandAt = System.currentTimeMillis();
        int minBase = Math.max(1, registry.baseCount());
        int desired = Math.min(maxServers, Math.max(minBase, (int) Math.ceil(concurrency / (double) requestsPerServer)));

        if (!enabled) {
            int currentHealthy = (int) registry.active().stream().filter(BackendServer::isHealthy).count();
            return Map.of(
                    "enabled", false,
                    "scaled", false,
                    "desiredServers", desired,
                    "activeServers", currentHealthy,
                    "addedServers", 0,
                    "reusedServers", 0,
                    "message", "Autoscaling is disabled; using fixed backend pool"
            );
        }

        List<BackendServer> initiallyHealthy = new ArrayList<>();
        for (BackendServer server : registry.active()) {
            if (server.isHealthy() || healthMonitor.probe(server)) {
                initiallyHealthy.add(server);
            }
        }
        retireExcess(desired);

        Set<BackendServer> healthySet = Set.copyOf(initiallyHealthy);
        List<BackendServer> healthy = new ArrayList<>();
        for (BackendServer server : registry.active()) {
            if (server.isHealthy() || healthMonitor.probe(server)) {
                healthy.add(server);
            }
        }
        int healthyOrStarting = healthy.size() + (int) managed.entrySet().stream()
                .filter(entry -> !entry.getKey().isRetired()
                        && entry.getValue().isAlive()
                        && !healthySet.contains(entry.getKey()))
                .count();
        int needed = Math.max(0, desired - healthyOrStarting);
        List<BackendServer> starting = new ArrayList<>();
        int startedCount = 0;
        int reusedCount = 0;

        if (needed > 0) {
            if (backendJar == null || !Files.isRegularFile(backendJar)) {
                return Map.of(
                        "enabled", true,
                        "scaled", false,
                        "desiredServers", desired,
                        "activeServers", healthy.size(),
                        "addedServers", 0,
                        "reusedServers", 0,
                        "message", "Backend JAR not found; build backend-server first"
                );
            }
            List<BackendServer> reusable = registry.all().stream()
                    .filter(server -> server.isAutoScaled() && server.isRetired())
                    .sorted(Comparator.comparingInt(this::port))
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
            for (int i = 0; i < needed && registry.active().size() < maxServers; i++) {
                BackendServer server = startBackend();
                if (server != null) {
                    starting.add(server);
                    startedCount++;
                }
            }
        }

        int failedStarts = 0;
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!starting.isEmpty() && System.nanoTime() < deadline) {
            Iterator<BackendServer> iterator = starting.iterator();
            while (iterator.hasNext()) {
                BackendServer server = iterator.next();
                Process proc = managed.get(server);
                if (proc == null || !proc.isAlive()) {
                    iterator.remove();
                    managed.remove(server);
                    registry.retire(server);
                    failedStarts++;
                    continue;
                }
                if (healthMonitor.probe(server)) {
                    iterator.remove();
                }
            }
            if (!starting.isEmpty()) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        // Clean up any servers that timed out before becoming healthy
        for (BackendServer unready : starting) {
            Process proc = managed.remove(unready);
            if (proc != null && proc.isAlive()) {
                stop(proc);
            }
            registry.retire(unready);
            failedStarts++;
        }

        int currentHealthy = (int) registry.active().stream().filter(BackendServer::isHealthy).count();
        String message = failedStarts > 0
                ? "Some auto-scaled backend instances failed to start or become healthy"
                : currentHealthy >= desired
                ? "Capacity ready (" + currentHealthy + " servers active)"
                : "Pool at " + currentHealthy + " of " + desired + " desired servers";
        return Map.of(
                "enabled", true,
                "scaled", (startedCount > 0 || reusedCount > 0) && failedStarts < startedCount + reusedCount,
                "desiredServers", desired,
                "activeServers", currentHealthy,
                "addedServers", Math.max(0, startedCount - reusedCount),
                "reusedServers", reusedCount,
                "message", message
        );
    }

    private BackendServer startBackend() {
        int maxPort = registry.all().stream().mapToInt(this::port).filter(p -> p > 0).max().orElse(8083);
        int port = maxPort + 1;
        int number = registry.all().stream().mapToInt(server -> serverNumber(server.getName())).max().orElse(3) + 1;
        BackendServer server = new BackendServer("Server-" + number, "http://localhost:" + port, true);
        if (!startBackendProcess(server)) return null;
        registry.add(server);
        return server;
    }

    private boolean startBackendProcess(BackendServer server) {
        int port = port(server);
        if (port <= 0) return false;
        try {
            String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            List<String> command = new ArrayList<>(List.of(
                    java, "-Xms32m", "-Xmx160m", "-jar", backendJar.toString(),
                    "--server.port=" + port,
                    "--server.address=127.0.0.1",
                    "--server.name=" + server.getName(),
                    "--backend.admin.allow-unauthenticated=" + allowUnauthenticatedAdmin
            ));
            if (!adminToken.isEmpty()) {
                command.add("--backend.admin.token=" + adminToken);
            }
            ProcessBuilder pb = new ProcessBuilder(command);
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
        if (!enabled || managed.isEmpty() || lastDemandAt == 0 || System.currentTimeMillis() - lastDemandAt < scaleInIdleMs) {
            return;
        }
        if (registry.active().stream().anyMatch(server -> server.getActiveConnections() != 0)) return;
        retireExcess(Math.max(1, registry.baseCount()));
    }

    public synchronized void recordDemand() {
        lastDemandAt = System.currentTimeMillis();
    }

    private void retireExcess(int desiredActive) {
        List<BackendServer> active = registry.active();
        int target = Math.max(Math.max(1, registry.baseCount()), desiredActive);
        if (active.size() <= target) return;
        active.stream()
                .filter(BackendServer::isAutoScaled)
                .filter(server -> server.getActiveConnections() == 0)
                .sorted(Comparator.comparingInt(this::port).reversed())
                .limit(Math.max(0, active.size() - target))
                .forEach(server -> {
                    registry.retire(server);
                    Process process = managed.remove(server);
                    if (process != null && process.isAlive()) {
                        stop(process);
                    }
                });
    }

    private int port(BackendServer server) {
        try {
            return URI.create(server.getUrl()).getPort();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static int serverNumber(String name) {
        try {
            return Integer.parseInt(name.substring(name.lastIndexOf('-') + 1));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    @PreDestroy
    public void stopManagedBackends() {
        managed.values().forEach(AutoScaler::stop);
        managed.clear();
    }

    private static void stop(Process process) {
        if (process == null || !process.isAlive()) return;
        process.destroy();
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private static Path resolveJar(String configured) {
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        for (Path candidate : List.of(
                Path.of("../backend-server/target/backend-server-0.0.1-SNAPSHOT.jar"),
                Path.of("backend-server/target/backend-server-0.0.1-SNAPSHOT.jar"))) {
            Path absolute = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(absolute)) return absolute;
        }
        return Path.of("../backend-server/target/backend-server-0.0.1-SNAPSHOT.jar").toAbsolutePath().normalize();
    }
}
