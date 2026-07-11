package dev.freshslot.service.application.v2;

import dev.freshslot.service.application.CapacityLedger;
import dev.freshslot.service.domain.BlackoutCalendar;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.domain.flight.DroneRules;
import dev.freshslot.service.domain.flight.WeatherCondition;
import dev.freshslot.service.domain.pool.CommitmentPlan;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.store.WindowId;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.weather.RequestWeather;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.OptionalInt;

/**
 * The ONE implementation of the 2.0 precedence chain (PRD 7 R-7a, TECH-SPEC
 * §6). Every v2 booking-shaped operation answers with the FIRST failing stage,
 * in exactly this total order:
 *
 * <pre>
 *  1 existence/validation  VALIDATION_ERROR (shape, tier, per-type field
 *                          legality), SLOT_NOT_FOUND (window-id parse, grid
 *                          membership incl. drone daylight/curfew envelope and
 *                          AUTO_CARE span-past-grid), STORE_NOT_FOUND,
 *                          CROSS_TYPE_RESCHEDULE (R-7h, reschedule only)
 *  2 store-open            STORE_CLOSED (effective hours, entire-window
 *                          containment) — evaluated BEFORE blackout (R-6e)
 *  3 eligibility           SERVICE_NOT_OFFERED (capability)
 *  4 blackout              BLACKOUT_DATE (global calendar; DR-8)
 *  5 horizon               HORIZON_EXCEEDED (tier 3/7 in the store zone;
 *                          ON_DEMAND: date must be the store-local today)
 *  6 cutoff                CUTOFF_PASSED (per-type instant, inclusive boundary)
 *  7 weather               WEATHER_GROUNDED (drone, same-day, grounding set)
 *  8 payload/range         PAYLOAD_EXCEEDED, OUT_OF_RANGE (haversine, R-8c)
 *  9 rx-compliance         controlled trio at DR-3's position:
 *                          HORIZON_EXCEEDED (&gt; 2 days),
 *                          RX_RESCHEDULE_FORBIDDEN, RX_LIMIT
 * 10 pool                  POOL_EXHAUSTED (G3 over the commitment plan, §5.2)
 * 11 capacity              SLOT_FULL (G5; G1 for the v1 pair)
 * </pre>
 *
 * <p>{@link #validate} runs stages 1–9 without side effects and returns the
 * resolved {@link BookingCommand}; {@link #consume} runs the stage 10–11
 * guards — plus stage 9's one side effect, the G7 controlled-RX claim —
 * inside the caller's booking transaction, acquiring counter rows in the
 * §5.3 canonical lock order (pool hours by ascending PK, then window rows,
 * then the v1 slot ledger, then the rx allowance). Stage 9's RX_LIMIT verdict
 * is a pure read in {@code validate}, so it answers at its chain position;
 * the in-transaction claim stays the authority under races. Gates that do not
 * apply to a type pass vacuously — the v1 pair reduces to existence →
 * store-open → eligibility → blackout → horizon → cutoff → capacity — and the
 * v1 endpoints never call this class at all.
 */
@Component
public class BookingGate {

    /**
     * How the caller entered the chain (§6). BOOK covers reservations AND
     * holds (a hold is a booking that parks in the {@code holds} table);
     * WAITLIST_JOIN runs stages 1–8 only — fullness and the G9/G10 guards are
     * the service's, and v1-pair types are rejected at stage 1 (R-13a);
     * PROMOTE re-validates a stored entry, skipping only the cutoff stage
     * (promotion fires pre-cutoff by construction) and re-running
     * rx-compliance (PRD 13 edge).
     */
    public enum Mode { BOOK, RESCHEDULE, WAITLIST_JOIN, PROMOTE }

    /** The R-7a stages as data, in chain order — pinned by unit test so a refactor cannot swap them. */
    public enum Stage {
        EXISTENCE_VALIDATION, STORE_OPEN, ELIGIBILITY, BLACKOUT, HORIZON,
        CUTOFF, WEATHER, PAYLOAD_RANGE, RX_COMPLIANCE, POOL, CAPACITY
    }

