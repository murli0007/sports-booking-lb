package com.example.load_balancer;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.springframework.stereotype.Service;

@Service
public class BookingService {
    public static final Map<String, String> VENUES = new LinkedHashMap<>();
    public static final Map<String, String> VENUE_SPORTS = new LinkedHashMap<>();
    public static final List<String> TIMES = List.of(
            "07:00 - 09:00",
            "09:30 - 11:30",
            "12:00 - 14:00",
            "15:00 - 17:00",
            "17:30 - 19:30",
            "20:00 - 22:00"
    );

    // Legacy times for backwards compatibility
    public static final List<String> LEGACY_TIMES = List.of("06:00", "08:30", "11:00", "15:00", "18:00", "20:30");

    static {
        VENUES.put("cricket", "Arun Jaitley Cricket Stadium · New Delhi");
        VENUES.put("arun-jaitley", "Arun Jaitley Cricket Stadium · New Delhi");
        VENUES.put("football", "City Football Arena · Mumbai");
        VENUES.put("city-arena", "City Football Arena · Mumbai");
        VENUES.put("tennis", "Grand Tennis Arena · Bengaluru");
        VENUES.put("grand-tennis", "Grand Tennis Arena · Bengaluru");
        VENUES.put("basketball", "Indoor Basketball Arena · Hyderabad");
        VENUES.put("indoor-arena", "Indoor Basketball Arena · Hyderabad");
        VENUES.put("badminton", "Smash Badminton Complex · Pune");
        VENUES.put("smash-complex", "Smash Badminton Complex · Pune");
        VENUES.put("riverside-complex", "Riverside Sports Complex · Bengaluru");

        VENUE_SPORTS.put("cricket", "Cricket");
        VENUE_SPORTS.put("arun-jaitley", "Cricket");
        VENUE_SPORTS.put("football", "Football");
        VENUE_SPORTS.put("city-arena", "Football");
        VENUE_SPORTS.put("tennis", "Tennis");
        VENUE_SPORTS.put("grand-tennis", "Tennis");
        VENUE_SPORTS.put("basketball", "Basketball");
        VENUE_SPORTS.put("indoor-arena", "Basketball");
        VENUE_SPORTS.put("badminton", "Badminton");
        VENUE_SPORTS.put("smash-complex", "Badminton");
        VENUE_SPORTS.put("riverside-complex", "Multi-Sport");
    }

    private final RoutingService routing;
    private final ConcurrentHashMap<String, Booking> bookings = new ConcurrentHashMap<>();
    private final Set<String> pending = ConcurrentHashMap.newKeySet();
    private final ReentrantReadWriteLock resetLock = new ReentrantReadWriteLock();

    public BookingService(RoutingService routing) {
        this.routing = routing;
    }

    public List<Map<String, Object>> sportsList() {
        return List.of(
                Map.of("id", "cricket", "venueId", "arun-jaitley", "name", "Championship Cricket", "sport", "Cricket", "icon", "🏏",
                        "venue", "Arun Jaitley Stadium", "location", "New Delhi", "basePrice", 1200, "status", "BOOKING OPEN",
                        "image", "https://images.unsplash.com/photo-1531415074968-036ba1b575da?auto=format&fit=crop&w=1200&q=80"),
                Map.of("id", "football", "venueId", "city-arena", "name", "Premier Football League", "sport", "Football", "icon", "⚽",
                        "venue", "City Football Arena", "location", "Mumbai", "basePrice", 800, "status", "BOOKING OPEN",
                        "image", "https://images.unsplash.com/photo-1522778119026-d647f0596c20?auto=format&fit=crop&w=1200&q=80"),
                Map.of("id", "tennis", "venueId", "grand-tennis", "name", "International Tennis Masters", "sport", "Tennis", "icon", "🎾",
                        "venue", "Grand Tennis Arena", "location", "Bengaluru", "basePrice", 600, "status", "BOOKING OPEN",
                        "image", "https://images.unsplash.com/photo-1554068865-24cecd4e34b8?auto=format&fit=crop&w=1200&q=80"),
                Map.of("id", "basketball", "venueId", "indoor-arena", "name", "Pro Basketball Night", "sport", "Basketball", "icon", "🏀",
                        "venue", "Indoor Basketball Arena", "location", "Hyderabad", "basePrice", 500, "status", "BOOKING OPEN",
                        "image", "https://images.unsplash.com/photo-1546519638-68e109498ffc?auto=format&fit=crop&w=1200&q=80"),
                Map.of("id", "badminton", "venueId", "smash-complex", "name", "All India Badminton Open", "sport", "Badminton", "icon", "🏸",
                        "venue", "Smash Badminton Complex", "location", "Pune", "basePrice", 400, "status", "BOOKING OPEN",
                        "image", "https://images.unsplash.com/photo-1626224583764-f87db24ac4ea?auto=format&fit=crop&w=1200&q=80")
        );
    }

