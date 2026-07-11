# PRD 13 — Waitlists

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Today a full window is a dead end; the customer refreshes and hopes. The
waitlist turns a cancellation into the next person's booking — fairly (strict
FIFO), promptly (an automatic promotion hold), and without ever leaking a
freed unit onto the open market while someone is queued for it.

## 2. Rules

- **R-13a (scope).** Waitlists exist for the four 2.0 types only —
  DRONE_DELIVERY, RX_DELIVERY, ON_DEMAND, AUTO_CARE. DELIVERY and PICKUP are
  excluded **by design**: a v1 cancellation must make the slot publicly
  bookable again immediately (PRD 3 R-3e / AC-3.6 are frozen), which a queue
  would violate. A join naming a v1 type → 400 `VALIDATION_ERROR`.
- **R-13b (join).** `POST /v2/waitlist` names a v2 window (plus the type's
  booking fields per R-12a — a promotion must be able to become a real
  booking; AUTO_CARE entries carry their `serviceCode`). Joining is allowed
  only while the window is **full** — `remaining(w) = 0` per R-7d — else 409
  `WINDOW_NOT_FULL`; and only before the window's ordering cutoff, else 422
  `CUTOFF_PASSED`. The queue is strict FIFO by join instant (request clock).
  Limits: max depth **10** per window (11th → 409 `WAITLIST_FULL`); one
  ACTIVE entry per (`customerId`, window) (409 `ALREADY_WAITLISTED`). The
  201 response carries `waitlistId` (`wl-<uuid>`), 1-based `position`, and
  status `ACTIVE`.
- **R-13c (promotion).** When a waitlisted window's `remaining(w)` (R-7d)
  would rise above 0 before its cutoff — by a cancellation, hold expiry, or
  reschedule-away anywhere in its arithmetic, including a pool unit freed in
  a coupled hour (R-7c turnaround) — the freed capacity goes to the queue
  head, **never** to the open market: the system
  creates a **promotion hold** for the head entry (entry status `PROMOTED`)
  with TTL **900 seconds** (15 minutes — overriding R-12a's 600 s for this
  hold kind only), committing the unit per R-7c so `remaining` stays 0 to
  everyone else. The customer confirms it through the ordinary
  `POST /v2/holds/{id}/confirm` (PRD 12 semantics, including
  confirm-outlives-cutoff R-12b). If the promotion hold expires or is
  deleted, the entry becomes `EXPIRED` and the unit cascades to the next
  ACTIVE entry, creating a fresh 900 s promotion hold; only when the queue
  is empty does capacity return to open sale. Promotion for an AUTO_CARE
  entry fires only when **all** covered hours of its `serviceCode` fit
  (R-11c); until then freed hours remain committed to no one and are open
  per hour.
- **R-13d (expiry at cutoff).** At the window's cutoff instant every
  remaining ACTIVE entry becomes `EXPIRED` (observably: reads at any later
  instant show `EXPIRED`, and no promotion fires after cutoff). A pending
  promotion hold survives to its own `expiresAt` per R-12b.
- **R-13e (leave & read).** `DELETE /v2/waitlist/{id}` → 204, idempotent;
  the queue compacts preserving FIFO order (positions renumber).
  `GET /v2/waitlist/{id}` returns entry, status, current position (position
  is absent once no longer ACTIVE). Unknown id → 404 `WAITLIST_NOT_FOUND`.
- **R-13f (fees).** The promotion hold freezes the fee at promotion-hold
  creation (PRD 14 R-14d) — surge (R-10e) is whatever it is at that
  instant, not at join time.
- **R-13g (observability).** Waitlist depth per window appears in capacity
  snapshots (PRD 15 R-15a). Availability for a full, waitlisted window stays
  omitted from listings (it is still full — the queue is why).

## 3. User stories

- **US-13.1** As a shopper who missed the last bay, I join the line and get
  15 minutes to claim it when someone cancels — before anyone else even
  sees it.
- **US-13.2** As the third person in line, two no-shows ahead of me still
  resolve to my turn automatically, in order.
- **US-13.3** As an ops analyst, queue depth per window tells me where to
  add pool units next week.

## 4. Acceptance criteria

**AC-13.1 (join requires fullness).** Joining a window with
`remaining > 0` → 409 `WINDOW_NOT_FULL`; after the window fills, the join
succeeds with `position: 1`. *(WLT-001, WLT-002)*

**AC-13.2 (FIFO order).** Three joiners then one cancellation: joiner 1 gets
the promotion hold; joiners 2 and 3 keep positions 1 and 2 (renumbered);
nothing is publicly bookable meanwhile (`remaining` stays 0). *(WLT-004; registry FS2-WAITLIST-002)*

**AC-13.3 (promotion TTL and cascade).** The promotion hold expires 900 s
after creation (inclusive boundary per AC-12.1); on expiry the next entry is
promoted with a fresh 900 s hold; when the last entry expires unclaimed, the
window lists publicly again. *(WLT-008, WLT-009)*

**AC-13.4 (promotion converts).** Confirming a promotion hold yields a
normal reservation under PRD 12 rules, fee frozen at promotion time; the
entry reads `PROMOTED` → reservation linkage via the hold. *(WLT-007)*

**AC-13.5 (duplicates and depth).** A second join by the same `customerId`
on the same window → 409 `ALREADY_WAITLISTED`; an 11th distinct customer →
409 `WAITLIST_FULL`. *(WLT-003, WLT-005)*

**AC-13.6 (cutoff kills the queue).** Joins at or after the window's cutoff
→ 422 `CUTOFF_PASSED`; at the cutoff instant existing ACTIVE entries read
`EXPIRED` thereafter, and a post-cutoff cancellation promotes no one. *(WLT-010, WLT-011)*

**AC-13.7 (leave).** DELETE → 204, repeatable; a departed head never
receives a promotion; the queue compacts in order. *(WLT-012, WLT-013)*

**AC-13.8 (multi-hour promotion).** For an AUTO_CARE BRAKE_SERVICE entry,
freeing one of two needed hours promotes nobody; freeing the second fires
the promotion with both hours committed atomically. *(WLT-014)*

**AC-13.9 (v1 types excluded).** `serviceType=DELIVERY` (or PICKUP) on a
waitlist join → 400 `VALIDATION_ERROR`; v1 cancel-refill behavior is
bit-identical to today. *(WLT-006)*

## 5. Edge cases considered

- Promotion hold vs RX rules: a controlled-RX promotion still honors
  `RX_LIMIT` at promotion time — if the customer acquired another controlled
  order since joining, the promotion skips to the next entry and the
  skipped entry reads `EXPIRED` with no hold.
- A freed unit races a concurrent direct booking: the promotion commits
  under the same conditional-atomic discipline (R-7g); the direct booking
  loses with the ordinary 409.
- Idempotency-Key applies to joins (R-12e): replayed joins return the same
  entry, one queue seat.
- `expiresAt`-style instants everywhere use the injected clock; QA can walk
  a whole cascade with `X-Test-Clock`.

## 6. Out of scope

Priority tiers on the queue (PREMIUM waits like everyone), multi-window
joins, notification delivery (the promotion hold is the notification
contract), waitlists for v1 types.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-22 | Draft | M. Okafor |
| 0.2 | 2026-06-30 | Freed-capacity-never-goes-public rule pinned (R-13c) | M. Okafor |
| 0.3 | 2026-07-06 | v1 types excluded with rationale (R-13a); multi-hour promotion rule | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
