# PRD 16 — Read-Side Caching & Freshness

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

## 1. Goal

Availability is read hundreds of times per booking. 2.0 adds an in-process
L2 cache (Caffeine — BRIEF constraint 7: no external infra) in front of v2
availability reads, with freshness rules tight enough to *test*: exact TTLs,
an exact invalidation map, exact staleness bounds, and a response header that
makes every cache decision observable. A cache that can serve a booking-rule
lie is worse than no cache; this one is not allowed to.

## 2. Rules

- **R-16a (scope).** Cached: v2 availability reads
  (`GET /v2/stores/{id}/availability`, `GET /v2/availability`) and catalog
  reads (store records, `resolve` results). **Never** cached: every v1
  endpoint (frozen behavior, including timing side effects), all v2
  mutations, `/pools`, and snapshots (PRD 15 R-15e reads truth).
- **R-16b (keys and TTLs).** Availability entries are keyed
  `(storeId, date, serviceType, tier)` — tier is in the key because fees
  differ by tier (R-14c) — with TTL **30 seconds**. Catalog entries are
  keyed `(storeId)` and resolution entries `(zip, serviceType)`, both TTL
  **300 seconds**. TTL is measured on the system clock at insertion;
  expiry makes the next read a MISS.
- **R-16c (time rules are never cached).** A cached entry stores the
  window/count/fee state, **not** time verdicts. Cutoff filtering (AC-1.2),
  hold-expiry visibility (R-12c), and horizon emptiness are recomputed
  against the request clock on **every** read, HIT or MISS. Consequently a
  HIT can never offer a window past its cutoff or show an expired hold as
  live — the only data that can age inside the TTL is counts and quotes,
  and R-16d keeps even those fresh.
- **R-16d (invalidation map — exact).** Each event synchronously evicts,
  before its own success response is sent:

  | event | evicted keys |
  |---|---|
  | v2 reservation create / cancel | availability `(store, date, type, *)` — all tiers |
  | v2 reschedule (success) | both affected `(store, date, type, *)` tuples |
  | hold create / confirm / delete / first-observed expiry | availability `(store, date, type, *)` |
  | waitlist join / leave / promotion | availability `(store, date, type, *)` |
  | v1 booking / cancel / reschedule on DELIVERY or PICKUP | the owning store's `(store, date, type, *)` v2 keys (one ledger, R-7i) |
  | weather-source change for a store (R-8e; not the test header) | all `(store, *, DRONE_DELIVERY, *)` keys for that store |
  | catalog / hours / holiday-override / pool-size config change | the store's catalog + resolution keys and **all** its availability keys |

- **R-16e (staleness bounds — the contract QA tests).**
  1. **Read-your-writes:** any v2 availability read that begins after a
     mutation's success response reflects that mutation (single process +
     synchronous eviction). Observable staleness after a mutation: **0 s**.
  2. **Absent mutations**, an entry may be served for at most **30 s** after
     the read that populated it; a read more than 30 s later is a MISS and
     recomputes.
  3. Time-rule verdicts are **never** stale (R-16c): staleness bounds apply
     to counts and fee quotes only.
- **R-16f (observability header).** Every v2 availability response carries
  `X-Cache-Status: HIT | MISS | BYPASS`. `BYPASS` — the request neither
  read nor wrote the cache — occurs exactly when the request carries
  `X-Test-Clock` or `X-Test-Weather` (pinned-clock and pinned-sky requests
  must see the source of truth, and must not poison real entries). No other
  request bypasses.
- **R-16g (correctness before speed).** A booking decision never reads the
  cache: the R-7a chain evaluates against the ledger and pools directly.
  The cache can therefore cost a customer at most a stale *listing* within
  the R-16e bounds — never a wrong accept/reject.

## 3. User stories

- **US-16.1** As a client developer, `X-Cache-Status` on every response
  means I can file "stale availability" bugs with evidence instead of
  vibes.
- **US-16.2** As a QA engineer, my pinned-clock tests bypass the cache
  automatically, so decision tables stay deterministic without a
  cache-flush endpoint.
- **US-16.3** As a shopper, the window count I see updates the moment my
  own cancel lands — my write is never hidden behind someone's cached
  read.

## 4. Acceptance criteria

**AC-16.1 (MISS then HIT).** Two identical availability reads back-to-back
(no test headers): first `X-Cache-Status: MISS`, second `HIT`, identical
bodies. *(registry FS2-CACHE-001)*

**AC-16.2 (TTL expiry).** A read more than 30 s after the populating read
is `MISS`; catalog/resolve reads flip to `MISS` after 300 s. *(registry FS2-CACHE-001)*

**AC-16.3 (mutation eviction, per class).** After each R-16d event —
booking, cancel, reschedule (both tuples), hold create, hold expiry
observation, waitlist promotion, and a **v1** booking on the store's
DELIVERY slots — the next matching v2 availability read is `MISS` and
reflects the change. *(registry FS2-CACHE-001)*

**AC-16.4 (read-your-writes).** A cancel followed immediately by a read
shows the freed unit, always — no interleaving of prior HITs may hide it. *(registry FS2-CACHE-001)*

**AC-16.5 (tier keying).** A STANDARD read does not warm the PREMIUM key:
PREMIUM's next read is `MISS` with PREMIUM fees; neither tier ever sees the
other's `fees` block. *(registry FS2-CACHE-001)*

**AC-16.6 (bypass).** Any request with `X-Test-Clock` or `X-Test-Weather`
answers `BYPASS`; it neither serves a prior entry nor creates one (a
follow-up plain read is `MISS` if none existed before). *(registry FS2-CACHE-001)*

**AC-16.7 (weather eviction).** An admin weather-source change for a store
makes the next DRONE_DELIVERY read `MISS`; other types' entries at that
store survive. *(registry FS2-CACHE-001)*

**AC-16.8 (no time-rule staleness).** With entries warm, a window whose
cutoff passes between two HIT reads is present in the first and absent in
the second — the HIT recomputed the filter (R-16c). *(registry FS2-CACHE-001)*

**AC-16.9 (v1 never cached).** v1 responses carry no `X-Cache-Status`
header and no v1 behavior shifts with cache state; the 80-green suite is
unaffected. *(registry FS2-CACHE-001)*

## 5. Edge cases considered

- Hold expiry is time-driven, not mutation-driven — that is why R-16c
  computes hold visibility per read; the *counter* effects of expiry evict
  on first observation (R-16d) so counts snap fresh too.
- Full-key eviction includes all tiers (`*`) so a STANDARD booking can
  never strand a stale PREMIUM quote.
- Cache capacity: bounded at 10,000 entries, LRU — eviction under pressure
  only ever causes extra MISSes, never staleness.
- Two processes would break bound 1; the contract is explicitly
  single-process (BRIEF constraint 7). If we ever shard, this PRD reopens.

## 6. Out of scope

HTTP caching headers (ETag/Cache-Control) for clients, distributed caches,
cache warming, negative caching of 4xx responses.

## 7. Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-25 | Draft | M. Okafor |
| 0.2 | 2026-07-03 | Test-header BYPASS decided over cache-flush endpoint (R-16f) | M. Okafor |
| 0.3 | 2026-07-08 | Time-rules-never-cached elevated to rule (R-16c); invalidation map finalized | M. Okafor |
| 1.0 | 2026-07-10 | Approved | M. Okafor |
