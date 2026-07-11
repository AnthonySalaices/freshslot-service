# PRD 8 — Drone Delivery (DRONE_DELIVERY)

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Drones are the fastest promise we make and the easiest one to break: physics
(payload, range, daylight), weather, and the FAA all get a veto before the
customer does. Every veto must be deterministic — QA pins the clock, so QA
must be able to pin the sky. Nothing here may leak into v1: the service type
is `DRONE_DELIVERY`, and the literal `DRONE` remains a rejected string on v1
forever (BRIEF constraint 2).

## 2. Rules

- **R-8a (shape).** DRONE_DELIVERY windows are the hourly grid (60 minutes,
  on the hour) at DRONE-capable stores (PRD 6 R-6f: 0202, 0460, 0850),
  further restricted by R-8d. Per-window cap `C = 2`; DRONE pool `P = 3`;
  each flight commits 1 drone for its flight hour **plus the following
  recharge hour** (PRD 7 R-7c/R-7d, clipped to the grid) — so heavy use of
  one hour reduces the next hour's drone availability. Booking and
  hold requests carry `payloadLbs`, `dropoffLat`, `dropoffLon` (all
  required); their absence, a non-positive payload, more than 2 decimal
  places of payload, or coordinates outside lat ∈ [−90, 90] / lon ∈
  [−180, 180] → 400 `VALIDATION_ERROR`.
- **R-8b (payload).** Maximum payload is **5.00 lbs, inclusive**:
  `payloadLbs ≤ 5.00` passes; anything greater → 422 `PAYLOAD_EXCEEDED`.
- **R-8c (range).** Distance is the **haversine** great-circle distance from
  the store's catalog lat/lon to the request's dropoff, computed with Earth
  radius **3958.8 miles**, **rounded half-up to 2 decimals**, then compared
  against **10.00 miles, inclusive**: a rounded distance ≤ 10.00 passes;
  greater → 422 `OUT_OF_RANGE`. (So a raw 10.0049 mi passes and a raw
  10.005 mi fails — the rounding is part of the contract.)
- **R-8d (daylight + FAA curfew).** Flights are daylight-only, defined by a
  **fixed civil-twilight table** (store-local clock, whole hours, identical
  for all stores — no live astronomy, ever):

  | month | dawn | dusk | | month | dawn | dusk |
  |---|---|---|---|---|---|---|
  | Jan | 08:00 | 17:00 | | Jul | 05:00 | 21:00 |
  | Feb | 07:00 | 18:00 | | Aug | 06:00 | 20:00 |
  | Mar | 07:00 | 19:00 | | Sep | 06:00 | 19:00 |
  | Apr | 06:00 | 20:00 | | Oct | 07:00 | 19:00 |
  | May | 06:00 | 20:00 | | Nov | 07:00 | 18:00 |
  | Jun | 05:00 | 21:00 | | Dec | 08:00 | 17:00 |

  The FAA curfew additionally forbids any window ending after **19:00**
  local. A DRONE_DELIVERY window exists only if
  `start ≥ max(08:00, dawn(month))` **and** `end ≤ min(19:00, dusk(month))`
  (and it fits store hours per PRD 6 R-6d). Windows outside this envelope do
  not exist: listings omit them; bookings answer 404 `SLOT_NOT_FOUND` at the
  existence gate.
- **R-8e (weather gate).** Weather is an injectable source, exactly like the
  clock. Conditions are the closed set `CLEAR`, `RAIN`, `SNOW`, `HIGH_WINDS`,
  `THUNDERSTORM`, `FOG`; the default source answers `CLEAR` per store. The
  **grounding set** is {`SNOW`, `HIGH_WINDS`, `THUNDERSTORM`, `FOG`};
  `CLEAR` and `RAIN` fly. The gate applies to windows whose date is **today
  in the store's zone** (future days are not forecast): a grounded same-day
  booking → 422 `WEATHER_GROUNDED`; a grounded same-day listing omits all
  DRONE_DELIVERY windows and carries `weather: "<CONDITION>"`,
  `grounded: true` (ungrounded listings carry the condition and
  `grounded: false`). In the test-clock profile the request header
  `X-Test-Weather: <CONDITION>` overrides the source for that request,
  mirroring `X-Test-Clock`; an unknown condition value → 400
  `VALIDATION_ERROR`.
- **R-8f (cutoff override).** DRONE_DELIVERY's ordering cutoff is **30
  minutes** before window start — explicitly overriding PRD 2 R-2a's 2-hour
  DELIVERY figure. R-2b's inclusive boundary and R-2c's zone evaluation
  (store zone, per PRD 6 R-6g) apply unchanged; violation → 422
  `CUTOFF_PASSED`.
