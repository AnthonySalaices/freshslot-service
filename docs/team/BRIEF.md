# FreshSlot 2.0 — team brief

**Mission.** Grow freshslot-service from a 6-endpoint grocery-slot demo into a
realistic large-retailer scheduling platform: one system that schedules grocery
delivery, store/curbside pickup, drone delivery, prescription delivery,
on-demand courier delivery, and automotive-care appointments — backed by real
store data, resource pools, capacity snapshots, and a read-side cache.

**Team.** PM (PRDs), Principal engineer (architecture + work packages), Senior
engineers (implementation passes), QA engineer (extends the black-box gating
suite), EM/integrator (builds, wires, arbitrates, keeps the gates green).

Everything decided lives in files under `docs/` — future contributors (and
future sessions) must be able to reconstruct intent without the chat.

## Non-negotiable constraints (read before writing anything)

1. **The v1 contract is FROZEN.** The six v1 endpoints, their request/response
   shapes, error envelope, slot-id format, and every behavior pinned by the 80
   green ITs in `../freshslot` must not change. All new surface is additive —
   new endpoints go under `/v2/…`. After EVERY implementation pass, the
   existing suite must still be 80/80 green (`mvn -pl api-tests verify
   -Denv=local-app` from `../freshslot`).
2. **The `DRONE` trap.** Suite row AVAIL-009 sends `serviceType=DRONE` to v1
   and asserts 400 VALIDATION_ERROR. Therefore no service type may be named
   exactly `DRONE`, and v1's accepted set stays exactly {DELIVERY, PICKUP}.
   New type names: `DRONE_DELIVERY`, `RX_DELIVERY`, `ON_DEMAND`, `AUTO_CARE`,
   `CURBSIDE` (final list is the PM's call, but names must contain no hyphens
   and must not collide with the v1 pair or the literal `DRONE`).
3. **Slot-id parsing.** v1 slot ids split on `-` into exactly 7 parts:
   `slot-<yyyy>-<mm>-<dd>-<zip>-<TYPE>-<HH>`. Type names therefore may use
   underscores, never hyphens. v2 may introduce richer identifiers, but v1 ids
   keep working forever.
4. **Pinned JSON schemas.** The suite pins v1 responses with
   `additionalProperties:false` (slots listing, reservation, capacity). Do not
   add fields to v1 responses. v2 responses are new shapes, free to be richer.
5. **The public suite repo's CI must stay green.** New tests in `../freshslot`
   are tagged `extended` (never `regression`/`smoke`), live on a LOCAL branch
   (`extended-suite`), and are NOT pushed without the owner's say-so — its CI
   runs against the stub servers, which will never implement 2.0 features.
6. **Deterministic time everywhere.** Every time-based rule reads the injected
   clock (`RequestClock`); the `X-Test-Clock` override (test-clock profile)
   must work for all new features, or QA cannot pin decision tables.
7. **Zero external runtime deps.** H2 file-backed stays; the L2 cache is
   in-process (Caffeine); no Redis/Kafka/Postgres. Realism comes from the
   modeling, not the infra bill.
8. **Demo seeds stay.** PRD 2 R-2e ↔ PRD 5 R-5d contradiction and the two
   untested ACs (AC-4.11, AC-5.10) are deliberate; do not fix, remove, or
   generalize them away. PRDs 01–05 are approved docs — extend, don't rewrite;
   a 2.0 PRD may supersede a clause only explicitly (with a revision note).
9. **Concurrency correctness is a feature.** Anything that consumes shared
   capacity (slots, pools, bays, drones, couriers, holds) uses conditional
   atomic updates in the DB, never read-modify-write. Follow the existing
   `CapacityLedger` two-phase pattern (row creation OUTSIDE the booking
   transaction; one pooled connection held at a time — see its javadoc).
10. **Layering.** `domain/` has no Spring-web or JPA imports; `application/`
    orchestrates transactions; `api/` is thin controllers + wire DTOs;
    `persistence/` is entities/repositories. New code follows the same comment
    density and naming as the existing code.

## Product scope (PM refines; this is the floor)

At least 10 features and at least 10 nuanced internal services, including:
store catalog (real store records: hours, geo, capabilities), per-store
resource pools (drivers, drones, pharmacists, service bays, couriers),
pool-derived capacity, multi-hour appointments (auto care), drone flight rules
(range/payload/daylight/weather), prescription compliance (ID check, signature,
controlled-substance limits), on-demand dispatch windows with surge fees, cart
holds with expiry, waitlists with promotion on cancel, slot fees & tier
waivers, capacity snapshot documents (point-in-time audit), L2 read cache with
invalidation, idempotency keys on booking. Weather, like time, must be an
injectable/test-overridable source.

## Gates (in order, every merge)

1. `mvn -q package` compiles + unit tests.
2. Existing suite 80/80 green against the running app.
3. New `extended` tier green.
4. `tools/prd_gap_analysis.py` — every new decision-table row traces to
   exactly one PRD AC.
