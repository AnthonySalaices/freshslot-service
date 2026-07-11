# FreshSlot PRD Portfolio — Index

**Product:** FreshSlot | **Author:** M. Okafor (PM, Fulfillment Scheduling) | **Status:** Approved

FreshSlot began as a grocery slot scheduler — hourly windows, two service
types, one capacity number — and PRDs 01–05 pinned that 1.0 contract so hard
it is now frozen (the v1 endpoints and their 80-green gating suite never
change). FreshSlot 2.0 grows the same engine into a large-retailer
scheduling platform: real stores with hours and capabilities, resource pools
that derive capacity, four new service types (`DRONE_DELIVERY`,
`RX_DELIVERY`, `ON_DEMAND`, `AUTO_CARE`) each with domain rules of its own,
plus cart holds, idempotent booking, waitlists, fees with tier benefits,
audit snapshots, and a read-side cache — all additive, all under `/v2`, all
deterministic under the injected clock (and now the injected weather). The
1.0 semantics — error envelope, inclusive boundaries, timezone-by-ZIP, tier
horizons, blackout calendar, preserve-on-failure — remain the house physics;
2.0 PRDs extend them and say so explicitly whenever a type overrides a
default. The single rule-precedence chain that totally orders every old and
new gate lives in PRD 7 R-7a.

| PRD | Title | One line |
|---|---|---|
| [01](01-slot-availability-and-search.md) | Slot Availability & Search | The v1 storefront: hourly 08:00–20:00 listings that are always bookable as shown. |
| [02](02-cutoff-windows-and-timezones.md) | Cutoff Windows & Timezones | 2 h/1 h ordering leads, inclusive boundaries, ZIP-prefix zones, DST-proof. |
| [03](03-capacity-management-and-overbooking-protection.md) | Capacity & Overbooking Protection | Capacity 3 (flash 08:00 = 1), atomic under any concurrency, releases exactly once. |
| [04](04-rescheduling-and-cancellation.md) | Rescheduling & Cancellation | Preserve-on-failure moves, idempotent cancels, the 1.0 rule-precedence order. |
| [05](05-customer-tiers-and-holiday-calendars.md) | Customer Tiers & Holiday Calendars | STANDARD 3 / PREMIUM 7 day horizons; the global blackout calendar outranks both. |
| [06](06-store-catalog.md) | Store Catalog & Service Eligibility | Real stores — geo, hours, capabilities, served ZIPs — plus per-store holiday hours vs global blackouts. |
| [07](07-resource-pools.md) | Resource Pools & Pool-Derived Capacity | Pools per (store, date); `remaining = min(C − booked, P − U)`; POOL_EXHAUSTED vs SLOT_FULL; the full 2.0 precedence chain. |
| [08](08-drone-delivery.md) | Drone Delivery (DRONE_DELIVERY) | 5 lb / 10 mi haversine limits, fixed twilight table + 19:00 curfew, injectable weather gate, 30-minute cutoff. |
| [09](09-prescription-delivery.md) | Prescription Delivery (RX_DELIVERY) | Pharmacist-gated, 4 h cutoff, ID/signature flags, controlled-substance trio, a privacy never-list. |
| [10](10-on-demand-delivery.md) | On-Demand Delivery (ON_DEMAND) | Even-hour 2 h dispatch windows, today only, orderable to end − 30 min, surge steps at 50%/75% pool utilization. |
| [11](11-auto-care.md) | Automotive Care (AUTO_CARE) | Fixed service menu, multi-hour bay occupancy consumed per covered hour, atomically, bays-only capacity. |
| [12](12-cart-holds-idempotency.md) | Cart Holds & Idempotent Booking | 600 s holds that really consume capacity, confirm-outlives-cutoff, exact Idempotency-Key replay semantics. |
| [13](13-waitlists.md) | Waitlists | FIFO queues (depth 10) on full v2 windows; freed units go to the head via 900 s promotion holds, never to the open market. |
| [14](14-slot-fees-tier-benefits.md) | Slot Fees & Tier Benefits | The fee schedule, PREMIUM waivers (surge never waived), quoted in availability, frozen at commitment. |
| [15](15-capacity-snapshots.md) | Capacity Snapshots & Operational Audit | Immutable per-(store, date) state documents, on demand and every 25 mutations, newest 20 retained. |
| [16](16-read-side-caching.md) | Read-Side Caching & Freshness | In-process L2: 30 s/300 s TTLs, exact invalidation map, read-your-writes, `X-Cache-Status` on every v2 availability read. |
| [17](17-order-pick-time.md) | Order Pick Time & Dispatch Deadlines | ON_DEMAND `itemCount` at 1 min/item: personal deadline end − max(30, itemCount) inclusive, ceiling 90 → 422 ORDER_TOO_LARGE, listings stay basket-agnostic. |

## Revision history

| rev | date | change | author |
|---|---|---|---|
| 0.1 | 2026-06-15 | Index opened with 01–05 and the 2.0 slate | M. Okafor |
| 1.0 | 2026-07-10 | All sixteen PRDs approved; index finalized | M. Okafor |
