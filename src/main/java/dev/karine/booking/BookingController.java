package dev.karine.booking;

import static dev.karine.booking.Models.*;
import java.net.URI;
import java.util.UUID;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class BookingController {
    private final BookingLedger ledger;

    public BookingController(BookingLedger ledger) { this.ledger = ledger; }

    @PostMapping("/reservations")
    public ResponseEntity<Reservation> create(
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody CreateReservation request) {
        CreateResult result = ledger.create(key, request);
        return ResponseEntity.status(result.replayed() ? 200 : 201)
                .location(URI.create("/api/reservations/" + result.reservation().id()))
                .header("Idempotency-Replayed", Boolean.toString(result.replayed()))
                .body(result.reservation());
    }

    @GetMapping("/reservations/{id}")
    public Reservation get(@PathVariable UUID id) { return ledger.get(id); }

    @DeleteMapping("/reservations/{id}")
    public Reservation cancel(@PathVariable UUID id) { return ledger.cancel(id); }

    @GetMapping("/inventory/{resourceId}")
    public Inventory inventory(@PathVariable String resourceId) { return ledger.inventory(resourceId); }
}
