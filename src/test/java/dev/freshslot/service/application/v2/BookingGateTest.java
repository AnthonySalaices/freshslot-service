package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.BookingPolicyProperties;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.ErrorCode;
import dev.freshslot.service.domain.flight.WeatherCondition;
import dev.freshslot.service.domain.pool.PoolType;
import dev.freshslot.service.domain.store.HolidayOverride;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.domain.v2.V2PolicyProperties;
import dev.freshslot.service.weather.RequestWeather;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The R-7a chain order as executable facts (WORK-PACKAGES WP2 risk 3): which
 * error wins on multi-fault requests — AC-7.7, AC-8.10, the DR-3 controlled
 * trio placement — plus the per-type field legality of stage 1. Stages 1–9
 * are pure, so no database is involved; the stage list itself is pinned as
 * data.
 */
class BookingGateTest {

    /** Monday 2026-07-13 08:00 in Boston, 07:00 in Chicago. */
    private static final Instant NOW = Instant.parse("2026-07-13T12:00:00Z");
    private static final LocalDate BLACKOUT = LocalDate.of(2026, 11, 26);

    private final BookingPolicy policy = new BookingPolicy(
            new BookingPolicyProperties(8, 20, 3, 8, 1, 2, 1, 3, 7, List.of()));

    /** Boston Beacon, closed (holiday override) on the Thanksgiving blackout. */
    private final Store boston = new Store("store-0202", 202, "Boston Beacon", "02108",
            new BigDecimal("42.3577"), new BigDecimal("-71.0637"),
            Set.of(V2ServiceType.DELIVERY, V2ServiceType.PICKUP,
                    V2ServiceType.DRONE_DELIVERY, V2ServiceType.AUTO_CARE),
            List.of("02108", "02116"), Map.of(),
            Map.of(BLACKOUT, new HolidayOverride(BLACKOUT, true, null, null)));

    private final Store chicago = new Store("store-0460", 460, "Chicago Loop", "60601",
            new BigDecimal("41.8858"), new BigDecimal("-87.6229"),
            Set.of(V2ServiceType.values()), List.of("60601"), Map.of(), Map.of());

    private WeatherCondition sky = WeatherCondition.CLEAR;
    private boolean rxAllowanceHeld = false;
    /** When true, the stubbed holder is an expired hold: sweeping frees the allowance (§4.8). */
    private boolean holderIsExpiredHold = false;

    private final HoldSweeper sweeper = new HoldSweeper() {
        @Override
        public void sweep(String storeId, java.time.LocalDate date) {
        }

        @Override
        public void sweepExpiredControlledHolder(String customerId) {
            if (holderIsExpiredHold) {
                rxAllowanceHeld = false;
            }
        }
    };

    private final BookingGate gate = new BookingGate(
            catalogOf(),
            new WindowGrid(policy),
            policy,
            new V2Policy(new V2PolicyProperties(null, null, null, null, null, null, null, null, null, null, null, null, null)),
            BLACKOUT::equals,
            new RequestWeather(storeId -> sky, new StandardEnvironment()),
            null, null, null, // pool/window/capacity ledgers: consume-side only
            new RxLimitLedger(null) {
                @Override
                public boolean isHeld(String customerId) {
                    return rxAllowanceHeld;
                }
            },
            sweeper);

    private StoreCatalogV2 catalogOf() {
        return new StoreCatalogV2() {
            @Override
            public List<Store> all() {
                return List.of(boston, chicago);
            }

            @Override
            public Optional<Store> byId(String storeId) {
                return all().stream().filter(s -> s.storeId().equals(storeId)).findFirst();
            }

            @Override
            public Optional<Store> resolve(String zip, V2ServiceType serviceType) {
                return all().stream()
                        .filter(s -> s.serves(zip) && s.offers(serviceType)).findFirst();
            }
        };
    }

    private static BookingCommand.Draft droneDraft(String windowId, String payload,
                                                   String lat, String lon) {
        return new BookingCommand.Draft(windowId, "cust-1", "STANDARD",
                new BigDecimal(payload), new BigDecimal(lat), new BigDecimal(lon),
                null, null, null, null, null, null);
    }

