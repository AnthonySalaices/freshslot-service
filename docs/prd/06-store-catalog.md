# PRD 6 — Store Catalog & Service Eligibility

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

1.0 pretended every ZIP conjures its own slots. 2.0 tells the truth: a real
store, with an address, opening hours, and a set of things it can actually do,
serves each customer. The catalog is the ground everything in 2.0 stands on —
pools (PRD 7), drone geography (PRD 8), bay counts (PRD 11), snapshots
(PRD 15) all hang off a store record. It must be exact, and it must not
disturb one byte of the frozen v1 surface.

## 2. Rules

- **R-6a (store record).** A store is: `id` (`store-NNNN`, four digits),
  `name`, `zip` (5 digits, the store's own), `lat`/`lon` (decimal degrees, 4
  decimal places in seed data), `timezone` (derived from the **store's** ZIP
  by PRD 2 R-2c — split-zone ZIPs resolve by the same fiat), operating hours
  per day-of-week, `capabilities` ⊆ the 2.0 service-type catalog, and
  `servedZips` (the customer ZIPs it fulfils).
- **R-6b (service-type catalog).** The full 2.0 catalog is exactly:
  `DELIVERY`, `PICKUP` (v1 pair, semantics frozen), `DRONE_DELIVERY` (PRD 8),
  `RX_DELIVERY` (PRD 9), `ON_DEMAND` (PRD 10), `AUTO_CARE` (PRD 11). Names
  never contain hyphens. The v1 endpoints continue to accept **exactly**
  {DELIVERY, PICKUP}; every other string — including each new name and the
  literal `DRONE` — remains 400 `VALIDATION_ERROR` on v1, byte-for-byte as
  today. New types are reachable only under `/v2`.
- **R-6c (serving resolution).** `(zip, serviceType)` resolves to the store
  that lists the ZIP in `servedZips` **and** has the capability; if several
  qualify, the lowest numeric store id wins. No qualifying store → 404
  `OUT_OF_AREA`. A store-scoped request naming a type outside the store's
  capabilities → 422 `SERVICE_NOT_OFFERED`. An unknown store id → 404
  `STORE_NOT_FOUND`.
- **R-6d (operating hours).** Default hours: Mon–Sat **07:00–22:00**, Sun
  **09:00–19:00**, store-local; per-store day-of-week overrides live in the
  catalog. A v2 window exists only if it lies entirely within that local
  day's hours (the hourly grid itself stays 08:00–20:00, so Sundays at a
  default store offer 09:00–19:00 — first start 09:00, last start 18:00).
  Booking a window outside hours → 422 `STORE_CLOSED`; listings simply omit
  such windows.
- **R-6e (holiday hour overrides vs global blackout).** A per-(store, date)
  override sets reduced hours or CLOSED for that store only, and beats the
  day-of-week hours. This is distinct from the global blackout calendar
  (PRD 5 R-5e), which still removes the day for everyone: a blackout listing
  answers `blackout: true`; a store-closure listing answers 200,
  `storeClosed: true`, `blackout: false`, zero windows. In the 2.0 precedence
  chain (PRD 7 R-7a) store-open is evaluated **before** blackout, so a v2
  booking on a date that is both closed and blacked out answers
  `STORE_CLOSED`; the date stays unbookable either way — this is a v2-only
  ordering refinement (v1 has no store dimension; PRD 5 R-5d's v1 outcomes
  are untouched). When both apply, the listing carries **both** flags.
- **R-6f (seed catalog — normative, config-overridable).**

  | id | name | zip | lat | lon | zone | capabilities beyond DELIVERY, PICKUP | servedZips |
  |---|---|---|---|---|---|---|---|
  | store-0101 | Manhattan Chelsea | 10001 | 40.7506 | −73.9972 | New_York | RX_DELIVERY, ON_DEMAND | 10001, 10011, 10014 |
  | store-0202 | Boston Beacon | 02108 | 42.3577 | −71.0637 | New_York | DRONE_DELIVERY, AUTO_CARE | 02108, 02116 |
  | store-0460 | Chicago Loop | 60601 | 41.8858 | −87.6229 | Chicago | DRONE_DELIVERY, RX_DELIVERY, ON_DEMAND, AUTO_CARE | 60601, 60606, 60611 |
  | store-0785 | Dallas Uptown | 75201 | 32.7876 | −96.7994 | Chicago | ON_DEMAND, AUTO_CARE | 75201, 75204 |
  | store-0850 | Phoenix Central | 85001 | 33.4484 | −112.0740 | Phoenix | DRONE_DELIVERY, RX_DELIVERY | 85001, 85004 |
  | store-0940 | LA Fairfax | 90036 | 34.0736 | −118.3610 | Los_Angeles | RX_DELIVERY, ON_DEMAND, AUTO_CARE | 90036, 90210 |

  Every store has DELIVERY and PICKUP. Seed holiday overrides: **all stores**
  2026-12-24 → hours 08:00–16:00; **store-0850** CLOSED 2026-09-07.
