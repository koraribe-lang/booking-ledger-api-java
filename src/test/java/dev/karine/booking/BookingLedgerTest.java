package dev.karine.booking;

import static dev.karine.booking.Models.*;
import static org.assertj.core.api.Assertions.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(15)
class BookingLedgerTest {
    private static final Instant NOW = Instant.parse("2026-01-15T10:00:00Z");
    private BookingLedger ledger;

    @BeforeEach
    void setUp() { ledger = new BookingLedger(Clock.fixed(NOW, ZoneOffset.UTC)); }

    private CreateReservation request(int units) { return new CreateReservation("demo-room", units, "fake-guest-01"); }

    @Test
    void createsWithFixedTimeAndConservesInventory() {
        CreateResult result = ledger.create("first", request(1));
        assertThat(result.replayed()).isFalse();
        assertThat(result.reservation().createdAt()).isEqualTo(NOW);
        assertThat(result.reservation().status()).isEqualTo(Status.ACTIVE);
        assertThat(result.reservation().cancelledAt()).isNull();
        assertThat(ledger.get(result.reservation().id())).isEqualTo(result.reservation());
        assertThat(ledger.inventory("demo-room")).isEqualTo(new Inventory("demo-room", 2, 1, 1));
    }

    @Test
    void replayDoesNotConsumeMoreInventoryEvenWhenSoldOut() {
        CreateResult first = ledger.create("same", request(2));
        CreateResult replay = ledger.create("same", request(2));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.reservation()).isEqualTo(first.reservation());
        assertThat(ledger.inventory("demo-room").reserved()).isEqualTo(2);
    }

    @Test
    void changedPayloadConflictsWithoutMutation() {
        ledger.create("same", request(1));
        assertCode("IDEMPOTENCY_MISMATCH", () -> ledger.create("same", request(2)));
        assertCode("IDEMPOTENCY_MISMATCH", () -> ledger.create("same", new CreateReservation("demo-room", 1, "fake-other")));
        assertCode("IDEMPOTENCY_MISMATCH", () -> ledger.create("same", new CreateReservation("demo-desk", 1, "fake-guest-01")));
        assertThat(ledger.inventory("demo-room").reserved()).isEqualTo(1);
        assertThat(ledger.inventory("demo-desk").reserved()).isZero();
    }

    @Test
    void soldOutDoesNotBindKeyAndCanRetryAfterCancellation() {
        Reservation full = ledger.create("full", request(2)).reservation();
        assertCode("SOLD_OUT", () -> ledger.create("retry", request(1)));
        ledger.cancel(full.id());
        assertThat(ledger.create("retry", request(1)).replayed()).isFalse();
    }

    @Test
    void unknownResourceAndReservationHaveExplicitCodes() {
        assertCode("RESOURCE_NOT_FOUND", () -> ledger.inventory("missing"));
        assertCode("RESOURCE_NOT_FOUND", () -> ledger.create("retry", new CreateReservation("missing", 1, "fake")));
        assertThat(ledger.create("retry", request(1)).replayed()).isFalse();
        assertCode("RESERVATION_NOT_FOUND", () -> ledger.get(UUID.randomUUID()));
        assertCode("RESERVATION_NOT_FOUND", () -> ledger.cancel(UUID.randomUUID()));
    }

    @Test
    void rejectsInvalidDomainInputsWithoutConsumingInventory() {
        for (String key : new String[] {"", "with space", "a".repeat(129)}) {
            assertCode("INVALID_IDEMPOTENCY_KEY", () -> ledger.create(key, request(1)));
        }
        assertCode("INVALID_IDEMPOTENCY_KEY", () -> ledger.create(null, request(1)));
        assertCode("INVALID_REQUEST", () -> ledger.create("valid", request(0)));
        assertCode("INVALID_REQUEST", () -> ledger.create("valid", request(-1)));
        assertCode("INVALID_REQUEST", () -> ledger.create("valid", request(101)));
        assertCode("INVALID_REQUEST", () -> ledger.create("valid", null));
        assertThat(ledger.inventory("demo-room").available()).isEqualTo(2);
    }

    @Test
    void cancellationRestoresExactlyOnceAndKeepsReplayBinding() {
        Reservation first = ledger.create("same", request(2)).reservation();
        Reservation cancelled = ledger.cancel(first.id());
        assertThat(cancelled.status()).isEqualTo(Status.CANCELLED);
        assertThat(cancelled.cancelledAt()).isEqualTo(NOW);
        assertThat(ledger.cancel(first.id())).isEqualTo(cancelled);
        assertThat(ledger.inventory("demo-room").available()).isEqualTo(2);
        assertThat(ledger.create("same", request(2)).reservation()).isEqualTo(cancelled);
        assertCode("IDEMPOTENCY_MISMATCH", () -> ledger.create("same", request(1)));
    }

    @Test
    void concurrentDuplicateRequestsCreateOneReservation() throws Exception {
        List<CreateResult> results = race(IntStream.range(0, 16)
                .<Callable<CreateResult>>mapToObj(i -> () -> ledger.create("shared", request(1))).toList());
        assertThat(results.stream().filter(result -> !result.replayed()).count()).isEqualTo(1);
        assertThat(results.stream().map(result -> result.reservation().id()).distinct().count()).isEqualTo(1);
        assertThat(ledger.inventory("demo-room")).isEqualTo(new Inventory("demo-room", 2, 1, 1));
    }

    @Test
    void concurrentUniqueRequestsCannotOversell() throws Exception {
        List<String> outcomes = race(IntStream.range(0, 16).<Callable<String>>mapToObj(i -> () -> {
            try { ledger.create("unique-" + i, request(1)); return "CREATED"; }
            catch (DomainException error) { return error.code(); }
        }).toList());
        assertThat(outcomes).containsOnly("CREATED", "SOLD_OUT");
        assertThat(outcomes.stream().filter("CREATED"::equals).count()).isEqualTo(2);
        assertThat(outcomes.stream().filter("SOLD_OUT"::equals).count()).isEqualTo(14);
        assertThat(ledger.inventory("demo-room")).isEqualTo(new Inventory("demo-room", 2, 2, 0));
    }

    @Test
    void concurrentMismatchedPayloadsHaveOneWinner() throws Exception {
        List<String> outcomes = race(List.of(
                () -> outcome("shared", new CreateReservation("demo-room", 1, "fake-a")),
                () -> outcome("shared", new CreateReservation("demo-room", 1, "fake-b"))));
        assertThat(outcomes).containsExactlyInAnyOrder("CREATED", "IDEMPOTENCY_MISMATCH");
        assertThat(ledger.inventory("demo-room").reserved()).isEqualTo(1);
    }

    @Test
    void concurrentCancellationRestoresInventoryOnce() throws Exception {
        UUID id = ledger.create("full", request(2)).reservation().id();
        List<Reservation> results = race(IntStream.range(0, 16)
                .<Callable<Reservation>>mapToObj(i -> () -> ledger.cancel(id)).toList());
        assertThat(results).allMatch(result -> result.status() == Status.CANCELLED);
        assertThat(results.stream().distinct().count()).isEqualTo(1);
        assertThat(ledger.inventory("demo-room")).isEqualTo(new Inventory("demo-room", 2, 0, 2));
    }

    @Test
    void concurrentReplayAndCancellationCannotRecreateReservation() throws Exception {
        UUID id = ledger.create("full", request(2)).reservation().id();
        List<UUID> ids = race(List.of(
                () -> ledger.cancel(id).id(),
                () -> ledger.create("full", request(2)).reservation().id()));
        assertThat(ids).containsOnly(id);
        assertThat(ledger.get(id).status()).isEqualTo(Status.CANCELLED);
        assertThat(ledger.inventory("demo-room").available()).isEqualTo(2);
    }

    private String outcome(String key, CreateReservation request) {
        try { ledger.create(key, request); return "CREATED"; }
        catch (DomainException error) { return error.code(); }
    }

    private static void assertCode(String code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(DomainException.class)
                .extracting(error -> ((DomainException) error).code()).isEqualTo(code);
    }

    /** All workers reach the barrier before any operation starts; no scheduling sleeps. */
    private static <T> List<T> race(List<Callable<T>> operations) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(operations.size());
        var pool = Executors.newFixedThreadPool(operations.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> operation : operations) {
                futures.add(pool.submit(() -> { barrier.await(5, TimeUnit.SECONDS); return operation.call(); }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) { results.add(future.get(10, TimeUnit.SECONDS)); }
            return results;
        } finally {
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