    private static BookingCommand.Draft rxDraft(String windowId, Boolean controlled) {
        return new BookingCommand.Draft(windowId, "cust-1", "STANDARD",
                null, null, null, "rx_1", controlled, null, null, null, null);
    }

    private ErrorCode bookFails(BookingCommand.Draft draft) {
        return assertThrows(DomainException.class,
                () -> gate.validate(draft, BookingGate.Mode.BOOK, null, NOW)).code();
    }

    // --- The stage list as data ---

    @Test
    void stageEnumPinsTheChainOrder() {
        assertEquals(List.of("EXISTENCE_VALIDATION", "STORE_OPEN", "ELIGIBILITY", "BLACKOUT",
                        "HORIZON", "CUTOFF", "WEATHER", "PAYLOAD_RANGE", "RX_COMPLIANCE",
                        "POOL", "CAPACITY"),
                List.of(BookingGate.Stage.values()).stream().map(Enum::name).toList());
    }

    // --- Multi-fault ordering (AC-7.7 / AC-8.10 / R-6e) ---

    @Test
    void storeOpenBeatsBlackoutOnAClosedBlackoutDay() {
        // 2026-11-26 is both blacked out AND a full-day closure for Boston.
        assertEquals(ErrorCode.STORE_CLOSED,
                bookFails(droneDraft("w2-0202-20261126-DRONE_DELIVERY-1000",
                        "1.00", "42.3577", "-71.0637")));
    }

    @Test
    void blackoutBeatsHorizon() {
        // 2026-11-26 is also far beyond the STANDARD horizon; blackout answers.
        assertEquals(ErrorCode.BLACKOUT_DATE,
                bookFails(rxDraft("w2-0460-20261126-RX_DELIVERY-1000", null)));
    }

    @Test
    void cutoffBeatsWeather() {
        sky = WeatherCondition.FOG;
        // The same-day 08:00 flight is past its 07:30 cutoff AND grounded.
        assertEquals(ErrorCode.CUTOFF_PASSED,
                bookFails(droneDraft("w2-0202-20260713-DRONE_DELIVERY-0800",
                        "1.00", "42.3577", "-71.0637")));
    }

    @Test
    void weatherBeatsPayload() {
        sky = WeatherCondition.FOG;
        // Same-day, pre-cutoff, grounded AND 9.99 lbs: weather answers first.
        assertEquals(ErrorCode.WEATHER_GROUNDED,
                bookFails(droneDraft("w2-0202-20260713-DRONE_DELIVERY-1400",
                        "9.99", "42.3577", "-71.0637")));
    }

    @Test
    void weatherGroundsTodayOnly() {
        sky = WeatherCondition.HIGH_WINDS;
        // Tomorrow is not forecast (R-8e): the same store books for 07-14.
        gate.validate(droneDraft("w2-0202-20260714-DRONE_DELIVERY-1000",
                "1.00", "42.3577", "-71.0637"), BookingGate.Mode.BOOK, null, NOW);
    }

    // --- Stage 8 boundaries (AC-8.1 / AC-8.2, SEED-DATA trio) ---

    @Test
    void payloadFiveExactlyBooksAndFiveOhOneDoesNot() {
        BookingCommand command = gate.validate(
                droneDraft("w2-0202-20260714-DRONE_DELIVERY-1000", "5.00", "42.3577", "-71.0637"),
                BookingGate.Mode.BOOK, null, NOW);
        assertEquals(List.of(10, 11), command.plan().hours()); // flight + recharge
        assertEquals(PoolType.DRONE, command.plan().poolType());
        assertEquals(ErrorCode.PAYLOAD_EXCEEDED,
                bookFails(droneDraft("w2-0202-20260714-DRONE_DELIVERY-1000",
                        "5.01", "42.3577", "-71.0637")));
    }

    @Test
    void rangeBoundaryHonorsTheContractualRounding() {
        // Raw 10.0048 mi rounds to 10.00 and books; one ten-thousandth of a
        // degree further rounds to 10.01 and does not.
        gate.validate(droneDraft("w2-0202-20260714-DRONE_DELIVERY-1000",
                "1.00", "42.5025", "-71.0637"), BookingGate.Mode.BOOK, null, NOW);
        assertEquals(ErrorCode.OUT_OF_RANGE,
                bookFails(droneDraft("w2-0202-20260714-DRONE_DELIVERY-1000",
                        "1.00", "42.5026", "-71.0637")));
    }

