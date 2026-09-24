package com.example.load_balancer;

import java.util.concurrent.atomic.AtomicInteger;

public class BackendServer {
    private final String name;
    private final String url;
    private final boolean autoScaled;
    private final AtomicInteger active = new AtomicInteger();
    private volatile boolean healthy;
    private volatile boolean retired;

    public BackendServer(String name, String url) { this(name, url, false); }
    public BackendServer(String name, String url, boolean autoScaled) {
        this.name = name; this.url = url; this.autoScaled = autoScaled;
    }
    public String getName() { return name; }
    public String getUrl() { return url; }
    public boolean isAutoScaled() { return autoScaled; }
    public boolean isRetired() { return retired; }
    public int getActiveConnections() { return active.get(); }
    public boolean isHealthy() { return healthy; }
    public void setHealthy(boolean healthy) { this.healthy = healthy; }
    public void retire() { this.retired = true; this.healthy = false; }
    public void reactivate() { this.retired = false; this.healthy = false; }
    public void begin() { active.incrementAndGet(); }
    public void end() { active.updateAndGet(value -> Math.max(0, value - 1)); }
}
