# Booking Ledger API

![Booking Ledger API — Java 21 and Spring Boot](docs/images/cover.jpg)

A Java 21 / Spring Boot reservation demo that makes duplicate requests safe and prevents two callers from taking the last available unit.

The examples use fictional rooms, desks and guests. [Resumo em português](README.pt-BR.md).

The bug worth talking about is small: a client retries a booking because the first response was lost. If both requests subtract inventory, one guest gets two reservations. A separate race happens when two callers both read “one unit left.” This repo keeps the inventory check, reservation insertion, and idempotency-key binding inside one lock. It is deliberately not a database-backed booking platform.

## Try one real change before an interview

In `src/main/java/dev/karine/booking/BookingLedger.java`, change the `demo-room` capacity from `2` to `3`. Run `mvn test -Dtest=BookingLedgerTest#concurrentUniqueRequestsCannotOversell`: it should fail because the test expects two winners. Update that test to expect three creations, thirteen `SOLD_OUT` responses, and inventory `(3, 3, 0)`, then rerun it.

That is a useful first customization: explain **why** the expected result changed, rather than just showing a successful result. Other tests and `examples/race_demo.py` intentionally assume the original capacity of two; restore the change before running the complete suite, or update all those expectations deliberately.

## Run locally

Requirements: **JDK 21** (not only the runtime), **Maven 3.6.3+**, and `curl`. Python 3 is only needed for the optional race script. The pinned Spring Boot parent is `3.5.8`; Maven Central supplies the dependencies, with no credentials or database setup.

From the repository root:

```bash
java -version
mvn -version
mvn --batch-mode --no-transfer-progress verify
java -jar target/booking-ledger-0.1.0.jar --server.address=127.0.0.1
```

The server listens on `http://localhost:8080`. Keep it running and open another terminal in this directory. If the port is occupied, append `--server.port=8081` and use that port below. Restarting the JVM resets **everything**, including key history.

## Copy/paste the lost-response scenario

![Verified local API results: 201 for creation, 200 for the replay and 409 for the changed request; one unit stays available](docs/images/demo.png)

Start with a fresh server. These keys are deliberately fixed so the output is easy to follow; restart before repeating this walkthrough.

```bash
# Starts at {"resourceId":"demo-room","capacity":2,"reserved":0,"available":2}
curl -sS http://localhost:8080/api/inventory/demo-room; printf '\n'

# 201 Created; Location: /api/reservations/<uuid>; Idempotency-Replayed: false
curl -i -sS -X POST http://localhost:8080/api/reservations \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-first' \
  --data-binary @examples/create.json

# Same fields and key: 200 OK, same id, Idempotency-Replayed: true
curl -i -sS -X POST http://localhost:8080/api/reservations \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-first' \
  --data-binary @examples/create.json

# Same key, different units: 409, code=IDEMPOTENCY_MISMATCH
curl -i -sS -X POST http://localhost:8080/api/reservations \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-first' \
  -d '{"resourceId":"demo-room","units":2,"guestReference":"fake-guest-01"}'

# A different key consumes the second unit: 201
curl -i -sS -X POST http://localhost:8080/api/reservations \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-second' \
  --data-binary @examples/create.json

# A third key cannot oversell: 409, code=SOLD_OUT
curl -i -sS -X POST http://localhost:8080/api/reservations \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-third' \
  --data-binary @examples/create.json

curl -sS http://localhost:8080/api/inventory/demo-room; printf '\n'
# {"resourceId":"demo-room","capacity":2,"reserved":2,"available":0}
```

For lookup and cancellation, copy an `id` from a successful response:

```bash
ID='replace-with-the-returned-uuid'
curl -sS "http://localhost:8080/api/reservations/$ID"; printf '\n'
curl -sS -X DELETE "http://localhost:8080/api/reservations/$ID"; printf '\n'
# 200, status=CANCELLED, cancelledAt populated. Repeat DELETE: no extra inventory release.
```

Errors use `application/problem+json`, with a stable `code`, HTTP `status`, and `type`, for example:

```json
{"type":"urn:booking-ledger:problem:sold-out","title":"Conflict","status":409,"detail":"Insufficient available units.","code":"SOLD_OUT"}
```

Spring also supplies the request `instance`. UUIDs and production UTC timestamps vary; tests use a fixed clock.

## Reproduce the races over HTTP

Restart the server first so `demo-room` is empty. This script uses only Python’s standard library, starts workers together with a barrier, asserts the results, and cancels its own successful reservations after each phase:

```bash
python3 examples/race_demo.py
# Optional port: python3 examples/race_demo.py http://localhost:8081
```

Expected highlights:

