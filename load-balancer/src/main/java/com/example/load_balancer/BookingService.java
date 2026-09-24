package com.example.load_balancer;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.springframework.stereotype.Service;

@Service
public class BookingService {
    public static final Map<String, String> VENUES = Map.of(
            "arun-jaitley", "Arun Jaitley Stadium",
            "city-arena", "City Football Arena",
            "riverside-complex", "Riverside Sports Complex");
    public static final List<String> TIMES = List.of("06:00", "08:30", "11:00", "15:00", "18:00", "20:30");

    private final RoutingService routing;
    private final ConcurrentHashMap<String, Booking> bookings = new ConcurrentHashMap<>();
    private final java.util.Set<String> pending = ConcurrentHashMap.newKeySet();
    private final ReentrantReadWriteLock resetLock = new ReentrantReadWriteLock();

    public BookingService(RoutingService routing) { this.routing = routing; }

    public List<Map<String, Object>> availability(String venueId, String date) {
        validateVenueAndDate(venueId, date);
        resetLock.readLock().lock();
        try {
            return TIMES.stream().map(time -> {
                String key = key(venueId, date, time);
                return Map.<String, Object>of("time", time, "booked", bookings.containsKey(key) || pending.contains(key));
            }).toList();
        } finally { resetLock.readLock().unlock(); }
    }

    public Booking reserve(String venueId, String date, String time, String customerName) {
        validateVenueAndDate(venueId, date);
        if (!TIMES.contains(time)) throw new IllegalArgumentException("Choose one of the listed booking times.");
        String name = customerName == null ? "" : customerName.trim();
        if (name.isBlank() || name.length() > 60) throw new IllegalArgumentException("Enter your name (up to 60 characters).");
        resetLock.readLock().lock();
        try {
            String key = key(venueId, date, time);
            if (bookings.containsKey(key) || !pending.add(key)) throw new SlotAlreadyBookedException();
            try {
                Map<String, Object> result = routing.postBooking(key);
                if (!Boolean.TRUE.equals(result.get("success"))) throw new SlotAlreadyBookedException();
                Booking booking = new Booking(UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
                        venueId, VENUES.get(venueId), date, time, name,
                        String.valueOf(result.get("serverName")), ((Number) result.get("latencyMs")).longValue());
                bookings.put(key, booking);
                return booking;
            } finally { pending.remove(key); }
        } finally { resetLock.readLock().unlock(); }
    }

    public int reset() {
        resetLock.writeLock().lock();
        try {
            int removed = bookings.size();
            bookings.clear();
            pending.clear();
            return removed;
        } finally { resetLock.writeLock().unlock(); }
    }

    private void validateVenueAndDate(String venueId, String date) {
        if (!VENUES.containsKey(venueId)) throw new IllegalArgumentException("Choose a valid sports venue.");
        try {
            LocalDate parsed = LocalDate.parse(date);
            if (parsed.isBefore(LocalDate.now()) || parsed.isAfter(LocalDate.now().plusDays(90)))
                throw new IllegalArgumentException("Choose a date within the next 90 days.");
        } catch (DateTimeParseException | NullPointerException e) {
            throw new IllegalArgumentException("Choose a valid booking date.");
        }
    }

    private String key(String venueId, String date, String time) { return venueId + "|" + date + "|" + time; }
    public record Booking(String bookingId, String venueId, String venue, String date, String time,
                          String customerName, String server, long latencyMs) { }
    public static class SlotAlreadyBookedException extends RuntimeException {
        public SlotAlreadyBookedException() { super("Sorry, another visitor just booked that time. Choose a different slot."); }
    }
}
