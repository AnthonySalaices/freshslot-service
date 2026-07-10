# PRD 3 — Capacity Management & Overbooking Protection

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

A window's capacity is a physical promise: vans, totes, staging lanes. An
overbook is a missed delivery for a real customer, so capacity must hold under
any load pattern — including simultaneous checkouts racing for the last unit.
Equally, capacity must never leak: a cancelled booking must free exactly the
space it held.

## 2. Rules

- **R-3a.** Default capacity is **3 bookings per slot**.
- **R-3b.** The **08:00 slot each day is a "flash" slot with capacity 1** — an
  early-bird promotion window with intentionally scarce supply.
- **R-3c.** A booking beyond capacity is rejected HTTP 409, code `SLOT_FULL`.
  Rejection is the only permitted outcome — never a 5xx, never a silent
  overbook, regardless of concurrency.
- **R-3d.** Capacity is observable per slot: `capacity`, `reserved`, and
  `remaining`, with `remaining = capacity − reserved` at all times, never
  negative.
- **R-3e.** Cancelling a booking releases its slot capacity **exactly once**
  (cancellation semantics in PRD 4); a full slot that frees up becomes
  bookable and listed again.

## 3. User stories

- **US-3.1** As an ops planner, I set per-slot capacity knowing the system will
  fill to exactly that number and not one more.
- **US-3.2** As a shopper grabbing the last window, either I get it or I get a
  clear "slot full" — never an error page, never a phantom booking.

## 4. Acceptance criteria

**AC-3.1 (fills to exactly capacity).** A standard slot accepts exactly 3
bookings; the 4th (and every later attempt) is `SLOT_FULL`. *(CAP-002,
CAP-003)*

**AC-3.2 (flash slot).** The 08:00 slot accepts exactly 1 booking and rejects
the 2nd. *(CAP-001, CAP-005)*

**AC-3.3 (arithmetic).** Every accepted booking decrements `remaining` by
exactly 1, and the capacity read-back always satisfies R-3d. *(CAP-004)*

**AC-3.4 (concurrency).** Under arbitrary concurrent booking pressure on one
slot, accepted bookings never exceed capacity and every rejection is a clean
`SLOT_FULL` (jqwik invariant `CapacityInvariantIT`; registry FS-CAP-003).

**AC-3.5 (release on cancel, exactly once).** Cancel frees one unit; repeated
cancels of the same reservation free nothing further (executed with PRD 4's
cancellation lifecycle; registry FS-CAP-002).

**AC-3.6 (full slots unlisted).** A slot at zero remaining disappears from
availability search and reappears if capacity frees up (listing-side rule in
PRD 1, AC-1.7; registry FS-CAP-002).

**AC-3.7 (capacity lookups for nonexistent slots).** A capacity query for a
structurally invalid slot id — or a slot on a blackout date, which does not
exist (PRD 5) — returns 404 `SLOT_NOT_FOUND` (blackout row BLK-009 traced in
PRD 5; registry FS-CAP-002).

## 5. Edge cases considered

- Two checkouts racing for the last unit: exactly one wins (AC-3.4).
- Cancel → rebook → cancel loops must not drift the ledger (AC-3.5 + AC-3.3).
- Reschedules move capacity atomically between two slots (owned by PRD 4).

## 6. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2025-11-06 | Draft | M. Okafor |
| 0.2 | 2025-11-21 | Flash-slot promotion added (R-3b) | M. Okafor |
| 1.0 | 2025-12-01 | Approved | M. Okafor |
