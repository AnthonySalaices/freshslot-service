# PRD 11 — Automotive Care Appointments (AUTO_CARE)

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Auto care is the first 2.0 type where one booking occupies capacity for
*several* consecutive hours: a brake job parks a car in a bay for two, a full
detail for three. The scheduling question changes from "is this window free"
to "is a bay free for this whole span" — and the answer must be atomic: a car
is never half-scheduled. None of the delivery-world semantics (payloads,
weather, pharmacists) may leak in.

## 2. Rules

- **R-11a (service menu — normative).** Bookings name a `serviceCode` from
  the fixed menu; unknown codes → 400 `VALIDATION_ERROR`. Prices are the
  full fee for the appointment (PRD 14 R-14a: tier-independent, no slot
  fee, no surge).

  | serviceCode | duration | price |
  |---|---|---|
  | OIL_CHANGE | 1 h | $49.99 |
  | TIRE_ROTATION | 1 h | $29.99 |
  | BRAKE_SERVICE | 2 h | $199.99 |
  | FULL_DETAIL | 3 h | $149.99 |

- **R-11b (bay occupancy — exact).** An appointment starts on a grid hour
  and occupies `[start, start + duration)`. Every covered hour must (a)
  exist on the 08:00–20:00 grid — a span ending after 20:00 does not exist
  and answers 404 `SLOT_NOT_FOUND` at the existence gate (FULL_DETAIL's
  last conceivable start is 17:00) — and (b) lie within store hours, else
  422 `STORE_CLOSED`. The booking commits **1 BAY unit in each covered
  hour** (PRD 7 R-7c), **atomically**: either every covered hour gets its
  bay or none does, under any concurrency (R-7g).
- **R-11c (capacity is purely bay-derived).** Per-window cap `C = P`
  (PRD 7 R-7d) with BAY pool `P = 3` (R-7f), so the pool is the only
  constraint: an AUTO_CARE rejection for space is **always** 409
  `POOL_EXHAUSTED` — `SLOT_FULL` is unreachable for this type, and
  `limitingFactor` is always `POOL` when a start hour is closed off. A start
  hour is sellable for a given `serviceCode` only if **every** covered hour
  has `P − U(hour) ≥ 1`.
