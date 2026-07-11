# PRD 10 — On-Demand Delivery (ON_DEMAND)

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

On-demand is "a courier is coming *now-ish*", not "pick a Thursday". It
trades the hourly grid for rolling two-hour dispatch windows, trades planning
distance for immediacy (today only), and prices scarcity honestly with surge
tiers driven by how busy the courier pool actually is. Every boundary —
window edges, order-by instants, surge thresholds — is pinned so QA can walk
the exact lines.

## 2. Rules

- **R-10a (dispatch windows).** ON_DEMAND windows are **2 hours long,
  even-hour aligned**: 08:00–10:00, 10:00–12:00, 12:00–14:00, 14:00–16:00,
  16:00–18:00, 18:00–20:00 store-local — six per day, non-overlapping, and
  only where the whole window fits store hours (PRD 6 R-6d; a default
  Sunday's 09:00–19:00 offers exactly the four windows 10–12 through
  16–18). Window ids use the R-6h shape with the start time (e.g.
  `w2-0460-20260715-ON_DEMAND-1000`). The dispatch promise is delivery
  before window end.
- **R-10b (horizon override: today only).** ON_DEMAND is bookable only for
  **today in the store's zone**, for both tiers — overriding PRD 5 R-5a's
  3/7-day horizons downward. Tomorrow or later → 422 `HORIZON_EXCEEDED`;
  past or future dates on availability answer empty per AC-1.3 semantics.
