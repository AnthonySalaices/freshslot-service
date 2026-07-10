# PRD 4 — Rescheduling & Cancellation

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Plans change. Customers must be able to move or drop a booking without risk:
the cardinal rule is that **trying to change a booking can never cost you the
booking**. A failed reschedule leaves everything exactly as it was; a
cancellation is final, safe to repeat, and frees the window for someone else.

## 2. Rules

- **R-4a.** A reschedule validates its target slot under **all** booking rules
  — existence → blackout → horizon → cutoff → capacity, in that precedence
  order — using the **reservation's** customer tier (not the caller's claim).
  "Existence" here means the target id parses to a well-formed slot within the
  service day (malformed ids answer 404 `SLOT_NOT_FOUND`); a structurally valid
  slot on a blackout date proceeds to the blackout rule's 422.
- **R-4b (preserve-on-failure).** If the target fails any rule, the reservation
  keeps its original slot, stays CONFIRMED, and **no capacity moves on either
  slot**. Reschedule is all-or-nothing.
- **R-4c.** On success the reservation keeps its id, moves atomically (old slot
  released, new slot consumed), records the previous slot in
  `rescheduledFrom`, and repeated moves always name the immediately previous
  slot there.
- **R-4d.** Rescheduling to the very same slot is an idempotent no-op (200, no
  state change, `rescheduledFrom` untouched). The no-op is detected **before**
  R-4a's target validation: keeping the slot you already hold is not a new
  booking, so it succeeds even if that slot could no longer be freshly booked
  (cutoff since passed, or at capacity — which a held flash slot always is).
- **R-4e.** Cancelled reservations cannot be rescheduled: HTTP 409,
  `RESERVATION_CANCELLED`. Unknown reservations: HTTP 404,
  `RESERVATION_NOT_FOUND`.
- **R-4f.** Cancellation (DELETE) returns 204, marks the reservation CANCELLED
  (it remains readable), releases capacity exactly once, and is idempotent —
  repeating it returns 204 again with no further effect.

## 3. User stories

- **US-4.1** As a shopper, when my Thursday frees up I move my Saturday
  delivery in one tap — and if the new window is taken, I still have Saturday.
- **US-4.2** As a shopper double-tapping "cancel" on a flaky connection, I
  cannot corrupt anything or free the window twice.
- **US-4.3** As a support agent, I can read a cancelled or moved reservation's
  history (`status`, `rescheduledFrom`) to explain what happened.

## 4. Acceptance criteria

**AC-4.1 (happy-path move).** A valid reschedule returns 200 with the same
reservation id, the new slot, `rescheduledFrom` = the old slot, and capacity
moved: old slot fully released, new slot holding the booking. *(RSC-001)*

**AC-4.2 (target full).** Rescheduling onto a full slot fails 409 `SLOT_FULL`
and preserves the original per R-4b. *(RSC-002)*

**AC-4.3 (target past cutoff).** Rescheduling onto a slot past its cutoff
(PRD 2 rules apply unchanged) fails 422 `CUTOFF_PASSED`, original preserved.
*(RSC-003)*

**AC-4.4 (target on a blackout).** Rescheduling onto a holiday blackout date
fails 422 `BLACKOUT_DATE` — blackout outranks the horizon check in R-4a's
precedence — original preserved. *(RSC-004)*

**AC-4.5 (tier horizon governs the move).** A STANDARD reservation cannot move
beyond its 3-day horizon (422 `HORIZON_EXCEEDED`); a PREMIUM reservation may
move into days 4–7. *(RSC-005, RSC-006)*

**AC-4.6 (garbage targets).** A malformed target slot id fails cleanly 404
`SLOT_NOT_FOUND`, original preserved. *(RSC-007)*

**AC-4.7 (same-slot no-op).** Reschedule to the current slot: 200, unchanged,
per R-4d. *(RSC-008)*

**AC-4.8 (lifecycle guards).** Reschedule of a cancelled reservation → 409
`RESERVATION_CANCELLED`; of an unknown id → 404 `RESERVATION_NOT_FOUND`;
repeated moves chain `rescheduledFrom` per R-4c (registry FS-RESCH-002).

**AC-4.9 (no-orphan invariant).** Across *every* failure mode — full, past
cutoff, blacked out, beyond horizon, malformed — the customer keeps their
original slot and no capacity leaks (jqwik invariant `RescheduleInvariantIT`;
registry FS-RESCH-003).

**AC-4.10 (cancellation contract).** Cancel returns 204, the reservation reads
back CANCELLED, capacity releases exactly once across repeats (registry
FS-CAP-002, FS-SMOKE-001).

**AC-4.11 (cancelling the unknown).** Cancelling a reservation id that does
not exist returns 404 `RESERVATION_NOT_FOUND` in the standard error envelope —
a DELETE must never report success for a resource that was never created.

## 5. Edge cases considered

- Reschedule races a concurrent booking for the target's last unit: normal
  capacity arbitration (PRD 3) decides; the loser's reservation is preserved.
- Cross-service-type moves (DELIVERY→PICKUP) are ordinary reschedules.
- A reschedule that fails must not leave even transient capacity movement
  observable (AC-4.9 checks both slots' ledgers after the fact).

## 6. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2025-11-07 | Draft | M. Okafor |
| 0.4 | 2025-11-24 | Preserve-on-failure elevated to cardinal rule (R-4b) | M. Okafor |
| 1.0 | 2025-12-01 | Approved | M. Okafor |
| 1.1 | 2026-07-10 | R-4a existence semantics + R-4d no-op ordering clarified (consistency review) | M. Okafor |
