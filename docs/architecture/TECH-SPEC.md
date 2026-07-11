# FreshSlot 2.0 — Technical Specification

**Author:** Principal Engineering | **Status:** Approved for implementation
**Inputs:** BRIEF (10 constraints), PRDs 01–16 (rev 1.0), the existing v1
implementation under `src/main/java`, `docs/CONTRACT.md`.

This document is the single technical source of truth for the 2.0 build.
Senior engineers implement it verbatim; deviations go through the EM. The
execution order lives in [WORK-PACKAGES.md](WORK-PACKAGES.md); the canonical
seed dataset in [SEED-DATA.md](SEED-DATA.md).

---

## 0. Ground rules inherited from v1 (restated, binding)

1. **v1 is frozen.** No file listed in §11 changes, except the explicitly
   additive ones. After every work package, `scripts/gate.sh` (80/80) passes.
2. **Layering.** `domain/` has no Spring-web or JPA imports; `application/`
   owns transactions; `api/` is thin controllers + wire DTOs; `persistence/`
   is entities + repositories. New code matches the existing comment density.
3. **Concurrency.** Every shared-capacity consumption is a *conditional
   atomic UPDATE* — never read-modify-write. Every ledger row is created
   OUTSIDE the booking transaction (the `CapacityLedger.prepare` /
   `consume` two-phase pattern; its javadoc explains the pool-starvation
   failure this prevents: a `REQUIRES_NEW` insert nested inside an open
   booking transaction holds two pooled connections at once and a loaded
   pool deadlocks against itself). §5 defines the 2.0 generalization.
4. **Determinism.** Every time rule reads `RequestClock`; every weather rule
   reads the new `RequestWeather` (§7). No background threads (§8 justifies).

---

## 1. Design rulings

The PRDs are internally consistent to a high standard, but implementation
forces a handful of decisions the text leaves open or in tension. Each ruling
below is resolved the way the R-7a precedence chain and BRIEF constraints
imply. **PRDs are not edited**; QA and PM should treat these as the
implementation's binding interpretation.

