# FreshSlot 2.0 — Work Packages (execution plan)

**Author:** Principal Engineering | **Status:** Approved for implementation
**Prerequisite reading per WP:** [TECH-SPEC.md](TECH-SPEC.md) (cited by §),
[SEED-DATA.md](SEED-DATA.md), the PRDs the WP implements.

Four strictly sequential packages. **After every WP:** `scripts/gate.sh`
passes (frozen v1, 80/80) and `mvn -q package` is clean. QA lands the
matching `extended` decision tables behind each WP; the EM merges only
green-on-both. The "files" lists are exhaustive — a senior needing a file
outside their list escalates to the EM (it usually means a boundary is
wrong).

Global rules for every WP:
- New files only in the TECH-SPEC §12 packages. Frozen files per §11 —
  `ErrorCode`/`DomainException`/`application.yaml`/`pom.xml` are
  append-only.
- Every shared-capacity write is one of the §5.1 guards. If you are writing
  `if (count < max) { update }` in Java, stop.
- Every row creation happens in a prepare phase outside the booking
  transaction (§5.4). Copy the `CapacityLedger`/`RowCreator` shape verbatim.
- Every time read is `RequestClock`; every weather read is `RequestWeather`.
- Curl checks below assume the app on :8090 with `--spring.profiles.active=test-clock`
  and `C` = `curl -s`; `TC` = `-H 'X-Test-Clock: <instant>'`.

---

## WP1 — Store catalog, v2 window grid, availability skeleton

**Implements:** PRD 6 (all), the §3 grid for all six types, availability
without pools/fees/cache. PRDs touched read-only: 1, 2, 5 (semantics carried
over).

### Files

Create (packages per §12):
- `domain/store/`: `Store`, `StoreHours`, `HolidayOverride`,
  `StoreCatalogV2`, `V2ServiceType`, `WindowId`, `WindowGrid`