- **R-11d (cutoff).** **1 hour** before appointment start, inclusive
  (matching PICKUP's R-2a figure; R-2b/store-zone rules unchanged);
  violation → 422 `CUTOFF_PASSED`. The cutoff keys off the *start* hour
  only.
- **R-11e (horizons).** Standard tier horizons apply unchanged (R-5a:
  STANDARD 3 / PREMIUM 7, inclusive, store-zone days).
- **R-11f (availability shape).** `GET …/availability?serviceType=AUTO_CARE`
  accepts an optional `serviceCode`. With it, the response lists exactly the
  start hours where the full duration fits (grid, store hours, bays each
  hour) with the R-14c fee block. Without it, the response lists per-hour
  bay availability (`remaining` per R-7d) and no start-hour filtering.
- **R-11g (reschedule).** Same type only (R-7h); the reservation's
  `serviceCode` (and duration) is fixed — changing the service means cancel
  + rebook. The target start is re-validated for **all** covered hours under
  the full R-7a chain; bays move all-or-nothing with PRD 4's
  preserve-on-failure guarantee.
- **R-11h (no semantic leaks).** `payloadLbs`, dropoff coordinates,
  `controlled`, `rxRef`, or `signatureRequired` on an AUTO_CARE request →
  400 `VALIDATION_ERROR`. Weather never gates bays. Holds (PRD 12),
  waitlists (PRD 13 — keyed by start hour + serviceCode), blackouts, and
  idempotency apply unchanged; a hold commits all covered bay-hours for its
  TTL.

## 3. User stories

- **US-11.1** As a service manager with 3 bays, a 10:00 brake job takes one
  bay for 10:00 *and* 11:00 — and the system never promises me four cars at
  once.
- **US-11.2** As a customer booking a full detail, I only see start times
  where the whole 3 hours actually fit — never a 6 pm start that dies at
  closing time.
- **US-11.3** As a shopper, moving my oil change from Tuesday to Thursday is
  one safe tap: if Thursday is bay-locked, I still have Tuesday.

## 4. Acceptance criteria

**AC-11.1 (multi-hour occupancy).** With BAY `P = 3`, booking BRAKE_SERVICE
at 10:00 raises `U` by 1 in both the 10:00 and 11:00 hours (PRD 7 AC-7.6);
after three 10:00 brake jobs, both a 10:00 *and* an 11:00 OIL_CHANGE → 409
`POOL_EXHAUSTED`, while 12:00 books. *(CAR-001, CAR-008, CAR-009, CAR-010)*

**AC-11.2 (end-of-grid existence).** FULL_DETAIL at 17:00 books (ends
20:00); at 18:00 → 404 `SLOT_NOT_FOUND` and no listing ever offers it. *(CAR-004, CAR-005)*

**AC-11.3 (store-hours span check).** At a default store on Sunday
(09:00–19:00), FULL_DETAIL at 16:00 books (ends 19:00); at 17:00 → 422
`STORE_CLOSED` — grid-valid but past closing. *(CAR-006, CAR-007)*

**AC-11.4 (atomicity under contention).** Concurrent multi-hour bookings
racing for the last bay across overlapping spans never leave a partial
commitment: each request either holds every covered hour or none, and losers
get clean 409 `POOL_EXHAUSTED` (extends AC-7.10).

**AC-11.5 (filtered availability).** With `serviceCode=FULL_DETAIL`, listed
start hours all satisfy R-11c across 3 hours and never exceed 17:00; without
`serviceCode`, per-hour `remaining` matches the R-7d formula. *(CAR-017, CAR-018)*

**AC-11.6 (cutoff).** Booking at exactly `start − 1h` succeeds; one minute
later → 422 `CUTOFF_PASSED`, regardless of duration. *(CAR-014, CAR-015)*

**AC-11.7 (release exactly once).** Cancelling a 3-hour detail frees one bay
in each of its three hours exactly once; repeat cancels free nothing
(AC-7.5). *(CAR-011)*

**AC-11.8 (reschedule is all-or-nothing).** Moving BRAKE_SERVICE to a start
whose second hour is bay-locked → 409 `POOL_EXHAUSTED`, original untouched
in **both** its hours; a successful move releases both old hours and commits
both new ones atomically. *(CAR-013)*

**AC-11.9 (no leaks, both directions).** Alien fields per R-11h → 400
`VALIDATION_ERROR`; AUTO_CARE responses never carry payload/weather/RX
fields; `serviceType=AUTO_CARE` on any v1 endpoint → 400 `VALIDATION_ERROR`,
unchanged from today. *(CAR-002, CAR-003, CAR-016, STO-024)*

**AC-11.10 (only pool speaks).** No AUTO_CARE booking is ever rejected
`SLOT_FULL`; space rejections are uniformly `POOL_EXHAUSTED` per R-11c. *(structurally unfalsifiable; the C = P rejection row is pinned at AC-7.4)*

## 5. Edge cases considered

- Two 1-hour jobs and one 2-hour job interleaving on 3 bays: the per-hour
  `U` arithmetic (not per-window) is what prevents phantom fits.
- A holiday-override short day (PRD 6 R-6e) shrinks the feasible start set
  per duration; 2026-12-24's 16:00 close leaves FULL_DETAIL a last start of
  13:00.
- Waitlist promotion for a multi-hour service re-checks all covered hours at
  promotion time (PRD 13); freeing one hour of a span promotes nobody until
  the whole span fits.
- The menu is config-overridable, but duration must stay a whole number of
  hours ≥ 1 — the grid is the contract.

## 6. Out of scope

Parts inventory, mechanic skill routing (bays are fungible), vehicle records,
loaner cars, sub-hour services.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-19 | Draft | M. Okafor |
| 0.2 | 2026-06-28 | Bay occupancy made per-hour, not per-window (R-11b/R-11c) | M. Okafor |
| 0.3 | 2026-07-04 | 404-vs-STORE_CLOSED split for span overruns (R-11b) | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