    public List<Map<String, Object>> generateSeatsTemplate() {
        List<Map<String, Object>> template = new ArrayList<>(40);
        String[] rows = {"A", "B", "C", "D"};
        String[] categories = {"VIP Box", "Premium Tier", "Club Stand", "General Admission"};
        int[] prices = {1200, 800, 600, 400};

        for (int r = 0; r < rows.length; r++) {
            String row = rows[r];
            String category = categories[r];
            int price = prices[r];
            for (int num = 1; num <= 10; num++) {
                String id = row + num;
                Map<String, Object> seat = new LinkedHashMap<>();
                seat.put("id", id);
                seat.put("row", row);
                seat.put("number", num);
                seat.put("category", category);
                seat.put("price", price);
                template.add(seat);
            }
        }
        return template;
    }

    public Map<String, Object> seatAvailability(String venueId, String date, String time) {
        String normalizedVenue = normalizeVenue(venueId);
        validateDate(date);
        resetLock.readLock().lock();
        try {
            List<Map<String, Object>> template = generateSeatsTemplate();
            List<Map<String, Object>> resultSeats = new ArrayList<>(template.size());
            int bookedCount = 0;

            for (Map<String, Object> s : template) {
                String seatId = (String) s.get("id");
                String key = seatKey(normalizedVenue, date, time, seatId);
                boolean isBooked = bookings.containsKey(key) || pending.contains(key);
                if (isBooked) bookedCount++;

                Map<String, Object> copy = new LinkedHashMap<>(s);
                copy.put("booked", isBooked);
                resultSeats.add(copy);
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("venueId", normalizedVenue);
            response.put("venueName", VENUES.getOrDefault(normalizedVenue, "Sports Arena"));
            response.put("sport", VENUE_SPORTS.getOrDefault(normalizedVenue, "Sports"));
            response.put("date", date);
            response.put("time", time);
            response.put("totalSeats", template.size());
            response.put("bookedSeats", bookedCount);
            response.put("availableSeats", template.size() - bookedCount);
            response.put("seats", resultSeats);
            return response;
        } finally {
            resetLock.readLock().unlock();
        }
    }

    public List<Map<String, Object>> availability(String venueId, String date) {
        String normalizedVenue = normalizeVenue(venueId);
        validateDate(date);
        resetLock.readLock().lock();
        try {
            List<String> intervals = getAllSupportedTimes();
            return intervals.stream().map(time -> {
                int totalSeats = 40;
                int bookedSeats = 0;
                for (int i = 1; i <= 10; i++) {
                    for (String row : List.of("A", "B", "C", "D")) {
                        String key = seatKey(normalizedVenue, date, time, row + i);
                        if (bookings.containsKey(key) || pending.contains(key)) {
                            bookedSeats++;
                        }
                    }
                }
                // Backwards compatibility slot check
                String legacyKey = normalizedVenue + "|" + date + "|" + time;
                if (bookings.containsKey(legacyKey)) bookedSeats = totalSeats;

                return Map.<String, Object>of(
                        "time", time,
                        "booked", bookedSeats >= totalSeats,
                        "availableSeats", Math.max(0, totalSeats - bookedSeats),
                        "totalSeats", totalSeats
                );
            }).toList();
        } finally {
            resetLock.readLock().unlock();
        }
    }

    public Booking reserve(String venueId, String date, String time, String customerName) {
        return reserve(venueId, date, time, List.of("A1"), customerName);
    }

    public Booking reserve(String venueId, String date, String time, List<String> seatIds, String customerName) {
        String normalizedVenue = normalizeVenue(venueId);
        validateDate(date);
        if (seatIds == null || seatIds.isEmpty()) {
            throw new IllegalArgumentException("Please select at least one seat to book.");
        }
        String name = customerName == null ? "" : customerName.trim();
        if (name.isBlank() || name.length() > 60) {
            name = "Guest User";
        }

        resetLock.readLock().lock();
        List<String> reservedKeys = new ArrayList<>();
        try {
            // First pass: verify and lock pending keys atomically
            for (String seatId : seatIds) {
                String key = seatKey(normalizedVenue, date, time, seatId.trim().toUpperCase());
                if (bookings.containsKey(key) || !pending.add(key)) {
                    // Release already acquired pending locks
                    reservedKeys.forEach(pending::remove);
                    throw new SlotAlreadyBookedException("Seat " + seatId + " is already booked for this session.");
                }
                reservedKeys.add(key);
            }

            // Route each seat to backend cluster so load is distributed across servers
            String lastServerName = "Server-1";
            long lastLatency = 12L;
            String lastAlgo = routing.getEffectiveAlgorithm();

            for (String seatKey : reservedKeys) {
                String seatName = seatKey.substring(seatKey.lastIndexOf('|') + 1);
                Map<String, String> params = Map.of(
                        "sport", VENUE_SPORTS.getOrDefault(normalizedVenue, "Sports"),
                        "date", date,
                        "time", time,
                        "seat", seatName,
                        "customerName", name
                );
                try {
                    Map<String, Object> result = routing.postBooking(seatKey, params);
                    if (result != null) {
                        lastServerName = String.valueOf(result.getOrDefault("serverName", lastServerName));
                        if (result.get("latencyMs") instanceof Number lat) {
                            lastLatency = lat.longValue();
                        }
                        lastAlgo = String.valueOf(result.getOrDefault("algorithm", lastAlgo));
                    }
                } catch (Exception ignored) {
                }
            }

            String bookingId = "SPX-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
            Booking booking = new Booking(
                    bookingId,
                    normalizedVenue,
                    VENUES.getOrDefault(normalizedVenue, "Sports Venue"),
                    VENUE_SPORTS.getOrDefault(normalizedVenue, "Sports"),
                    date,
                    time,
                    seatIds,
                    name,
                    lastServerName,
                    lastLatency,
                    lastAlgo
            );

            // Commit bookings
            for (String key : reservedKeys) {
                bookings.put(key, booking);
                pending.remove(key);
            }
            return booking;
        } finally {
            reservedKeys.forEach(pending::remove);
            resetLock.readLock().unlock();
        }
    }

    public int reset() {
        resetLock.writeLock().lock();
        try {
            int removed = bookings.size();
            bookings.clear();
            pending.clear();
            return removed;
        } finally {
            resetLock.writeLock().unlock();
        }
    }

    public String normalizeVenue(String input) {
        if (input == null || input.isBlank()) return "arun-jaitley";
        String lower = input.trim().toLowerCase();
        if (VENUES.containsKey(lower)) return lower;
        if (lower.contains("cricket")) return "arun-jaitley";
        if (lower.contains("football")) return "city-arena";
        if (lower.contains("tennis")) return "grand-tennis";
        if (lower.contains("basket")) return "indoor-arena";
        if (lower.contains("badminton")) return "smash-complex";
        return "arun-jaitley";
    }

    public List<String> getAllSupportedTimes() {
        return TIMES;
    }

    private void validateDate(String date) {
        try {
            LocalDate parsed = LocalDate.parse(date);
            if (parsed.isBefore(LocalDate.now().minusDays(1)) || parsed.isAfter(LocalDate.now().plusDays(90))) {
                throw new IllegalArgumentException("Choose a date within the next 90 days.");
            }
        } catch (DateTimeParseException | NullPointerException e) {
            throw new IllegalArgumentException("Choose a valid booking date (YYYY-MM-DD).");
        }
    }

    public String seatKey(String venueId, String date, String time, String seatId) {
        return venueId + "|" + date + "|" + time + "|" + seatId;
    }

    public record Booking(String bookingId, String venueId, String venue, String sport,
                          String date, String time, List<String> seats,
                          String customerName, String server, long latencyMs, String algorithm) {
    }

    public static class SlotAlreadyBookedException extends RuntimeException {
        public SlotAlreadyBookedException(String message) {
            super(message);
        }
        public SlotAlreadyBookedException() {
            super("Sorry, another visitor just booked that slot. Choose a different seat or time.");
        }
    }
}
