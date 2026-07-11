# FreshSlot 2.0 — Canonical Seed Dataset

**Author:** Principal Engineering | **Status:** Approved for implementation
**Normative sources:** PRD 6 R-6f (stores, holiday overrides), PRD 7 R-7f
(pool sizes), PRD 5 R-5e (blackout calendar — already seeded by v1's
untouched `SeedData`).

This file is the exact dataset `V2SeedData` writes and QA's decision tables
pin against. Values are configuration (`freshslot.v2.*` in
`application.yaml`) so ops can override per environment; **the values below
are the shipped contract**.

## 1. Seeding semantics (idempotent, v1-pattern)

- Runs at startup as an `ApplicationRunner`, after the existing v1 `SeedData`
  (ordered; v1's runner is untouched).
- Per row: `existsById → skip; else insert` (or MERGE-when-missing), exactly
  like the v1 blackout seeder — **existing rows are never modified on
  restart**, so runtime state (weather changes, capacity churn) survives.
- Tables seeded: `stores`, `store_capabilities`, `store_served_zips`,
  `store_hours` (all 7 day-of-week rows per store), `store_holiday_overrides`,
  `resource_pools`. Nothing else: `pool_hours`, `v2_window_capacity`,
  `waitlist_windows`, `store_date_meta` rows are created lazily on first use
  (the CapacityLedger prepare pattern); `weather_state` is absent-means-CLEAR.
- If a config override *changes* a seed value, the changed rows are updated at
  startup and the store's cache keys evicted (TECH-SPEC §10.4 last row);
  unchanged rows are untouched. (Detection: compare column-by-column.)

## 2. Stores (PRD 6 R-6f — verbatim, with derived zone)

| store_id | numeric_id | name | zip | lat | lon | timezone (derived) | capabilities (beyond DELIVERY, PICKUP) | servedZips |
|---|---|---|---|---|---|---|---|---|
| store-0101 | 101 | Manhattan Chelsea | 10001 | 40.7506 | -73.9972 | America/New_York | RX_DELIVERY, ON_DEMAND | 10001, 10011, 10014 |
| store-0202 | 202 | Boston Beacon | 02108 | 42.3577 | -71.0637 | America/New_York | DRONE_DELIVERY, AUTO_CARE | 02108, 02116 |
| store-0460 | 460 | Chicago Loop | 60601 | 41.8858 | -87.6229 | America/Chicago | DRONE_DELIVERY, RX_DELIVERY, ON_DEMAND, AUTO_CARE | 60601, 60606, 60611 |
| store-0785 | 785 | Dallas Uptown | 75201 | 32.7876 | -96.7994 | America/Chicago | ON_DEMAND, AUTO_CARE | 75201, 75204 |
| store-0850 | 850 | Phoenix Central | 85001 | 33.4484 | -112.0740 | America/Phoenix | DRONE_DELIVERY, RX_DELIVERY | 85001, 85004 |
| store-0940 | 940 | LA Fairfax | 90036 | 34.0736 | -118.3610 | America/Los_Angeles | RX_DELIVERY, ON_DEMAND, AUTO_CARE | 90036, 90210 |

Every store additionally has `DELIVERY` and `PICKUP`. Timezones are **not
stored** — derived at runtime from the store ZIP via the untouched
`ZipZones` (85001 → America/Phoenix, the no-DST case; leading-zero 02108 is
a valid ZIP everywhere).

`servedZips` do not overlap per capability in this dataset (PRD 6 edge
case), so the R-6c lowest-numeric-id tiebreak is dormant but implemented.

## 3. Operating hours (PRD 6 R-6d defaults; all six stores identical)

| day | open | close |
|---|---|---|
| MONDAY–SATURDAY (6 rows) | 07:00 | 22:00 |
| SUNDAY | 09:00 | 19:00 |

Consequences QA pins (TECH-SPEC §3, DR-1/DR-2):
- Sunday hourly-grid types: first start 09:00, last start 18:00.
- Sunday ON_DEMAND: exactly 10–12, 12–14, 14–16, 16–18.
- Sunday AUTO_CARE FULL_DETAIL: last start 16:00 (ends 19:00 = close;
  AC-11.3's 17:00 start → 422 STORE_CLOSED).

## 4. Holiday overrides (PRD 6 R-6f)

| store | date | hours |
|---|---|---|
| ALL six stores | 2026-12-24 | 08:00–16:00 |
| store-0850 | 2026-09-07 | CLOSED |

2026-12-24 consequences: hourly types last start 15:00 (AC-6.5); ON_DEMAND
last window 14:00–16:00; FULL_DETAIL last start 13:00 (PRD 11 edge case).
2026-09-07 (store-0850 only): listing 200 `storeClosed: true`,
`blackout: false`, zero windows; bookings 422 `STORE_CLOSED` (AC-6.6).

Distinct from the **global blackout calendar** (v1-seeded, untouched):
2026-11-26, 2026-12-25, 2027-01-01, 2027-07-04 → `blackout: true` for every
store, v2 bookings per the R-6e ordering (store-open before blackout).

## 5. Pool sizes (PRD 7 R-7f — per store, uniform across dates)

Seeded into `resource_pools` wherever the store has the gated capability;
`DRIVER 8` seeded for **every** store (reporting/snapshots only, never
gates — R-7b):

| store | DRONE (3) | COURIER (6) | PHARMACIST (2) | BAY (3) | DRIVER (8) |
|---|---|---|---|---|---|
| store-0101 | — | 6 | 2 | — | 8 |
| store-0202 | 3 | — | — | 3 | 8 |
| store-0460 | 3 | 6 | 2 | 3 | 8 |
| store-0785 | — | 6 | — | 3 | 8 |
| store-0850 | 3 | — | 2 | — | 8 |
| store-0940 | — | 6 | 2 | 3 | 8 |

Untouched-window arithmetic these force (AC-7.1): RX_DELIVERY
`remaining = min(C=3, P=2) = 2`; ON_DEMAND `= min(4, 6) = 4`;
DRONE_DELIVERY `= min(2, 3) = 2`; AUTO_CARE per-hour `= P = 3`.

## 6. Drone geography — worked haversine examples (PRD 8 R-8c)

Contract: distance from **store catalog lat/lon** to request dropoff;
haversine with Earth radius **R = 3958.8 mi**; result **rounded HALF_UP to
2 decimals**; pass iff rounded ≤ **10.00**.

Formula (φ in radians):
`a = sin²(Δφ/2) + cos φ₁ · cos φ₂ · sin²(Δλ/2)`, `d = 2R · asin(√a)`.

### EX1 — store-0460 → Lincoln Park (in range)

Store (41.8858, −87.6229) → dropoff **(41.9484, −87.6553)** — a customer in
served ZIP 60614-adjacent territory booking to a Lincoln Park address.

```
φ1 = 0.7310451198   φ2 = 0.7321376959
Δφ = 0.0010925761   Δλ = −0.0005654867
sin²(Δφ/2) = 2.984306103039e−07
cos φ1 · cos φ2 = 0.5537026642
sin²(Δλ/2) = 7.994379351847e−08
a = 3.426957017589e−07      √a = 0.0005854022
d = 2 · 3958.8 · asin(√a) = 4.634980 mi  →  rounds 4.63  →  ≤ 10.00  ✅ books
```

### EX2 — store-0202 → (42.5025, −71.0637): the rounding-is-contractual pass

Store (42.3577, −71.0637) → dropoff **(42.5025, −71.0637)** (due north,
Δλ = 0 — the arithmetic is auditable by eye).

```
φ1 = 0.7392813286   φ2 = 0.7418085653
Δφ = 0.0025272368   Δλ = 0
sin²(Δφ/2) = 1.596730556491e−06
cos φ1 · cos φ2 = 0.5447914865      sin²(Δλ/2) = 0
a = 1.596730556491e−06      √a = 0.0012636180
d = 2 · 3958.8 · 0.0012636184 = 10.004825 mi  →  rounds HALF_UP to 10.00  ✅ books
```

**Raw 10.0048 > 10 yet the booking passes** — this row pins R-8c's "the
rounding is part of the contract" clause. Its boundary siblings on the same
meridian (QA: pin all three):

| dropoff lat (lon −71.0637) | raw distance | rounded | verdict |
|---|---|---|---|
| 42.5024 | 9.997915 | 10.00 | ✅ books |
| **42.5025** | **10.004825** | **10.00** | ✅ books (rounding saves it) |
| 42.5026 | 10.011734 | 10.01 | ❌ 422 OUT_OF_RANGE |

### EX3 — store-0850 → Mesa (out of range)

Store (33.4484, −112.0740) → dropoff **(33.4152, −111.8315)** (Mesa 85201).

```
φ1 = 0.5837847095   φ2 = 0.5832052602
Δφ = −0.0005794493  Δλ = 0.0042324234
sin²(Δφ/2) = 8.394037384777e−08
cos φ1 · cos φ2 = 0.6964606160
sin²(Δλ/2) = 4.478345350374e−06
a = 3.202931535154e−06      √a = 0.0017896736
d = 2 · 3958.8 · 0.0017896745 = 14.169927 mi  →  rounds 14.17  →  ❌ 422 OUT_OF_RANGE
```

### Per-drone-store in/out reference dropoffs (all verified with the exact formula)

| store | in-range dropoff (customer ZIP context) | raw → rounded | out-of-range dropoff | raw → rounded |
|---|---|---|---|---|
| store-0202 | (42.3505, −71.0763) — Back Bay, served ZIP 02116 | 0.813261 → **0.81** ✅ | (42.2626, −71.8023) — Worcester | 38.307059 → **38.31** ❌ |
| store-0460 | (41.9484, −87.6553) — Lincoln Park | 4.634980 → **4.63** ✅ | (42.0451, −87.6877) — Evanston | 11.499130 → **11.50** ❌ |
| store-0850 | (33.4519, −112.0700) — downtown, served ZIP 85004 | 0.334152 → **0.33** ✅ | (33.4152, −111.8315) — Mesa 85201 | 14.169927 → **14.17** ❌ |

Notes for QA:
- The dropoff at the store's own coordinates books at 0.00 mi (AC-8.2).
- Range gates the **dropoff coordinates**, not the customer ZIP: the ZIP
  (via `servedZips`) selects the store at the eligibility stage; a served
  customer can still request an out-of-range dropoff and must get 422
  `OUT_OF_RANGE` at the payload/range stage (after weather, before
  rx-compliance — chain order per TECH-SPEC §6).
- Implementation must compute with `double` trig then round via
  `BigDecimal.setScale(2, RoundingMode.HALF_UP)` on the string-converted
  double (`Decimal(str(d))` semantics) — the table above is the conformance
  fixture.

## 7. Everything else the demos rely on (already covered elsewhere)

- **Fee schedule** (PRD 14 R-14a) and **AUTO_CARE menu** (PRD 11 R-11a) are
  config constants, not DB rows — shipped values in `freshslot.v2.fees` /
  `freshslot.v2.auto-care-menu` (TECH-SPEC §13).
- **Weather** starts `CLEAR` for every store (absent `weather_state` row).
- **v1 blackout calendar** stays seeded by the untouched v1 `SeedData`.
- Deterministic worked example for surge (AC-10.4, P = 6): U=2 → $0.00
  (2·2 < 6); U=3 → $2.00 (2·3 ≥ 6, 4·3 < 18); U=5 → $5.00 (4·5 ≥ 18, 5 < 6);
  U=6 → POOL_EXHAUSTED. Integer cross-multiplication only — no floats.
