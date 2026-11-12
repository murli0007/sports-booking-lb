package com.example.load_balancer;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.main.allow-bean-definition-overriding=true",
        "balancer.backend-1=http://stub-backend-1:8081",
        "balancer.backend-2=http://stub-backend-2:8082",
        "balancer.backend-3=http://stub-backend-3:8083",
        "balancer.autoscale.enabled=false",
        "balancer.health-check-ms=600000",
        "balancer.admin.token=test-admin-secret"
})
class LoadBalancerApplicationTests {

    private static final Map<String, StubBackend> STUBS = Map.of(
            "http://stub-backend-1:8081", new StubBackend("Server-1"),
            "http://stub-backend-2:8082", new StubBackend("Server-2"),
            "http://stub-backend-3:8083", new StubBackend("Server-3")
    );

    @TestConfiguration
    static class StubClientConfig {
        @Bean("backendRestClient")
        @Primary
        RestClient stubBackendRestClient() {
            ClientHttpRequestFactory factory = (uri, method) -> new MockClientHttpRequest(method, uri) {
                @Override
                protected org.springframework.http.client.ClientHttpResponse executeInternal() throws IOException {
                        String base = uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
                        StubBackend stub = STUBS.get(base);
                        if (stub == null) {
                            throw new IOException("Unknown stub backend: " + base);
                        }
                        StubResponse resp = stub.handle(uri, method, getHeaders());
                        byte[] bytes = resp.json().getBytes(StandardCharsets.UTF_8);
                        MockClientHttpResponse response = new MockClientHttpResponse(bytes, resp.status());
                        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                        response.getHeaders().setContentLength(bytes.length);
                        return response;
                }
            };
            return RestClient.builder().requestFactory(factory).build();
        }
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private BookingService bookingService;

    @Autowired
    private RoutingService routingService;

    @Autowired
    private ServerRegistry serverRegistry;

    @Autowired
    private HealthMonitor healthMonitor;

    @Autowired
    private MetricsService metricsService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        STUBS.values().forEach(StubBackend::reset);
        serverRegistry.all().forEach(BackendServer::recordSuccess);
        routingService.setAlgorithm("AUTO");
        bookingService.reset();
        metricsService.reset();
    }

    private String futureDate(int daysAhead) {
        return LocalDate.now().plusDays(daysAhead).toString();
    }

    @Test
    void sportsAndSeatAvailabilityEndpointsWork() throws Exception {
        String date = futureDate(3);
        mockMvc.perform(get("/api/sports"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5));

        mockMvc.perform(get("/api/bookings/availability").param("venueId", "arun-jaitley").param("date", date))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(6))
                .andExpect(jsonPath("$[0].availableSeats").value(40));

