# PRD 12 — Cart Holds & Idempotent Booking

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Checkout takes minutes; capacity math takes milliseconds. The hold bridges
them: a short-lived reservation-before-the-reservation that keeps the window
yours while you pay. And because checkout networks are flaky, every v2
booking POST is idempotent on demand: the same key can be replayed forever
and produce exactly one side effect. Together these kill the two classic
checkout bugs — "my slot vanished at payment" and "I was charged twice into
two reservations".

## 2. Rules

- **R-12a (hold creation).** `POST /v2/holds` names a v2 window (R-6h id or
  equivalent fields) plus everything the type's booking would need
  (`customerId`, tier, and per-type fields — payload/dropoff for
  DRONE_DELIVERY, `rxRef`/flags for RX_DELIVERY, `serviceCode` for
  AUTO_CARE, and — per PRD 17 R-17a/R-17d — optional `itemCount` for
  ON_DEMAND, validated at create and frozen on the hold). The request is validated under the **full** R-7a chain exactly
  like a booking; on success it consumes slot capacity and pool unit-hours
  (R-7c) immediately and answers 201 with `holdId` (`hold-<uuid>`), status
  `ACTIVE`, `expiresAt = createdAt + 600 s`, and the frozen fee quote
  (PRD 14 R-14d). The TTL is exactly **600 seconds** (10 minutes), measured
  on the injected request clock. Holds work for all six service types; on
  DELIVERY/PICKUP they consume the same v1 slot ledger (R-7i) — additively,
  never changing v1 semantics.
- **R-12b (confirm).** `POST /v2/holds/{id}/confirm` succeeds while
  `now ≤ expiresAt` (**inclusive**, the house boundary rule R-2b) → 201 with
  the reservation (PRD 4 lifecycle applies from here). Capacity transfers
  hold→reservation with no observable gap or double-count. The confirm step
  re-runs **no** availability gates: a cutoff that passed *during* the hold
  does not block confirm — the hold is the promise (explicit override of
  R-2a for this step only). The fee is the one frozen at hold creation.
- **R-12c (expiry & release).** After `expiresAt` the hold is `EXPIRED`:
  confirm → 410 `HOLD_EXPIRED`; its slot capacity and pool unit-hours
  release **exactly once**, and the release must be externally complete — an
  availability or pool read at any instant `> expiresAt` already reflects
  it (lazy internal reclamation is fine; observable lag is not). Unknown
  hold id → 404 `HOLD_NOT_FOUND`. `DELETE /v2/holds/{id}` → 204, releases
  exactly once, idempotent, and is valid on ACTIVE or EXPIRED holds alike
  (mirroring R-4f).
- **R-12d (holds are visible capacity).** Unexpired holds count in
  `booked(w)` and `U(w)` everywhere: availability `remaining`, surge
  utilization (R-10e), snapshots (reported separately as `activeHolds`,
  PRD 15 R-15a), and the RX_LIMIT allowance (R-9d).
- **R-12e (Idempotency-Key).** The optional `Idempotency-Key` header applies
  to `POST /v2/reservations`, `POST /v2/holds`,
  `POST /v2/holds/{id}/confirm`, and `POST /v2/waitlist`. Format
  `[A-Za-z0-9_-]{1,64}`; anything else → 400 `VALIDATION_ERROR`. Scope is
  **(route, key)**. The first completed outcome — any 2xx **or** 4xx-family
  envelope — is stored for **86,400 seconds** (24 h) and replayed
  **verbatim** (same status, same body, same generated ids) on every repeat
  with the byte-identical request body, with **zero** new side effects. A
  repeat with a *different* request body → 409 `IDEMPOTENCY_CONFLICT`.
  Stored outcomes win even when the world changes: a stored 409 `SLOT_FULL`
  replays as 409 `SLOT_FULL` after the window frees — retrying a business
  rejection requires a fresh key. After 86,400 s the key is forgotten and
  reusable. Without the header, POSTs behave as today (no replay
  protection).
- **R-12f (direct booking unchanged).** `POST /v2/reservations` without a
  prior hold remains first-class: full chain, immediate consumption, fee
  frozen at booking instant. Holds are optional UX, not a required step.

## 3. User stories