- `domain/v2/`: `V2Policy`, `V2PolicyProperties`
- `application/v2/`: `V2Config` (registers properties; no cache beans yet),
  `V2AvailabilityService` (returns `AvailabilityResult` with a hardcoded
  `CacheStatus.MISS` until WP4 — the record exists from day one so WP4
  doesn't change the signature)
- `api/v2/`: `StoresControllerV2`, `AvailabilityControllerV2`,
  `dto/V2Dtos` (StoreView, availability shapes per §2.3–2.4; no `fees`,
  no `X-Cache-Status` header yet)
- `persistence/v2/`: `StoreEntity`, `StoreHoursEntity`,
  `StoreHolidayOverrideEntity`, `ResourcePoolEntity` (table only; unused
  until WP2), repositories, `DatabaseStoreCatalog`, `V2SeedData`
- `cache/`: `CacheStatus` (enum only)

Modify (append-only): `ErrorCode` (+STORE_NOT_FOUND, OUT_OF_AREA,
SERVICE_NOT_OFFERED, STORE_CLOSED), `DomainException` (factories),
`application.yaml` (`freshslot.v2.stores/pools/holiday-overrides` per
SEED-DATA), `pom.xml` (caffeine + aop deps land now so the build settles
early, even though unused until WP2/WP4).

### Availability semantics in this WP

Full §2.4 listing pipeline **except**: pool-gated `remaining` is computed as
`C` minus nothing (no consumption exists yet — emit the grid with
`remaining = capacity = C`, `limitingFactor: "NONE"`); v1-pair windows read
the real `slot_capacity` ledger read-only (DR-2 mapping) so v1 bookings
already dent v2 DELIVERY/PICKUP listings. AUTO_CARE: unfiltered per-hour
view with `remaining = P` from `resource_pools`; `serviceCode`-filtered view
lists starts whose span fits grid+hours. Drone: daylight/curfew envelope
(TwilightTable lands **here** in `domain/flight/` — move it up from WP2 if
you prefer; either way it ships with the first drone listing), but **no
weather gate yet** (weather is WP2; omit `weather`/`grounded` fields until
then — additive later).

### Interfaces exposed to WP2

- `StoreCatalogV2`: `byId`, `resolve(zip, type)` (R-6c tiebreak),
  `effectiveHours(store, date)` (override ▸ DOW ▸ default).
- `WindowGrid.windowsFor(store, date, type[, serviceCode])` and
  `WindowGrid.exists(windowId)` → grid/hours/envelope verdicts split as
  404-vs-STORE_CLOSED per §3.
- `WindowId.parse/format` (+ `toV1SlotId(store)` for the DR-2 mapping).
- `V2ServiceType.parse` (rejects `DRONE`, v1 enum untouched).

### Manual curl checks

```
C localhost:8090/v2/stores | jq '.stores | length'                       # 6
C localhost:8090/v2/stores/store-0850 | jq .timezone                     # America/Phoenix
C 'localhost:8090/v2/stores/resolve?zip=60606&serviceType=AUTO_CARE' | jq .storeId  # store-0460
C 'localhost:8090/v2/stores/resolve?zip=99999&serviceType=PICKUP' -o /dev/null -w '%{http_code}'  # 404 OUT_OF_AREA
C $TC('2026-07-13T08:00:00Z') 'localhost:8090/v2/stores/store-0460/availability?date=2026-07-19&serviceType=ON_DEMAND' \
  | jq '.windows|length'                                                 # Sunday: 4
C … 'date=2026-12-24&serviceType=RX_DELIVERY' | jq '.windows[-1].startTime'   # "15:00" (holiday hours)
C … 'store-0850 date=2026-09-07' | jq '{storeClosed, blackout}'          # true, false
C … 'date=2026-11-26' | jq '{blackout, windows:(.windows|length)}'       # true, 0
C … 'store-0202 date=2026-01-15&serviceType=DRONE_DELIVERY' | jq '.windows[-1].startTime'  # "16:00" (Jan dusk 17:00)
C 'localhost:8090/v1/slots?date=2026-07-15&zip=10001&serviceType=DRONE' -o /dev/null -w '%{http_code}'  # 400, forever
scripts/gate.sh    # 80/80
```

### Top 3 risks

1. **Grid off-by-ones (DR-1).** v1-pair = 13 starts (08..20); pool-gated
   types end ≤ 20:00 (starts 08..19). Sunday first/last starts, 12-24
   last starts, FULL_DETAIL 17:00-books/18:00-404 — encode TECH-SPEC §3's
   consequence list as unit tests before wiring controllers.
2. **404 vs STORE_CLOSED split.** Off-grid/out-of-envelope = existence (404
   `SLOT_NOT_FOUND`, listings omit); in-grid-outside-hours = 422
   `STORE_CLOSED` (listings omit). Getting these swapped poisons every
   later decision table; centralize the verdict in `WindowGrid`, nowhere
   else.
3. **Seed determinism.** `V2SeedData` must be idempotent (existsById-skip)
   and must not disturb v1's runner or the H2 file already on disk in dev
   (`data/freshslot.mv.db`). Test a double-restart before merging.

---

## WP2 — Pools, BookingGate, v2 reservations (all four rule-sets), weather

**Implements:** PRD 7 (all), PRD 8, PRD 9 (except RX_LIMIT-vs-holds
interplay, which completes in WP3), PRD 10 (except surge *dollars* — the
utilization math and POOL_EXHAUSTED land here), PRD 11 (all). This is the
concurrency WP; §5 of the TECH-SPEC is the review checklist.

### Files

Create:
- `domain/pool/`: `PoolType`, `PoolPolicy`, `CommitmentPlan`
- `domain/flight/`: `WeatherCondition`, `WeatherSource`, `Haversine`,
  `DroneRules` (+`TwilightTable` if not landed in WP1)
- `domain/v2/`: `SurgeSchedule` (integer cross-multiplication; returns tier
  index now, cents in WP4), `AutoCareMenu`
- `application/v2/`: `BookingGate`, `BookingCommand`, `PoolLedger`
  (+RowCreator), `WindowLedger` (+RowCreator), `RxLimitLedger`,
  `V2ReservationService`
- `application/v2/` (stub): `HoldSweeper` no-op interface point so
  availability/pools call sites exist before WP3 fills them
- `api/v2/`: `ReservationsControllerV2`, `CapacityControllerV2`,
  `PoolsController` (or fold into `StoresControllerV2` — one file, your
  call, name it in the PR), `WeatherAdminController`
- `persistence/v2/`: `PoolHourEntity`, `V2WindowCapacityEntity`,
  `V2ReservationEntity`, `RxActiveControlledEntity`, `WeatherStateEntity`,
  repositories with guards G3–G8/G14, `DatabaseWeatherSource`
- `weather/`: `RequestWeather`

Modify (append-only): `ErrorCode`/`DomainException` (+POOL_EXHAUSTED,
CROSS_TYPE_RESCHEDULE, PAYLOAD_EXCEEDED, OUT_OF_RANGE, WEATHER_GROUNDED,
RX_LIMIT, RX_RESCHEDULE_FORBIDDEN), `application.yaml`
(auto-care-menu, surge steps). Modify (WP1 files, normal review):
`V2AvailabilityService` (+real `remaining` from counters, `weather`/
`grounded` fields, ON_DEMAND/AUTO_CARE arithmetic), `V2Dtos` (additive
fields), `WindowGrid` (envelope hooks if TwilightTable moved).

### Core mechanics (checklist)

- `CommitmentPlan` is pure domain: covered hours + turnaround, clipped to
  {08..19}; reschedule = merged delta map (§5.2).
- `PoolLedger.applyDelta` sorts by PK ascending, +1 via G3 / −1 via G4,
  inside the caller's `TransactionTemplate`; §5.3 order across tables.
- Prepare phase order (§5.4): sweep(no-op stub) → PoolLedger.prepare →
  WindowLedger.prepare → CapacityLedger.prepare (v1 pair) → tx.
- POOL_EXHAUSTED before SLOT_FULL: pool rows update before window row
  (§5.3's order delivers R-7e for free).
- BookingGate stage order per §6 — copy the stage list into the class
  javadoc and keep the methods in that order; AC-7.7/AC-8.10 pin it.
- v2 reservations for DELIVERY/PICKUP: chain + `CapacityLedger.consume` on
  the DR-2 slot id; no pool, no window row.
- Reschedule: no-op pre-check → type lock → full chain on target with
  stored tier/fields → merged delta in one tx (AC-11.8's "original untouched
  in both hours" is the rollback test).

### Interfaces exposed to WP3

- `BookingGate.validate(command, mode)` — stages 1–9 pure; and
  `BookingGate.consume(command)` — stages 10–11 guards, callable inside any
  caller-owned transaction (holds and promotions reuse it verbatim).
- `PoolLedger.applyDelta(deltaMap)` / `releasePlan(plan)`.
- `RxLimitLedger.claim/transfer/release(customerId, holderKind, holderId)`.
- `V2ReservationService.createFromHold(hold)` (used by confirm in WP3).
- `MutationTracker` call sites are **stubbed as no-ops** (interface exists,
  implementation in WP4) at every point §8.3 lists — WP4 fills one bean, not
  twenty call sites.

### Manual curl checks

```
# RX pool binds before cap (seeds: C=3, P=2) — AC-9.1 / AC-7.2
book() { C -X POST localhost:8090/v2/reservations $TC('2026-07-13T08:00:00Z') \
  -H 'Content-Type: application/json' -d "$1"; }
book '{"windowId":"w2-0460-20260715-RX_DELIVERY-1400","customerId":"a","customerTier":"STANDARD","rxRef":"r1"}'   # 201
book '{…"customerId":"b","rxRef":"r2"}'                                  # 201
book '{…"customerId":"c","rxRef":"r3"}'                                  # 409 POOL_EXHAUSTED
# Drone turnaround dents the next hour — AC-8.7 second half
2x book 10:00 drone (payload 4, in-range dropoff) + 1x 11:00             # then:
book 11:00 again                                                          # 409 POOL_EXHAUSTED (U=3=P, booked=1<C)
# Payload/range/rounding — AC-8.1/8.2 + SEED-DATA EX2 boundary trio
payload 5.00 → 201; 5.01 → 422 PAYLOAD_EXCEEDED
dropoff 42.5025,-71.0637 from store-0202 → 201; 42.5026 → 422 OUT_OF_RANGE
# Weather — AC-8.4/8.5
same-day book with -H 'X-Test-Weather: HIGH_WINDS' → 422 WEATHER_GROUNDED; RAIN → 201
PUT /v2/admin/weather/store-0202 {"condition":"FOG"} then same-day book (no header) → 422
# AUTO_CARE atomic span — AC-11.1
3x BRAKE_SERVICE@10:00 → 201,201,201; OIL_CHANGE@11:00 → 409 POOL_EXHAUSTED; @12:00 → 201
# Cross-type lock — AC-7.8
reschedule drone res → RX window → 422 CROSS_TYPE_RESCHEDULE
# Controlled trio — AC-9.3/9.4/9.5
controlled 3 days out → 422 HORIZON_EXCEEDED; 2nd controlled same customer → 409 RX_LIMIT;
reschedule controlled → 422 RX_RESCHEDULE_FORBIDDEN
# Concurrency smoke (also QA's jqwik territory):
seq 1 20 | xargs -P20 -I{} curl -s -X POST …same RX window… | grep -c 201   # exactly 2
scripts/gate.sh    # 80/80 still
```

### Top 3 risks

1. **Deadlocks from unordered multi-row updates.** Any code path that
   touches pool rows outside the single sorted `applyDelta` pass (e.g. a
   reschedule doing "consume then release" as two passes) will deadlock
   under QA's concurrency properties. One pass, merged deltas, ascending PK
   — review every `@Modifying` call site against §5.3.
2. **Pool starvation via nested row creation.** `PoolLedger.prepare` for a
   3-hour span creates up to 4 rows; if anyone calls it (or
   `CapacityLedger.prepare`) inside the open booking transaction, the
   two-connection deadlock returns. The prepare phase is a *flat sequence*
   before `bookingTx.execute` — assert with a test that holds the pool at
   size 1 (Hikari `maximumPoolSize=1`) and books concurrently.
3. **Gate-order regressions.** AC-7.7/AC-8.10/AC-9.x pin *which* error wins
   on multi-fault requests (closed+exhausted → STORE_CLOSED; grounded+
   overweight → WEATHER_GROUNDED; controlled trio at rx position per DR-3).
   Build the stage list as data (ordered enum) and unit-test the order, so
   a refactor can't silently swap stages.

---

## WP3 — Holds, idempotency, waitlists

**Implements:** PRD 12 (all), PRD 13 (all), PRD 9's holds interplay
(RX_LIMIT counts holds; sweep-then-retry). Fees still placeholder zeros
(frozen-fee *columns* fill with real numbers in WP4; the freezing *mechanics*
— compute once at commitment, copy on confirm — are built here against the
zero schedule so WP4 only swaps the schedule in).

### Files

Create:
- `application/v2/`: `HoldService`, `WaitlistService` (promotion engine §9),
  `IdempotencyService`, real `HoldSweeper` (replaces WP2 stub)
- `api/v2/`: `HoldsController`, `WaitlistController`
- `persistence/v2/`: `HoldEntity`, `WaitlistWindowEntity`,
  `WaitlistEntryEntity`, `IdempotencyRecordEntity`, repositories with guards
  G9–G13, G16

Modify (append-only): `ErrorCode`/`DomainException` (+HOLD_NOT_FOUND,
HOLD_EXPIRED, HOLD_ALREADY_CONFIRMED, IDEMPOTENCY_CONFLICT,
WINDOW_NOT_FULL, WAITLIST_FULL, ALREADY_WAITLISTED, WAITLIST_NOT_FOUND),
`application.yaml` (TTLs, depth). Modify: `V2AvailabilityService` +
`PoolsController` + `CapacityControllerV2` (call the real sweeper first),
`V2ReservationService` (cancel routes through `WaitlistService.
onCapacityFreed`), `BookingGate` (WAITLIST_JOIN + PROMOTE modes).

### Core mechanics (checklist)

- Hold create = BookingGate BOOK + `holds` row with
  `expiresAt = clock.now() + 600s`; counters already count it (§5.5).
- Confirm: read hold; `now ≤ expiresAt` **inclusive**; G12; reservation via
  `createFromHold` (fees copied, not recomputed); no counter movement; no
  gate re-runs (AC-12.4 is the test).
- Expiry: G11 transition owns the release + promotion + count + eviction
  mark; sweep call sites per §8.1 (reads and writes).
- Idempotency wrapper order at the controller boundary: key-format 400 →
  claim (§4.9, own tx) → execute → COMPLETE/DELETE. Replays must be
  byte-verbatim: store the serialized response body, don't re-serialize.
- Waitlist join: chain stages 1–8 → remaining>0? 409 WINDOW_NOT_FULL →
  G9 depth → G10 duplicate → entry row with seq.
- Promotion: §9 single-transaction release-and-re-consume; net `remaining`
  0; PROMOTION hold TTL 900 s; cascade on expiry; AUTO_CARE whole-span
  rule; RX_LIMIT skip-to-next.

### Interfaces exposed to WP4

- `HoldService`/`WaitlistService`/`V2ReservationService` all funnel
  mutations through one internal `V2MutationListener` seam
  (mutation-counting stub + cache-eviction no-op) — WP4 implements the seam;
  WP3 finishes with every §8.3/§10.4 event firing through it.
- `SnapshotService` inputs are already computable: `booked`, `activeHolds`,
  waitlist depth per window; `committedByHour` per pool.

### Manual curl checks

```
# TTL boundary — AC-12.1 (pinned clock walks)
hold at T; confirm $TC(T+600s) → 201; fresh hold; confirm $TC(+601s) → 410 HOLD_EXPIRED
# Hold is real capacity — AC-12.2 (RX window: 2 holds then book → 409 POOL_EXHAUSTED)
# Expiry releases exactly once — AC-12.3 (availability read at T+601 shows it back; DELETE frees nothing more)
# Confirm outlives cutoff — AC-12.4 (hold 5min pre-cutoff, confirm 5min post → 201; fresh book → 422)
# Replay — AC-12.6/12.7/12.8
-H 'Idempotency-Key: k1' book … → 201 res2-X; repeat → 201 res2-X (same body); different body → 409 IDEMPOTENCY_CONFLICT
keyed book into full window → 409 SLOT_FULL; cancel a unit; replay same key → 409 SLOT_FULL; fresh key → 201
# Waitlist FIFO + promotion — AC-13.1/13.2/13.3
join open window → 409 WINDOW_NOT_FULL; fill it; join x3; cancel one booking:
  joiner1 GET → PROMOTED + holdId; availability still omits window (remaining 0)
  $TC(+901s) any read → cascade: joiner2 PROMOTED; joiner1 EXPIRED
# Depth/dupes: 11th distinct → 409 WAITLIST_FULL; same customer twice → 409 ALREADY_WAITLISTED
# v1 types excluded: join DELIVERY → 400 VALIDATION_ERROR; v1 cancel → slot publicly bookable immediately
scripts/gate.sh    # 80/80 — especially after wiring sweeps near shared code paths
```

### Top 3 risks

1. **Observable-lag on expiry (R-12c).** Every read path that can surface
   counters must sweep first — availability, /pools, /v2/capacity,
   snapshots, GET hold. Miss one and QA's "read at expiresAt+1s" rows fail
   intermittently. Grep for repository count/read calls in review; they must
   all sit behind the sweeping services.
2. **Promotion leaks to the open market.** Release and re-consume must share
   one transaction (§9). If release commits first, a racing direct booking
   can steal the unit — AC-13.2's "nothing publicly bookable meanwhile" is
   the regression test. Also: promotion runs inside cancel/expiry
   transactions — watch transaction propagation (REQUIRED, not
   REQUIRES_NEW, or you re-introduce the two-connection deadlock).
3. **Replay byte-fidelity.** Store the exact serialized body + status;
   replay must not re-render (a Jackson upgrade or field reorder would break
   "byte-identical"). Also scope PENDING claims correctly (DR-5) and never
   store 5xx.

---

## WP4 — Fees, snapshots, L2 cache, observability

**Implements:** PRD 14 (all), PRD 15 (all), PRD 16 (all), PRD 10's surge
dollars, the v1 bridge aspect (§10.5).

### Files

Create:
- `domain/v2/`: `FeeSchedule`, `FeeQuote` (integer cents; DR-12 rendering)
- `application/v2/`: `SnapshotService`, `MutationTracker` (real; fills the
  WP2/WP3 seams), cache-aware `V2AvailabilityService` decoration (in-place
  edit, signature unchanged since WP1)
- `application/v2/bridge/`: `V1MutationBridge` (aspect)
- `api/v2/`: `SnapshotsController`
- `persistence/v2/`: `CapacitySnapshotEntity`, `StoreDateMetaEntity`,
  repositories (G15)
- `cache/`: `V2Caches` (Caffeine beans in `V2Config`), `V2CacheInvalidator`

Modify (append-only): `ErrorCode`/`DomainException` (+SNAPSHOT_NOT_FOUND),
`application.yaml` (fees, cache, snapshot config). Modify: `V2Dtos` (+`fees`
blocks on availability/reservation/hold views — additive JSON fields),
`HoldService`/`V2ReservationService`/`WaitlistService` (swap zero-schedule
for `FeeSchedule`; freeze/re-quote per R-14d), `AvailabilityControllerV2`
(+`X-Cache-Status` header from `AvailabilityResult`).

### Core mechanics (checklist)

- Fees: quote per window/tier in availability (tier in cache key!); freeze
  at earlier-of hold/booking; reschedule success re-quotes, failure
  preserves; promotion freezes at promotion-hold creation; surge only
  ON_DEMAND, never waived; DRONE PREMIUM = 500 cents exactly (half-up).
- Snapshots: G15 pair inside every counted mutation's tx (§8.3); manual
  POST resets counter; retention 20 by seq window; document serialized once;
  reads bypass cache; RX rows aggregate-only by schema.
- Cache: §10.1 instances; DayState values; HIT re-applies time filters
  (§10.2); BYPASS on either test header; eviction map §10.4 wired through
  the `V2MutationListener` seam (v2 events) and the aspect (v1 events).
- Aspect: @Around on the three untouched v1 methods; success-only effects;
  no-op for unowned ZIPs; counts + evicts in a follow-up tx.

### Manual curl checks

```
# Fee schedule — AC-14.1/14.2 (STANDARD vs PREMIUM key/quote)
availability RX tier=STANDARD → fees {"2.99","0.00","2.99"}; tier=PREMIUM → {"0.00","0.00","0.00"}
ON_DEMAND at U=3 → surge "2.00": STANDARD total "9.99", PREMIUM "2.00"
# Freeze — AC-14.3/14.4 (book at surge 0, push window to tier 1, re-read reservation: unchanged)
# MISS/HIT/BYPASS — AC-16.1/16.6 (NO test headers for the first two!)
read → X-Cache-Status: MISS; read → HIT (identical bodies); read $TC(...) → BYPASS
sleep 31; read → MISS                                     # AC-16.2 (system-clock TTL)
# Eviction classes — AC-16.3/16.4: after book/cancel/hold/waitlist events → next read MISS w/ change
# v1 cross-eviction: warm v2 DELIVERY key for store-0101; POST /v1/reservations zip=10011 → v2 read MISS
# Tier keying — AC-16.5: STANDARD read then PREMIUM read → PREMIUM is MISS with its own fees
# Weather eviction — AC-16.7: PUT weather → DRONE key MISS; RX key at same store still HIT
# Snapshot threshold — AC-15.2/15.3 (pinned clock; count 24 mutations → no snap; 25th → snap; manual resets)
C -X POST 'localhost:8090/v2/stores/store-0460/snapshots?date=2026-07-15' | jq .seq
# Immutability — AC-15.5: GET snapshot, book, GET again → byte-identical (diff <(a) <(b))
# Retention — AC-15.4: 21 snapshots → list shows seq 2..21; GET seq-1 id → 404 SNAPSHOT_NOT_FOUND
# v1 never cached — AC-16.9: v1 responses have no X-Cache-Status header
scripts/gate.sh all    # frozen 80/80 + full extended tier
```

### Top 3 risks

1. **Cache serving a time-rule lie.** The HIT path must re-filter cutoffs /
   horizon emptiness / ON_DEMAND orderability against the request clock and
   must sweep holds first (§10.2). AC-16.8 (window vanishes between two
   HITs) and AC-16.6 (BYPASS never populates) are the sharp edges. Never
   cache anything computed from an overridden clock or weather.
2. **The aspect perturbing v1.** The bridge must be invisible: no argument
   mutation, no exception translation, effects only after success, and the
   80-suite is the detector — run `scripts/gate.sh` after wiring it, plus
   AVAIL-009 (`DRONE` 400) and the reservation-schema rows specifically.
   If any v1 IT flakes, the aspect is guilty until proven otherwise.
3. **Threshold race double-snapshots.** Two mutations crossing 25 together
   must yield exactly one MUTATION_THRESHOLD snapshot (G15 claim). Also
   note the counter row is the **last** lock in the canonical order (§5.3)
   — a snapshot builder that re-reads counters must do so in the same
   transaction *after* the claim, and must not touch rows outside its
   (store, date) scope or it serializes unrelated stores.

---

## Cross-WP definition of done

1. `mvn -q package` green (unit tests included).
2. `scripts/gate.sh` → frozen v1 80/80.
3. WP's own curl checklist executed and pasted into the PR.
4. `scripts/gate.sh extended` green for all tiers QA has landed so far.
5. `tools/prd_gap_analysis.py` — every new decision-table row traces to
   exactly one PRD AC (QA owns rows; engineering owns not breaking trace).
6. No diff in any TECH-SPEC §11 frozen file (`git diff --stat` on the list
   is part of review).
