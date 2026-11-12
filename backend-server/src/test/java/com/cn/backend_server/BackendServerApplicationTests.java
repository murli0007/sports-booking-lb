package com.cn.backend_server;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "backend.admin.token=test-secret-token",
        "backend.simulated-delay-ms=0"
})
class BackendServerApplicationTests {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private SeatRepository seatRepository;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
        seatRepository.deleteAllInBatch();
        seatRepository.save(new Seat("A1"));
    }

    @Test
    void healthAndInfoEndpointsWork() throws Exception {
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/api/hello"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.server").exists());
    }

    @Test
    void bookValidatesInputAndRejectsDuplicatesWithConflict() throws Exception {
        mockMvc.perform(post("/book").param("seat", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        mockMvc.perform(post("/book").param("seat", "A1").param("customerName", "x".repeat(61)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        mockMvc.perform(post("/book").param("seat", "A1").param("customerName", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.seat").value("A1"));

        mockMvc.perform(post("/book").param("seat", "A1").param("customerName", "Bob"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void concurrentDuplicateBookingsAllowOnlyOneWinner() throws Exception {
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Integer> statuses = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            List<Callable<Integer>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                tasks.add(() -> {
                    ready.countDown();
                    go.await();
                    MvcResult result = mockMvc.perform(post("/book")
                                    .param("seat", "CONCURRENT-SLOT-1")
                                    .param("customerName", "User-" + idx))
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

        long okCount = statuses.stream().filter(s -> s == 200).count();
        long conflictCount = statuses.stream().filter(s -> s == 409).count();
        assertEquals(1, okCount);
        assertEquals(threads - 1, conflictCount);
    }

    @Test
    void adminResetRequiresConfiguredToken() throws Exception {
        mockMvc.perform(delete("/admin/seat-data").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/admin/seat-data").header("X-Admin-Token", "wrong"))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete("/admin/seat-data").header("X-Admin-Token", "test-secret-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(1));
    }
}
