# PRD 17 — Order Pick Time & Dispatch Deadlines (ON_DEMAND)

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

PRD 10 promised delivery before window end and let anyone order until 30
minutes before it. That arithmetic quietly assumed every basket picks
itself. It doesn't: picking runs at roughly one minute per item, and a
90-item basket ordered at 19:30 cannot be picked, staged, and delivered by
20:00 no matter how heroic the courier. This PRD makes basket size a
first-class input to the dispatch deadline: an order must leave enough
runway before window end for *both* clocks — the existing 30-minute
dispatch buffer and the pick line at 1 minute per item — and whichever
clock is longer is the one that binds. Small baskets change nothing:
requests without `itemCount` (or with 30 items or fewer) reduce **exactly**
to PRD 10 R-10c's end − 30, so every shipped boundary stays where the
suite pinned it. As always, every new line is inclusive, integer-exact,
and walkable on the injected clock.

## 2. Rules

- **R-17a (declared basket size).** v2 ON_DEMAND booking-shaped requests —
  `POST /v2/reservations`, `POST /v2/holds`, and `POST /v2/waitlist`
  (TECH-SPEC §2.6–2.8) — accept a new optional field `itemCount`: a JSON
  integer, **default 1** when absent. Malformed values (non-integer,
  fractional, string, zero, negative) → 400 `VALIDATION_ERROR` at the
  R-7a existence/validation stage. `itemCount` on any other service type
  (the v1 pair or the other three v2 types) is an alien field → 400
  `VALIDATION_ERROR`, exactly the R-10h discipline. Accepted values are
  echoed on the hold and reservation views (absent for other types, per
  the §2.6 echo convention).
- **R-17b (pick-time deadline — the formula).** Pick rate is **exactly 1
  minute per item**. An ON_DEMAND order's *personal dispatch deadline* is

  `deadline = window end − max(30, itemCount) minutes`, **inclusive**
  (R-2b boundary discipline): at the deadline instant the order is
  accepted; any instant after → 422 `CUTOFF_PASSED` (the existing code —
  lateness is lateness, and the R-7a cutoff stage owns it). For
  `itemCount ≤ 30` the pick line fits inside the existing dispatch buffer
  and the deadline is R-10c's end − 30, unchanged to the second. The
  formula is total: the cutoff stage evaluates it for *any* supplied
  positive integer, including one destined to fail R-17c — precedence,
  not plausibility, picks the error code. Worked boundaries (18:00–20:00
  window): 45 items → last order **19:15** (19:15 books; 19:16 → 422
  `CUTOFF_PASSED`); 90 items → last order **18:30**; 30 items → 19:30,
  identical to a bare request; 31 items → 19:29, the first shifted minute.