    private static final String ID_PATTERN = "[A-Za-z0-9_-]{1,64}";
    private static final String RX_REF_PATTERN = "[A-Za-z0-9_-]{1,32}";

    /** Controlled substances book at most this many days ahead, both tiers (R-9d). */
    private static final int CONTROLLED_HORIZON_DAYS = 2;

    /**
     * ON_DEMAND's dispatch buffer in minutes — the R-10c end − 30 lead the
     * grid quotes as {@code cutoffAt}. The R-17b personal deadline is
     * end − max(30, itemCount): one pick-minute per item, binding only once
     * the pick line outgrows this buffer.
     */
    private static final int ON_DEMAND_DISPATCH_LEAD_MINUTES = 30;

    /** R-17c: pick time + the 30-minute dispatch leg must fit the 120-minute window. */
    private static final int ON_DEMAND_MAX_ITEMS = 90;

    /**
     * Clamp for the R-17b deadline shift (a year of minutes). The formula is
     * total for any positive integer, but the instant arithmetic must never
     * overflow; every clamped value still lands centuries past its (today-
     * only) window, so the CUTOFF_PASSED verdict is unchanged.
     */
    private static final long PICK_MINUTES_CLAMP = 366L * 24 * 60;

    private final StoreCatalogV2 catalog;
    private final WindowGrid grid;
    private final BookingPolicy bookingPolicy;
    private final V2Policy v2Policy;
    private final BlackoutCalendar blackouts;
    private final RequestWeather weather;
    private final PoolLedger poolLedger;
    private final WindowLedger windowLedger;
    private final CapacityLedger capacityLedger;
    private final RxLimitLedger rxLimit;
    private final HoldSweeper sweeper;

    public BookingGate(StoreCatalogV2 catalog, WindowGrid grid, BookingPolicy bookingPolicy,
                       V2Policy v2Policy, BlackoutCalendar blackouts, RequestWeather weather,
                       PoolLedger poolLedger, WindowLedger windowLedger,
                       CapacityLedger capacityLedger, RxLimitLedger rxLimit, HoldSweeper sweeper) {
        this.catalog = catalog;
        this.grid = grid;
        this.bookingPolicy = bookingPolicy;
        this.v2Policy = v2Policy;
        this.blackouts = blackouts;
        this.weather = weather;
        this.poolLedger = poolLedger;
        this.windowLedger = windowLedger;
        this.capacityLedger = capacityLedger;
        this.rxLimit = rxLimit;
        this.sweeper = sweeper;
    }

