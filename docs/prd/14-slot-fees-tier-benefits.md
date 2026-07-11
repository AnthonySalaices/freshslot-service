# PRD 14 — Slot Fees & Tier Benefits

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

1.0 sold PREMIUM exactly one thing: planning distance (PRD 5). 2.0 adds the
second thing members actually ask for — fee relief — without ever touching
the horizon contract. Fees must be quoted where the customer decides
(availability), frozen where they commit (booking), and never become a
booking gate: this PRD prices, it does not reject.

## 2. Rules

- **R-14a (fee schedule — normative, config-overridable).** Base fees per
  service type, and the PREMIUM benefit for each:

  | serviceType | base fee | PREMIUM benefit | PREMIUM pays |
  |---|---|---|---|
  | DELIVERY | $4.99 | waived | $0.00 |
  | PICKUP | $0.00 | — | $0.00 |
  | DRONE_DELIVERY | $9.99 | 50% off (half-up to the cent) | $5.00 |
  | RX_DELIVERY | $2.99 | waived | $0.00 |
  | ON_DEMAND | $7.99 | base waived; **surge never waived** | $0.00 + surge |
  | AUTO_CARE | menu price (PRD 11 R-11a) | none — labor is labor | menu price |

  All amounts are exact decimal USD cents, rounding half-up where derived.
  Tier affects fees and horizons only — never cutoffs or capacity (R-5c
  still stands).
- **R-14b (surge composes with base).** Surge (PRD 10 R-10e) exists only for
  ON_DEMAND and is additive: `totalFee = base(tier) + surge`. No other type
  ever carries surge.
- **R-14c (quoted in availability).** Every v2 availability window carries a
  `fees` block: `{baseFee, surgeFee, totalFee, currency: "USD"}`, computed
  for the requesting tier (`tier` query parameter, `STANDARD` when absent;
  unrecognized values → 400 `VALIDATION_ERROR`). v1 responses remain
  fee-free forever — the pinned schemas (BRIEF constraint 4) do not admit
  new fields, and DELIVERY/PICKUP fees are therefore visible only on v2
  reads.
- **R-14d (frozen at commitment).** The fee is computed once, at the
  **earlier of hold creation or reservation creation** (whichever the
  customer's path hits first — R-12a/R-12f; waitlist promotions freeze at
  promotion-hold creation, R-13f), stored on the reservation as its `fees`
  block, and never changes with later surge or utilization shifts. A
  **successful** reschedule re-quotes at the reschedule instant and replaces
  the frozen block; a **failed** reschedule preserves the original frozen
  fee along with everything else (R-4b).
- **R-14e (fees never gate).** No booking is rejected for fee reasons;
  payment is upstream's problem. Fee fields are informational contract
  surface — but *exact*: QA asserts the numbers.
- **R-14f (tier source).** The quoted/frozen tier is the request's asserted
  tier (R-5f trust model unchanged); reschedule re-quotes use the
  **reservation's** stored tier, mirroring R-4a.

## 3. User stories

- **US-14.1** As a STANDARD shopper comparing 14:00 options, I see $4.99
  van delivery vs $9.99 drone before I choose, in the same response that
  shows the windows.
- **US-14.2** As a PREMIUM member, my grocery delivery fee is $0.00 — but
  Saturday-rush on-demand surge costs me exactly what it costs everyone.
- **US-14.3** As a finance analyst, the fee on a reservation is the fee we
  quoted at commitment, auditable months later regardless of what surge did
  afterwards.

## 4. Acceptance criteria

**AC-14.1 (schedule).** For each service type, availability quotes exactly
the R-14a base for STANDARD and exactly the PREMIUM column for PREMIUM —
including the $5.00 half-up drone figure and AUTO_CARE menu prices per
`serviceCode`. *(FEE-001, FEE-002, FEE-003, FEE-004, FEE-005, FEE-006, FEE-007, FEE-008, FEE-009, FEE-010, FEE-015, FEE-016, FEE-017, FEE-018)*

**AC-14.2 (surge composition).** An ON_DEMAND window at surge tier 1
quotes `totalFee` $9.99 STANDARD / $2.00 PREMIUM; at tier 2, $12.99 / $5.00
(with PRD 10 AC-10.4/10.5). *(FEE-011, FEE-012, FEE-013, FEE-014)*

**AC-14.3 (freeze).** A reservation's `fees` block equals the quote at its
commitment instant and is unchanged on later reads after surge moves; a
fresh availability read shows the new quote next to the old frozen fee
(PRD 10 AC-10.6). *(FEE-021)*

**AC-14.4 (hold-path freeze).** A hold created at surge $0.00 and confirmed
after the window reaches tier 2 yields a reservation with surge $0.00
(R-12b + R-14d). *(FEE-022)*

**AC-14.5 (reschedule re-quote).** A successful ON_DEMAND move onto a
tier-1 window replaces the frozen block with the tier-1 quote; a failed
move (any R-7a gate) leaves the original block untouched. *(FEE-023, FEE-024)*

**AC-14.6 (tier discipline).** `tier=PREMIUM` never changes *which* windows
appear or any cutoff verdict — only the `fees` block differs from the
STANDARD read (R-5c preserved). *(FEE-020)*

**AC-14.7 (v1 untouched).** v1 availability, reservation, and capacity
responses contain no fee fields; pinned schemas stay green. *(FEE-025)*

**AC-14.8 (validation).** `tier=GOLD` on v2 availability → 400
`VALIDATION_ERROR`. *(FEE-019)*

## 5. Edge cases considered

- Waitlist promotions can capture a *better* price than join-time (surge
  fell) or worse (rose) — promotion-instant quoting is the deliberate,
  explainable rule (R-13f).
- PICKUP's $0.00 still renders a full `fees` block ($0.00/$0.00/$0.00) —
  absence of fee is a number, not a missing field.
- A DELIVERY reservation created via **v1** has no fee block anywhere (v1
  shape frozen); the same slot booked via **v2** does. One ledger, two wire
  contracts (R-7i).
- Config overrides change amounts, never the structure: waive/discount
  semantics are per-type constants of this PRD.

## 6. Out of scope

Payment capture/refunds, promo codes, dynamic pricing beyond the R-10e
steps, currency other than USD, taxing.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-23 | Draft | M. Okafor |
| 0.2 | 2026-07-01 | Surge-never-waived decided (R-14a); freeze instant unified (R-14d) | M. Okafor |
| 0.3 | 2026-07-07 | Reschedule re-quote semantics pinned after finance review | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