    // --- Stage 1 existence: the drone envelope is a 404, not a rule failure ---

    @Test
    void outOfEnvelopeDroneHourDoesNotExist() {
        // July curfew: last start 18:00; 19:00 is off-envelope → SLOT_NOT_FOUND.
        assertEquals(ErrorCode.SLOT_NOT_FOUND,
                bookFails(droneDraft("w2-0202-20260714-DRONE_DELIVERY-1900",
                        "1.00", "42.3577", "-71.0637")));
    }

    // --- Stage 9: the controlled trio at DR-3's position ---

    @Test
    void controlledHorizonEvaluatesAtRxCompliance() {
        // 3 days out passes the STANDARD tier horizon (stage 5) and fails the
        // controlled 2-day rule at stage 9.
        assertEquals(ErrorCode.HORIZON_EXCEEDED,
                bookFails(rxDraft("w2-0460-20260716-RX_DELIVERY-1400", true)));
        // 2 days out books.
        gate.validate(rxDraft("w2-0460-20260715-RX_DELIVERY-1400", true),
                BookingGate.Mode.BOOK, null, NOW);
    }

    @Test
    void secondControlledOrderAnswersRxLimitAtStageNine() {
        rxAllowanceHeld = true;
        assertEquals(ErrorCode.RX_LIMIT,
                bookFails(rxDraft("w2-0460-20260715-RX_DELIVERY-1400", true)));
        // Non-controlled orders never trip the limit (AC-9.4).
        gate.validate(rxDraft("w2-0460-20260715-RX_DELIVERY-1400", null),
                BookingGate.Mode.BOOK, null, NOW);
    }

    @Test
    void controlledRescheduleIsForbiddenButBlackoutStillWins() {
        BookingCommand.Draft nearTarget = rxDraft("w2-0460-20260714-RX_DELIVERY-1400", true);
        assertEquals(ErrorCode.RX_RESCHEDULE_FORBIDDEN,
                assertThrows(DomainException.class, () -> gate.validate(nearTarget,
                        BookingGate.Mode.RESCHEDULE, V2ServiceType.RX_DELIVERY, NOW)).code());
        // DR-3: a controlled reschedule onto a blackout date answers
        // BLACKOUT_DATE — the earlier gate wins.
        BookingCommand.Draft blackoutTarget = rxDraft("w2-0460-20261126-RX_DELIVERY-1400", true);
        assertEquals(ErrorCode.BLACKOUT_DATE,
                assertThrows(DomainException.class, () -> gate.validate(blackoutTarget,
                        BookingGate.Mode.RESCHEDULE, V2ServiceType.RX_DELIVERY, NOW)).code());
    }

    // --- The type lock (R-7h) sits at stage 1, after existence ---

    @Test
    void crossTypeRescheduleLocksBeforeFieldLegality() {
        // A drone reservation aimed at an RX window: the stored drone fields
        // would be "alien" to RX, but the lock answers, not VALIDATION_ERROR.
        BookingCommand.Draft target = new BookingCommand.Draft(
                "w2-0460-20260715-RX_DELIVERY-1400", "cust-1", "STANDARD",
                new BigDecimal("4.20"), new BigDecimal("42.3505"), new BigDecimal("-71.0763"),
                null, null, null, null, null, null);
        assertEquals(ErrorCode.CROSS_TYPE_RESCHEDULE,
                assertThrows(DomainException.class, () -> gate.validate(target,
                        BookingGate.Mode.RESCHEDULE, V2ServiceType.DRONE_DELIVERY, NOW)).code());
    }

    // --- Stage 1 per-type field legality (R-9c / R-10h / R-11h) ---

    @Test
    void alienFieldsAnswerValidationError() {
        assertEquals(ErrorCode.VALIDATION_ERROR, bookFails(new BookingCommand.Draft(
                "w2-0460-20260715-ON_DEMAND-1000", "cust-1", "STANDARD",
                new BigDecimal("1.00"), null, null, null, null, null, null, null, null)));
        assertEquals(ErrorCode.VALIDATION_ERROR, bookFails(new BookingCommand.Draft(
                "w2-0460-20260713-ON_DEMAND-1000", "cust-1", "STANDARD",
                null, null, null, "rx_1", null, null, null, null, null)));
    }

