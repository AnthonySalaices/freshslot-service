# The extracted contract (suite-driven development, Step 0)

What the black-box suite in `../freshslot` pins, extracted from its DTOs, raw
JSON schemas, decision tables, jqwik properties, and test registry. This file
is the implementation's reading of the specification; the suite itself remains
the source of truth.

## Endpoints

| # | endpoint | success | errors |
|---|---|---|---|
| 1 | `GET /health` | 200 `{status:"UP", ...}` | — |
| 2 | `GET /v1/slots?date&zip&serviceType` | 200 `{date, zip, serviceType, timezone, blackout, slots[]}`; each slot `{slotId, date, startTime "HH:mm", endTime, timezone, zip, serviceType, capacity, remaining, cutoffAt}` — pinned by `slots-response.schema.json`, `additionalProperties:false` | 400 `VALIDATION_ERROR` |
| 3 | `POST /v1/reservations` `{slotId, customerId, customerTier}` | 201 reservation resource `{reservationId "res-<uuid>", slotId, customerId, customerTier, status, rescheduledFrom (nullable, present), createdAt, updatedAt}` — pinned by `reservation.schema.json` | 400, 404 `SLOT_NOT_FOUND`, 409 `SLOT_FULL`, 422 `BLACKOUT_DATE`/`HORIZON_EXCEEDED`/`CUTOFF_PASSED` |
| 4 | `GET /v1/reservations/{id}` | 200 reservation resource | 404 `RESERVATION_NOT_FOUND` |
| 5 | `PUT /v1/reservations/{id}/reschedule` `{newSlotId}` | 200 moved (or no-op) resource, `rescheduledFrom` = previous slot | 404 (reservation or slot), 409 `RESERVATION_CANCELLED`/`SLOT_FULL`, 422 as above |
| 6 | `DELETE /v1/reservations/{id}` | 204, idempotent | 404 `RESERVATION_NOT_FOUND` |

Error envelope, always: `{"error":{"code":"...","message":"..."}}`.

## Rules the tables encode

- Hourly slots 08:00–20:00 local (13/day/zip/serviceType); slot id
  `slot-<date>-<zip>-<serviceType>-<HH>`; **no hidden catalog** — a slot exists
  iff the id is structurally valid, in-hours, and the date isn't blacked out.
- Timezone from ZIP prefix: 0–3 NY, 4–7 Chicago, 8 Denver (85… Phoenix,
  no DST), 9 LA.
- Cutoffs: DELIVERY 2h, PICKUP 1h before start, **inclusive boundary**,
  evaluated in the slot's zone (DST-correct). Listings hide past-cutoff slots.
- Capacity: 3/slot, 08:00 flash slot 1; overflow → 409 `SLOT_FULL`; full slots
  unlisted; cancel releases exactly once.
- Horizon: STANDARD 3 / PREMIUM 7 days ahead inclusive, measured from today in
  the slot's zone; listings extend to the premium max. Tier touches nothing
  else.
- Blackouts (2026-11-26, 2026-12-25, 2027-01-01, 2027-07-04): listings
  `blackout:true` + empty; reserve → 422; capacity → 404.
- Rule precedence everywhere: existence → blackout → horizon → cutoff →
  capacity.
- Reschedule: full chain against the target with the reservation's tier;
  all-or-nothing (failure preserves original exactly); same-slot no-op;
  cancelled → 409.

## Invariants (jqwik)

1. Capacity never exceeded, `remaining = capacity − reserved ≥ 0`, rejects are
   clean 409s — under any booking pressure.
2. Cutoff verdict == the one recomputed in the slot's own zone, all regions.
3. A failed reschedule never orphans or moves the original.

## Seed data the suite implies

Only the blackout calendar (the four dates above). Everything else is virtual
or lazily created: tests mint fresh ZIPs per row, so no slot/zone/date rows can
be pre-seeded. Clock determinism comes from the `X-Test-Clock` header
(test-clock profile), not from data.