- **US-12.1** As a shopper, the window I picked is still mine after 8
  minutes of card fumbling — and released for others 10 minutes after I
  wander off.
- **US-12.2** As a checkout service, I retry a timed-out booking POST with
  the same key and get the same reservation back — never a sibling.
- **US-12.3** As an ops analyst, held-but-unconfirmed demand is visible in
  every capacity read, so "why is 14:00 sold out" has one answer.

## 4. Acceptance criteria

**AC-12.1 (TTL boundary, inclusive).** Confirm at exactly `expiresAt`
(pinned clock) → 201; one second later → 410 `HOLD_EXPIRED`. *(HLD-002, HLD-003)*

**AC-12.2 (hold consumes real capacity).** Creating a hold decrements the
window's `remaining` by 1 and raises pool `U` per R-7c; a competing booking
for the last unit → the normal 409; confirm produces no further decrement. *(HLD-001, HLD-005, HLD-017; registry FS2-HOLD-002)*

**AC-12.3 (expiry releases exactly once).** After `expiresAt`, `remaining`
and `/pools` read as if the hold never was; deleting the expired hold, or
re-reading, frees nothing further. *(HLD-004, HLD-006, HLD-007, HLD-018)*

**AC-12.4 (confirm outlives the cutoff).** A hold created 5 minutes before
a window's cutoff confirms successfully 5 minutes after it; a *fresh*
booking at that instant → 422 `CUTOFF_PASSED`. *(HLD-016)*

**AC-12.5 (hold creation obeys the chain).** Hold attempts on a blackout
date, a closed store, an exhausted pool, or past cutoff fail with exactly
the codes a booking would get, in R-7a order. *(HLD-013, HLD-014, HLD-015)*

**AC-12.6 (replay).** Two identical `POST /v2/reservations` with one key →
identical responses, one reservation, capacity consumed once; same for hold
creation and confirm. *(IDM-001, IDM-005, IDM-007, IDM-008, IDM-009, IDM-010)*

**AC-12.7 (conflict).** Same key, different body → 409
`IDEMPOTENCY_CONFLICT`, no side effects. *(IDM-002)*

**AC-12.8 (stored outcome wins).** A keyed booking rejected 409 `SLOT_FULL`
replays 409 `SLOT_FULL` after a cancellation frees the window; a fresh key
succeeds. *(IDM-006, IDM-011)*

**AC-12.9 (lifecycle guards).** Confirm/delete of an unknown hold → 404
`HOLD_NOT_FOUND`; malformed key header → 400 `VALIDATION_ERROR`; confirm of
an already-confirmed hold replays idempotently only via its Idempotency-Key
(without one, a second confirm → 409 `HOLD_ALREADY_CONFIRMED`). *(HLD-008, HLD-009, HLD-010, HLD-011, HLD-012, IDM-003, IDM-004)*

## 5. Edge cases considered

- Hold expiry with a waitlisted window: the freed unit routes to the
  waitlist head, not the open market (PRD 13 R-13c).
- A controlled-RX hold consumes the customer's RX_LIMIT allowance for its
  lifetime (R-9d).
- Clock pinned *backwards* between create and confirm: `expiresAt` is an
  instant, so an earlier `now` still satisfies `now ≤ expiresAt` —
  deterministic, if odd; QA pins forward.
- Idempotency storage is per-route: the same key string on `/v2/holds` and
  `/v2/reservations` are unrelated entries.
- 5xx outcomes are never stored — a retry after a genuine server fault
  re-executes.

## 6. Out of scope

Payment capture, hold extension/renewal (one TTL, no extensions), holds on
v1 endpoints (v1 surface is frozen), cross-customer hold transfer.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-20 | Draft | M. Okafor |
| 0.2 | 2026-06-29 | Confirm-outlives-cutoff decided (R-12b); TTL fixed at 600 s | M. Okafor |
| 0.3 | 2026-07-05 | Stored-outcome-wins replay semantics pinned (R-12e) | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
| 1.1 | 2026-07-11 | R-12a per-type field list extended by PRD 17 (ON_DEMAND itemCount); R-12b confirm-re-runs-no-gates unchanged and now explicitly covers the PRD 17 personal deadline (R-17d) | M. Okafor |
