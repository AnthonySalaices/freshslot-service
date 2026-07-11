# freshslot-service

The real FreshSlot application: a Java 21 / Spring Boot implementation of the
grocery slot-scheduling API whose behavioral contract is owned by the black-box
gating suite in the sibling
[`freshslot`](https://github.com/AnthonySalaices/freshslot) repo (checked out
next to this one as `../freshslot`). That suite is the specification — this
service exists to make its full regression tier pass, and does. It is the
suite-driven-development half of the pattern: the tests came first, the app
was built to them.

## Quickstart

Requires JDK 21+ and Maven 3.9+.

```bash
# bare metal (test-clock profile: the header override the test suite needs)
mvn spring-boot:run -Dspring-boot.run.profiles=test-clock

# or Docker
docker compose up --build

# then, from the test repo:
cd ../freshslot
mvn -B -pl api-tests verify -Denv=local-app -Dgroups=smoke        # fast gate
mvn -B -pl api-tests verify -Denv=local-app -Dgroups=regression   # every rule
mvn -B -pl api-tests verify -Denv=local-app                       # + parity (self)
```

The service listens on **:8090** (`FRESHSLOT_PORT` to change; keep
`api-tests/src/test/resources/env/local-app.yaml` in step).

## The API

Six endpoints, one error envelope (`{"error":{"code","message"}}`):

| endpoint | purpose |
|---|---|
| `GET /health` | liveness |
| `GET /v1/slots?date&zip&serviceType` | the day's bookable windows |
| `POST /v1/reservations` | book a slot |
| `GET /v1/reservations/{id}` | read a reservation |
| `PUT /v1/reservations/{id}/reschedule` | move a reservation, all-or-nothing |
| `DELETE /v1/reservations/{id}` | cancel (idempotent, 204) |

Business rules (cutoffs, capacity, tiers, blackouts, precedence) are documented
in the test repo's `docs/business-rules.md`, specified row-by-row in its
decision tables, and re-stated product-side in [`docs/prd/`](docs/prd/).

## Clock injection

Every time-based rule (cutoff, horizon) reads "now" from an injected
`java.time.Clock`, never from the system clock directly. Two override layers:

- **`X-Test-Clock` header** (per request, ISO-8601 instant): honored **only**
  when the app runs with the `test-clock` Spring profile. This is what lets the
  suite's decision tables pin exact DST-boundary instants forever.
  **Production deployments run without this profile**, and the header is then
  ignored entirely.
- **`FIXED_CLOCK` env var** (process-wide, ISO-8601 instant): freezes the base
  clock — handy for demos and local exploration, works in any profile.

## Seed data & persistence

H2, file-backed (`./data/freshslot.mv.db`; `FRESHSLOT_DB_DIR` to relocate,
`/data` volume in Docker), schema owned by the app. The only startup seed is
the **holiday blackout calendar** (2026-11-26, 2026-12-25, 2027-01-01,
2027-07-04), inserted idempotently on every boot — restarts neither duplicate
nor lose anything.

Nothing else needs seeding by design: **the slot catalog is virtual**. A slot
exists iff its deterministic id (`slot-<date>-<zip>-<serviceType>-<HH>`) is
structurally valid, its hour is within the 08:00–20:00 service day, and its
date isn't blacked out. Capacity ledger rows (default 3, flash 08:00 slot 1)
are created lazily on first booking.

## Architecture

```
api/            controllers, wire DTOs, the error-envelope advice
  └─ time/      RequestClock: injected Clock + per-request test override
application/    transactional orchestration
  ├─ AvailabilityService   listing + capacity reads
  ├─ ReservationService    reserve / read / reschedule / cancel
  └─ CapacityLedger        concurrency-safe consume/release (see below)
domain/         the rules themselves — no Spring web, no JPA
  ├─ SlotId, ZipZones      deterministic identity & timezone derivation
  ├─ BookingPolicy(+Props) cutoffs, capacities, horizons (configurable)
  └─ BookingRules          the precedence chain: existence → blackout →
                           horizon → cutoff → capacity
persistence/    Spring Data JPA: reservations, slot_capacity, blackout_dates
```

**Capacity under concurrency:** consuming capacity is a single conditional
atomic update (`SET reserved = reserved + 1 WHERE reserved < capacity`) — the
database serializes writers on the row, so the guard cannot be overtaken and
overbooking is impossible. Ledger rows are created *before* the booking
transaction opens (two-phase, one connection held at a time; see
`CapacityLedger` for why). Reschedules run in one transaction: validate target
→ consume target → release original → move — any failure rolls back to exactly
the pre-call state, which is the suite's no-orphan invariant.

## Product docs

Five PRDs in [`docs/prd/`](docs/prd/): availability & search, cutoff windows &
timezones, capacity & overbooking protection, rescheduling & cancellation,
tiers & holiday calendars. Every decision-table row in the test repo traces to
an acceptance criterion in exactly one PRD.