    /**
     * Stages 1–9, no side effects. BOOK and WAITLIST_JOIN validate the wire
     * request in full; RESCHEDULE and PROMOTE receive stored tier and type
     * fields (already valid, R-8h) — RESCHEDULE adds the type lock and the
     * controlled no-reschedule rule, PROMOTE skips only the cutoff stage.
     * {@code lockedType} is the reservation's type on a reschedule, null
     * otherwise.
     */
    public BookingCommand validate(BookingCommand.Draft draft, Mode mode,
                                   V2ServiceType lockedType, Instant now) {
        boolean wireRequest = mode == Mode.BOOK || mode == Mode.WAITLIST_JOIN;
        // --- Stage 1: existence/validation -------------------------------
        if (draft.windowId() == null || draft.windowId().isBlank()) {
            throw DomainException.validation("Body field '"
                    + (mode == Mode.RESCHEDULE ? "newWindowId" : "windowId") + "' is required");
        }
        CustomerTier tier;
        if (wireRequest) {
            if (draft.customerId() == null || draft.customerId().isBlank()) {
                throw DomainException.validation("Body field 'customerId' is required");
            }
            if (!draft.customerId().matches(ID_PATTERN)) {
                throw DomainException.validation(
                        "Body field 'customerId' must match " + ID_PATTERN);
            }
            tier = CustomerTier.parse(draft.customerTier())
                    .orElseThrow(() -> DomainException.validation(
                            "Body field 'customerTier' must be STANDARD or PREMIUM"));
        } else {
            // Stored on the reservation/entry; recognized by construction.
            tier = CustomerTier.parse(draft.customerTier()).orElseThrow();
        }

        WindowId id = WindowId.parse(draft.windowId())
                .orElseThrow(() -> DomainException.slotNotFound(draft.windowId()));
        V2ServiceType type = id.serviceType();
        if (mode == Mode.WAITLIST_JOIN && type.isV1Pair()) {
            // R-13a: v1 cancel-refill semantics are frozen — a queue on the v1
            // pair would violate them, so the exclusion is a shape error.
            throw DomainException.validation(
                    "Waitlists exist for v2 types only; " + type + " is not waitlistable");
        }

        int durationHours;
        if (wireRequest) {
            durationHours = checkTypeFields(type, draft);
        } else {
            // A same-type AUTO_CARE move/promotion keeps its stored
            // serviceCode/duration (R-11g); on a cross-type reschedule target
            // the lock below rejects anyway.
            durationHours = type == V2ServiceType.AUTO_CARE && draft.serviceCode() != null
                    ? v2Policy.autoCareDurationHours(draft.serviceCode()).orElse(1)
                    : defaultDuration(type);
        }
        // R-17a: the declared ON_DEMAND basket size, default 1. Shape-checked
        // here at stage 1 for wire requests; a stored value on a reschedule or
        // promotion draft (R-17f/R-17d) re-passes by construction. Alien
        // presence on other types was already rejected by checkTypeFields.
        long itemCount = checkItemCount(draft);
        if (!grid.exists(id, durationHours)) {
            throw DomainException.slotNotFound(draft.windowId());
        }
        Store store = catalog.byId(id.storeId())
                .orElseThrow(() -> DomainException.storeNotFound(id.storeId()));
        if (mode == Mode.RESCHEDULE && type != lockedType) {
            throw DomainException.crossTypeReschedule(lockedType.name(), type.name());
        }

        // --- Stage 2: store-open (before blackout, R-6e) ------------------
        if (grid.verdict(store, id, durationHours) == WindowGrid.Verdict.STORE_CLOSED) {
            throw DomainException.storeClosed(store.storeId(), id.date().toString());
        }

        // --- Stage 3: eligibility -----------------------------------------
        if (!store.offers(type)) {
            throw DomainException.serviceNotOffered(store.storeId(), type.name());
        }

        // --- Stage 4: blackout --------------------------------------------
        if (blackouts.isBlackout(id.date())) {
            throw DomainException.blackout(id.value());
        }

        // --- Stage 5: horizon ---------------------------------------------
        LocalDate today = now.atZone(store.zone()).toLocalDate();
        if (type == V2ServiceType.ON_DEMAND) {
            if (id.date().isAfter(today)) {
                throw DomainException.onDemandTodayOnly(id.value()); // R-10b: today only
            }
        } else if (id.date().isAfter(today.plusDays(bookingPolicy.horizonDaysFor(tier)))) {
            throw DomainException.horizonExceeded(tier, bookingPolicy.horizonDaysFor(tier));
        }

        // --- Stage 6: cutoff (inclusive boundary; past dates land here too).
        // PROMOTE skips it: promotions fire pre-cutoff by construction, and a
        // promotion hold — like any hold — outlives the cutoff (R-12b).
        // WAITLIST_JOIN closes one tick earlier: joins at/after the cutoff
        // instant fail (R-13b's "only before the ordering cutoff", §2.8).
        WindowGrid.Window window = new WindowGrid.Window(
                id, id.start(), id.start().plusHours(durationHours));
        if (mode != Mode.PROMOTE) {
            Instant cutoff = grid.cutoffAt(window, store.zone()).toInstant();
            // R-17b: ON_DEMAND's personal dispatch deadline is
            // end − max(30, itemCount) minutes — the quoted end − 30 cutoff,
            // pulled one minute earlier per item past 30 (pick rate is exactly
            // 1 min/item). The formula is total: it is evaluated even for
            // baskets destined to fail R-17c, so this stage always answers
            // before the envelope stage (precedence, not plausibility).
            if (type == V2ServiceType.ON_DEMAND && itemCount > ON_DEMAND_DISPATCH_LEAD_MINUTES) {
                cutoff = cutoff.minusSeconds(60L
                        * (Math.min(itemCount, PICK_MINUTES_CLAMP) - ON_DEMAND_DISPATCH_LEAD_MINUTES));
            }
            boolean pastCutoff = mode == Mode.WAITLIST_JOIN
                    ? !now.isBefore(cutoff)
                    : now.isAfter(cutoff);
            if (pastCutoff) {
                throw DomainException.cutoffPassed(id.value());
            }
        }

        // --- Stage 7: weather (drone, same-day in the store zone, R-8e) ----
        if (type == V2ServiceType.DRONE_DELIVERY && id.date().equals(today)) {
            WeatherCondition condition = weather.forStore(store.storeId());
            if (condition.grounds()) {
                throw DomainException.weatherGrounded(store.storeId(), condition.name());
            }
        }

        // --- Stage 8: payload/range (the per-type physics envelope) ---------
        if (type == V2ServiceType.DRONE_DELIVERY) {
            DroneRules.checkPayload(draft.payloadLbs());
            DroneRules.checkRange(store.lat(), store.lon(), draft.dropoffLat(), draft.dropoffLon());
        }
        // R-17c: the ON_DEMAND basket ceiling — pick time plus the 30-minute
        // dispatch leg cannot exceed the 120-minute window, so 90 items is the
        // largest basket that fits at all. Beside PAYLOAD_EXCEEDED by design:
        // a late AND oversized basket answered CUTOFF_PASSED at stage 6.
        if (type == V2ServiceType.ON_DEMAND && itemCount > ON_DEMAND_MAX_ITEMS) {
            throw DomainException.orderTooLarge(itemCount);
        }

        // --- Stage 9: rx-compliance (the controlled trio, DR-3). A waitlist
        // join runs stages 1–8 only (§6) — the trio re-runs at promotion.
        boolean controlledRx = type == V2ServiceType.RX_DELIVERY
                && Boolean.TRUE.equals(draft.controlled());
        if (controlledRx && mode != Mode.WAITLIST_JOIN) {
            if (id.date().isAfter(today.plusDays(
                    Math.min(bookingPolicy.horizonDaysFor(tier), CONTROLLED_HORIZON_DAYS)))) {
                throw DomainException.controlledHorizonExceeded(CONTROLLED_HORIZON_DAYS);
            }
            if (mode == Mode.RESCHEDULE) {
                throw DomainException.rxRescheduleForbidden(id.value());
            }
            // Pure verdict at the chain position; the G7 claim in consume()
            // remains the authority under races. When the holder is an
            // expired-but-unswept hold, sweep it and re-check once (§4.8) —
            // BOOK only: PROMOTE runs inside the freeing transaction, where
            // opening the sweeper's own transaction is forbidden (§5.4).
            if (rxLimit.isHeld(draft.customerId())) {
                if (mode == Mode.BOOK) {
                    sweeper.sweepExpiredControlledHolder(draft.customerId());
                }
                if (rxLimit.isHeld(draft.customerId())) {
                    throw DomainException.rxLimit(draft.customerId());
                }
            }
        }

        CommitmentPlan plan = CommitmentPlan
                .forBooking(id, durationHours, bookingPolicy.lastSlotHour())
                .orElse(null);
        boolean rx = type == V2ServiceType.RX_DELIVERY;
        return new BookingCommand(store, window, type, draft.customerId(), tier,
                draft.payloadLbs(), draft.dropoffLat(), draft.dropoffLon(),
                rx ? draft.rxRef() : null,
                rx ? Boolean.TRUE.equals(draft.controlled()) : null,
                rx ? !Boolean.FALSE.equals(draft.idVerificationRequired()) : null,
                rx ? Boolean.TRUE : null, // signatureRequired is server-set true (R-9c)
                type == V2ServiceType.AUTO_CARE ? draft.serviceCode() : null,
                // Past stage 8, an ON_DEMAND count is 1..90 — int-safe (R-17a echo).
                type == V2ServiceType.ON_DEMAND ? (int) itemCount : null,
                durationHours, plan);
    }

