# PRD 7 — Resource Pools & Pool-Derived Capacity

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

A slot ledger says "3 bookings fit in this window". A pool says "there are 2
pharmacists in the building". 2.0 capacity is the *smaller* of the two truths,
and when we say no, the customer (and ops) must be able to tell **which** truth
said it. This PRD defines the pool model, the exact capacity formula for every
2.0 service type, and the single rule-precedence chain that totally orders
every 1.0 and 2.0 booking rule.

## 2. Rules

- **R-7a (the 2.0 precedence chain).** Every v2 booking-shaped operation
  (reservation create, hold create, reschedule target validation, waitlist
  promotion) evaluates rules in exactly this total order, answering with the
  **first** failure:

  **existence/validation → store-open → eligibility → blackout → horizon →
  cutoff → weather → payload/range → rx-compliance → pool → capacity**

  where *existence/validation* covers request shape, tier recognition
  (PRD 5 AC-5.10), window-id parse/grid existence, and the v2 type lock
  (R-7h); *store-open* and *eligibility* are PRD 6 R-6d/R-6c; *blackout*,
  *horizon*, *cutoff* are PRDs 5/2 with per-type overrides (PRDs 8–11);
  *weather* and *payload/range* are PRD 8; *rx-compliance* is PRD 9; *pool*
  and *capacity* are R-7d/R-7e below. Gates that don't apply to a type pass
  vacuously, so for DELIVERY/PICKUP via **v1** the chain reduces exactly to
  PRD 4 R-4a's existence → blackout → horizon → cutoff → capacity — v1
  behavior is unchanged.
- **R-7b (pool model).** A pool is `(storeId, date, poolType)` with an
  integer `size`. Pool types and the service type each gates:
  `COURIER` → ON_DEMAND, `DRONE` → DRONE_DELIVERY, `PHARMACIST` →
  RX_DELIVERY, `BAY` → AUTO_CARE. `DRIVER` pools exist for reporting and
  snapshots (PRD 15) only — they never gate any booking, because v1
  DELIVERY/PICKUP capacity semantics are frozen (PRD 3).
- **R-7c (commitment).** Every active v2 reservation and every unexpired hold
  (PRD 12) commits exactly **1 unit** of its type's pool for **every hour its
  window covers, plus the type's turnaround hour** immediately after:
  DRONE_DELIVERY = flight hour + 1 recharge hour (PRD 8 R-8a); RX_DELIVERY =
  1 hour, no turnaround; ON_DEMAND = the 2 window hours + 1 return hour
  (PRD 10 R-10d); AUTO_CARE = the menu duration, no turnaround (PRD 11).
  Commitment hours are clipped to the 08:00–20:00 grid (a turnaround falling
  after 20:00 commits nothing). Cancellation and hold expiry release all
  committed unit-hours exactly once (R-3e extended).