```text
duplicate: 1 created, 15 replays, 1 reservation, reserved=1
sold-out: 2 created, 14 SOLD_OUT conflicts, reserved=2, available=0
mismatch: 1 created, 1 IDEMPOTENCY_MISMATCH conflict, reserved=1
cleanup: reserved=0, available=2 (key history remains until restart)
```

Use an idle local instance: unrelated traffic can invalidate the script’s exact inventory assertions. It generates new fake keys on each run, so it can be repeated without restarting when no other bookings remain.

## Contract and architecture

| Operation | Result |
| --- | --- |
| `POST /api/reservations` | Requires `Idempotency-Key`; first success `201`, replay `200`; both return `Location` and `Idempotency-Replayed` |
| `GET /api/reservations/{uuid}` | `200`, or `404 RESERVATION_NOT_FOUND` |
| `DELETE /api/reservations/{uuid}` | `200` with current cancelled representation, including on repeated cancellation |
| `GET /api/inventory/{resourceId}` | Capacity/reserved/available snapshot, or `404 RESOURCE_NOT_FOUND` |

Seed resources are `demo-room` (2 units) and `demo-desk` (5 units). These are generic counters, **not dated hotel stays**. `units` is an integer from 1 to 100. `resourceId` is 1–64 lowercase ASCII letters/digits/hyphens; `guestReference` is nonblank and at most 64 characters. Use fake references only. Missing headers, invalid fields, invalid UUIDs, fractional units, trailing JSON and unknown JSON fields return `400`.

`BookingController` handles HTTP and validation; `BookingLedger` owns state and domain transitions; `ApiErrors` translates failures to problem details. Records are immutable. All reads and writes share a single `ReentrantLock`, so a read sees a coherent snapshot. The invariant is `reserved = sum(units of ACTIVE reservations)` and `available = capacity - reserved`, with `0 <= reserved <= capacity`. Cancellation releases units only on the first ACTIVE → CANCELLED transition.

Keys are case-sensitive, 1–128 ASCII letters/digits/dots/underscores/colons/hyphens, and **global within this one process**. Fingerprints compare the three parsed field values exactly, not JSON bytes: property order and formatting do not matter, but guest-reference spaces/case do. Only successful creations bind keys; validation, missing-resource and sold-out failures may be retried later. Reusing a bound key with different valid fields is `409 IDEMPOTENCY_MISMATCH`, checked before inventory availability. Cancellation preserves the key: replay returns the **current CANCELLED representation**, not the original response bytes, and cannot recreate the reservation. A new booking needs a new key.

### The trade-off I would discuss

One lock is easier to reason about than a set of concurrent maps. Concurrent maps alone cannot make “check inventory + subtract units + bind key” atomic. The price here is serialization across unrelated resources. Lock fairness, throughput and latency have not been benchmarked. Barrier tests reproduce competing operations; they are not a proof of every possible schedule.

A durable version would need a transaction encompassing inventory, reservation and a uniquely constrained idempotency record, plus explicit cross-instance locking/isolation and a retention policy. That design is **not implemented or verified** here. Merely replacing `HashMap` with a database repository would not preserve the guarantees.

## Tests

```bash
mvn --batch-mode --no-transfer-progress verify
# Focus on domain races:
mvn test -Dtest=BookingLedgerTest
```

The current suite has **30 test executions**: 12 domain tests (including concurrent duplicates, sold-out, mismatched payloads, cancellation, and replay/cancel), 17 MockMvc HTTP cases including parameterized validation, and one real random-port Spring Boot test. Each domain/MockMvc test gets fresh state; fixed clocks make timestamp assertions deterministic. There are no external services and no sleeps used to coordinate races. GitHub Actions runs `verify` for pushes, pull requests and manual dispatch, with read-only repository permission.

## Limits, on purpose

Everything is memory-only, lost on restart and unrelated across multiple JVMs. Reservations and key records grow without eviction. There is no authentication, authorization, tenant isolation, payment, rate limiting, expiry, scheduling, audit trail, database or production deployment. Anyone reaching this demo can read or cancel a reservation by its UUID; a UUID is not authorization. The sample launch binds to loopback. **Do not expose it publicly or use real customer data.**

## Interview walkthrough

Start with the lost-response curl retry, then run the HTTP race script. Open `concurrentUniqueRequestsCannotOversell` and explain why exactly two of sixteen calls may succeed. Trace the single critical section in `create`, then explain why cancellation must use that same lock and retain the key. Show the capacity-change exercise and describe the test result honestly. Finish with the hardest missing piece: preserving these guarantees across restarts and multiple application instances, rather than adding more endpoints.