    /**
     * Stages 10–11 — the conditional-guard consumption — plus stage 9's one
     * side effect, the G7 controlled-RX claim. Callable inside any
     * caller-owned transaction; row-lock acquisition follows the §5.3
     * canonical order (pool hours ascending PK → window row → v1 slot row →
     * rx allowance), so every booking-shaped transaction in the system locks
     * in one global total order. Any throw rolls the caller's transaction
     * back: all-or-nothing. {@code holderId} names the reservation (later:
     * hold) that will hold the controlled-RX allowance.
     */
    public void consume(BookingCommand command, String holderKind, String holderId) {
        // Stage 10: pool — one sorted delta pass (POOL_EXHAUSTED before
        // SLOT_FULL falls out of this ordering, R-7e).
        if (command.plan() != null) {
            poolLedger.consume(command.plan());
        }
        // Stage 11: capacity. AUTO_CARE has no window row at all (C = P,
        // R-11c) — its space rejections are structurally POOL_EXHAUSTED.
        if (command.serviceType().isV1Pair()) {
            capacityLedger.consume(SlotId.parse(command.v1SlotId()).orElseThrow());
        } else if (command.serviceType() != V2ServiceType.AUTO_CARE) {
            windowLedger.consume(command.windowIdValue());
        }
        // Stage 9's side effect, physically last per the §5.3 lock order.
        if (command.controlledRx()) {
            rxLimit.claim(command.customerId(), holderKind, holderId);
        }
    }