- **R-7d (capacity formula).** For a window `w` of a pool-gated type at a
  store on a date, with per-window booking cap `C`, pool size `P`,
  `booked(w)` = active reservations + unexpired holds on `w`, and `U(w)` =
  pool unit-commitments to any hour `w` covers (including `w`'s own):

  `remaining(w) = max(0, min(C − booked(w), P − U(w)))`

  Per-window caps: DRONE_DELIVERY `C = 2`, RX_DELIVERY `C = 3`, ON_DEMAND
  `C = 4`, AUTO_CARE `C = P` (purely bay-bound — see PRD 11 R-11c).
  `remaining` is the number availability lists and snapshots record; a window
  with `remaining = 0` is omitted from listings (AC-1.7 extended).
- **R-7e (exhaustion vs fullness — distinct outcomes).** The pool gate runs
  **before** the capacity gate: if `P − U(w) ≤ 0` the booking is rejected
  409 `POOL_EXHAUSTED` (even if the window is also at cap); otherwise if
  `booked(w) ≥ C` it is rejected 409 `SLOT_FULL` (PRD 3 R-3c). Availability
  and snapshots expose `limitingFactor` per window: `POOL` when
  `remaining = 0` because `P − U(w) ≤ 0`, `CAPACITY` when `remaining = 0`
  otherwise, `NONE` when `remaining > 0`.
- **R-7f (seed pool sizes — normative, config-overridable).** Per store, per
  date, wherever the store has the capability: `DRONE 3`, `COURIER 6`,
  `PHARMACIST 2`, `BAY 3`, `DRIVER 8`. Uniform across dates in seed data.
- **R-7g (no overbooking, ever).** Pool commitment uses conditional atomic
  updates like the slot ledger: under any concurrency, committed unit-hours
  never exceed `P` for any hour, and every rejection is a clean
  `POOL_EXHAUSTED` or `SLOT_FULL` — never a 5xx, never a silent overcommit
  (R-3c's guarantee extended to pools).
- **R-7h (v2 type lock).** A v2 reservation's service type is fixed for life:
  a reschedule whose target names a different type → 422
  `CROSS_TYPE_RESCHEDULE`, checked at the existence/validation stage, before
  any other gate. v1 reservations keep PRD 4's behavior (DELIVERY↔PICKUP
  moves via v1 remain ordinary reschedules).
- **R-7i (one ledger for the v1 pair).** v2 surfaces (holds, snapshots,
  availability) read and consume the **same** slot ledger v1 uses for
  DELIVERY/PICKUP — capacity 3, flash 08:00 capacity 1 (PRD 3) — with no pool
  gate. Nothing v2 does changes what a pure-v1 client can observe beyond
  ordinary capacity consumption.
- **R-7j (pool observability).** `GET /v2/stores/{id}/pools?date` returns,
  per pool: `poolType`, `size`, `committed` (peak concurrent unit-commitments
  across the day's hours), `committedByHour` (per grid hour), `available`
  per hour = `size − committedByHour[h]`, never negative.

## 3. User stories

- **US-7.1** As an ops planner, when 14:00 drone windows stop selling I can
  see in one read whether we ran out of *slots* or out of *drones*.
- **US-7.2** As a pharmacist scheduler, staffing 2 pharmacists means the
  system never accepts more concurrent RX work than 2, no matter how many
  windows are technically open.
- **US-7.3** As a shopper, a sold-out window tells me why, so I know whether
  a bigger basket or a later hour would help.

## 4. Acceptance criteria

**AC-7.1 (formula arithmetic).** With seeds, an untouched RX_DELIVERY window
lists `remaining = 2` (min(C=3, P=2)); an untouched ON_DEMAND window lists
`remaining = 4` (min(C=4, P=6)); each accepted booking or hold decrements it
by exactly 1. *(POOL-001, POOL-002, POOL-003, POOL-004)*

**AC-7.2 (pool exhaustion).** With PHARMACIST `P = 2`, the 3rd concurrent
RX booking in one hour → 409 `POOL_EXHAUSTED`, and the listing shows the
window omitted with snapshot `limitingFactor = POOL`. *(POOL-005)*

**AC-7.3 (slot fullness distinct).** With COURIER `P = 6`, a 5th booking
into one ON_DEMAND window (booked = C = 4, but U = 4 < 6) → 409 `SLOT_FULL`;
`limitingFactor = CAPACITY`. *(POOL-006)*

**AC-7.4 (pool outranks capacity).** When a window is simultaneously at cap
and its pool is exhausted, the rejection is `POOL_EXHAUSTED` per R-7e's
ordering. *(POOL-012)*

**AC-7.5 (release exactly once).** Cancelling a v2 reservation (or letting a
hold expire) restores every committed unit-hour exactly once; repeats free
nothing further; `remaining` and `/pools` read-backs return to their prior
values. *(POOL-011, POOL-013)*

**AC-7.6 (cross-hour commitment).** An AUTO_CARE booking of a 2-hour service
raises `U` by 1 in **both** covered hours; a drone booking raises `U` in its
flight hour **and** the following recharge hour, so it dents the next
window's `remaining`; an 18:00-starting commitment whose turnaround falls at
20:00 commits nothing off-grid. *(POOL-008, POOL-010)*

**AC-7.7 (chain order observable).** A booking that would fail multiple
gates answers the earliest: closed store + exhausted pool → `STORE_CLOSED`;
blackout + exhausted pool → `BLACKOUT_DATE`; past-cutoff + full →
`CUTOFF_PASSED`. *(the chain's total order is pinned by AC-8.10's precedence rows)*

**AC-7.8 (type lock).** A DRONE_DELIVERY reservation rescheduled toward an
RX_DELIVERY window (or any other type, either direction) → 422
`CROSS_TYPE_RESCHEDULE`, original preserved per R-4b. *(CAR-012)*

**AC-7.9 (drivers never gate).** DRIVER pools appear in `/pools` and
snapshots but no DELIVERY/PICKUP booking is ever rejected `POOL_EXHAUSTED`;
the v1 suite remains green. *(registry FS2-SNAPSHOT-001; the frozen v1 tier stays pool-blind)*

**AC-7.10 (concurrency invariant).** Under arbitrary concurrent v2 booking
pressure, no hour's pool commitment exceeds `P` and no window's `booked`
exceeds `C`; every loser gets its clean 409 (property-based, extending
PRD 3 AC-3.4). *(registry FS2-POOL-002)*

## 5. Edge cases considered

- A reschedule between two windows of the same pool moves unit-hours
  atomically; a failed move leaves both windows' `U` untouched (R-4b).
- Holds count in both `booked` and `U` from creation, so a held-then-expired
  window's arithmetic round-trips exactly (with PRD 12).
- `C = P` for AUTO_CARE means `SLOT_FULL` is unreachable for that type — the
  bay pool is the only constraint, by design.
- Pool sizes of 0 (a capability with no staffed pool that day) make every
  window of that type answer `POOL_EXHAUSTED`, not `SERVICE_NOT_OFFERED` —
  the store offers it; today it has nobody to do it.

## 6. Out of scope

Pool scheduling by shift (pools are per-date, not per-shift), cross-store
pool borrowing, DRIVER-gated v1 capacity (frozen).

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-16 | Draft | M. Okafor |
| 0.2 | 2026-06-24 | POOL_EXHAUSTED split from SLOT_FULL; limitingFactor added (R-7e) | M. Okafor |
| 0.3 | 2026-07-02 | Single 2.0 precedence chain pinned (R-7a); type lock moved here (R-7h) | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
