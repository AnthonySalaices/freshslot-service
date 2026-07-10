# PRD 2 — Cutoff Windows & Timezone Handling

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Pickers and drivers need lead time. The cutoff window is the contract between
the storefront ("book me for 14:00") and the warehouse ("then stop taking
orders at 12:00"). It must be enforced exactly — one accepted late order breaks
a route; one wrongly rejected on-time order is a lost basket — and it must be
correct in the customer's local time, everywhere we operate, every day of the
year including DST transitions.

## 2. Rules

- **R-2a.** An order (new reservation *or* reschedule target) must be placed at
  least **2 hours** before slot start for DELIVERY and **1 hour** before for
  PICKUP.
- **R-2b.** The boundary is **inclusive**: placing an order at exactly
  `start − cutoff` succeeds; any instant after it is rejected.
- **R-2c.** "Before slot start" is evaluated in the **slot's own timezone**,
  derived from the ZIP prefix: `0–3` → America/New_York, `4–7` →
  America/Chicago, `8` → America/Denver (except `85…` → America/Phoenix, no
  DST), `9` → America/Los_Angeles.
- **R-2d.** A rejected order returns HTTP 422, code `CUTOFF_PASSED`.
- **R-2e.** Within a customer's booking horizon, the cutoff window is the only
  time-based restriction on which dates and windows may be ordered; a customer
  whose tier horizon (PRD 5) covers a date may order any window of that date
  that is still ahead of its cutoff.

## 3. User stories

- **US-2.1** As a warehouse lead, I need zero orders to arrive inside my
  picking window, in any region, so routes can be sealed on time.
- **US-2.2** As a shopper at 09:00, I want to book today's 11:00 delivery (2h
  lead exactly) and be told clearly if I'm even a minute late for it.

## 4. Acceptance criteria

**AC-2.1 (delivery cutoff, inclusive boundary).** DELIVERY at exactly 2h lead
is accepted; 1 minute past is rejected `CUTOFF_PASSED`; comfortably before is
accepted. *(CUT-001, CUT-002, CUT-003)*

**AC-2.2 (pickup cutoff, inclusive boundary).** PICKUP at exactly 1h lead is
accepted; 1 minute past is rejected; 1 minute before the boundary is accepted.
*(CUT-004, CUT-005, CUT-006)*

**AC-2.3 (started slots).** A slot whose start time has arrived or passed can
never be booked. *(CUT-007)*

**AC-2.4 (per-zone evaluation).** The same UTC instant yields different
verdicts in different ZIP zones, matching each zone's local clock. *(CUT-008,
CUT-009)*

**AC-2.5 (DST correctness).** On US DST-transition days the verdict tracks the
zone's actual offset: spring-forward shifts the local clock an hour later while
no-DST Phoenix does not, and pre-transition arithmetic must not leak an extra
hour. *(CUT-010, CUT-011, CUT-012, CUT-013)*

**AC-2.6 (tier-independence).** Customer tier never relaxes or tightens a
cutoff; PREMIUM is rejected identically to STANDARD. *(CUT-014)*

**AC-2.7 (listings agree).** Availability search never offers a slot the
cutoff rule would reject at that same instant (listing-side assertion of R-2a
lives in PRD 1, AC-1.2).

**AC-2.8 (invariant, any input).** For *any* region, service type, and lead
time, a booking succeeds if and only if it is placed at or before
`start − cutoff` in the slot's own zone (jqwik invariant `CutoffInvariantIT`;
registry FS-CUTOFF-002).

## 5. Edge cases considered

- The 2026-03-08 US spring-forward: 13:00 UTC is 09:00 in New York (EDT) but
  still 06:00 in Phoenix; both must be exact (AC-2.5).
- ZIP prefix mapping is a business simplification; split-zone ZIPs resolve to
  the mapped zone by fiat.
- Reschedule targets get the identical treatment (executed rows live with
  PRD 4's reschedule matrix).

## 6. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2025-11-05 | Draft | M. Okafor |
| 0.3 | 2025-11-20 | Inclusive boundary decided (R-2b) after CS escalations | M. Okafor |
| 1.0 | 2025-12-01 | Approved | M. Okafor |
| 1.1 | 2026-01-12 | Added R-2e clarifying horizon/cutoff interplay | M. Okafor |