    /** Per-type field legality and shape (R-8a, R-9c, R-10h, R-11h, R-17a). Returns the window duration. */
    private int checkTypeFields(V2ServiceType type, BookingCommand.Draft draft) {
        switch (type) {
            case DRONE_DELIVERY -> {
                requireAbsentRxFields(type, draft);
                requireAbsentOnDemandFields(type, draft);
                forbid(draft.serviceCode() != null, "serviceCode", type);
                if (draft.payloadLbs() == null) {
                    throw DomainException.validation("Body field 'payloadLbs' is required for " + type);
                }
                if (draft.payloadLbs().signum() <= 0 || draft.payloadLbs().scale() > 2) {
                    throw DomainException.validation(
                            "Body field 'payloadLbs' must be positive with at most 2 decimal places");
                }
                requireCoordinate(draft.dropoffLat(), "dropoffLat", 90);
                requireCoordinate(draft.dropoffLon(), "dropoffLon", 180);
            }
            case RX_DELIVERY -> {
                requireAbsentDroneFields(type, draft);
                requireAbsentOnDemandFields(type, draft);
                forbid(draft.serviceCode() != null, "serviceCode", type);
                if (draft.rxRef() == null || draft.rxRef().isBlank()) {
                    throw DomainException.validation("Body field 'rxRef' is required for " + type);
                }
                if (!draft.rxRef().matches(RX_REF_PATTERN)) {
                    throw DomainException.validation("Body field 'rxRef' must match " + RX_REF_PATTERN);
                }
                if (Boolean.FALSE.equals(draft.signatureRequired())) {
                    throw DomainException.validation(
                            "Body field 'signatureRequired' cannot be disabled for " + type);
                }
            }
            case AUTO_CARE -> {
                requireAbsentDroneFields(type, draft);
                requireAbsentRxFields(type, draft);
                requireAbsentOnDemandFields(type, draft);
                if (draft.serviceCode() == null || draft.serviceCode().isBlank()) {
                    throw DomainException.validation("Body field 'serviceCode' is required for " + type);
                }
                OptionalInt duration = v2Policy.autoCareDurationHours(draft.serviceCode());
                if (duration.isEmpty()) {
                    throw DomainException.validation("Body field 'serviceCode' must be one of "
                            + String.join(", ", v2Policy.autoCareServiceCodes()));
                }
                return duration.getAsInt();
            }
            case DELIVERY, PICKUP -> {
                requireAbsentDroneFields(type, draft);
                requireAbsentRxFields(type, draft);
                requireAbsentOnDemandFields(type, draft);
                forbid(draft.serviceCode() != null, "serviceCode", type);
            }
            case ON_DEMAND -> {
                // itemCount is this type's own field (R-17a); its shape is
                // validated by checkItemCount after this per-type pass.
                requireAbsentDroneFields(type, draft);
                requireAbsentRxFields(type, draft);
                forbid(draft.serviceCode() != null, "serviceCode", type);
            }
        }
        return defaultDuration(type);
    }

