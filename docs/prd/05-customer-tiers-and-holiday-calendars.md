# PRD 5 — Customer Tiers & Holiday Calendars

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Two levers shape *which days* a customer can book. The membership program sells
**planning distance**: PREMIUM members lock in windows further ahead. The
**holiday calendar** protects operations: on days the network does not run, no
window exists for anyone. Both must be exact — the horizon is a paid
entitlement, and one accepted holiday order strands a driver on a day with no
routes.

## 2. Rules

- **R-5a.** STANDARD customers may book at most **3 days ahead**; PREMIUM at
  most **7 days ahead** — both **inclusive** of the boundary day.
- **R-5b.** "Days ahead" is measured from *today in the slot's local timezone*
  (PRD 2's ZIP mapping), not from UTC and not from the server's clock.
- **R-5c.** A booking beyond the tier's horizon is rejected HTTP 422,
  `HORIZON_EXCEEDED`. Tier affects **only** the horizon — never cutoffs (PRD 2)
  or capacity (PRD 3).
- **R-5d.** On a blackout date no slots exist: listings return an empty day
  flagged `blackout: true`; reservation attempts are rejected 422
  `BLACKOUT_DATE`; capacity lookups answer 404 `SLOT_NOT_FOUND`. The blackout
  applies to all customers on all service types; blackout dates are never
  bookable regardless of the customer's tier or how the date falls within a
  booking horizon.
- **R-5e.** The 2026–27 blackout calendar: 2026-11-26 (Thanksgiving),
  2026-12-25 (Christmas), 2027-01-01 (New Year's Day), 2027-07-04
  (Independence Day).
- **R-5f.** A reservation request must carry a recognized tier; membership is
  asserted per request (upstream identity owns truthfulness).

## 3. User stories

- **US-5.1** As a PREMIUM member, I plan my week: I book next Saturday six days
  out while my STANDARD neighbor cannot yet.
- **US-5.2** As an ops director, I declare Thanksgiving dark and *nothing* —
  no listing, no booking, no reschedule into it — can land on it.
- **US-5.3** As a shopper the night before a holiday, adjacent days behave
  completely normally.

## 4. Acceptance criteria

**AC-5.1 (STANDARD horizon, inclusive).** STANDARD books exactly 3 days ahead
successfully; 4 days ahead is `HORIZON_EXCEEDED`. *(HRZ-001, HRZ-002)*

**AC-5.2 (PREMIUM horizon, inclusive).** PREMIUM books 4 and exactly 7 days
ahead successfully; 8 days ahead is rejected. *(HRZ-003, HRZ-004, HRZ-005)*

**AC-5.3 (same-day).** Today is always inside every tier's horizon. *(HRZ-006)*

**AC-5.4 (local-day measurement).** The day count uses the slot zone's local
date: when UTC has rolled over but the slot's zone hasn't (or vice versa), the
local reckoning governs — a UTC-naive count must neither grant nor steal a day.
*(HRZ-007, HRZ-008, HRZ-009)*

**AC-5.5 (horizon in every zone).** The inclusive boundary holds identically in
every ZIP zone. *(HRZ-010)*

**AC-5.6 (blackout listings).** Blackout-date listings: 200, `blackout: true`,
zero slots, for either service type. *(BLK-001, BLK-003)*

**AC-5.7 (blackout bookings).** Reservations on any calendar blackout date are
rejected 422 `BLACKOUT_DATE`, regardless of tier or service type. *(BLK-002,
BLK-004, BLK-005, BLK-008)*

**AC-5.8 (blackout capacity).** Capacity lookups for blackout-date slots answer
404 `SLOT_NOT_FOUND` — the slot does not exist. *(BLK-009)*

**AC-5.9 (adjacent days unaffected).** The day before and the day after a
blackout offer the full normal day. *(BLK-006, BLK-007)*

**AC-5.10 (tier validation).** A reservation whose `customerTier` is missing
or not a recognized tier (STANDARD, PREMIUM) is rejected HTTP 400
`VALIDATION_ERROR` before any booking rule is evaluated.

## 5. Edge cases considered

- Blackout + horizon overlap (a blackout date inside a PREMIUM horizon): the
  blackout wins by rule precedence (R-5d; reschedule-side row RSC-004 traced
  in PRD 4).
- Horizon boundaries around midnight in the slot's zone (AC-5.4) — the classic
  UTC-naive regression.
- Tier is per-reservation and travels with it: reschedules use the stored tier
  (PRD 4, AC-4.5).

## 6. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2025-11-10 | Draft | M. Okafor |
| 0.2 | 2025-11-25 | Blackout surfaces unified (R-5d) | M. Okafor |
| 1.0 | 2025-12-01 | Approved | M. Okafor |
| 1.1 | 2026-01-15 | 2027-07-04 added to calendar (R-5e) | M. Okafor |
