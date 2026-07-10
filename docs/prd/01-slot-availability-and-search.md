# PRD 1 — Slot Availability & Search

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Shoppers deciding *when* to get groceries need one trustworthy answer to "what
windows can I still book for this address on this day?" Availability search is
the storefront of the scheduling system: everything it offers must actually be
bookable at the moment it is shown, and everything bookable must be shown.

## 2. Background

Fulfillment operates hourly windows, 08:00–20:00 local time, per ZIP code and
service type (DELIVERY or PICKUP) — 13 windows per day per (ZIP, service type).
Windows are addressable by a deterministic public id
(`slot-<date>-<zip>-<serviceType>-<HH>`) so clients can deep-link and re-query
without a lookup round-trip. The customer's timezone is derived from the ZIP
(see PRD 2 for the mapping and all cutoff timing rules).

## 3. User stories

- **US-1.1** As a shopper, I want to see every open window for my ZIP and date
  so I can pick the one that fits my day.
- **US-1.2** As a shopper browsing days ahead, I want dates that can't be booked
  yet (or at all) to come back clearly empty rather than erroring, so my
  calendar UI can render them as unavailable.
- **US-1.3** As a client developer, I want malformed queries rejected with a
  machine-readable error so I can surface form validation instead of a spinner.

## 4. Functional requirements & acceptance criteria

**AC-1.1 (happy path).** For a valid (date, zip, serviceType) within the
booking window, the response lists every hourly slot 08:00–20:00 that is still
open, in start-time order, each with id, date, start/end time, timezone, zip,
service type, capacity, remaining, and its cutoff instant. An untouched future
date inside the horizon lists all 13. *(AVAIL-001, AVAIL-006, AVAIL-015)*

**AC-1.2 (cutoff-aware same-day listing).** Same-day searches offer only slots
whose ordering cutoff (PRD 2) has not passed at request time; earlier slots are
omitted, not flagged. *(AVAIL-002, AVAIL-003, AVAIL-012)*

**AC-1.3 (past and far-future dates are empty, not errors).** A wholly past
date, and a date beyond the maximum booking horizon (7 days — the widest any
tier can book, PRD 5), return HTTP 200 with an empty `slots` array; `blackout`
stays `false` unless the date is on the holiday calendar — a blackout date
carries its flag (AC-1.5) at any distance, past or future. *(AVAIL-004,
AVAIL-005)*

**AC-1.4 (timezone derivation).** The response's `timezone` and all slot times
are in the ZIP's own zone per the published prefix mapping, including
DST-transition days and no-DST Arizona. *(AVAIL-013, AVAIL-014; zone mapping
itself also exercised by AVAIL-001, AVAIL-015)*

**AC-1.5 (blackout days are flagged).** On a holiday blackout date (calendar in
PRD 5) the listing returns 200, `blackout: true`, and zero slots.
*(AVAIL-007)*

**AC-1.6 (validation).** `date` is required and must be ISO `YYYY-MM-DD`;
`zip` must be exactly 5 digits; `serviceType` must be DELIVERY or PICKUP. Any
violation is HTTP 400 with error code `VALIDATION_ERROR` in the standard error
envelope. *(AVAIL-008, AVAIL-009, AVAIL-010, AVAIL-011)*

**AC-1.7 (full slots disappear).** A slot with zero remaining capacity is not
listed (see PRD 3 for capacity semantics).

## 5. Edge cases considered

- UTC has rolled to the next day but the ZIP's local day hasn't (late-evening
  shoppers): the local date governs (AVAIL-012).
- The 13-slot day shrinking mid-day as cutoffs pass, down to a single 20:00
  pickup at 18:xx local.
- ZIPs with leading zeros (Northeast) are valid 5-digit ZIPs.

## 6. Out of scope

Pagination (13 items max), multi-day search, slot pricing.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2025-11-03 | Draft | M. Okafor |
| 0.2 | 2025-11-17 | Empty-not-error for past/far dates (US-1.2) | M. Okafor |
| 1.0 | 2025-12-01 | Approved; timezone rules split out to PRD 2 | M. Okafor |
| 1.1 | 2026-07-10 | AC-1.3: blackout-flag scope clarified (consistency review) | M. Okafor |