    /**
     * R-17a: the optional ON_DEMAND basket size, default 1 when absent. The
     * wire value arrives untyped so no mapper coercion can launder shape:
     * only a JSON integer is accepted — fractional, string, boolean, zero
     * and negative values are malformed (400 at this stage). An integer
     * beyond long range is clamped, never rejected: the formula is total,
     * and every clamped value keeps its CUTOFF_PASSED verdict (R-17b).
     */
    private static long checkItemCount(BookingCommand.Draft draft) {
        Object raw = draft.itemCount();
        if (raw == null) {
            return 1L;
        }
        long value;
        if (raw instanceof Integer || raw instanceof Long) {
            value = ((Number) raw).longValue();
        } else if (raw instanceof java.math.BigInteger bigValue) {
            value = bigValue.signum() > 0
                    ? bigValue.min(java.math.BigInteger.valueOf(Long.MAX_VALUE)).longValueExact()
                    : -1; // negative-huge: rejected just below like any other non-positive
        } else {
            throw DomainException.validation("Body field 'itemCount' must be a positive integer");
        }
        if (value <= 0) {
            throw DomainException.validation("Body field 'itemCount' must be a positive integer");
        }
        return value;
    }

    private static int defaultDuration(V2ServiceType type) {
        return type == V2ServiceType.ON_DEMAND ? 2 : 1;
    }

    private void requireCoordinate(BigDecimal value, String field, int absoluteBound) {
        if (value == null) {
            throw DomainException.validation("Body field '" + field + "' is required for DRONE_DELIVERY");
        }
        if (value.abs().compareTo(BigDecimal.valueOf(absoluteBound)) > 0) {
            throw DomainException.validation(
                    "Body field '" + field + "' must be within [-" + absoluteBound + ", " + absoluteBound + "]");
        }
    }

    private void requireAbsentDroneFields(V2ServiceType type, BookingCommand.Draft draft) {
        forbid(draft.payloadLbs() != null, "payloadLbs", type);
        forbid(draft.dropoffLat() != null, "dropoffLat", type);
        forbid(draft.dropoffLon() != null, "dropoffLon", type);
    }

    private void requireAbsentRxFields(V2ServiceType type, BookingCommand.Draft draft) {
        forbid(draft.rxRef() != null, "rxRef", type);
        forbid(draft.controlled() != null, "controlled", type);
        forbid(draft.idVerificationRequired() != null, "idVerificationRequired", type);
        forbid(draft.signatureRequired() != null, "signatureRequired", type);
    }

    /** R-17a's alien-field half: itemCount belongs to ON_DEMAND alone (the R-10h discipline). */
    private void requireAbsentOnDemandFields(V2ServiceType type, BookingCommand.Draft draft) {
        forbid(draft.itemCount() != null, "itemCount", type);
    }

    private void forbid(boolean present, String field, V2ServiceType type) {
        if (present) {
            throw DomainException.validation("Body field '" + field + "' does not apply to " + type);
        }
    }
}