    @Test
    void signatureRequiredCannotBeDisabled() {
        assertEquals(ErrorCode.VALIDATION_ERROR, bookFails(new BookingCommand.Draft(
                "w2-0460-20260715-RX_DELIVERY-1400", "cust-1", "STANDARD",
                null, null, null, "rx_1", null, null, Boolean.FALSE, null, null)));
    }

    @Test
    void rxDefaultsAreServerSet() {
        BookingCommand command = gate.validate(rxDraft("w2-0460-20260715-RX_DELIVERY-1400", null),
                BookingGate.Mode.BOOK, null, NOW);
        assertEquals(Boolean.FALSE, command.controlled());
        assertEquals(Boolean.TRUE, command.idVerificationRequired());
        assertEquals(Boolean.TRUE, command.signatureRequired());
    }

    // --- ON_DEMAND horizon override (R-10b) ---

    @Test
    void onDemandBooksTodayAndOnlyToday() {
        gate.validate(new BookingCommand.Draft("w2-0460-20260713-ON_DEMAND-1000",
                        "cust-1", "STANDARD", null, null, null, null, null, null, null, null, null),
                BookingGate.Mode.BOOK, null, NOW);
        assertEquals(ErrorCode.HORIZON_EXCEEDED, bookFails(new BookingCommand.Draft(
                "w2-0460-20260714-ON_DEMAND-1000", "cust-1", "STANDARD",
                null, null, null, null, null, null, null, null, null)));
    }

    // --- Stage 9 is sweep-aware (§4.8): an expired hold's allowance frees ---

    @Test
    void expiredControlledHolderIsSweptAndTheClaimRetriesOnce() {
        rxAllowanceHeld = true;
        holderIsExpiredHold = true;
        // The pre-check finds the allowance held, sweeps the lapsed hold, and
        // the single retry books; a live holder (previous test) still 409s.
        gate.validate(rxDraft("w2-0460-20260715-RX_DELIVERY-1400", true),
                BookingGate.Mode.BOOK, null, NOW);
    }

    // --- WAITLIST_JOIN mode (R-13a, §6): stages 1–8 only, v1 pair excluded ---