        mockMvc.perform(get("/api/bookings/seats")
                        .param("venueId", "arun-jaitley")
                        .param("date", date)
                        .param("time", "07:00 - 09:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalSeats").value(40))
                .andExpect(jsonPath("$.availableSeats").value(40));
    }

    @Test
    void bookingValidationReturnsClearBadRequestErrors() throws Exception {
        String validDate = futureDate(5);

        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"unknown-arena\",\"date\":\"" + validDate + "\",\"time\":\"07:00 - 09:00\",\"seats\":[\"A1\"],\"customerName\":\"Alice\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"arun-jaitley\",\"date\":\"2020-01-01\",\"time\":\"07:00 - 09:00\",\"seats\":[\"A1\"],\"customerName\":\"Alice\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"arun-jaitley\",\"date\":\"" + validDate + "\",\"time\":\"99:99\",\"seats\":[\"A1\"],\"customerName\":\"Alice\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"arun-jaitley\",\"date\":\"" + validDate + "\",\"time\":\"07:00 - 09:00\",\"seats\":[\"Z99\"],\"customerName\":\"Alice\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"arun-jaitley\",\"date\":\"" + validDate + "\",\"time\":\"07:00 - 09:00\",\"seats\":[\"A1\",\"a1\"],\"customerName\":\"Alice\"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"arun-jaitley\",\"date\":\"" + validDate + "\",\"time\":\"07:00 - 09:00\",\"seats\":[\"A1\"],\"customerName\":\"   \"}"))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/book").param("seat", "INVALID"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void concurrentDuplicateReservationsAllowOnlyOneWinner() throws Exception {
        String date = futureDate(7);
        String payload = "{\"venueId\":\"city-arena\",\"date\":\"" + date + "\",\"time\":\"09:30 - 11:30\",\"seats\":[\"A1\"],\"customerName\":\"Concurrent User\"}";

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(() -> {
                    ready.countDown();
                    go.await();
                    MvcResult result = mockMvc.perform(post("/api/bookings")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(payload))
                            .andReturn();
                    return result.getResponse().getStatus();
                });
            }
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> task : tasks) {
                futures.add(executor.submit(task));
            }
            ready.await();
            go.countDown();
            for (Future<Integer> future : futures) {
                statuses.add(future.get());
            }
        }

        assertEquals(1, statuses.stream().filter(s -> s == 200).count());
        assertEquals(threads - 1, statuses.stream().filter(s -> s == 409).count());

        mockMvc.perform(get("/api/bookings/seats")
                        .param("venueId", "city-arena")
                        .param("date", date)
                        .param("time", "09:30 - 11:30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableSeats").value(39))
                .andExpect(jsonPath("$.bookedSeats").value(1));
    }

    @Test
    void unhealthyBackendsAreSkippedAndReturn503WhenAllAreDown() throws Exception {
        StubBackend stub1 = STUBS.get("http://stub-backend-1:8081");
        StubBackend stub2 = STUBS.get("http://stub-backend-2:8082");
        StubBackend stub3 = STUBS.get("http://stub-backend-3:8083");

        stub1.setHealthy(false);
        BackendServer first = serverRegistry.active().get(0);
        for (int i = 0; i < 3; i++) {
            assertFalse(healthMonitor.checkNow(first));
        }
        assertFalse(first.isHealthy());

        int beforeServer1Hits = stub1.helloHits.get();
        mockMvc.perform(get("/api/proxy/api/hello"))
                .andExpect(status().isOk());
        assertEquals(beforeServer1Hits, stub1.helloHits.get());

        stub2.setHealthy(false);
        stub3.setHealthy(false);
        for (int i = 0; i < 3; i++) {
            healthMonitor.checkServers();
        }
        assertTrue(serverRegistry.active().stream().noneMatch(BackendServer::isHealthy));

        mockMvc.perform(get("/api/proxy/api/hello"))
                .andExpect(status().isServiceUnavailable());

        String date = futureDate(4);
        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"arun-jaitley\",\"date\":\"" + date + "\",\"time\":\"12:00 - 14:00\",\"seats\":[\"B2\"],\"customerName\":\"Alice\"}"))
                .andExpect(status().isServiceUnavailable());

        mockMvc.perform(get("/api/bookings/seats")
                        .param("venueId", "arun-jaitley")
                        .param("date", date)
                        .param("time", "12:00 - 14:00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableSeats").value(40));

        stub1.setHealthy(true);
        healthMonitor.checkServers();
        assertTrue(first.isHealthy());
        mockMvc.perform(get("/api/proxy/api/hello"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.server").value("Server-1"));
    }

    @Test
    void client4xxFromBackendDoesNotTripHealthChecks() throws Exception {
        mockMvc.perform(get("/api/proxy/api/not-found"))
                .andExpect(status().isNotFound());
        assertTrue(serverRegistry.active().stream().allMatch(BackendServer::isHealthy));
    }

    @Test
    void routingAlgorithmsAndTrafficGenerationWorkAcrossStubs() throws Exception {
        mockMvc.perform(put("/api/config/algorithm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"algorithm\":\"ROUND_ROBIN\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.algorithm").value("ROUND_ROBIN"));

        mockMvc.perform(post("/api/traffic/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requests\":18,\"concurrency\":6}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requested").value(18))
                .andExpect(jsonPath("$.succeeded").value(18))
                .andExpect(jsonPath("$.failed").value(0));

        assertEquals(6, STUBS.get("http://stub-backend-1:8081").helloHits.get());
        assertEquals(6, STUBS.get("http://stub-backend-2:8082").helloHits.get());
        assertEquals(6, STUBS.get("http://stub-backend-3:8083").helloHits.get());

        mockMvc.perform(put("/api/config/algorithm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"algorithm\":\"INVALID_ALGO\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void adminEndpointsRequireValidTokenAndForwardResetToBackends() throws Exception {
        mockMvc.perform(get("/admin/stats"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/admin/reset"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/admin/reset").header("X-Admin-Token", "wrong"))
                .andExpect(status().isForbidden());

        String date = futureDate(6);
        mockMvc.perform(post("/api/bookings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"venueId\":\"grand-tennis\",\"date\":\"" + date + "\",\"time\":\"15:00 - 17:00\",\"seats\":[\"C1\"],\"customerName\":\"Bob\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/admin/reset").header("X-Admin-Token", "test-admin-secret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bookingsRemoved").value(1))
                .andExpect(jsonPath("$.backendResetFailures.length()").value(0))
                .andExpect(jsonPath("$.metricsReset").value(true));

        assertTrue(STUBS.values().stream().allMatch(s -> s.resetHits.get() == 1));
    }

    @Test
    void configExposesAccurateAutoscaleState() throws Exception {
        mockMvc.perform(get("/api/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.autoscale.enabled").value(false))
                .andExpect(jsonPath("$.adminProtected").value(true));
    }

    @Test
    void weightedRoundRobinAndLeastConnectionsAndLegacyBookStatusCodesWork() throws Exception {
        mockMvc.perform(put("/api/config/algorithm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"algorithm\":\"WEIGHTED_ROUND_ROBIN\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/traffic/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requests\":20,\"concurrency\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.succeeded").value(20));

        assertEquals(10, STUBS.get("http://stub-backend-1:8081").helloHits.get());
        assertEquals(6, STUBS.get("http://stub-backend-2:8082").helloHits.get());
        assertEquals(4, STUBS.get("http://stub-backend-3:8083").helloHits.get());

        // Verify legacy /book returns 200, then 409 on duplicate, and 503 when backends are down
        String date = futureDate(8);
        mockMvc.perform(post("/book").param("seat", "D4").param("date", date))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(post("/book").param("seat", "D4").param("date", date))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false));

        serverRegistry.active().forEach(s -> s.setHealthy(false));
        mockMvc.perform(post("/book").param("seat", "D5").param("date", date))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false));
    }

    private static final class StubBackend {
        private final String name;
        private final AtomicBoolean healthy = new AtomicBoolean(true);
        private final AtomicInteger helloHits = new AtomicInteger();
        private final AtomicInteger resetHits = new AtomicInteger();
        private final Set<String> bookedSeats = ConcurrentHashMap.newKeySet();

        StubBackend(String name) {
            this.name = name;
        }

        void setHealthy(boolean value) {
            healthy.set(value);
        }

        void reset() {
            healthy.set(true);
            helloHits.set(0);
            resetHits.set(0);
            bookedSeats.clear();
        }

        StubResponse handle(URI uri, HttpMethod method, HttpHeaders headers) {
            String path = uri.getPath();
            if ("/health".equals(path)) {
                return healthy.get()
                        ? new StubResponse(HttpStatus.OK, "{\"server\":\"" + name + "\",\"status\":\"UP\"}")
                        : new StubResponse(HttpStatus.SERVICE_UNAVAILABLE, "{\"status\":\"DOWN\"}");
            }
            if ("/api/hello".equals(path)) {
                if (!healthy.get()) {
                    return new StubResponse(HttpStatus.SERVICE_UNAVAILABLE, "{\"error\":\"Unavailable\"}");
                }
                helloHits.incrementAndGet();
                return new StubResponse(HttpStatus.OK, "{\"server\":\"" + name + "\",\"message\":\"Hello from " + name + "\"}");
            }
            if ("/book".equals(path) && method == HttpMethod.POST) {
                if (!healthy.get()) {
                    return new StubResponse(HttpStatus.SERVICE_UNAVAILABLE, "{\"error\":\"Unavailable\"}");
                }
                String query = uri.getRawQuery();
                String seat = "A1";
                if (query != null) {
                    for (String pair : query.split("&")) {
                        if (pair.startsWith("seat=")) {
                            seat = java.net.URLDecoder.decode(pair.substring(5), StandardCharsets.UTF_8);
                            break;
                        }
                    }
                }
                if (!bookedSeats.add(seat)) {
                    return new StubResponse(HttpStatus.CONFLICT, "{\"success\":false,\"error\":\"Already booked\"}");
                }
                return new StubResponse(HttpStatus.OK, "{\"success\":true,\"server\":\"" + name + "\",\"seat\":\"" + seat + "\"}");
            }
            if ("/admin/seat-data".equals(path) && method == HttpMethod.DELETE) {
                String token = headers.getFirst("X-Admin-Token");
                if (!"test-admin-secret".equals(token)) {
                    return new StubResponse(HttpStatus.FORBIDDEN, "{\"error\":\"Forbidden\"}");
                }
                resetHits.incrementAndGet();
                int removed = bookedSeats.size();
                bookedSeats.clear();
                return new StubResponse(HttpStatus.OK, "{\"deleted\":" + removed + "}");
            }
            return new StubResponse(HttpStatus.NOT_FOUND, "{\"error\":\"Not found\"}");
        }
    }

    private record StubResponse(HttpStatus status, String json) {}
}
