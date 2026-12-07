package dev.karine.booking;

import static dev.karine.booking.Models.*;
import static org.springframework.http.HttpStatus.*;

import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;

/** Single-process demo. Every state read/write uses the same lock. */
@Service
public class BookingLedger {
    private record Replay(CreateReservation request, UUID reservationId) {}

    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, Integer> capacities = Map.of("demo-room", 2, "demo-desk", 5);
    private final Map<String, Integer> reserved = new HashMap<>();
    private final Map<UUID, Reservation> reservations = new HashMap<>();
    private final Map<String, Replay> replays = new HashMap<>();

    public BookingLedger(Clock clock) { this.clock = clock; }

    public CreateResult create(String key, CreateReservation request) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new DomainException(BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must contain 1–128 ASCII letters, digits, dots, underscores, colons or hyphens.");
        }
        // Keep domain entry points safe even when called without the HTTP validator.
        if (request == null || request.resourceId() == null
                || !request.resourceId().matches("[a-z0-9-]{1,64}")
                || request.units() == null || request.units() < 1 || request.units() > 100
                || request.guestReference() == null || request.guestReference().isBlank()
                || request.guestReference().length() > 64) {
            throw new DomainException(BAD_REQUEST, "INVALID_REQUEST", "Invalid reservation fields.");
        }
        lock.lock();
        try {
            Replay previous = replays.get(key);
            if (previous != null) {
                if (!previous.request().equals(request)) {
                    throw new DomainException(CONFLICT, "IDEMPOTENCY_MISMATCH",
                            "This key was already used with different reservation fields.");
                }
                return new CreateResult(reservations.get(previous.reservationId()), true);
            }
            int capacity = capacity(request.resourceId());
            int used = reserved.getOrDefault(request.resourceId(), 0);
            if (request.units() > capacity - used) {
                throw new DomainException(CONFLICT, "SOLD_OUT", "Insufficient available units.");
            }
            Reservation reservation = new Reservation(UUID.randomUUID(), request.resourceId(),
                    request.units(), request.guestReference(), Status.ACTIVE, clock.instant(), null);
            // The capacity check, reservation, inventory delta and key binding are one critical section.
            reservations.put(reservation.id(), reservation);
            reserved.put(request.resourceId(), used + request.units());
            replays.put(key, new Replay(request, reservation.id()));
            return new CreateResult(reservation, false);
        } finally {
            lock.unlock();
        }
    }

    public Reservation get(UUID id) {
        lock.lock();
        try { return find(id); } finally { lock.unlock(); }
    }

    public Inventory inventory(String resourceId) {
        lock.lock();
        try {
            int capacity = capacity(resourceId);
            int used = reserved.getOrDefault(resourceId, 0);
            return new Inventory(resourceId, capacity, used, capacity - used);
        } finally { lock.unlock(); }
    }

    public Reservation cancel(UUID id) {
        lock.lock();
        try {
            Reservation current = find(id);
            if (current.status() == Status.CANCELLED) { return current; }
            Reservation cancelled = new Reservation(current.id(), current.resourceId(), current.units(),
                    current.guestReference(), Status.CANCELLED, current.createdAt(), clock.instant());
            reserved.put(current.resourceId(), reserved.get(current.resourceId()) - current.units());
            reservations.put(id, cancelled);
            return cancelled;
        } finally { lock.unlock(); }
    }

    private int capacity(String resourceId) {
        Integer value = capacities.get(resourceId);
        if (value == null) {
            throw new DomainException(NOT_FOUND, "RESOURCE_NOT_FOUND", "Resource does not exist.");
        }
        return value;
    }

    private Reservation find(UUID id) {
        Reservation value = reservations.get(id);
        if (value == null) {
            throw new DomainException(NOT_FOUND, "RESERVATION_NOT_FOUND", "Reservation does not exist.");
        }
        return value;
    }
}