- **R-6g (v2 read surface).** `GET /v2/stores`, `GET /v2/stores/{id}`,
  `GET /v2/stores/resolve?zip&serviceType` (returns the R-6c store), and
  store-scoped availability `GET /v2/stores/{id}/availability?date&serviceType`
  (plus the zip-resolved convenience `GET /v2/availability?zip&date&serviceType`).
  All v2 window times, cutoffs, and horizon day-counts are evaluated in the
  **store's** timezone; PRD 1/2/5 semantics (empty-not-error, inclusive
  boundaries, blackout flags, tier horizons) carry over unchanged unless a
  type PRD explicitly overrides them.
- **R-6h (v2 window identity).** v2 windows are addressable as
  `w2-<storeId4>-<yyyyMMdd>-<TYPE>-<HHmm>` (start time; length is implied by
  the type — see PRDs 8–11). The `w2-` prefix and 5-token shape can never
  collide with the 7-token v1 slot id, which keeps working forever.

## 3. User stories

- **US-6.1** As a shopper, I enter my ZIP once and see only services my store
  actually offers — no phantom drone slots from a store with no drones.
- **US-6.2** As a store manager, I set Christmas Eve hours to 08:00–16:00 and
  the storefront stops selling evening windows for my store only.
- **US-6.3** As an ops director, I can tell "the network is dark"
  (blackout) apart from "store 0850 is closed today" at a glance.

## 4. Acceptance criteria

**AC-6.1 (catalog read-back).** `GET /v2/stores/{id}` returns every R-6a
field, with `timezone` matching the PRD 2 mapping for the store's ZIP
(store-0850 → America/Phoenix). Unknown id → 404 `STORE_NOT_FOUND`. *(STO-006, STO-007)*

**AC-6.2 (resolution).** `resolve?zip=60606&serviceType=AUTO_CARE` →
store-0460. A ZIP served by no store for the requested type → 404
`OUT_OF_AREA`. If two stores ever qualify, the lowest numeric id wins. *(STO-001, STO-002, STO-003, STO-004, STO-005, STO-012)*

**AC-6.3 (capability gate).** Store-scoped availability or booking for a
type the store lacks (DRONE_DELIVERY at store-0101) → 422
`SERVICE_NOT_OFFERED`. *(STO-008)*

**AC-6.4 (hours shape the day).** At a default-hours store, a Sunday listing
offers first start 09:00 and last start 18:00; Mon–Sat offers the full
08:00–20:00 grid. Booking an omitted window → 422 `STORE_CLOSED`. *(STO-009, STO-010, STO-011)*

**AC-6.5 (holiday reduced hours).** On 2026-12-24 every store's last window
start is 15:00; a 16:00 booking → 422 `STORE_CLOSED`; 2026-12-23 is normal. *(STO-013, STO-014, STO-015)*

**AC-6.6 (full-day closure).** store-0850 on 2026-09-07: listing is 200,
`storeClosed: true`, `blackout: false`, zero windows; any booking → 422
`STORE_CLOSED`; other stores are unaffected that day. *(STO-016, STO-017, STO-018)*

**AC-6.7 (closure vs blackout are distinct).** On a global blackout date
(PRD 5 R-5e) every store's v2 listing carries `blackout: true` (and
`storeClosed` only if that store also declared closure); v2 bookings answer
per the R-6e ordering. *(STO-019)*

**AC-6.8 (v1 untouched).** `serviceType=DRONE_DELIVERY` (or any new name, or
`DRONE`) on v1 availability → 400 `VALIDATION_ERROR` exactly as today; v1
responses gain no store fields (pinned schemas hold). *(STO-020)*

**AC-6.9 (store zone governs).** For a store and a served ZIP that would map
to different zones, v2 window times, cutoffs, and horizon counts follow the
store's zone. *(walked at the Phoenix store by AC-9.2's cutoff boundary rows)*

## 5. Edge cases considered

- Leading-zero ZIPs (store-0202's 02108) are valid everywhere a ZIP appears.
- A date holiday override beats the day-of-week override, which beats the
  default (most-specific wins; the three-level chain is total).
- A holiday override may *extend* hours (e.g. 07:00–22:00 on a Sunday); the
  grid still caps sellable windows at 08:00–20:00.
- `servedZips` sets may not overlap for the same capability in seed data;
  R-6c's lowest-id tiebreak exists so a future overlap stays deterministic.

## 6. Out of scope

Store CRUD/admin APIs (catalog is seed + config), geo-search ("nearest
store"), multi-store fan-out for one ZIP.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-15 | Draft | M. Okafor |
| 0.2 | 2026-06-22 | Holiday overrides split from blackout (R-6e); seed catalog pinned | M. Okafor |
| 0.3 | 2026-07-01 | Lowest-id tiebreak + `w2-` id shape (R-6c, R-6h) | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