**DR-1 — Pool-gated grids end at 20:00 (start hours 08..19).**
R-7c clips pool commitments to the 08:00–20:00 grid and AC-7.6 treats an hour
bucket starting at 20:00 as off-grid ("turnaround falls at 20:00 commits
nothing"). A window whose *own* covered hour committed nothing would evade
R-7g's no-overbooking guarantee, which is not permitted. Therefore the four
pool-gated types sell only windows whose covered hours all lie in the
**pool-hour domain {08, 09, …, 19}** (i.e. every window ends ≤ 20:00):
DRONE_DELIVERY and RX_DELIVERY start hours 08..19 (12/day maximum, before
per-type envelopes), ON_DEMAND's six 2-hour windows end at 20:00, AUTO_CARE
spans end ≤ 20:00 (already explicit in R-11b). The **v1 pair keeps its frozen
13-start day (08..20)** on both v1 and v2 surfaces — DELIVERY/PICKUP have no
pool gate, so nothing forces the clip, and PRD 1's "13 windows" is pinned.

**DR-2 — v2 DELIVERY/PICKUP windows bind to the store's OWN ZIP ledger.**
The v1 ledger is keyed per (date, customer-zip, type, hour); a store serves
several ZIPs. `w2-<storeId4>-…-DELIVERY-<HHmm>` carries no ZIP, so a store's
v2 DELIVERY/PICKUP window maps to exactly one v1 slot:
`slot-<date>-<store.zip>-<TYPE>-<HH>` (the store fulfils from one dock).
R-7i holds: v2 reads/consumes that same ledger, capacity 3 / flash 1.
Consequences: (a) a v2 booking for a customer in 10011 via store-0101
consumes the 10001 ledger; (b) v1 mutations on *any* ZIP a store owns (R-6c
resolution) still trigger the R-16d eviction and the R-15b mutation counter —
eviction may be conservative (extra MISS, never staleness), which the PRD
permits; (c) snapshots record the store-zip ledger windows for the v1 pair.

**DR-3 — The controlled-RX trio evaluates at the rx-compliance position.**
R-9d says so explicitly, including its horizon clause: a controlled booking
3 days out emits `HORIZON_EXCEEDED` *from the rx-compliance stage* — meaning
blackout/cutoff/weather-stage failures on the same request pre-empt it, and
the ordinary tier-horizon check at the horizon stage has already passed
(controlled ⇒ 2 ≤ both tier horizons, so the stage placement is observable
only through gate-ordering ACs like AC-7.7). `RX_RESCHEDULE_FORBIDDEN` also
evaluates at rx-compliance: a controlled reschedule onto a blackout date
answers `BLACKOUT_DATE` (earliest gate wins, per the chain); AC-9.5's "even
to the same day one hour later" is unaffected because such targets fail no
earlier gate.

**DR-4 — Unfiltered AUTO_CARE availability carries no `fees` block.**
R-14c says every availability window carries fees; R-11a prices only
`serviceCode`s. An unfiltered AUTO_CARE listing (R-11f) is a per-hour
*capacity view*, not a priceable offer — its windows omit `fees`. With
`serviceCode` present, every listed start hour carries the menu price as
`{baseFee = menu, surgeFee = "0.00", totalFee = menu}` for both tiers.

**DR-5 — Idempotency scope is (concrete request path, key).**
"(route, key)" is implemented as the exact request path, so
`/v2/holds/hold-a/confirm` and `/v2/holds/hold-b/confirm` are distinct
scopes (safer than route-template scoping; PRD 12's per-route edge case is
satisfied a fortiori). A concurrent duplicate that arrives while the first
execution is still in flight (key row `PENDING`) answers 409
`IDEMPOTENCY_CONFLICT` — the PRD defines replay only for *completed*
outcomes; failing closed is the only answer with zero double-side-effect
risk. QA replays sequentially, so this surfaces only under races.

**DR-6 — Waitlist DELETE retains the row.** Entry status becomes
`CANCELLED`; repeated DELETE is a 204 no-op; `GET /v2/waitlist/{id}` still
returns the entry (status, no `position` — R-13e drops position for any
non-ACTIVE status). Unknown ids remain 404 `WAITLIST_NOT_FOUND`.

**DR-7 — v2 reservations are a new table with id prefix `res2-`.** §4.6
justifies. v1 ids are not readable via `/v2/reservations/{id}` nor vice
versa; each surface answers 404 for the other's ids.

**DR-8 — R-2e vs R-5d.** The deliberate PRD 2/PRD 5 contradiction (BRIEF
constraint 8) is resolved as v1 already resolves it: blackout wins. All v2
code paths inherit this through the chain (blackout stage precedes cutoff).

**DR-9 — `U(w)` reads as a per-hour maximum.** Writes are always per hour
(that is what the guards enforce); the read-side aggregate in R-7d/R-10e is
`U(w) = max{ committed(h) : h ∈ hours(w) }` where `hours(w)` is the window's
own covered hours (not its turnaround). AC-10.7's arithmetic confirms this
reading (returns from 10:00–12:00 land *in* hour 12, raising the 12:00–14:00
window's `U`).

**DR-10 — Weather fields appear on every DRONE_DELIVERY availability
response.** `weather` is the effective condition for the request;
`grounded` is `true` only when the queried date is today in the store's zone
*and* the condition is in the grounding set. Future-date listings show the
condition with `grounded: false` (nothing is forecast, per R-8e).

**DR-11 — `HOLD_ALREADY_CONFIRMED` maps to HTTP 409** (AC-12.9 names the
code without a status; 409 matches the house convention for state
conflicts). `HOLD_EXPIRED` is 410 as pinned by R-12c.

**DR-12 — Fees render as strings with exactly two decimals** (`"7.99"`,
`"0.00"`). All fee math is integer cents in code; serialization is
`cents/100` formatted `#.00`. This pins the wire bytes against Jackson
float drift, same philosophy as the v1 timestamp strings.

**DR-13 — Reschedule of a v2 reservation created from a hold re-quotes per
R-14d**; the hold linkage (`holdId`) is provenance only and never changes
semantics after confirm.

---

## 2. The v2 REST surface

### 2.1 Conventions

- Error envelope: unchanged — `{"error":{"code":"…","message":"…"}}` via the
  existing `ApiExceptionHandler` (untouched; new codes flow through new
  `DomainException` factories).
- All v2 window times, cutoffs, horizons: **store's timezone** (R-6g),
  derived from the store ZIP via the existing `ZipZones`.
- Window id: `w2-<storeId4>-<yyyyMMdd>-<TYPE>-<HHmm>` (R-6h), e.g.
  `w2-0460-20260715-ON_DEMAND-1000`. `<storeId4>` is the 4-digit tail of
  `store-NNNN`. Parse failure at the existence gate → 404 `SLOT_NOT_FOUND`.
- `tier` query param / `customerTier` body field: `STANDARD` | `PREMIUM`;
  absent on reads defaults `STANDARD`; anything else 400 `VALIDATION_ERROR`.
- `Idempotency-Key` header (format `[A-Za-z0-9_-]{1,64}`) honored on the four
  POSTs of R-12e; malformed → 400 `VALIDATION_ERROR` before anything else.
- `X-Test-Clock` (existing) and `X-Test-Weather` (§7) honored in the
  `test-clock` profile on every v2 endpoint; both force `X-Cache-Status:
  BYPASS` on availability reads.

### 2.2 Error-code table (complete v2 vocabulary)

| code | HTTP | introduced by |
|---|---|---|
| VALIDATION_ERROR | 400 | v1 (reused) |
| SLOT_NOT_FOUND | 404 | v1 (reused; also v2 window existence) |
| RESERVATION_NOT_FOUND | 404 | v1 (reused) |
| RESERVATION_CANCELLED | 409 | v1 (reused) |
| SLOT_FULL | 409 | v1 (reused; v2 capacity gate) |
| CUTOFF_PASSED | 422 | v1 (reused; per-type cutoffs) |
| HORIZON_EXCEEDED | 422 | v1 (reused; per-type overrides) |
| BLACKOUT_DATE | 422 | v1 (reused) |
| STORE_NOT_FOUND | 404 | PRD 6 |
| OUT_OF_AREA | 404 | PRD 6 |
| SERVICE_NOT_OFFERED | 422 | PRD 6 |
| STORE_CLOSED | 422 | PRD 6 |
| POOL_EXHAUSTED | 409 | PRD 7 |
| CROSS_TYPE_RESCHEDULE | 422 | PRD 7 |
| PAYLOAD_EXCEEDED | 422 | PRD 8 |
| OUT_OF_RANGE | 422 | PRD 8 |
| WEATHER_GROUNDED | 422 | PRD 8 |
| RX_LIMIT | 409 | PRD 9 |
| RX_RESCHEDULE_FORBIDDEN | 422 | PRD 9 |
| HOLD_NOT_FOUND | 404 | PRD 12 |
| HOLD_EXPIRED | 410 | PRD 12 |
| HOLD_ALREADY_CONFIRMED | 409 | PRD 12 (DR-11) |
| IDEMPOTENCY_CONFLICT | 409 | PRD 12 |
| WINDOW_NOT_FULL | 409 | PRD 13 |
| WAITLIST_FULL | 409 | PRD 13 |
| ALREADY_WAITLISTED | 409 | PRD 13 |
| WAITLIST_NOT_FOUND | 404 | PRD 13 |
| SNAPSHOT_NOT_FOUND | 404 | PRD 15 |

New constants are **appended** to the existing `ErrorCode` enum with new
`DomainException` factories (additive change, §11).

### 2.3 Store catalog reads (PRD 6)

**`GET /v2/stores`** → 200

```json
{ "stores": [ <StoreView>, … ] }   // ordered by numeric store id
```

**`GET /v2/stores/{id}`** → 200 `StoreView` | 404 `STORE_NOT_FOUND`

```json
StoreView = {
  "storeId": "store-0460",
  "name": "Chicago Loop",
  "zip": "60601",
  "lat": 41.8858,                    // JSON number, 4 dp as seeded
  "lon": -87.6229,
  "timezone": "America/Chicago",     // derived from store zip via R-2c
  "capabilities": ["DELIVERY","PICKUP","DRONE_DELIVERY","RX_DELIVERY","ON_DEMAND","AUTO_CARE"],
  "servedZips": ["60601","60606","60611"],
  "hours": {                          // effective day-of-week hours
    "MONDAY":    {"open":"07:00","close":"22:00"},
    "…":         {},
    "SUNDAY":    {"open":"09:00","close":"19:00"}
  },
  "holidayOverrides": [
    {"date":"2026-12-24","closed":false,"open":"08:00","close":"16:00"},
    {"date":"2026-09-07","closed":true,"open":null,"close":null}   // store-0850 only
  ]
}
```

**`GET /v2/stores/resolve?zip=&serviceType=`** → 200 `StoreView` (R-6c:
servedZips ∧ capability, lowest numeric id wins) | 404 `OUT_OF_AREA` |
400 `VALIDATION_ERROR` (bad zip / unknown type incl. `DRONE`).
`serviceType` here accepts the full six-name v2 catalog only.

### 2.4 Availability (PRDs 6, 7, 8, 10, 11, 14, 16)

**`GET /v2/stores/{id}/availability?date=&serviceType=[&tier=][&serviceCode=]`**
**`GET /v2/availability?zip=&date=&serviceType=[&tier=][&serviceCode=]`**
(the second resolves per R-6c then behaves identically; 404 `OUT_OF_AREA`
when no store qualifies)

Response 200 (always 200 for well-formed queries — empty-not-error carries
over from AC-1.3):

```json
{
  "storeId": "store-0460",
  "date": "2026-07-15",
  "serviceType": "DRONE_DELIVERY",
  "tier": "STANDARD",
  "timezone": "America/Chicago",
  "blackout": false,                  // PRD 5 calendar flag (both flags may be true, R-6e)
  "storeClosed": false,               // full-day holiday closure flag
  "weather": "CLEAR",                 // DRONE_DELIVERY responses only (DR-10)
  "grounded": false,                  // DRONE_DELIVERY responses only
  "windows": [
    {
      "windowId": "w2-0460-20260715-DRONE_DELIVERY-0900",
      "date": "2026-07-15",
      "startTime": "09:00",
      "endTime": "10:00",
      "serviceType": "DRONE_DELIVERY",
      "capacity": 2,                  // effective bound: min(C, P − U) at compute time
      "remaining": 2,                 // R-7d
      "limitingFactor": "NONE",       // always NONE on listed windows (remaining > 0)
      "cutoffAt": "2026-07-15T13:30:00Z",   // ISO-8601 instant (offset form), per-type rule
      "serviceCode": "FULL_DETAIL",   // AUTO_CARE filtered listings only
      "fees": {                       // omitted only for unfiltered AUTO_CARE (DR-4); WP4+
        "baseFee": "9.99",
        "surgeFee": "0.00",           // non-zero only for ON_DEMAND
        "totalFee": "9.99",
        "currency": "USD"
      }
    }
  ]
}
```

Headers: `X-Cache-Status: HIT|MISS|BYPASS` on every response (R-16f).

Listing semantics, in order:
1. Validation: date ISO, zip 5-digit (resolve form), serviceType ∈ six-name
   catalog, tier recognized, `serviceCode` only with AUTO_CARE and from the
   menu → else 400 `VALIDATION_ERROR`.
2. Unknown store → 404 `STORE_NOT_FOUND`; capability missing → 422
   `SERVICE_NOT_OFFERED` (read-side per AC-6.3).
3. Blackout date → `blackout: true`, zero windows (plus `storeClosed` if
   both, R-6e). Full-day closure → `storeClosed: true`, zero windows.
4. Past date / beyond-max-horizon date → zero windows (AC-1.3 semantics;
   ON_DEMAND: any date ≠ store-local today → zero windows).
5. Window enumeration per type (grid §3), filtered by: store hours
   (entire-window containment), per-type envelope (drone daylight/curfew),
   cutoff at request clock (inclusive), `remaining > 0` (R-7d), same-day
   drone grounding (empty list + `grounded: true`).
6. AUTO_CARE with `serviceCode`: start hours where **every** covered hour has
   `committed < size`. Without: per-hour rows,
   `remaining = size − committed(h)`, no fees (DR-4).

**`GET /v2/capacity/{windowId}`** → 200 (never cutoff-filtered; mirror of
v1 `/v1/capacity`)

```json
{
  "windowId": "w2-0460-20260715-RX_DELIVERY-1400",
  "storeId": "store-0460", "date": "2026-07-15", "serviceType": "RX_DELIVERY",
  "capacity": 2,            // min(C, P − U) effective bound (snapshot semantics, R-15a)
  "booked": 1,              // active reservations + unexpired holds
  "activeHolds": 1,
  "remaining": 1,
  "limitingFactor": "POOL", // POOL | CAPACITY | NONE (R-7e)
  "waitlistDepth": 0
}
```
Errors: malformed/off-grid id 404 `SLOT_NOT_FOUND`; blackout date 404
`SLOT_NOT_FOUND` (AC-3.7 discipline); unknown store 404 `STORE_NOT_FOUND`;
type not offered 422 `SERVICE_NOT_OFFERED`. Reads bypass the cache (only
availability + catalog reads are cached, R-16a).

### 2.5 Pools (PRD 7)

**`GET /v2/stores/{id}/pools?date=`** → 200

```json
{
  "storeId": "store-0460", "date": "2026-07-15",
  "pools": [
    {
      "poolType": "DRONE", "size": 3,
      "committed": 2,                       // peak concurrent unit-commitments over hours
      "committedByHour": {"08": 0, "09": 1, "…": 0, "19": 2},
      "availableByHour": {"08": 3, "09": 2, "…": 3, "19": 1}
    },
    { "poolType": "DRIVER", "size": 8, "committed": 0, "committedByHour": {…}, "availableByHour": {…} }
  ]
}
```
Hour keys are the pool-hour domain `"08"…"19"` (DR-1). Pools listed for every
pool type the store's capabilities imply, plus DRIVER always (R-7b). Never
cached; sweeps expired holds first (§8). Errors: 404 `STORE_NOT_FOUND`,
400 `VALIDATION_ERROR`.

### 2.6 v2 reservations (PRDs 7–11, 14)

**`POST /v2/reservations`** → 201 | chain errors (§6)

Request (union; per-type field legality is the *validation* stage — alien
fields → 400 `VALIDATION_ERROR` per R-10h/R-11h):

```json
{
  "windowId": "w2-0202-20260715-DRONE_DELIVERY-1000",
  "customerId": "cust-42",              // required, [A-Za-z0-9_-]{1,64}
  "customerTier": "STANDARD",           // required, recognized (AC-5.10 discipline)
  "payloadLbs": 4.20,                   // DRONE only: required, >0, ≤2dp
  "dropoffLat": 42.3505,                // DRONE only: required, [-90,90]
  "dropoffLon": -71.0763,               // DRONE only: required, [-180,180]
  "rxRef": "rx_7f3a",                   // RX only: required, [A-Za-z0-9_-]{1,32}
  "controlled": false,                  // RX only: optional, default false
  "idVerificationRequired": true,       // RX only: optional, default true
  "signatureRequired": true,            // RX only: server-set true; sending false → 400
  "serviceCode": "BRAKE_SERVICE"        // AUTO_CARE only: required, from menu
}
```

Response 201 (`V2ReservationView`):

```json
{
  "reservationId": "res2-<uuid>",
  "windowId": "w2-0202-20260715-DRONE_DELIVERY-1000",
  "storeId": "store-0202", "date": "2026-07-15",
  "serviceType": "DRONE_DELIVERY",
  "startTime": "10:00", "endTime": "11:00",     // AUTO_CARE end = start + duration
  "timezone": "America/New_York",
  "customerId": "cust-42", "customerTier": "STANDARD",
  "status": "CONFIRMED",
  "rescheduledFrom": null,                       // previous windowId after a move (R-4c)
  "holdId": null,                                // provenance when created via confirm
  "payloadLbs": 4.20, "dropoffLat": 42.3505, "dropoffLon": -71.0763,  // type fields echoed;
  "rxRef": "…", "controlled": false,                                   // absent for other types
  "idVerificationRequired": true, "signatureRequired": true,
  "serviceCode": "…",
  "fees": {"baseFee":"9.99","surgeFee":"0.00","totalFee":"9.99","currency":"USD"},  // frozen (R-14d)
  "createdAt": "2026-07-14T15:00:00Z", "updatedAt": "2026-07-14T15:00:00Z"
}
```
Never any R-9e never-list field, anywhere.

**`GET /v2/reservations/{id}`** → 200 view | 404 `RESERVATION_NOT_FOUND`
(v1 `res-` ids answer 404 here, DR-7).

**`PUT /v2/reservations/{id}/reschedule`** body `{"newWindowId": "…"}` →
200 moved-or-no-op view. Chain per §6 with the **reservation's** stored tier
and stored type fields (R-8h); type lock first (`CROSS_TYPE_RESCHEDULE`
422); controlled RX → 422 `RX_RESCHEDULE_FORBIDDEN` at rx-compliance (DR-3);
same-window no-op detected before target validation (R-4d carries over);
preserve-on-failure all-or-nothing (R-4b; §5.4); success re-quotes fees
(R-14d). Errors: 404 `RESERVATION_NOT_FOUND`, 409 `RESERVATION_CANCELLED`,
plus any chain code.

**`DELETE /v2/reservations/{id}`** → 204, idempotent, releases every
committed unit-hour + window unit exactly once (R-7c), routes freed capacity
through waitlist promotion (§9) before anything reaches the open market.
404 `RESERVATION_NOT_FOUND` for unknown ids (AC-4.11 discipline).

### 2.7 Holds (PRD 12)

**`POST /v2/holds`** → 201. Request = reservation request (§2.6) with the
same per-type rules; works for **all six** types (DELIVERY/PICKUP consume the
v1 ledger per R-7i/DR-2). Full chain validation (§6), immediate consumption.

```json
{
  "holdId": "hold-<uuid>",
  "kind": "CART",                       // CART | PROMOTION (waitlist-created)
  "windowId": "…", "storeId": "…", "date": "…", "serviceType": "…",
  "status": "ACTIVE",                   // ACTIVE | CONFIRMED | EXPIRED | CANCELLED
  "customerId": "…", "customerTier": "…",
  "…type fields echoed as in §2.6…",
  "fees": { … },                        // frozen at hold creation (R-14d)
  "createdAt": "2026-07-14T15:00:00Z",
  "expiresAt": "2026-07-14T15:10:00Z",  // createdAt + 600 s (900 s for PROMOTION), request clock
  "reservationId": null                 // set on confirm
}
```

**`GET /v2/holds/{id}`** → 200 view (status computed against request clock:
an ACTIVE row past `expiresAt` reads — and is transitioned to — `EXPIRED`,
§8) | 404 `HOLD_NOT_FOUND`.

**`POST /v2/holds/{id}/confirm`** → 201 `V2ReservationView`. Succeeds iff
`now ≤ expiresAt` (inclusive). **No availability gates re-run** (R-12b);
capacity transfers with zero observable movement (§5.5). Errors: 404
`HOLD_NOT_FOUND`, 410 `HOLD_EXPIRED`, 409 `HOLD_ALREADY_CONFIRMED` (repeat
confirm without an Idempotency-Key). Confirm of a deleted (CANCELLED) hold
answers 410 `HOLD_EXPIRED` — released is released; the 410 "gone" family
matches R-12c's intent.

**`DELETE /v2/holds/{id}`** → 204, idempotent, valid on ACTIVE and EXPIRED
alike (release exactly once); 404 only for never-existed ids
(`HOLD_NOT_FOUND` — mirroring AC-4.11's "never report success for a resource
never created").

### 2.8 Waitlists (PRD 13)

**`POST /v2/waitlist`** → 201. Request = reservation request (§2.6) — v2
types only; `DELIVERY`/`PICKUP` → 400 `VALIDATION_ERROR` (R-13a).

```json
{ "waitlistId": "wl-<uuid>", "windowId": "…", "storeId": "…", "date": "…",
  "serviceType": "AUTO_CARE", "serviceCode": "BRAKE_SERVICE",
  "customerId": "…", "status": "ACTIVE", "position": 1,
  "joinedAt": "2026-07-14T15:00:00Z" }
```
Gate order for join (§6, waitlist mode): chain stages 1–8, then fullness —
`remaining(w) > 0` → 409 `WINDOW_NOT_FULL`; depth 10 → 409 `WAITLIST_FULL`;
same (customerId, window) ACTIVE → 409 `ALREADY_WAITLISTED`. Join at/after
cutoff → 422 `CUTOFF_PASSED` (cutoff stage).

**`GET /v2/waitlist/{id}`** → 200 entry; `position` present only while
ACTIVE (1-based among ACTIVE entries by seq); statuses: `ACTIVE`, `PROMOTED`
(promotion hold issued; response then also carries `"holdId"`), `EXPIRED`,
`CANCELLED` (DR-6). 404 `WAITLIST_NOT_FOUND`.

**`DELETE /v2/waitlist/{id}`** → 204, idempotent (DR-6); a departed head
never promotes; positions renumber implicitly (derived, §4.10).

### 2.9 Snapshots (PRD 15)

**`POST /v2/stores/{id}/snapshots?date=`** → 201 full document (also resets
the mutation counter, AC-15.3).
**`GET /v2/stores/{id}/snapshots?date=`** → 200
`{"storeId","date","snapshots":[{"snapshotId","seq","takenAt","trigger"}]}`
(seq ascending, surviving 20 only).
**`GET /v2/stores/{id}/snapshots/{snapshotId}`** → 200 document | 404
`SNAPSHOT_NOT_FOUND`.

Document (stored verbatim as a JSON CLOB at creation; served byte-identical
forever — immutability is by construction):

```json
{
  "snapshotId": "snap-0460-20260715-3",
  "storeId": "store-0460", "date": "2026-07-15", "seq": 3,
  "takenAt": "2026-07-14T15:00:00Z",
  "trigger": "ON_DEMAND_REQUEST",       // or MUTATION_THRESHOLD
  "windows": [
    { "windowId": "w2-0460-20260715-RX_DELIVERY-1400", "serviceType": "RX_DELIVERY",
      "startTime": "14:00", "endTime": "15:00",
      "capacity": 2, "booked": 1, "activeHolds": 1, "remaining": 1,
      "limitingFactor": "NONE", "waitlistDepth": 0 }
    // per (serviceType, window) for every capability incl. DELIVERY/PICKUP
    // (v1-pair rows: ledger capacity semantics, limitingFactor CAPACITY|NONE,
    //  waitlistDepth 0, windows per DR-2). No cutoff filtering. AUTO_CARE
    //  rows are per grid hour: capacity = size, booked = committed(h).
  ],
  "pools": [
    { "poolType": "PHARMACIST", "size": 2,
      "committedByHour": {"08":0, "…":0}, "availableByHour": {"08":2, "…":2} }
    // includes DRIVER (R-7b); numbers verbatim from §2.5
  ]
}
```
RX privacy holds by schema: window rows carry counts only — there is no
field anywhere in the document that can carry a reservation id, customerId,
or rxRef (AC-15.8). Snapshot reads and writes never touch the L2 cache
(R-15e). Generation mechanics in §8.3.

### 2.10 Weather admin (PRD 8)

**`PUT /v2/admin/weather/{storeId}`** body `{"condition":"HIGH_WINDS"}` →
200 `{"storeId","condition","updatedAt"}`; unknown condition → 400
`VALIDATION_ERROR`; unknown store → 404 `STORE_NOT_FOUND`. This mutates the
durable weather source (§7) and synchronously evicts the store's
`DRONE_DELIVERY` availability keys (R-16d).
**`GET /v2/admin/weather/{storeId}`** → 200 same shape (default `CLEAR`).

---

## 3. Window grids per type (normative summary)

All grids are store-local; a window exists only when fully inside the
effective day's hours (holiday override ▸ day-of-week override ▸ default;
R-6e most-specific-wins) *and* its type envelope. Existence failures are 404
`SLOT_NOT_FOUND`; in-grid-but-outside-hours failures are 422 `STORE_CLOSED`
(R-11b's (a)/(b) split generalized to all types).

| type | shape | start hours (grid) | cutoff (inclusive) | horizon | C | pool (turnaround) |
|---|---|---|---|---|---|---|
| DELIVERY (v2 view) | 60 min | 08..20 (v1's 13, DR-2) | start − 2 h | tier 3/7 | ledger 3 (flash 08 = 1) | none |
| PICKUP (v2 view) | 60 min | 08..20 | start − 1 h | tier 3/7 | ledger 3 (flash 08 = 1) | none |
| DRONE_DELIVERY | 60 min | 08..19 ∩ [max(08, dawn), min(19, dusk) − 1] | start − 30 min | tier 3/7 | 2 | DRONE: flight hour + 1 recharge |
| RX_DELIVERY | 60 min | 08..19 | start − 4 h | tier 3/7 (controlled: ≤ 2 at rx stage, DR-3) | 3 | PHARMACIST: 1 hour |
| ON_DEMAND | 120 min even-aligned | 08,10,12,14,16,18 | **end** − 30 min (orderable from 00:00) | today only | 4 | COURIER: 2 window hours + 1 return |
| AUTO_CARE | 60·duration min | 08..(20 − duration) | start − 1 h | tier 3/7 | C = P (SLOT_FULL unreachable) | BAY: every covered hour, no turnaround |

Consequences the numbers force (called out per PM instruction):
- Windows are **store-zone-local**: the same UTC instant can be pre-cutoff in
  Phoenix and past-cutoff in New York; QA decision tables must name the store.
- ON_DEMAND even-hour pairs mean a default Sunday (09:00–19:00) offers
  exactly 10–12, 12–14, 14–16, 16–18 (AC-10.1): 08–10 starts before open,
  18–20 ends after close.
- AUTO_CARE `C = P` means no AUTO_CARE window ledger rows exist at all
  (§4.5): `booked(hour) ≡ committed(hour)` and every space rejection is
  `POOL_EXHAUSTED` structurally, not by convention (AC-11.10 is
  unfalsifiable by construction).
- Dec/Jan drone days are exactly 08:00–17:00 (dawn 08 = grid start); June's
  last drone start is 18:00 (curfew binds, dusk 21:00 doesn't).
- The 2026-12-24 seed override (08:00–16:00) leaves hourly types a last start
  of 15:00 (AC-6.5), ON_DEMAND a last window of 14–16, FULL_DETAIL a last
  start of 13:00 (PRD 11 edge case).

Pool-hour domain: `{08..19}` (DR-1). Turnaround hours falling at/after 20:00
commit nothing (R-7c, AC-7.6).

---

## 4. Database schema

H2 file-backed, `ddl-auto: update` (additive tables only — existing
`reservations`, `slot_capacity`, `blackout_dates` untouched). All new
conditional updates are JPQL/native `@Modifying` queries in repository
interfaces, exactly like `SlotCapacityRepository`. Naming: table prefixes
keep v2 objects unmistakable.

### 4.1 `stores` + children (PRD 6)

```sql
stores (
  store_id      VARCHAR(16) PRIMARY KEY,     -- 'store-0460'
  numeric_id    INT NOT NULL,                -- 460; R-6c lowest-id tiebreak sorts on this
  name          VARCHAR(64) NOT NULL,
  zip           VARCHAR(5)  NOT NULL,
  lat           DECIMAL(8,4) NOT NULL,
  lon           DECIMAL(9,4) NOT NULL
)
store_capabilities ( store_id, service_type VARCHAR(16), PRIMARY KEY (store_id, service_type) )
store_served_zips  ( store_id, zip VARCHAR(5),           PRIMARY KEY (store_id, zip) )
  -- index idx_served_zip (zip): resolve is by zip first
store_hours (
  store_id, day_of_week VARCHAR(9),          -- MONDAY..SUNDAY
  open_time TIME NOT NULL, close_time TIME NOT NULL,
  PRIMARY KEY (store_id, day_of_week)        -- all 7 rows seeded per store
)
store_holiday_overrides (
  store_id, date DATE,
  closed BOOLEAN NOT NULL,
  open_time TIME NULL, close_time TIME NULL, -- null when closed
  PRIMARY KEY (store_id, date)
)
```
Why: resolve (`zip`,`type`) needs an index on served zips + capability join;
hours read whole-store and are memoized in the catalog cache (§10). Timezone
is derived (`ZipZones.zoneFor(store.zip)`), not stored — one source of truth.

### 4.2 `resource_pools` (PRD 7 R-7f — config level)

```sql
resource_pools (
  store_id, pool_type VARCHAR(12),           -- DRONE|COURIER|PHARMACIST|BAY|DRIVER
  size INT NOT NULL,
  PRIMARY KEY (store_id, pool_type)
)
```
Pools are per-(store, date, poolType) in the model (R-7b) but seed-uniform
across dates; this table is the size **configuration**, and `pool_hours`
(next) is the per-date materialization. A capability with no row = size 0 →
every window `POOL_EXHAUSTED` (PRD 7 edge case).

### 4.3 `pool_hours` — THE pool ledger (PRDs 7–11)

```sql
pool_hours (
  store_id   VARCHAR(16),
  date       DATE,
  pool_type  VARCHAR(12),
  hour       SMALLINT,                        -- 8..19 (DR-1)
  size       INT NOT NULL,                    -- copied from resource_pools at row creation
  committed  INT NOT NULL DEFAULT 0,          -- unit-commitments: reservations + unexpired holds
  PRIMARY KEY (store_id, date, pool_type, hour)
)
```
Rows are created lazily by `PoolLedger.prepare(...)` — **outside** the
booking transaction, MERGE-if-missing, one row per needed hour — the exact
`CapacityLedger.RowCreator` pattern. Conditional updates (§5.2) are the only
writers of `committed`. `U(h)` reads = `committed`; `P − U` never negative
because release is guarded. This is a *derived-but-materialized* counter:
the derivation source (reservations + holds rows) exists for audit, but the
counter is authoritative for gating — deriving at gate time would be
read-modify-write, which constraint 9 forbids.

### 4.4 `v2_window_capacity` — per-window booking cap (DRONE/RX/ON_DEMAND)

```sql
v2_window_capacity (
  window_id  VARCHAR(48) PRIMARY KEY,         -- the w2- id
  store_id   VARCHAR(16) NOT NULL,
  date       DATE NOT NULL,
  service_type VARCHAR(16) NOT NULL,
  capacity   INT NOT NULL,                    -- C: 2 / 3 / 4 per R-7d
  booked     INT NOT NULL DEFAULT 0,          -- active reservations + unexpired holds
  INDEX idx_v2wc_store_date (store_id, date)
)
```
Why a separate table from `slot_capacity`: the v1 ledger's shape and javadoc
are frozen; v2 windows have different ids, caps, and index needs.
**AUTO_CARE gets no rows here** (C = P; §3). **DELIVERY/PICKUP get no rows
here** — they consume `slot_capacity` via the untouched `CapacityLedger`
(R-7i, DR-2).

### 4.5 `v2_reservations` (DR-7: new table, not reuse)

Reuse of the v1 `reservations` table was considered and **rejected**:
(1) `ReservationEntity` is frozen — adding 12 nullable columns means editing
a frozen file and re-verifying every pinned v1 response against a mutated
entity; (2) v1 rows must stay invisible to `/v2/reservations/{id}` and vice
versa (different wire contracts, different id prefixes) — one table would
force a discriminator into frozen v1 queries; (3) v2 rows carry per-type
fields, fee blocks, and hold provenance that would be permanently NULL noise
on the hot v1 path. Two tables, one ledger (R-7i) is the PRDs' own model.

```sql
v2_reservations (
  reservation_id  VARCHAR(48) PRIMARY KEY,    -- 'res2-<uuid>'
  window_id       VARCHAR(48) NOT NULL,
  store_id        VARCHAR(16) NOT NULL,
  date            DATE NOT NULL,
  service_type    VARCHAR(16) NOT NULL,
  customer_id     VARCHAR(64) NOT NULL,
  customer_tier   VARCHAR(16) NOT NULL,
  status          VARCHAR(16) NOT NULL,       -- CONFIRMED | CANCELLED
  rescheduled_from VARCHAR(48) NULL,
  hold_id         VARCHAR(48) NULL,           -- provenance when confirmed from a hold
  payload_lbs     DECIMAL(6,2) NULL,          -- DRONE
  dropoff_lat     DECIMAL(10,6) NULL,         -- DRONE (request precision preserved)
  dropoff_lon     DECIMAL(10,6) NULL,
  rx_ref          VARCHAR(32) NULL,           -- RX (opaque; never in snapshots)
  controlled      BOOLEAN NULL,
  id_verification_required BOOLEAN NULL,
  signature_required BOOLEAN NULL,
  service_code    VARCHAR(24) NULL,           -- AUTO_CARE
  base_fee_cents  INT NOT NULL, surge_fee_cents INT NOT NULL, total_fee_cents INT NOT NULL,
  created_at TIMESTAMP NOT NULL, updated_at TIMESTAMP NOT NULL,
  version BIGINT NOT NULL,                    -- optimistic lock, as v1
  INDEX idx_v2res_window (window_id),
  INDEX idx_v2res_store_date (store_id, date)
)
```
Status stays the two-value v1 lifecycle (PRD 4 applies from confirm, R-12b).
Cancel uses a conditional transition
(`UPDATE … SET status='CANCELLED' WHERE reservation_id=? AND
status='CONFIRMED'`, rowcount 1 ⇒ this caller performs the release) so
release-exactly-once holds even under concurrent double-DELETE.

### 4.6 `holds` (PRD 12, 13)

```sql
holds (
  hold_id        VARCHAR(48) PRIMARY KEY,     -- 'hold-<uuid>'
  kind           VARCHAR(12) NOT NULL,        -- CART | PROMOTION
  window_id      VARCHAR(48) NOT NULL,
  store_id       VARCHAR(16) NOT NULL,
  date           DATE NOT NULL,
  service_type   VARCHAR(16) NOT NULL,
  status         VARCHAR(12) NOT NULL,        -- ACTIVE | CONFIRMED | EXPIRED | CANCELLED
  customer_id    VARCHAR(64) NOT NULL,
  customer_tier  VARCHAR(16) NOT NULL,
  …the same nullable per-type columns as v2_reservations…,
  base_fee_cents INT NOT NULL, surge_fee_cents INT NOT NULL, total_fee_cents INT NOT NULL,
  created_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,              -- created + 600 s (CART) / 900 s (PROMOTION), request clock
  reservation_id VARCHAR(48) NULL,            -- set by confirm
  waitlist_id    VARCHAR(48) NULL,            -- PROMOTION provenance
  INDEX idx_holds_window_status (window_id, status),
  INDEX idx_holds_store_date_status (store_id, date, status),
  INDEX idx_holds_expiry (status, expires_at) -- the sweep index
)
```
DELIVERY/PICKUP holds store the mapped v1 `slot_id` in `window_id`'s
companion column? No — window_id stays the `w2-` id; the v1 slot id is
recomputed from it (pure function, DR-2). All status transitions are
conditional updates (§5.5, §8.1) — exactly-once release is a rowcount check,
never an if-then-write.

### 4.7 `waitlist_entries` + `waitlist_windows` (PRD 13)

```sql
waitlist_windows (                             -- one row per window ever waitlisted
  window_id     VARCHAR(48) PRIMARY KEY,
  active_count  INT NOT NULL DEFAULT 0,        -- guard: < 10
  total_joined  BIGINT NOT NULL DEFAULT 0      -- monotonic seq source (FIFO order)
)
waitlist_entries (
  waitlist_id   VARCHAR(48) PRIMARY KEY,       -- 'wl-<uuid>'
  window_id     VARCHAR(48) NOT NULL,
  store_id      VARCHAR(16) NOT NULL,
  date          DATE NOT NULL,
  service_type  VARCHAR(16) NOT NULL,
  seq           BIGINT NOT NULL,               -- from total_joined; FIFO = ascending seq
  status        VARCHAR(12) NOT NULL,          -- ACTIVE | PROMOTED | EXPIRED | CANCELLED
  customer_id   VARCHAR(64) NOT NULL,
  customer_tier VARCHAR(16) NOT NULL,
  …the same nullable per-type columns…,
  hold_id       VARCHAR(48) NULL,              -- the promotion hold once PROMOTED
  joined_at     TIMESTAMP NOT NULL,
  UNIQUE (window_id, seq),
  INDEX idx_wl_window_status (window_id, status)
)
```
Positions are **derived** at read time (`1 + count(ACTIVE with smaller
seq)`), so leaving compacts positions with zero renumbering writes (R-13e).
Depth and duplicate guards are atomic (§5.6).

### 4.8 `rx_active_controlled` (PRD 9 R-9d)

```sql
rx_active_controlled (
  customer_id VARCHAR(64) PRIMARY KEY,
  holder_kind VARCHAR(12) NOT NULL,            -- HOLD | RESERVATION
  holder_id   VARCHAR(48) NOT NULL
)
```
The one-active-controlled-order allowance as a capacity-1 conditional
counter: acquire = single-statement MERGE-when-absent (rowcount 0 →
`RX_LIMIT`); transfer on confirm = guarded UPDATE on `holder_id`; release on
cancel/expiry = guarded DELETE on `holder_id` (exactly once). Cross-store by
construction (no store column). If acquire fails, the service checks whether
the current holder is an expired-but-unswept hold, sweeps it (§8.1), and
retries **once**.

### 4.9 `idempotency_records` (PRD 12 R-12e)

```sql
idempotency_records (
  route         VARCHAR(128),                  -- concrete request path (DR-5)
  idem_key      VARCHAR(64),
  body_sha256   CHAR(64) NOT NULL,             -- hash of raw request bytes
  state         VARCHAR(12) NOT NULL,          -- PENDING | COMPLETE
  status_code   INT NULL,
  response_body CLOB NULL,                     -- stored verbatim; replayed byte-identical
  created_at    TIMESTAMP NOT NULL,
  expires_at    TIMESTAMP NOT NULL,            -- created + 86 400 s, request clock
  PRIMARY KEY (route, idem_key)
)
```
Flow (in `IdempotencyService`, wrapping the four POST handlers):
1. Validate key format (400 before anything).
2. Atomic claim: `INSERT … PENDING` in its own short transaction (two-phase
   discipline — never inside the booking tx). PK collision → load row:
   expired → guarded DELETE + re-claim; PENDING → 409 `IDEMPOTENCY_CONFLICT`
   (DR-5); COMPLETE + hash mismatch → 409 `IDEMPOTENCY_CONFLICT`; COMPLETE +
   hash match → replay stored status/body verbatim, zero side effects.
3. Execute the operation. 2xx/4xx outcome → UPDATE row to COMPLETE with
   status + body. 5xx/unexpected → DELETE the PENDING row (5xx never stored).
Expired keys are purged lazily on collision, not by a sweeper.

### 4.10 `capacity_snapshots` + `store_date_meta` (PRD 15)

```sql
capacity_snapshots (
  snapshot_id  VARCHAR(48) PRIMARY KEY,        -- 'snap-<storeId4>-<yyyyMMdd>-<seq>'
  store_id     VARCHAR(16) NOT NULL,
  date         DATE NOT NULL,
  seq          INT NOT NULL,
  taken_at     TIMESTAMP NOT NULL,
  trigger_kind VARCHAR(24) NOT NULL,           -- ON_DEMAND_REQUEST | MUTATION_THRESHOLD
  document     CLOB NOT NULL,                  -- the JSON, serialized once, immutable
  UNIQUE (store_id, date, seq)
)
store_date_meta (                              -- one row per (store, date) with any v2/v1 churn
  store_id  VARCHAR(16),
  date      DATE,
  mutations INT NOT NULL DEFAULT 0,            -- the every-25 counter
  last_seq  INT NOT NULL DEFAULT 0,            -- snapshot seq allocator (never resets, R-15d)
  PRIMARY KEY (store_id, date)
)
```
Retention: after inserting seq S, `DELETE FROM capacity_snapshots WHERE
store_id=? AND date=? AND seq <= S - 20` in the same transaction (newest 20
survive; evicted ids 404).

### 4.11 `weather_state` (PRD 8)

```sql
weather_state ( store_id VARCHAR(16) PRIMARY KEY,
                condition VARCHAR(16) NOT NULL,      -- the closed six-value set
                updated_at TIMESTAMP NOT NULL )
```
Absent row = `CLEAR` (default source). Written only by the admin endpoint.

---

## 5. Concurrency design: guards, lock order, two-phase discipline

### 5.1 The complete conditional-guard inventory

Every shared-capacity invariant is enforced by exactly one guarded UPDATE
(or single-statement MERGE/INSERT); the rowcount is the verdict. This is the
R-7d formula `remaining(w) = max(0, min(C − booked(w), P − U(w)))`
decomposed into independently-enforceable invariants:

| # | invariant | statement (conceptual) | on rowcount 0 |
|---|---|---|---|
| G1 | v1 pair: `booked ≤ C_ledger` | existing `slot_capacity.tryConsume` (`reserved < capacity`) | SLOT_FULL |
| G2 | v1 pair release ≥ 0 | existing `slot_capacity.release` (`reserved > 0`) | no-op |
| G3 | pools: `U(h) ≤ P` per hour | `UPDATE pool_hours SET committed = committed + 1 WHERE …PK… AND committed < size` | POOL_EXHAUSTED (rollback all) |
| G4 | pool release ≥ 0 | `… committed = committed − 1 WHERE …PK… AND committed > 0` | no-op (log; must not happen) |
| G5 | v2 windows: `booked ≤ C` | `UPDATE v2_window_capacity SET booked = booked + 1 WHERE window_id=? AND booked < capacity` | SLOT_FULL |
| G6 | v2 window release ≥ 0 | `… booked = booked − 1 WHERE window_id=? AND booked > 0` | no-op |
| G7 | one active controlled RX per customer | MERGE-when-absent into `rx_active_controlled` | RX_LIMIT |
| G8 | controlled release exactly once | `DELETE … WHERE customer_id=? AND holder_id=?` | no-op |
| G9 | waitlist depth ≤ 10 | `UPDATE waitlist_windows SET active_count = active_count + 1, total_joined = total_joined + 1 WHERE window_id=? AND active_count < 10` | WAITLIST_FULL |
| G10 | one ACTIVE entry per (customer, window) | native `INSERT … SELECT … WHERE NOT EXISTS (ACTIVE same customer+window)` | ALREADY_WAITLISTED |
| G11 | hold expiry releases exactly once | `UPDATE holds SET status='EXPIRED' WHERE hold_id=? AND status='ACTIVE' AND expires_at < :now` | someone else swept |
| G12 | hold confirm exactly once | `UPDATE holds SET status='CONFIRMED', reservation_id=? WHERE hold_id=? AND status='ACTIVE'` (after the inclusive `now ≤ expiresAt` read check) | HOLD_ALREADY_CONFIRMED / HOLD_EXPIRED per current status |
| G13 | hold delete releases exactly once | `UPDATE holds SET status='CANCELLED' WHERE hold_id=? AND status IN ('ACTIVE','EXPIRED') AND …release-not-yet-done…` — modeled as: releases run only on the ACTIVE→(EXPIRED\|CANCELLED) transition, so a DELETE of an already-EXPIRED hold transitions EXPIRED→CANCELLED with **no** release | idempotent 204 |
| G14 | v2 cancel releases exactly once | `UPDATE v2_reservations SET status='CANCELLED' WHERE reservation_id=? AND status='CONFIRMED'` | idempotent 204 |
| G15 | snapshot threshold fires exactly once per crossing | `UPDATE store_date_meta SET mutations = mutations + 1 WHERE …PK…` **then** `UPDATE store_date_meta SET mutations = 0, last_seq = last_seq + 1 WHERE …PK… AND mutations >= 25` — rowcount 1 elects this transaction to take the snapshot | not the 25th; continue |
| G16 | idempotency single execution | PK INSERT of the (route, key) claim row | replay / conflict path (§4.9) |

Note on G13: the release side effect is bound to the *transition out of
ACTIVE*, wherever it happens (expiry sweep G11, delete, or never — confirm
transfers instead of releasing). EXPIRED→CANCELLED and repeat transitions
carry no release. That single rule makes AC-12.3/AC-7.5 unconditional.

### 5.2 Multi-row atomic consumption (the turnaround / AUTO_CARE problem)

A single pool commitment spans several `pool_hours` rows (ON_DEMAND: 3;
AUTO_CARE FULL_DETAIL: 3; DRONE: 2). The consumption algorithm, shared by
every writer (`PoolLedger.applyDelta`):

1. Compute the **commitment plan** in the domain layer
   (`CommitmentPlan.forBooking(type, window, serviceCode)`): the set of
   (poolType, hour) unit-deltas, turnaround included, clipped to {08..19}.
2. For reschedules, merge source-release and target-consume plans into one
   **delta map** `(store, date, poolType, hour) → −1 | +1` (overlapping
   hours net to 0 and touch nothing — moving BRAKE_SERVICE 10:00→11:00
   touches only hours 10 and 12).
3. Apply inside the caller's single booking transaction, **strictly in
   canonical order** (§5.3): each +1 via G3, each −1 via G4.
4. Any G3 rowcount 0 → throw `POOL_EXHAUSTED` → the `TransactionTemplate`
   rolls back every row already updated. All-or-nothing (R-11b, AC-11.4,
   AC-11.8) is the transaction, not compensation logic.

### 5.3 Canonical lock/update order (deadlock freedom)

All row-lock acquisition inside any booking-shaped transaction follows one
global total order:

1. **`pool_hours` rows**, ascending by primary key
   `(store_id, date, pool_type, hour)` — consume and release alike, merged
   into the single sorted pass of §5.2. Never interleave "target hours then
   source hours": two opposing reschedules would deadlock; the merged sorted
   pass cannot.
2. **`v2_window_capacity` rows**, ascending by `window_id` (a reschedule
   touches two).
3. **`slot_capacity` rows**, ascending by `slot_id` (v2 operations on the
   v1 pair; v1 code itself touches only this table and is unaffected).
4. **`rx_active_controlled`**, then **`waitlist_windows`**, then entity rows
   (`holds` / `v2_reservations` / `waitlist_entries` — fresh PKs or
   optimistic-locked, no ordering hazard), then **`store_date_meta`** (G15,
   always last so the mutation counter serializes on the least-contended
   resource).

Rule of thumb for reviewers: **counters lock in table order 1→4 and PK order
within a table; row creation never happens inside the transaction.**

### 5.4 Two-phase discipline (the CapacityLedger template, generalized)

Every entry point does, in order:
1. **Sweep phase** (own short tx, §8.1) — expire lapsed holds for the
   touched (store, date) scope.
2. **Prepare phase** (each in its own short tx via `REQUIRES_NEW`
   row-creators, sequentially, never nested): `PoolLedger.prepare` (MERGE
   pool_hours rows for every hour the delta map touches),
   `WindowLedger.prepare` (MERGE v2_window_capacity row),
   `CapacityLedger.prepare` (v1 pair), `store_date_meta` MERGE,
   `waitlist_windows` MERGE (join path), idempotency claim (§4.9).
   Creating rows for a request the chain later rejects is harmless and
   unobservable — the v1 reschedule path already establishes this pattern.
3. **Booking transaction** (one `TransactionTemplate.execute`, one pooled
   connection): pure chain gates (§6) → guarded counter updates in canonical
   order → entity writes → mutation counter G15 (+ inline snapshot §8.3).
4. **Post-commit**: cache eviction (§10.4) runs after successful commit,
   before the response is written (R-16d "before its own success response").
   Idempotency COMPLETE update (own tx).

### 5.5 Hold confirm without observable movement

Counters count "active reservations + unexpired holds" *as one number*
(`booked`, `committed`). Confirm therefore moves **no counters**: within one
transaction it (a) checks `now ≤ expiresAt` (inclusive), (b) G12-transitions
the hold, (c) inserts the `v2_reservations` row (or, for the v1 pair, the
commitment simply stays where the hold put it in `slot_capacity`),
(d) G7-transfers the controlled-RX allowance `holder_id` when applicable.
`booked`/`committed` are identical before and after — the "no observable gap
or double-count" of R-12b is arithmetic, not timing.

---

## 6. The BookingGate pipeline (PRD 7 R-7a)

One class — `application/v2/BookingGate` — is the **only** implementation of
the 2.0 precedence chain. Callers and modes:

| caller | mode | consumes? |
|---|---|---|
| `POST /v2/reservations` | BOOK | yes (G3/G5/G1 + G7) |
| `POST /v2/holds` | BOOK (hold flavor) | yes |
| `PUT /v2/reservations/{id}/reschedule` | RESCHEDULE (stored tier + stored type fields; type-lock + no-op pre-checks) | delta map |
| `POST /v2/waitlist` | WAITLIST_JOIN (stages 1–8 only, then fullness check) | no capacity; G9/G10 |
| waitlist promotion (§9) | PROMOTE (stages skip cutoff — promotion only fires pre-cutoff by construction; re-runs rx-compliance per PRD 13 edge) | yes |

The stages, in R-7a's exact total order, each throwing the *first* failure:

```
1 existence/validation  VALIDATION_ERROR (shape, tier, per-type field legality,
                        Idempotency-Key format), SLOT_NOT_FOUND (window-id parse,
                        grid membership incl. drone daylight/curfew envelope and
                        AUTO_CARE span-past-20:00), STORE_NOT_FOUND,
                        CROSS_TYPE_RESCHEDULE (R-7h, reschedule only)
2 store-open            STORE_CLOSED (effective hours; entire-window containment;
                        holiday override ▸ DOW ▸ default) — evaluated BEFORE
                        blackout (R-6e's v2 ordering refinement)
3 eligibility           SERVICE_NOT_OFFERED (capability); OUT_OF_AREA (resolve form)
4 blackout              BLACKOUT_DATE (global calendar; DR-8)
5 horizon               HORIZON_EXCEEDED (tier 3/7 in store zone; ON_DEMAND:
                        date ≠ store-local today)
6 cutoff                CUTOFF_PASSED (per-type instant from §3, inclusive
                        boundary; request clock)
7 weather               WEATHER_GROUNDED (DRONE, same-day in store zone,
                        grounding set; RequestWeather §7)
8 payload/range         PAYLOAD_EXCEEDED (payload > 5.00), OUT_OF_RANGE
                        (haversine R=3958.8 mi, HALF_UP to 2 dp, > 10.00)
9 rx-compliance         controlled trio (DR-3): HORIZON_EXCEEDED (> 2 days),
                        RX_RESCHEDULE_FORBIDDEN, RX_LIMIT (G7 — the one gate
                        with a side effect, executed in the booking tx)
10 pool                 POOL_EXHAUSTED (G3 over the commitment plan, §5.2)
11 capacity             SLOT_FULL (G5, or G1 for the v1 pair)
```

Stages 1–8 are pure domain checks (`domain/` code, no Spring-web/JPA);
9–11 execute inside the booking transaction. Gates that don't apply pass
vacuously, so the v1 pair reduces to existence → store-open → eligibility →
blackout → horizon → cutoff → capacity — and **the v1 endpoints never call
BookingGate at all**: `ReservationService`/`BookingRules` are untouched,
byte-for-byte (constraint 1).

Preserve-on-failure: RESCHEDULE mode runs entirely inside one transaction;
any throw rolls back the merged delta map and entity change — both windows'
`U` and `booked` untouched (AC-11.8, R-4b).

---

## 7. Clock and weather injection

- **Clock**: v2 code injects the existing `RequestClock` (untouched). All
  TTLs (`expiresAt`, idempotency expiry, waitlist cutoff-expiry) are
  *instants computed from the request clock* and compared to later requests'
  clocks (PRD 12's "clock pinned backwards" edge is thereby deterministic).
- **Weather**: mirror image of the clock stack, in package `weather/`:
  - `domain/flight/WeatherCondition` — enum of the closed six-value set.
  - `domain/flight/WeatherSource` — interface `WeatherCondition forStore(String storeId)`.
  - `persistence/v2/DatabaseWeatherSource` — reads `weather_state`, absent →
    `CLEAR` (memoized per request; tiny table).
  - `weather/RequestWeather` — the `RequestClock` twin: in the `test-clock`
    profile, `X-Test-Weather: <CONDITION>` overrides the source for that
    request; unknown value → 400 `VALIDATION_ERROR`; without the header (or
    outside the profile) it delegates to `WeatherSource`. Also exposes
    `boolean overridden()` for the cache BYPASS decision (§10.3).
  - Admin endpoint (§2.10) writes the durable source and evicts DRONE keys;
    the test header never touches the cache or the durable state (R-8e,
    R-16f).

---

## 8. Time-driven state without background threads

No scheduler, no `@Async`, no timer threads — deterministic under
`X-Test-Clock` and consistent with the single-process contract. Two
mechanisms replace them:

### 8.1 Hold expiry: lazy on read + sweep on write

- **Lazy on read**: any read that surfaces a hold (`GET /v2/holds/{id}`) or
  hold-derived number first runs the G11 transition for that hold/scope if
  `expires_at < now`. The winner of G11 performs, in the same transaction:
  counter releases (delta map reversal), controlled-RX release (G8),
  waitlist promotion attempt (§9), mutation-counter bump (R-15b
  "first-observed expiry"), and marks the scope for cache eviction
  (post-commit).
- **Sweep on write**: every booking-shaped mutation and every
  availability/pools/capacity/snapshot computation for a (store, date)
  scope first sweeps `idx_holds_expiry` for that scope (own short
  transaction, before the prepare phase — §5.4 step 1).
- R-12c's bar is *observable completeness*: any read at `t > expiresAt`
  reflects the release. Both paths guarantee it because every read that
  could observe the counters sweeps first; G11 makes double-release
  impossible.

### 8.2 Waitlist expiry at cutoff (R-13d)

Purely derived: an ACTIVE entry whose window cutoff `< now` **reads** as
EXPIRED (GET, position math, promotion scans all filter on
`cutoff ≥ now`), and the promotion engine never promotes past cutoff. Rows
are opportunistically transitioned during sweeps; no eager write is needed
for correctness because every consumer applies the filter.

### 8.3 Snapshot trigger (R-15b)

Inside every counted mutation's booking transaction, after the entity
writes: G15's increment-then-claim pair. When the claim returns 1, the same
transaction reads the full (store, date) state (counters + holds + queues —
consistent, same connection), serializes the document, inserts the
`capacity_snapshots` row with `seq = last_seq` (just allocated by the claim
statement), applies retention. Exactly one snapshot per crossing under any
concurrency, because the claim is a conditional atomic update. Manual
snapshots (`POST …/snapshots`) run the same document builder in their own
transaction and reset `mutations = 0` (AC-15.3) — without touching
`last_seq` allocation logic (they claim a seq via
`last_seq = last_seq + 1` unconditionally).

Counted mutations (each calls `MutationTracker.count(storeId, date)` in-tx):
v2 reservation create/cancel, reschedule (once per affected (store, date) —
two calls when dates differ), hold create/confirm/delete/first-observed
expiry, waitlist join/leave/promotion, and v1 create/cancel/reschedule
bridged by the aspect (§10.5) for ZIPs owned by a store.

---

## 9. Waitlist promotion engine (PRD 13)

`WaitlistService.onCapacityFreed(scope)` runs **inside the same transaction
that freed the capacity** (cancel, hold expiry/delete, reschedule-away).
Sequence:

1. Release the delta map (counters go up — but the transaction still holds
   the row locks, so no concurrent booking can observe the interim state).
2. Find waitlisted windows whose arithmetic the freed hours touch (window
   itself + coupled turnaround hours, R-13c) with cutoff still ahead.
3. For each, oldest-ACTIVE-first (`min seq`): re-run BookingGate PROMOTE
   mode targeting the entry's stored fields. AUTO_CARE: the full span must
   fit (G3 on every covered hour) or the entry stays ACTIVE and the hours
   remain open per-hour (AC-13.8, R-13c). Controlled RX: G7 re-claimed; on
   RX_LIMIT the entry is marked EXPIRED with no hold and the scan cascades
   (PRD 13 edge).
4. On success: create the PROMOTION hold (TTL 900 s from the request clock,
   fees frozen now per R-13f), entry → PROMOTED, counters re-consumed —
   net effect on `remaining` is zero, so the freed unit was never publicly
   visible (AC-13.2). Count the promotion mutation.
5. If no entry can take the unit, the release stands and the window lists
   publicly again (queue empty ⇒ open sale, R-13c).

Because release + re-consume share one transaction and the canonical lock
order, a racing direct booking serializes behind the row locks and loses
with its ordinary 409 (PRD 13 edge case). Promotion-hold expiry re-enters
this engine from the sweep (cascade, fresh 900 s each hop, AC-13.3).

---

## 10. L2 cache design (PRD 16)

### 10.1 Instances (Caffeine, in-process, all bounded)

| cache | key (string) | value | TTL (system clock) | max size |
|---|---|---|---|---|
| `v2-availability` | `storeId\|date\|serviceType\|tier\|serviceCodeOrDash` | `DayState` (grid snapshot: every existing window with counts, limitingFactor inputs, fee quote, cutoff instant; plus blackout/closed/weather flags) | 30 s (`expireAfterWrite`) | 8 000 |
| `v2-store-catalog` | `storeId` | `StoreView` materialization | 300 s | 100 |
| `v2-store-resolve` | `zip\|serviceType` | resolved storeId or OUT_OF_AREA marker | 300 s | 1 900 |

Total bound 10 000 entries, size-based eviction (Caffeine default LRU-ish
W-TinyLFU — pressure eviction causes MISSes, never staleness). The
`serviceCode` key segment (`-` when absent) keeps AUTO_CARE's two listing
shapes from colliding; both evict together via prefix matching.

### 10.2 Time rules are never cached (R-16c)

`DayState` stores window *state* (counts, quotes, `cutoffAt` instants,
existence). Serving a HIT re-applies, against the request clock: cutoff
filtering, ON_DEMAND end−30 orderability, horizon-date emptiness. Hold
expiry can never be served stale because **every availability read sweeps
first (§8.1)**; if the sweep transitioned anything, its eviction already
removed the entry and the read proceeds as a MISS.

### 10.3 BYPASS rule and header plumbing

`X-Test-Clock` or `X-Test-Weather` present (test-clock profile) ⇒ the read
neither consults nor populates any cache and answers
`X-Cache-Status: BYPASS`. Plumbing: `V2AvailabilityService` returns
`AvailabilityResult(body, CacheStatus)`; the controller sets the header on
the `ResponseEntity`. No filters, no ThreadLocals. v1 endpoints emit no
header and touch no cache (they don't pass through any v2 code).

### 10.4 Synchronous eviction map (implemented in `cache/V2CacheInvalidator`)

Evictions run post-commit, pre-response (§5.4). "All tiers/serviceCodes" =
prefix scan of `cache.asMap().keySet()` (≤ 8 000 entries; O(n) scans are
micro-seconds and only on writes).

| event | evicted |
|---|---|
| v2 reservation create / cancel | `v2-availability` prefix `store\|date\|type\|` |
| v2 reschedule success | both `store\|date\|type\|` prefixes (source + target) |
| hold create / confirm / delete / first-observed expiry | `store\|date\|type\|` |
| waitlist join / leave / promotion | `store\|date\|type\|` |
| **v1** booking / cancel / reschedule on a ZIP owned by a store (DR-2) | that store's `store\|date\|DELIVERY-or-PICKUP\|` v2 keys — via the bridge aspect (§10.5) |
| weather admin change for a store | every `v2-availability` key `store\|*\|DRONE_DELIVERY\|*` |
| catalog / hours / holiday-override / pool-size config change (seed reload) | store's `v2-store-catalog` key, all `v2-store-resolve` keys naming its ZIPs, and **all** its `v2-availability` keys |

Read-your-writes (R-16e bound 1) follows from single-process + synchronous
eviction ordering; no versioning scheme is needed.

### 10.5 The v1 bridge aspect (zero v1 edits)

`application/v2/bridge/V1MutationBridge` — a Spring AOP `@Aspect` (new file;
`spring-boot-starter-aop` added to the pom, additive) advising the
**untouched** `ReservationService.reserve/reschedule/cancel`:

- `@Around` captures the pre-state it needs (reschedule: old slot id;
  cancel: whether the reservation was CONFIRMED — read-only peek), invokes,
  and on successful return derives `(zip, date, type)` → owning store per
  R-6c. No owning store (v1's virtual ZIPs) → no-op.
- Effects, in a small follow-up transaction: mutation-counter bump(s)
  (R-15b; reschedule counts each affected (store, date) once; repeat
  cancels of already-CANCELLED rows count nothing) and cache eviction.
- The aspect never modifies arguments, return values, or exceptions — v1
  wire behavior is bit-identical; the 80-suite cannot observe it.

---

## 11. What stays untouched (the frozen-v1 gate)

**Byte-for-byte frozen — any diff to these files fails review:**

```
src/main/java/dev/freshslot/service/api/ApiExceptionHandler.java
src/main/java/dev/freshslot/service/api/HealthController.java
src/main/java/dev/freshslot/service/api/ReservationsController.java
src/main/java/dev/freshslot/service/api/SlotsController.java
src/main/java/dev/freshslot/service/api/dto/ApiDtos.java
src/main/java/dev/freshslot/service/application/AvailabilityService.java
src/main/java/dev/freshslot/service/application/CapacityLedger.java
src/main/java/dev/freshslot/service/application/ReservationService.java
src/main/java/dev/freshslot/service/domain/BlackoutCalendar.java
src/main/java/dev/freshslot/service/domain/BookingPolicy.java
src/main/java/dev/freshslot/service/domain/BookingPolicyProperties.java
src/main/java/dev/freshslot/service/domain/BookingRules.java
src/main/java/dev/freshslot/service/domain/CustomerTier.java
src/main/java/dev/freshslot/service/domain/ServiceType.java
src/main/java/dev/freshslot/service/domain/SlotCatalog.java
src/main/java/dev/freshslot/service/domain/SlotId.java
src/main/java/dev/freshslot/service/domain/ZipZones.java
src/main/java/dev/freshslot/service/FreshSlotApplication.java
src/main/java/dev/freshslot/service/persistence/*.java   (all 8 files)
src/main/java/dev/freshslot/service/time/ClockConfig.java
src/main/java/dev/freshslot/service/time/RequestClock.java
```

(`FreshSlotApplication` stays frozen because v2 configuration-properties
registration lives on a new `@Configuration` class in `application/v2/`.)

**Additive-only changes permitted (append, never modify existing lines):**

| file | permitted additions |
|---|---|
| `domain/ErrorCode.java` | new enum constants from §2.2 |
| `domain/DomainException.java` | new static factories for those codes |
| `src/main/resources/application.yaml` | new `freshslot.v2.*` subtree; existing keys untouched |
| `pom.xml` | `com.github.ben-manes.caffeine:caffeine`, `spring-boot-starter-aop` |

**Reused, unmodified, by v2 code:** `RequestClock`, `ZipZones`,
`CapacityLedger` (v1-pair consumption via v2, R-7i), `BlackoutCalendar`,
`CustomerTier`, `DomainException`/`ErrorCode`, `ApiExceptionHandler`
(handles v2 controllers automatically via `@RestControllerAdvice`).

---

## 12. Package layout (new code)

```
dev.freshslot.service
├── domain
│   ├── store        Store, StoreHours, HolidayOverride, StoreCatalogV2 (interface),
│   │                V2ServiceType (six-name enum incl. DELIVERY/PICKUP; parse rejects
│   │                'DRONE' and hyphens by construction), WindowId (w2- parse/format),
│   │                WindowGrid (per-type enumeration + hours containment, §3)
│   ├── pool         PoolType, PoolPolicy (C, P, turnaround per type),
│   │                CommitmentPlan (per-hour delta computation, grid clipping)
│   ├── flight       WeatherCondition, WeatherSource (interface), TwilightTable,
│   │                Haversine (R=3958.8, HALF_UP 2dp), DroneRules (envelope, payload, range)
│   └── v2           V2Policy + V2PolicyProperties (freshslot.v2.* binding),
│                    FeeSchedule, FeeQuote (integer cents; DR-12 rendering),
│                    SurgeSchedule (integer cross-multiplication, R-10e),
│                    AutoCareMenu (serviceCode → duration, priceCents)
├── application.v2   BookingGate, BookingCommand, V2AvailabilityService,
│                    V2ReservationService, HoldService, WaitlistService,
│                    SnapshotService, PoolLedger (+RowCreator), WindowLedger (+RowCreator),
│                    RxLimitLedger, IdempotencyService, MutationTracker,
│                    HoldSweeper, V2Config (@Configuration: props + Caffeine beans)
├── application.v2.bridge   V1MutationBridge (the §10.5 aspect)
├── api.v2           StoresControllerV2, AvailabilityControllerV2, CapacityControllerV2,
│                    ReservationsControllerV2, HoldsController, WaitlistController,
│                    SnapshotsController, WeatherAdminController, dto.V2Dtos
├── persistence.v2   StoreEntity (+capabilities/servedZips element collections),
│                    StoreHoursEntity, StoreHolidayOverrideEntity, ResourcePoolEntity,
│                    PoolHourEntity, V2WindowCapacityEntity, V2ReservationEntity,
│                    HoldEntity, WaitlistWindowEntity, WaitlistEntryEntity,
│                    RxActiveControlledEntity, IdempotencyRecordEntity,
│                    CapacitySnapshotEntity, StoreDateMetaEntity, WeatherStateEntity,
│                    (matching repositories with the §5.1 @Modifying guards),
│                    DatabaseStoreCatalog, DatabaseWeatherSource, V2SeedData
├── cache            V2Caches (named cache holder), V2CacheInvalidator, CacheStatus (enum)
└── weather          RequestWeather
```

Layering check: `domain.*` imports only JDK + `org.springframework.stereotype` /
`boot.context.properties` (matching `BookingRules`/`BookingPolicyProperties`
precedent) — no web, no JPA. All transactions open in `application.v2`.
Controllers never touch repositories.

---

## 13. Configuration additions (`freshslot.v2.*`, additive)

```yaml
freshslot:
  v2:
    stores:            # the R-6f seed catalog (see SEED-DATA.md), list of records
    pools:             # R-7f sizes: DRONE 3, COURIER 6, PHARMACIST 2, BAY 3, DRIVER 8
    holiday-overrides: # R-6f seed overrides
    fees:              # R-14a schedule in cents; surge steps 0/200/500
    auto-care-menu:    # R-11a codes, durations, prices in cents
    hold-ttl-seconds: 600
    promotion-ttl-seconds: 900
    idempotency-ttl-seconds: 86400
    waitlist-depth: 10
    snapshot-mutation-threshold: 25
    snapshot-retention: 20
    cache:
      availability-ttl-seconds: 30
      catalog-ttl-seconds: 300
      max-entries: 10000
```

All bound by `V2PolicyProperties`; every PRD "config-overridable" number
lives here; defaults are the PRD normative values.