- **R-17c (basket ceiling).** A basket must fit the window at all: pick
  time plus the 30-minute dispatch leg cannot exceed the window's 120
  minutes, so `maxItems = window minutes − 30 = 90` for every ON_DEMAND
  window. `itemCount > 90` → **422 `ORDER_TOO_LARGE`** (new code, appended
  to the `ErrorCode` enum per TECH-SPEC §2.2's additive rule), evaluated
  at the R-7a **per-type envelope stage** (stage 8, beside
  `PAYLOAD_EXCEEDED`) — so a too-large basket submitted after its computed
  deadline gets 422 `CUTOFF_PASSED` (stage 6 fires first), exactly the
  drone overweight-past-cutoff discipline. The largest basket that fits is
  **90 items, orderable until end − 90 = window start + 30, inclusive**
  (18:30 for the 18:00–20:00 window); 91 items is rejected at any instant,
  even 00:01.
- **R-17d (holds and waitlists carry the basket).** `itemCount` is
  captured at hold create and validated **then**, under the full R-7a
  chain including R-17b and R-17c, and frozen on the hold like the fee
  (R-12a discipline). Per R-12b, confirm re-runs **no** availability
  gates: a hold confirmed after its personal deadline — but within its
  TTL — still succeeds; the hold is the promise. A *fresh* booking with
  the same basket at that instant → 422 `CUTOFF_PASSED`. Waitlist joins
  validate and store `itemCount` the same way; the promotion hold (PRD 13
  R-13c) inherits it. Idempotent replays are untouched: a repeat with a
  different `itemCount` is a different body → 409 `IDEMPOTENCY_CONFLICT`
  (already R-12e; restated, not extended).
- **R-17e (listings stay basket-agnostic).** Availability responses do
  not change: the quoted `cutoffAt` remains the end − 30 default, windows
  drop from listings at end − 30 exactly as today, there is no
  `itemCount` query parameter on availability (considered and rejected —
  it would fragment the PRD 16 cache key for a number only the booking
  needs), and `GET /v2/capacity/{windowId}` is untouched. The *effective
  personal deadline* shifts with basket size and is visible only as the
  booking-time verdict. QA must therefore keep pinning listing rows to
  end − 30 — a large-basket shopper seeing a listed window they can no
  longer book is correct behavior, not a freshness bug.
- **R-17f (reschedule).** The stored `itemCount` travels with the
  reservation like every stored type field (R-8h discipline): a
  same-type move re-validates the target window under the full chain with
  the stored basket, so the target's personal deadline is its own
  end − max(30, itemCount). A failed move preserves the original
  reservation and its frozen fee (R-4b, R-10g unchanged).
- **R-17g (no pool impact).** Basket size does not change courier
  commitment: every order commits exactly 1 courier for the R-10d span (2
  window hours + the return leg) whether it carries 1 item or 90.
  Surge inputs (R-10e) are therefore unchanged. Modeling pick labor as
  its own resource pool was considered and **deferred** — this PRD is
  pure deadline math (see §6).

## 3. User stories

- **US-17.1** As a shopper with 45 items in my cart at 19:20, I'm told
  the 18:00–20:00 window closed for *my basket* at 19:15 — not at 19:30 —
  because someone has to actually pick those bags.
- **US-17.2** As a store associate, I am never handed an order whose pick
  time cannot physically fit before the courier must leave; a 91-item
  on-demand basket is refused at add-to-window, not discovered at 19:40.
- **US-17.3** As a shopper with a pint of ice cream and a lime, nothing
  about my on-demand experience changes: same windows, same 19:30 last
  call, same price.

## 4. Acceptance criteria

**AC-17.1 (default reduces to R-10c).** A booking with no `itemCount`, and
bookings with `itemCount` 1 and 30, are accepted at exactly end − 30 and
rejected 422 `CUTOFF_PASSED` one minute later — byte-identical behavior to
PRD 10, whose existing end−30 boundary rows stay green unmodified. *(PKT-001)*

**AC-17.2 (shifted deadline, exact).** On the 18:00–20:00 window,
`itemCount = 45` books at exactly 19:15 and → 422 `CUTOFF_PASSED` at
19:16; `itemCount = 90` books at exactly 18:30 and fails at 18:31. *(PKT-005, PKT-006, PKT-007, PKT-014)*

**AC-17.3 (the floor boundary).** On the same window at 19:30,
`itemCount = 30` → 201 and `itemCount = 31` → 422 `CUTOFF_PASSED`; at
19:29 both book. *(PKT-002, PKT-003, PKT-004)*

**AC-17.4 (ceiling and precedence).** `itemCount = 91` → 422
`ORDER_TOO_LARGE` at 06:00 (early is irrelevant); the same request at
19:45 → 422 `CUTOFF_PASSED` (cutoff stage precedes the envelope stage,
R-7a order); `itemCount = 90` at 06:00 → 201. *(PKT-008, PKT-009)*

**AC-17.5 (validation and alien field).** `itemCount` of 0, −3, 2.5, or
`"12"` → 400 `VALIDATION_ERROR`; `itemCount` on a DRONE_DELIVERY,
RX_DELIVERY, AUTO_CARE, DELIVERY, or PICKUP request → 400
`VALIDATION_ERROR` (R-10h pattern); any `itemCount` on a v1 endpoint →
400 `VALIDATION_ERROR` (frozen surface). *(PKT-010, PKT-011, PKT-012, PKT-013; registry FS2-PICKTIME-002)*

**AC-17.6 (listings basket-agnostic).** An ON_DEMAND listing at 18:45
still shows the 18:00–20:00 window with `cutoffAt` = 19:30, regardless of
any large baskets booked into it; no availability field varies with
`itemCount`. *(PKT-015)*

**AC-17.7 (hold outlives the personal deadline).** A 60-item hold on
18:00–20:00 created at 18:56 (deadline 19:00) confirms successfully at
19:04 (`now ≤ expiresAt`); a fresh 60-item booking at 19:04 → 422
`CUTOFF_PASSED`. Both R-12b and R-17b hold simultaneously. *(registry FS2-PICKTIME-002)*

**AC-17.8 (reschedule carries the basket).** A 45-item reservation on
14:00–16:00 rescheduled at 17:20 to 18:00–20:00 succeeds (17:20 ≤ 19:15);
the same move attempted at 19:16 fails 422 `CUTOFF_PASSED` and the
original reservation and fee are preserved (R-4b). *(registry FS2-PICKTIME-002)*

*(Suite case ids to be assigned by QA at decision-table time; rows must
trace 1:1 to the ACs above per the gap-analysis gate.)*

## 5. Edge cases considered

- The two deadlines coexist on one window: at 19:20 the 18:00–20:00
  window is sellable to a 10-item basket and closed to a 45-item basket —
  both verdicts from the same listing row.
- end − 90 = start + 30 is the earliest any personal deadline can sit, so
  no basket's deadline ever precedes window start and the
  orderable-from-00:00 rule (R-10c) never conflicts with the formula.
- A 90-item order and a 1-item order each commit exactly 1 courier
  (R-17g), so two identical-surge windows can hide wildly different pick
  loads — deliberate for now; the deferred labor pool is the fix if it
  ever matters.
- Replaying a keyed booking with a corrected `itemCount` is a different
  body: 409 `IDEMPOTENCY_CONFLICT`, fresh key required (R-12e unchanged).
- The formula is evaluated even for over-ceiling baskets at the cutoff
  stage (R-17b), keeping the R-7a total order deterministic — QA can pin
  the 91-items-at-19:45 row to `CUTOFF_PASSED` with confidence.
- Clock pinned to exactly the deadline second: inclusive means inclusive
  (R-2b); 19:15:00 books a 45-item basket, 19:15:01 does not — same
  second-granularity discipline as every other v2 boundary.

## 6. Out of scope

Pick-labor as a resource pool (considered and deferred — deadlines only,
no pool or surge coupling, per R-17g); per-item or weight-based fees;
store-specific or configurable pick rates (1 min/item is universal);
editing `itemCount` after hold or booking commitment; partial fulfillment
or basket splitting; an `itemCount` availability parameter (rejected,
R-17e); any change to the v1 surface (frozen).

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-07-11 | Draft — owner directive: 1 min/item pick time must bound the last order instant | M. Okafor |
| 0.2 | 2026-07-11 | Formula fixed at end − max(30, itemCount) inclusive; ceiling 90 with new 422 ORDER_TOO_LARGE at the envelope stage; listings stay basket-agnostic | M. Okafor |
| 1.0 | 2026-07-11 | Approved | M. Okafor |