- **R-8g (defaults that do apply).** Tier horizons (PRD 5 R-5a: 3/7 days,
  inclusive, counted in the store's zone), the global blackout calendar
  (R-5d/R-5e), fees (PRD 14), holds and idempotency (PRD 12), and waitlists
  (PRD 13) apply to DRONE_DELIVERY with no drone-specific changes.
- **R-8h (reschedule).** Same-type only (PRD 7 R-7h). The target is
  re-validated under the full R-7a chain using the reservation's stored
  `payloadLbs` and dropoff coordinates — including weather if the target is
  same-day — with PRD 4's preserve-on-failure guarantee throughout.

## 3. User stories

- **US-8.1** As a shopper 6 miles from store-0460, I book a 5-lb drone drop
  30 minutes out; my cousin at 11 miles is told plainly it's out of range.
- **US-8.2** As a flight-ops lead, one weather flip grounds every same-day
  window at my store instantly, and QA can reproduce that grounding in a
  test with one header.
- **US-8.3** As a compliance officer, no flight is ever sold that would land
  after civil twilight or the 19:00 curfew, in any month, in any zone.

## 4. Acceptance criteria

**AC-8.1 (payload boundary).** `payloadLbs = 5.00` books; `5.01` → 422
`PAYLOAD_EXCEEDED`. Missing or malformed payload → 400 `VALIDATION_ERROR`. *(DRN-001, DRN-002, DRN-003, DRN-004)*

**AC-8.2 (range boundary, rounding included).** A dropoff whose haversine
distance rounds to 10.00 books; one that rounds to 10.01 → 422
`OUT_OF_RANGE`; a dropoff at the store's own coordinates (0.00 mi) books. *(DRN-005, DRN-006, DRN-007)*

**AC-8.3 (monthly daylight envelope).** In January the drone day is
08:00–17:00 (last start 16:00); in June the curfew binds and the last start
is 18:00 (end 19:00); a booking at an out-of-envelope hour → 404
`SLOT_NOT_FOUND` and the listing never shows it. *(DRN-008, DRN-009, DRN-010, DRN-011, DRN-012)*

**AC-8.4 (weather grounds today only).** With `X-Test-Weather: HIGH_WINDS`,
a same-day booking → 422 `WEATHER_GROUNDED` and the same-day listing is
empty with `grounded: true`; a booking for tomorrow at the same store
succeeds; with `RAIN` everything flies. *(DRN-013, DRN-014, DRN-015, DRN-018, DRN-020)*

**AC-8.5 (weather is per-request injectable).** The same request with
`X-Test-Weather: CLEAR` and `X-Test-Weather: FOG` yields accept and
`WEATHER_GROUNDED` respectively; without the header the default source
(`CLEAR`) governs. *(DRN-016, DRN-017, DRN-019)*

**AC-8.6 (30-minute cutoff, inclusive).** Booking at exactly `start − 30min`
in the store's zone succeeds; one minute later → 422 `CUTOFF_PASSED`; the
listing agrees (AC-1.2 extended). *(DRN-021, DRN-022)*

**AC-8.7 (pool vs capacity).** With seeds (`C = 2`, `P = 3`): a 3rd booking
into an untouched window → 409 `SLOT_FULL` (booked = C, while
`U = 2 < P`). With two 10:00 flights booked (each recharging through
11:00) plus one 11:00 flight, `U(11:00) = 3 = P`: a 2nd 11:00 booking → 409
`POOL_EXHAUSTED` even though the window holds only 1 of its 2 cap (with
PRD 7 AC-7.2/7.3 semantics). *(POOL-007)*

**AC-8.8 (type lock, both directions).** DRONE_DELIVERY → any other type,
and any other type → DRONE_DELIVERY, both reschedule attempts → 422
`CROSS_TYPE_RESCHEDULE`, originals preserved. *(the type lock is pinned both ways at AC-7.8)*

**AC-8.9 (v1 firewall).** `serviceType=DRONE` and `serviceType=DRONE_DELIVERY`
on any v1 endpoint → 400 `VALIDATION_ERROR`, unchanged from today. *(STO-021)*

**AC-8.10 (chain position).** A same-day grounded window that is *also* past
cutoff answers `CUTOFF_PASSED` (cutoff precedes weather in R-7a); a grounded
window with an over-limit payload answers `WEATHER_GROUNDED` (weather
precedes payload/range). *(DRN-023, DRN-024)*

## 5. Edge cases considered

- DST days: the 30-minute lead is wall-clock in the store's zone, same
  arithmetic discipline as PRD 2 AC-2.5.
- Dec/Jan at default-hours stores: dawn 08:00 equals grid start, so the
  envelope is exactly 08:00–17:00 — no zero-window months.
- Weather flips between listing and booking: the booking-time condition
  governs; the availability cache invalidates on source change (PRD 16
  R-16d), and `X-Test-Weather` requests bypass the cache (R-16f).
- Reschedule of a grounded-day reservation *away* to tomorrow is allowed —
  weather gates the target, not the source.

## 6. Out of scope

Live weather feeds, per-drone airframe capacities, multi-stop flights,
dropzone surveys (coordinates are trusted input).

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-17 | Draft | M. Okafor |
| 0.2 | 2026-06-25 | Fixed twilight table replaces sunset API (determinism); grounding set finalized | M. Okafor |
| 0.3 | 2026-07-03 | Rounding made contractual in R-8c; curfew tightened to 19:00 | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
