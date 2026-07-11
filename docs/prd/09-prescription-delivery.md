# PRD 9 — Prescription Delivery (RX_DELIVERY)

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Prescription delivery is the one service where a scheduling bug is a
compliance incident. A pharmacist must be free to verify each order, identity
and signature rules must travel with the reservation, controlled substances
get strictly tighter handling — and the scheduling system must know as little
as possible about the medicine itself. What we never store, we can never
leak.

## 2. Rules

- **R-9a (shape).** RX_DELIVERY windows are the hourly grid at RX-capable
  stores (PRD 6 R-6f: 0101, 0460, 0850, 0940). Per-window cap `C = 3`;
  PHARMACIST pool `P = 2`; each order commits 1 pharmacist for its 1 hour
  (PRD 7 R-7c/R-7d) — so an untouched window's `remaining` is 2, and the
  pool is always the first constraint to bind.
- **R-9b (cutoff override).** The ordering cutoff is **4 hours** before
  window start — pharmacist verification needs more lead than groceries,
  explicitly overriding PRD 2 R-2a's 2-hour DELIVERY figure. Inclusive
  boundary (R-2b) and store-zone evaluation (PRD 6 R-6g) unchanged;
  violation → 422 `CUTOFF_PASSED`.
- **R-9c (verification flags).** Every RX_DELIVERY booking carries
  `customerId` (`[A-Za-z0-9_-]{1,64}`, required) and may carry
  `idVerificationRequired` (boolean, **default true**). `signatureRequired`
  is server-set **true** on every RX reservation and cannot be disabled — a
  request supplying `signatureRequired: false` → 400 `VALIDATION_ERROR`.
  Both flags are echoed on the reservation for the delivery app.
- **R-9d (controlled substances).** A booking with `controlled: true`
  (default false) additionally obeys, in R-7a's rx-compliance position:
  - **Horizon**: at most **2 days ahead**, both tiers — the effective
    horizon is `min(tier horizon, 2)`; PREMIUM buys no extra distance here.
    Violation → 422 `HORIZON_EXCEEDED`.
  - **One active reservation**: at most one CONFIRMED-or-held controlled RX
    reservation per `customerId` across all stores; a second → 409
    `RX_LIMIT`. Cancellation (or hold expiry) frees the allowance
    immediately.
  - **No reschedule, ever**: any reschedule of a controlled reservation →
    422 `RX_RESCHEDULE_FORBIDDEN`, original preserved (R-4b). Cancel + rebook
    is the only path, and it re-runs every rule.
  Non-controlled RX orders use normal tier horizons and may reschedule
  (same-type only, R-7h), target re-validated under the full chain.
- **R-9e (privacy — the never list).** These must **never** appear in any
  API response, capacity snapshot (PRD 15), error message, or availability
  surface: medication or drug name, NDC code, prescription number,
  prescriber identity, diagnosis, and customer date of birth. Booking
  requests carry only an opaque pharmacy reference `rxRef`
  (`[A-Za-z0-9_-]{1,32}`, required), which is echoed verbatim on the
  reservation and nowhere else. Snapshots report RX windows as aggregate
  counts only — no reservation ids, no `customerId`, no `rxRef` (PRD 15
  R-15a defers to this rule).
- **R-9f (everything else is standard).** Blackouts (R-5d), store hours and
  eligibility (PRD 6), fees ($2.99 base, PREMIUM waived — PRD 14), holds and
  idempotency (PRD 12), waitlists (PRD 13) apply unchanged. `controlled`
  and both R-9c flags are frozen at booking and survive reschedules.

## 3. User stories

- **US-9.1** As a pharmacy manager with two pharmacists on shift, the
  system physically cannot sell me a third concurrent verification.
- **US-9.2** As a patient on a controlled medication, I can hold exactly one
  upcoming delivery, and if my plans change I cancel and rebook — no
  quiet date-shuffling.
- **US-9.3** As a privacy officer, I can read every response and snapshot
  the system can produce and learn nothing about what is being delivered.

## 4. Acceptance criteria

**AC-9.1 (pharmacist gate).** With seeds, a window accepts exactly 2 orders;
the 3rd → 409 `POOL_EXHAUSTED` with `limitingFactor = POOL`; a cancellation
reopens exactly one. *(RXR-006)*

**AC-9.2 (4-hour cutoff, inclusive).** Booking at exactly `start − 4h` in
the store's zone succeeds; one minute later → 422 `CUTOFF_PASSED`; listings
agree. *(RXR-018, RXR-019)*

**AC-9.3 (controlled horizon).** `controlled: true` books 2 days ahead for
either tier and → 422 `HORIZON_EXCEEDED` at 3 days ahead — including for
PREMIUM, whose 7-day horizon still governs its *non-controlled* RX orders. *(RXR-007, RXR-008, RXR-009, RXR-010, RXR-011, RXR-012)*

**AC-9.4 (one active controlled order).** A second `controlled: true`
booking for the same `customerId` — any store, any date — → 409 `RX_LIMIT`;
after cancelling the first, the second attempt succeeds; non-controlled
orders never trip the limit. *(RXR-013, RXR-014, RXR-015)*

**AC-9.5 (controlled never reschedules).** Any reschedule of a controlled
reservation, even to the same day one hour later, → 422
`RX_RESCHEDULE_FORBIDDEN`, reservation and capacity untouched. *(RXR-016)*

**AC-9.6 (non-controlled reschedules normally).** A non-controlled RX
reservation moves under the standard chain (same type only), preserving the
original on any failure. *(RXR-017)*

**AC-9.7 (flags).** A reservation echoes `signatureRequired: true` always
and `idVerificationRequired` as requested (true when omitted); attempting
`signatureRequired: false` → 400 `VALIDATION_ERROR`. *(RXR-001, RXR-002, RXR-003)*

**AC-9.8 (privacy).** RX reservation and availability responses contain
`rxRef` and the R-9c flags but no field from the R-9e never-list; snapshots
covering RX windows contain counts only. Missing `rxRef` or `customerId` →
400 `VALIDATION_ERROR`. *(RXR-004, RXR-005)*

**AC-9.9 (v1 firewall).** `serviceType=RX_DELIVERY` on any v1 endpoint →
400 `VALIDATION_ERROR`, unchanged from today. *(STO-022)*

## 5. Edge cases considered

- `RX_LIMIT` counts unexpired holds (PRD 12): a held controlled order blocks
  a second booking until the hold expires or is cancelled.
- Controlled + blackout target date: blackout precedes rx-compliance in
  R-7a, so the answer is `BLACKOUT_DATE`.
- A controlled reservation created via hold-confirm keeps its
  hold-creation-time flags; confirm never re-asks compliance questions it
  already answered at hold time (PRD 12 R-12b), except `RX_LIMIT`, which was
  consumed by the hold itself.
- `rxRef` is opaque by contract: the scheduling system never parses it.

## 6. Out of scope

Pharmacy inventory, e-prescription intake, DEA schedule tiers beyond the
single `controlled` boolean, cold-chain handling.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-18 | Draft | M. Okafor |
| 0.2 | 2026-06-26 | Controlled-substance trio pinned (R-9d); privacy never-list (R-9e) | M. Okafor |
| 0.3 | 2026-07-06 | Cutoff raised 2h→4h after pharmacy-ops review | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
