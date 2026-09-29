package com.example.load_balancer;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class LoadBalancerApplicationTests {

    @Autowired
    private BookingService bookingService;

    @Autowired
    private LoadBalancerController controller;

    @Autowired
    private RoutingService routingService;

    @Test
    void testSportsListAndVenues() {
        List<Map<String, Object>> sports = bookingService.sportsList();
        assertNotNull(sports);
        assertEquals(5, sports.size());
        assertTrue(sports.stream().anyMatch(s -> "cricket".equals(s.get("id"))));
        assertTrue(sports.stream().anyMatch(s -> "football".equals(s.get("id"))));
        assertTrue(sports.stream().anyMatch(s -> "tennis".equals(s.get("id"))));
        assertTrue(sports.stream().anyMatch(s -> "basketball".equals(s.get("id"))));
        assertTrue(sports.stream().anyMatch(s -> "badminton".equals(s.get("id"))));
    }

    @Test
    void testSeatAvailabilityPerInterval() {
        String venue = "arun-jaitley";
        String date = "2026-10-15";
        String time = "07:00 - 09:00";

        Map<String, Object> avail = bookingService.seatAvailability(venue, date, time);
        assertNotNull(avail);
        assertEquals(40, avail.get("totalSeats"));
        assertEquals(40, avail.get("availableSeats"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> seats = (List<Map<String, Object>>) avail.get("seats");
        assertEquals(40, seats.size());

        // Check rows
        assertTrue(seats.stream().anyMatch(s -> "A1".equals(s.get("id")) && "VIP Box".equals(s.get("category"))));
        assertTrue(seats.stream().anyMatch(s -> "B1".equals(s.get("id")) && "Premium Tier".equals(s.get("category"))));
        assertTrue(seats.stream().anyMatch(s -> "C1".equals(s.get("id")) && "Club Stand".equals(s.get("category"))));
        assertTrue(seats.stream().anyMatch(s -> "D1".equals(s.get("id")) && "General Admission".equals(s.get("category"))));
    }

    @Test
    void testMultiSeatReservationAndLoadDistribution() {
        String venue = "city-arena";
        String date = "2026-10-20";
        String time = "09:30 - 11:30";

        // Book A1 and A2
        BookingService.Booking booking = bookingService.reserve(venue, date, time, List.of("A1", "A2"), "Test User");
        assertNotNull(booking);
        assertNotNull(booking.bookingId());
        assertNotNull(booking.server());
        assertTrue(booking.latencyMs() >= 0);

        // Check availability now
        Map<String, Object> updatedAvail = bookingService.seatAvailability(venue, date, time);
        assertEquals(38, updatedAvail.get("availableSeats"));
        assertEquals(2, updatedAvail.get("bookedSeats"));

        // Duplicate booking for A1 should throw SlotAlreadyBookedException
        assertThrows(BookingService.SlotAlreadyBookedException.class, () -> {
            bookingService.reserve(venue, date, time, List.of("A1"), "Another User");
        });
    }

    @Test
    void testBookControllerEndpoint() {
        Map<String, Object> res1 = controller.book("B1", "cricket", "arun-jaitley", "2026-10-25", "12:00 - 14:00", "Alice");
        assertNotNull(res1);
        assertTrue((Boolean) res1.get("success"));
    }

    @Autowired
    private HealthMonitor healthMonitor;

    @Test
    void testDirectRoutingAndHealthCheck() {
        BackendServer server = new BackendServer("Server-1", "http://localhost:8081");
        try {
            boolean healthy = healthMonitor.checkNow(server);
            System.out.println("Health check result for Server-1: " + healthy);
            Object res = routingService.get("/api/hello");
            System.out.println("Routing get /api/hello result: " + res);
        } catch (Exception e) {
            e.printStackTrace();
            fail("Direct routing failed: " + e.getMessage());
        }
    }

    @Test
    void testCreateBookingEndpoint() {
        BookingService.Booking booking = controller.createBooking(Map.of(
                "sport", "cricket",
                "venueId", "arun-jaitley",
                "date", "2026-11-01",
                "time", "15:00 - 17:00",
                "seats", List.of("C1", "C2"),
                "customerName", "Test Attendee"
        ));
        assertNotNull(booking);
        assertNotNull(booking.bookingId());
        assertEquals("arun-jaitley", booking.venueId());
        assertEquals(2, booking.seats().size());
        assertEquals("Test Attendee", booking.customerName());
    }

    @Test
    void testTrafficGeneration() {
        Map<String, Object> traffic = controller.generateTraffic(Map.of("requests", 20, "concurrency", 5));
        assertNotNull(traffic);
        assertEquals(20, traffic.get("requested"));
        assertEquals(20, traffic.get("succeeded"));
        assertEquals(0, traffic.get("failed"));
    }
}

