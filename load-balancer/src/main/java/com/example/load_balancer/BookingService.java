package com.example.load_balancer;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Pattern;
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
    private static final Pattern VALID_SEAT_PATTERN = Pattern.compile("^[A-D](10|[1-9])$");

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
        String normalizedTime = validateTime(time);
        resetLock.readLock().lock();
        try {
            List<Map<String, Object>> template = generateSeatsTemplate();
            List<Map<String, Object>> resultSeats = new ArrayList<>(template.size());
            int bookedCount = 0;

            for (Map<String, Object> s : template) {
                String seatId = (String) s.get("id");
                String key = seatKey(normalizedVenue, date, normalizedTime, seatId);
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
            response.put("time", normalizedTime);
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
        return reserve(venueId, date, time, List.of("A1"), customerName, true);
    }

    public Booking reserve(String venueId, String date, String time, List<String> seatIds, String customerName) {
        return reserve(venueId, date, time, seatIds, customerName, false);
    }

    public Booking reserve(String venueId, String date, String time, List<String> seatIds, String customerName, boolean allowDefaultName) {
        String normalizedVenue = normalizeVenue(venueId);
        String normalizedDate = validateDate(date);
        String normalizedTime = validateTime(time);
        List<String> normalizedSeats = normalizeAndValidateSeats(seatIds);
        String name = validateCustomerName(customerName, allowDefaultName);

        resetLock.readLock().lock();
        List<String> reservedKeys = new ArrayList<>(normalizedSeats.size());
        try {
            for (String seatId : normalizedSeats) {
                String key = seatKey(normalizedVenue, normalizedDate, normalizedTime, seatId);
                if (bookings.containsKey(key) || !pending.add(key)) {
                    throw new SlotAlreadyBookedException("Seat " + seatId + " is already booked for this session.");
                }
                reservedKeys.add(key);
            }

            Set<String> serversUsed = new LinkedHashSet<>();
            long totalLatency = 0L;
            String lastAlgo = routing.getEffectiveAlgorithm();

            for (String seatKey : reservedKeys) {
                Map<String, String> params = Map.of(
                        "sport", VENUE_SPORTS.getOrDefault(normalizedVenue, "Sports"),
                        "date", normalizedDate,
                        "time", normalizedTime,
                        "customerName", name
                );
                Map<String, Object> result = routing.postBooking(seatKey, params);
                if (result == null) {
                    throw new NoHealthyBackendException();
                }
                serversUsed.add(String.valueOf(result.getOrDefault("serverName", "Backend")));
                if (result.get("latencyMs") instanceof Number lat) {
                    totalLatency += lat.longValue();
                }
                lastAlgo = String.valueOf(result.getOrDefault("algorithm", lastAlgo));
            }

            long averageLatency = Math.round((double) totalLatency / reservedKeys.size());
            String serverSummary = String.join(", ", serversUsed);
            String bookingId = "SPX-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT);
            Booking booking = new Booking(
                    bookingId,
                    normalizedVenue,
                    VENUES.getOrDefault(normalizedVenue, "Sports Venue"),
                    VENUE_SPORTS.getOrDefault(normalizedVenue, "Sports"),
                    normalizedDate,
                    normalizedTime,
                    List.copyOf(normalizedSeats),
                    name,
                    serverSummary,
                    averageLatency,
                    lastAlgo
            );

            for (String key : reservedKeys) {
                bookings.put(key, booking);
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
        if (input == null || input.isBlank()) {
            throw new IllegalArgumentException("Venue or sport is required.");
        }
        String lower = input.trim().toLowerCase(Locale.ROOT);
        if (VENUES.containsKey(lower)) return lower;
        if (lower.contains("cricket")) return "arun-jaitley";
        if (lower.contains("football")) return "city-arena";
        if (lower.contains("tennis")) return "grand-tennis";
        if (lower.contains("basket")) return "indoor-arena";
        if (lower.contains("badminton")) return "smash-complex";
        throw new IllegalArgumentException("Unsupported venue '" + input.trim() + "'.");
    }

    public List<String> getAllSupportedTimes() {
        return TIMES;
    }

    private String validateDate(String date) {
        if (date == null || date.isBlank()) {
            throw new IllegalArgumentException("Choose a valid booking date (YYYY-MM-DD).");
        }
        String trimmed = date.trim();
        try {
            LocalDate parsed = LocalDate.parse(trimmed);
            if (parsed.isBefore(LocalDate.now().minusDays(1)) || parsed.isAfter(LocalDate.now().plusDays(90))) {
                throw new IllegalArgumentException("Choose a booking date within the next 90 days.");
            }
            return trimmed;
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Choose a valid booking date (YYYY-MM-DD).");
        }
    }

    private String validateTime(String time) {
        if (time == null || time.isBlank()) {
            throw new IllegalArgumentException("Choose a valid time slot.");
        }
        String trimmed = time.trim();
        if (!TIMES.contains(trimmed)) {
            throw new IllegalArgumentException("Unsupported time slot '" + trimmed + "'. Allowed slots: " + String.join(", ", TIMES));
        }
        return trimmed;
    }

    private List<String> normalizeAndValidateSeats(List<String> seatIds) {
        if (seatIds == null || seatIds.isEmpty()) {
            throw new IllegalArgumentException("Select at least one seat between A1 and D10.");
        }
        if (seatIds.size() > 40) {
            throw new IllegalArgumentException("Cannot book more than 40 seats in one request.");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String raw : seatIds) {
            String normalized = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
            if (!VALID_SEAT_PATTERN.matcher(normalized).matches()) {
                throw new IllegalArgumentException("Invalid seat '" + (raw == null ? "" : raw.trim()) + "'. Valid seats are A1-A10, B1-B10, C1-C10, D1-D10.");
            }
            if (!unique.add(normalized)) {
                throw new IllegalArgumentException("Duplicate seat '" + normalized + "' in booking request.");
            }
        }
        return new ArrayList<>(unique);
    }

    private String validateCustomerName(String customerName, boolean allowDefault) {
        String trimmed = customerName == null ? "" : customerName.trim();
        if (trimmed.isEmpty()) {
            if (allowDefault) {
                return "Guest User";
            }
            throw new IllegalArgumentException("Attendee / customer name is required.");
        }
        if (trimmed.length() > 60) {
            throw new IllegalArgumentException("Customer name must be 60 characters or fewer.");
        }
        return trimmed;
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