- **R-10c (cutoff override: order until near the end).** A window is
  orderable from 00:00 store-local until **30 minutes before window end,
  inclusive** (R-2b's inclusive-boundary discipline): at `end − 30min` the
  order is accepted; any instant after → 422 `CUTOFF_PASSED`. A window
  already in progress therefore remains sellable until its final half hour —
  that is the "rolling" behavior; there is no lead-time-before-*start* rule
  for this type (explicit override of PRD 2 R-2a). *[Refined by PRD 17
  R-17b: the "30 minutes before window end" sentence is the
  `itemCount ≤ 30` (and default) case of `end − max(30, itemCount)`; this
  clause remains the listing-quoted cutoff and the drop-from-listing
  instant (PRD 17 R-17e).]*
- **R-10d (courier pool).** COURIER pool `P = 6` (PRD 7 R-7f); per-window
  cap `C = 4`; each order commits 1 courier for the full 2-hour window
  **plus the following return-leg hour**, clipped to the grid (R-7c) — so a
  busy 10:00–12:00 window depletes couriers for 12:00–14:00 too. Rejections
  follow R-7e: pool first (`POOL_EXHAUSTED`), then capacity (`SLOT_FULL`).
- **R-10e (surge tiers — exact).** At quote and at booking, courier
  utilization for window `w` is `u = U(w) / P` (PRD 7 terms). The surge fee
  is a step function with **inclusive lower bounds**, evaluated by integer
  cross-multiplication (no floating point):
  - `2·U(w) < P` (u < 50%) → surge **$0.00**
  - `2·U(w) ≥ P` and `4·U(w) < 3·P` (50% ≤ u < 75%) → surge **$2.00**
  - `4·U(w) ≥ 3·P` and `U(w) < P` (75% ≤ u < 100%) → surge **$5.00**
  - `U(w) ≥ P` → not sellable: 409 `POOL_EXHAUSTED`
  Surge is quoted per window in availability (PRD 14 R-14c) and frozen at
  booking (R-14d). Surge is never waived or discounted for any tier
  (PRD 14 R-14a).
- **R-10f (fees).** Base fee **$7.99**; PREMIUM pays $0.00 base;
  `total = base(tier) + surge`. Full schedule and freezing rules in PRD 14.
- **R-10g (reschedule).** Same type only (R-7h), and — since the horizon is
  today — only to another of today's windows, re-validated under the full
  R-7a chain. A successful move re-quotes and re-freezes the fee at the
  reschedule instant (PRD 14 R-14d); a failed move preserves the original
  reservation *and* its frozen fee (R-4b).
- **R-10h (standard machinery applies).** Blackouts (today can be a
  blackout: `BLACKOUT_DATE`), store closures (`STORE_CLOSED`), holds and
  idempotency (PRD 12), waitlists (PRD 13) all apply unchanged. No
  drone/RX semantics: `payloadLbs`, dropoff coordinates, `controlled`,
  `rxRef` on an ON_DEMAND request → 400 `VALIDATION_ERROR`.

## 3. User stories

- **US-10.1** As a shopper at 13:40, I can still get the 12:00–14:00... no —
  I'm told that window closed at 13:30, and the 14:00–16:00 window is one
  tap away.
- **US-10.2** As a dispatch lead, when 5 of my 6 couriers are committed the
  price says so before the customer books, and the 7th order physically
  cannot exist.
- **US-10.3** As a PREMIUM member, my base fee is free but I pay the same
  surge as everyone — scarcity pricing is not a perk.

## 4. Acceptance criteria

**AC-10.1 (window grid).** A Mon–Sat listing at a default-hours ON_DEMAND
store offers exactly the six R-10a windows (fewer only by cutoff, hours, or
fullness); a default Sunday offers exactly four; ids carry the even start
hour. *(OND-004, OND-005)*

**AC-10.2 (today only).** Booking any tomorrow window → 422
`HORIZON_EXCEEDED` for both tiers; availability for tomorrow returns 200
with zero windows. *(OND-002, OND-003, OND-006)*

**AC-10.3 (order-until boundary).** At exactly 13:30 store-local the
12:00–14:00 window books; at 13:31 → 422 `CUTOFF_PASSED`; the listing drops
the window at the same instant (AC-1.2 discipline). *(OND-001, OND-007, OND-008, OND-009)*

**AC-10.4 (surge thresholds, exact).** With `P = 6`: at `U = 2` the quote
shows surge $0.00; at `U = 3` (2·3 ≥ 6) surge $2.00; at `U = 5` (4·5 ≥ 18)
surge $5.00; at `U = 6` the window is gone and booking → 409
`POOL_EXHAUSTED`. With a config-overridden `P = 4`: `U = 2` → $2.00 and
`U = 3` → $5.00 (both boundaries land exactly). *(OND-010, OND-011, OND-013, OND-014)*

**AC-10.5 (fee math).** STANDARD total at surge tier 1 is $9.99
(7.99 + 2.00); PREMIUM total at the same instant is $2.00 — base waived,
surge intact. *(OND-012)*

**AC-10.6 (frozen at booking).** A reservation booked at surge $0.00 keeps
`totalFee` unchanged when later bookings push the window to tier 2; a fresh
availability read shows the new surge alongside the unchanged reservation. *(OND-015)*

**AC-10.7 (pool vs capacity).** A 5th order into an untouched window → 409
`SLOT_FULL` (booked = C = 4, `U = 4 < 6`); with 4 orders in 10:00–12:00
(return legs through 12:59) plus 2 in 12:00–14:00, `U(12:00–14:00) = 6 = P`
and a 3rd 12:00–14:00 order → 409 `POOL_EXHAUSTED` at only 2 of 4 cap (with
PRD 7 AC-7.3/7.2). *(POOL-009)*

**AC-10.8 (no alien fields).** `payloadLbs` or `rxRef` on an ON_DEMAND
booking → 400 `VALIDATION_ERROR`. *(OND-016, OND-017)*

**AC-10.9 (v1 firewall).** `serviceType=ON_DEMAND` on any v1 endpoint → 400
`VALIDATION_ERROR`, unchanged from today. *(STO-023)*

## 5. Edge cases considered

- 18:00–20:00 is orderable until 19:30 inclusive — the last on-demand order
  of the day, later than any grid slot's cutoff; that asymmetry is the
  point of the type.
- Midnight straddles: "today" is the store's local date (R-5b discipline);
  a UTC rollover must neither open tomorrow early nor close today late.
- Surge is quoted per window, so two windows the same afternoon can carry
  different surge tiers simultaneously.
- A hold (PRD 12) commits its courier immediately, so holds push surge up —
  quoting reflects real commitment, not just confirmed orders.

## 6. Out of scope

Live courier GPS/ETA, partial-window promises ("within 45 minutes"),
cross-store courier pooling, tipping.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-19 | Draft | M. Okafor |
| 0.2 | 2026-06-27 | Even-hour window grid replaces free-floating windows (determinism) | M. Okafor |
| 0.3 | 2026-07-03 | Surge thresholds moved to integer cross-multiplication (R-10e) | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
| 1.1 | 2026-07-11 | R-10c's end − 30 refined (not changed) by PRD 17 R-17b: personal deadline is end − max(30, itemCount); default reduces to this rule exactly | M. Okafor |