    @Test
    void waitlistJoinRejectsTheV1PairAsAShapeError() {
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(DomainException.class, () -> gate.validate(new BookingCommand.Draft(
                        "w2-0460-20260715-DELIVERY-1000", "cust-1", "STANDARD",
                        null, null, null, null, null, null, null, null, null),
                        BookingGate.Mode.WAITLIST_JOIN, null, NOW)).code());
    }

    @Test
    void waitlistJoinSkipsRxComplianceEntirely() {
        // Controlled, 3 days out, allowance held: stage 9 would answer twice
        // over on a BOOK — a join runs stages 1–8 only (§2.8) and passes.
        rxAllowanceHeld = true;
        gate.validate(rxDraft("w2-0460-20260716-RX_DELIVERY-1400", true),
                BookingGate.Mode.WAITLIST_JOIN, null, NOW);
    }

    @Test
    void waitlistJoinCutoffIsExclusiveAtTheBoundary() {
        // RX cutoff = start − 4 h: the 16:00 Chicago window (21:00Z) cuts off
        // at 17:00Z. A booking at exactly the cutoff instant still books
        // (R-2b inclusive); a join at that same instant is already too late.
        Instant atCutoff = Instant.parse("2026-07-13T17:00:00Z");
        BookingCommand.Draft draft = rxDraft("w2-0460-20260713-RX_DELIVERY-1600", null);
        gate.validate(draft, BookingGate.Mode.BOOK, null, atCutoff);
        assertEquals(ErrorCode.CUTOFF_PASSED,
                assertThrows(DomainException.class, () -> gate.validate(draft,
                        BookingGate.Mode.WAITLIST_JOIN, null, atCutoff)).code());
    }

    // --- PROMOTE mode (§6): only the cutoff stage is skipped ---

    @Test
    void promoteModeSkipsCutoffButNothingElse() {
        // Past the window's cutoff: BOOK rejects, PROMOTE passes (R-12b — the
        // promotion hold is the promise the queue was waiting for).
        Instant pastCutoff = Instant.parse("2026-07-13T18:00:00Z");
        BookingCommand.Draft draft = rxDraft("w2-0460-20260713-RX_DELIVERY-1600", null);
        assertEquals(ErrorCode.CUTOFF_PASSED,
                assertThrows(DomainException.class, () -> gate.validate(draft,
                        BookingGate.Mode.BOOK, null, pastCutoff)).code());
        gate.validate(draft, BookingGate.Mode.PROMOTE, null, pastCutoff);
        // …but rx-compliance re-runs at promotion time (PRD 13 edge case).
        rxAllowanceHeld = true;
        assertEquals(ErrorCode.RX_LIMIT,
                assertThrows(DomainException.class, () -> gate.validate(
                        rxDraft("w2-0460-20260713-RX_DELIVERY-1600", true),
                        BookingGate.Mode.PROMOTE, null, pastCutoff)).code());
    }

    // --- PRD 17: the ON_DEMAND pick-time deadline (R-17a / R-17b / R-17c) ---

    /** Chicago's 18:00–20:00 window on the pinned Monday; CDT, so 20:00 = 01:00Z. */
    private static final String OD_18_20 = "w2-0460-20260713-ON_DEMAND-1800";

    private static BookingCommand.Draft onDemandDraft(String windowId, Object itemCount) {
        return new BookingCommand.Draft(windowId, "cust-1", "STANDARD",
                null, null, null, null, null, null, null, null, itemCount);
    }

    private ErrorCode bookFailsAt(BookingCommand.Draft draft, Instant now) {
        return assertThrows(DomainException.class,
                () -> gate.validate(draft, BookingGate.Mode.BOOK, null, now)).code();
    }

    @Test
    void fortyFiveItemsMoveTheDeadlineTo1915Inclusive() {
        // R-17b / AC-17.2: end − max(30, 45) = 19:15 local (00:15Z). The
        // boundary is inclusive to the second (R-2b): 19:15:00 books,
        // 19:15:01 does not, and 19:16 is the PM's worked minute.
        BookingCommand command = gate.validate(onDemandDraft(OD_18_20, 45),
                BookingGate.Mode.BOOK, null, Instant.parse("2026-07-14T00:15:00Z"));
        assertEquals(45, command.itemCount());
        assertEquals(ErrorCode.CUTOFF_PASSED,
                bookFailsAt(onDemandDraft(OD_18_20, 45), Instant.parse("2026-07-14T00:15:01Z")));
        assertEquals(ErrorCode.CUTOFF_PASSED,
                bookFailsAt(onDemandDraft(OD_18_20, 45), Instant.parse("2026-07-14T00:16:00Z")));
    }

    @Test
    void ninetyItemsAreTheLargestBasketAndOrderUntil1830() {
        // R-17c: 90 items is the biggest basket that fits at all; its personal
        // deadline is end − 90 = start + 30 = 18:30 local (23:30Z), inclusive.
        gate.validate(onDemandDraft(OD_18_20, 90),
                BookingGate.Mode.BOOK, null, Instant.parse("2026-07-13T23:30:00Z"));
        assertEquals(ErrorCode.CUTOFF_PASSED,
                bookFailsAt(onDemandDraft(OD_18_20, 90), Instant.parse("2026-07-13T23:31:00Z")));
    }

    @Test
    void thirtyItemsKeepThePrd10CutoffAndThirtyOneShiftsTheFirstMinute() {
        // AC-17.3: ≤ 30 items sit inside the dispatch buffer — 19:30 (00:30Z)
        // still books, exactly R-10c; 31 items bind at 19:29.
        Instant at1929 = Instant.parse("2026-07-14T00:29:00Z");
        Instant at1930 = Instant.parse("2026-07-14T00:30:00Z");
        gate.validate(onDemandDraft(OD_18_20, 30), BookingGate.Mode.BOOK, null, at1930);
        gate.validate(onDemandDraft(OD_18_20, 31), BookingGate.Mode.BOOK, null, at1929);
        assertEquals(ErrorCode.CUTOFF_PASSED, bookFailsAt(onDemandDraft(OD_18_20, 31), at1930));
    }

    @Test
    void absentItemCountDefaultsToOneAndReducesToPrd10() {
        // AC-17.1: no itemCount = basket of 1 — the shipped end − 30 boundary
        // to the second, and the default echoes on the command (R-17a).
        BookingCommand command = gate.validate(onDemandDraft(OD_18_20, null),
                BookingGate.Mode.BOOK, null, Instant.parse("2026-07-14T00:30:00Z"));
        assertEquals(1, command.itemCount());
        assertEquals(ErrorCode.CUTOFF_PASSED,
                bookFailsAt(onDemandDraft(OD_18_20, null), Instant.parse("2026-07-14T00:30:01Z")));
    }

    @Test
    void ninetyOneItemsAnswerOrderTooLargeAtTheEnvelopeStage() {
        // AC-17.4: over the ceiling at an early clock (07:00 local) — the
        // stage-6 deadline (18:29) is far ahead, so stage 8 answers.
        assertEquals(ErrorCode.ORDER_TOO_LARGE, bookFails(onDemandDraft(OD_18_20, 91)));
        // …and exactly 90 at the same early instant books (the ceiling is inclusive).
        gate.validate(onDemandDraft(OD_18_20, 90), BookingGate.Mode.BOOK, null, NOW);
    }

    @Test
    void cutoffBeatsOrderTooLargeOnALateOversizedBasket() {
        // R-17b is total + R-7a order: a 91-item basket at 19:45 (00:45Z) is
        // past its computed 18:29 deadline, so the cutoff stage answers
        // CUTOFF_PASSED before the envelope stage can say ORDER_TOO_LARGE.
        assertEquals(ErrorCode.CUTOFF_PASSED,
                bookFailsAt(onDemandDraft(OD_18_20, 91), Instant.parse("2026-07-14T00:45:00Z")));
        // The formula stays total for absurd integers too — the clamped
        // deadline sits years in the past, same verdict, no overflow.
        assertEquals(ErrorCode.CUTOFF_PASSED, bookFails(onDemandDraft(OD_18_20, 99_999_999_999L)));
    }

    @Test
    void malformedItemCountsAreShapeErrors() {
        // AC-17.5: zero, negative, fractional, string and boolean values all
        // fail at the R-7a validation stage, never deeper.
        for (Object malformed : List.of(0, -3, 2.5d, "12", Boolean.TRUE)) {
            assertEquals(ErrorCode.VALIDATION_ERROR,
                    bookFails(onDemandDraft(OD_18_20, malformed)), "itemCount=" + malformed);
        }
    }

    @Test
    void itemCountIsAlienOffOnDemand() {
        // R-17a / R-10h: the field belongs to ON_DEMAND alone — the v1 pair
        // and the other v2 types reject it as a shape error.
        assertEquals(ErrorCode.VALIDATION_ERROR, bookFails(new BookingCommand.Draft(
                "w2-0460-20260713-DELIVERY-1000", "cust-1", "STANDARD",
                null, null, null, null, null, null, null, null, 5)));
        assertEquals(ErrorCode.VALIDATION_ERROR, bookFails(new BookingCommand.Draft(
                "w2-0202-20260714-DRONE_DELIVERY-1000", "cust-1", "STANDARD",
                new BigDecimal("1.00"), new BigDecimal("42.3577"), new BigDecimal("-71.0637"),
                null, null, null, null, null, 5)));
    }

    @Test
    void rescheduleCarriesTheStoredBasketIntoTheTargetDeadline() {
        // R-17f: a same-type move re-validates the target with the STORED
        // itemCount — 45 items make the 18–20 target's own deadline 19:15.
        BookingCommand.Draft stored = onDemandDraft(OD_18_20, 45);
        gate.validate(stored, BookingGate.Mode.RESCHEDULE, V2ServiceType.ON_DEMAND,
                Instant.parse("2026-07-14T00:15:00Z"));
        assertEquals(ErrorCode.CUTOFF_PASSED,
                assertThrows(DomainException.class, () -> gate.validate(stored,
                        BookingGate.Mode.RESCHEDULE, V2ServiceType.ON_DEMAND,
                        Instant.parse("2026-07-14T00:16:00Z"))).code());
    }
}
