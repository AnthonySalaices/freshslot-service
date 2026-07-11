# PRD 15 — Capacity Snapshots & Operational Audit

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

When a customer says "it told me sold out at 2:14 pm" and the window looks
open at 2:40, ops needs the 2:14 truth, not the 2:40 one. A capacity snapshot
is a point-in-time document of everything that decides availability for one
(store, date): every window's ledger, every pool's commitment, every hold and
queue. Snapshots are generated on demand and automatically as booking churn
accumulates, and they are immutable — the audit trail is the product.

## 2. Rules

- **R-15a (document contents).** A snapshot for `(storeId, date)` contains:
  `snapshotId` (`snap-<storeId4>-<yyyyMMdd>-<seq>`), `seq` (1-based,
  strictly increasing per (store, date)), `takenAt` (the request clock
  instant), `trigger` (`ON_DEMAND_REQUEST` | `MUTATION_THRESHOLD`), and:
  - per (serviceType, window) across all six types the store offers:
    window id, `capacity` (the R-7d effective bound: `min(C, P − U)` for
    pool-gated types; the PRD 3 ledger capacity for DELIVERY/PICKUP),
    `booked`, `activeHolds` (counted within `booked`, also broken out —
    R-12d), `remaining`, `limitingFactor` (R-7e; `CAPACITY`/`NONE` for the
    v1 pair), and waitlist depth (R-13g; 0 for the v1 pair);
  - per pool (including `DRIVER`, R-7b): `poolType`, `size`,
    `committedByHour`, `availableByHour` (R-7j numbers, verbatim);
  - RX privacy: RX_DELIVERY rows are aggregate-only — no reservation ids,
    `customerId`s, or `rxRef`s anywhere in any snapshot (R-9e governs).
  No cutoff/time filtering is applied: snapshots record state, not
  sellability — a past-cutoff window appears with its real counts.
- **R-15b (generation).** On demand:
  `POST /v2/stores/{id}/snapshots?date=YYYY-MM-DD` → 201 with the document
  (validation per PRD 1 AC-1.6 conventions; unknown store → 404
  `STORE_NOT_FOUND`). Automatically: each (store, date) keeps a **mutation
  counter**; when it reaches **25** the system takes a
  `MUTATION_THRESHOLD` snapshot at that mutation's commit and resets the
  counter. Counted mutations: v2 reservation create and cancel, reschedule
  (counts once on **each** affected (store, date)), hold create, confirm,
  delete, and first-observed expiry, waitlist join, leave, and promotion —
  and v1 reservation create/cancel/reschedule touching the store's
  DELIVERY/PICKUP slots (one ledger, R-7i; v1 wire behavior is of course
  unchanged). Every snapshot — manual or automatic — resets the counter to
  0.
- **R-15c (retrieval).** `GET /v2/stores/{id}/snapshots?date=` lists that
  day's surviving snapshots (seq ascending: `snapshotId`, `seq`, `takenAt`,
  `trigger`); `GET /v2/stores/{id}/snapshots/{snapshotId}` returns the full
  document. Unknown snapshot id → 404 `SNAPSHOT_NOT_FOUND`.
- **R-15d (retention).** The newest **20** snapshots per (store, date)
  survive; creating the 21st evicts the oldest (`seq` keeps climbing —
  eviction never renumbers).
- **R-15e (immutability & determinism).** A snapshot never changes after
  creation. Two snapshots taken with the same pinned clock and identical
  state are identical except `snapshotId`/`seq`. Snapshot reads never
  consult the L2 cache (PRD 16 R-16a) — they are the tie-breaker, so they
  read the source of truth.
- **R-15f (the questions it answers).** The document must be sufficient,
  with no other data source, to answer: *Which constraint said no at time T
  — ledger, pool, or holds?* (`limitingFactor` + `activeHolds`); *Was the
  pool sized wrong or the demand lumpy?* (`committedByHour` shape); *Who was
  ahead of the freed unit?* (waitlist depth); *Did the counter-threshold
  churn concentrate in one window?* (diff two adjacent `seq`s). QA treats
  this sufficiency as testable: every listed question resolves from
  snapshot fields alone.

## 3. User stories

- **US-15.1** As a support agent, I pull the snapshot nearest the
  customer's screenshot and read off exactly which gate they hit.
- **US-15.2** As an ops planner, I diff the morning's snapshots to see
  whether drones or drone *windows* ran out first, before I buy airframe
  number four.
- **US-15.3** As an auditor, high-churn days document themselves — every
  25 mutations, no one remembering to press a button.

## 4. Acceptance criteria

**AC-15.1 (on-demand accuracy).** A requested snapshot's per-window and
per-pool numbers equal the live availability/`/pools` reads at the same
pinned clock, including `activeHolds` and `limitingFactor`. *(SNP-001, SNP-002, SNP-009)*

**AC-15.2 (threshold fires at exactly 25).** With a reset counter, the 24th
counted mutation produces no snapshot; the 25th produces one with
`trigger: MUTATION_THRESHOLD`; the counter then requires 25 more. *(registry FS2-SNAPSHOT-002)*

**AC-15.3 (manual reset).** An on-demand snapshot at counter 24 resets it:
the next mutation is 1 of 25, not 25 of 25. *(registry FS2-SNAPSHOT-002)*

**AC-15.4 (seq and retention).** `seq` increases by 1 per snapshot per
(store, date); after 21 snapshots the list holds seqs 2–21, oldest evicted;
fetching the evicted id → 404 `SNAPSHOT_NOT_FOUND`. *(SNP-010; registry FS2-SNAPSHOT-002)*

**AC-15.5 (immutability).** A snapshot fetched before and after subsequent
bookings is byte-identical; only new snapshots see new state. *(SNP-008)*

**AC-15.6 (reschedule counts twice, once each).** A v2 reschedule across
two dates increments both dates' counters by exactly 1. *(registry FS2-SNAPSHOT-002)*

**AC-15.7 (holds and queues visible).** A snapshot taken while a hold and
two waitlist entries exist shows `activeHolds: 1` on the window, its
`booked` including the hold, and waitlist depth 2. *(SNP-003)*

**AC-15.8 (RX privacy).** Snapshots covering RX_DELIVERY windows contain
counts only — asserted by schema: no id-bearing fields exist on RX rows
(R-9e). *(SNP-004)*

**AC-15.9 (validation).** Bad `date`, unknown store, unknown snapshot id →
400 `VALIDATION_ERROR` / 404 `STORE_NOT_FOUND` / 404 `SNAPSHOT_NOT_FOUND`
respectively, standard envelope. *(SNP-005, SNP-006, SNP-007)*

## 5. Edge cases considered

- Blackout or closed dates snapshot fine: zero windows, pools at full
  availability — the document proves the emptiness.
- Hold expiry is counted when first *observed* (R-12c's lazy reclamation),
  so counters advance deterministically with the read that surfaced it.
- Concurrent mutations racing the 25th tick: exactly one snapshot per
  crossing (conditional-atomic counter, R-7g discipline).
- `seq` never resets, so evicted history leaves visible gaps — an auditor
  can *see* that retention discarded something.

## 6. Out of scope

Cross-store rollups, scheduled/cron snapshots, snapshot diffs as an API
(clients diff), export formats, infinite retention.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-24 | Draft | M. Okafor |
| 0.2 | 2026-07-02 | Mutation-counter trigger fixed at 25; retention 20 (R-15b/R-15d) | M. Okafor |
| 0.3 | 2026-07-07 | Snapshots bypass L2 cache; RX aggregate-only rows (R-15e, R-15a) | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
