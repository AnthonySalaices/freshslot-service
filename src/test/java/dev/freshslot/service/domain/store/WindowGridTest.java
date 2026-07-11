package dev.freshslot.service.domain.store;

import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.BookingPolicyProperties;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TECH-SPEC §3's consequence list as executable facts — the DR-1 off-by-ones
 * QA's decision tables pin (WORK-PACKAGES WP1 risk 1) and the
 * 404-vs-STORE_CLOSED split (risk 2).
 */
class WindowGridTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 7, 13);
    private static final LocalDate SUNDAY = LocalDate.of(2026, 7, 19);
    private static final LocalDate CHRISTMAS_EVE = LocalDate.of(2026, 12, 24);
    private static final LocalDate JANUARY_DAY = LocalDate.of(2026, 1, 15);
    private static final LocalDate JUNE_DAY = LocalDate.of(2026, 6, 15);

    private final WindowGrid grid = new WindowGrid(new BookingPolicy(
            new BookingPolicyProperties(8, 20, 3, 8, 1, 2, 1, 3, 7, List.of())));

    private final Store store = new Store("store-0460", 460, "Chicago Loop", "60601",
            new BigDecimal("41.8858"), new BigDecimal("-87.6229"),
            Set.of(V2ServiceType.values()), List.of("60601"),
            Map.of(), // no DOW rows: R-6d defaults apply through the three-level chain
            Map.of(CHRISTMAS_EVE, new HolidayOverride(CHRISTMAS_EVE, false,
                    LocalTime.of(8, 0), LocalTime.of(16, 0))));

    // --- DR-1: v1 pair keeps 13 starts; pool-gated hourly types get 12 ---

    @Test
    void v1PairOffersThirteenStartsOnAWeekday() {
        List<WindowGrid.Window> day = grid.windowsFor(store, MONDAY, V2ServiceType.DELIVERY);
        assertEquals(13, day.size());
        assertEquals(LocalTime.of(8, 0), day.getFirst().start());
        assertEquals(LocalTime.of(20, 0), day.getLast().start());
    }

    @Test
    void poolGatedHourlyGridEndsAtTwenty() {
        List<WindowGrid.Window> day = grid.windowsFor(store, MONDAY, V2ServiceType.RX_DELIVERY);
        assertEquals(12, day.size());
        assertEquals(LocalTime.of(19, 0), day.getLast().start());
        assertEquals(LocalTime.of(20, 0), day.getLast().end());
    }

    // --- Sunday default hours (09:00–19:00) ---

    @Test
    void sundayHourlyGridRunsNineToEighteen() {
        List<WindowGrid.Window> day = grid.windowsFor(store, SUNDAY, V2ServiceType.PICKUP);
        assertEquals(LocalTime.of(9, 0), day.getFirst().start());
        assertEquals(LocalTime.of(18, 0), day.getLast().start());
    }

    @Test
    void sundayOnDemandOffersExactlyFourWindows() {
        List<WindowGrid.Window> day = grid.windowsFor(store, SUNDAY, V2ServiceType.ON_DEMAND);
        assertEquals(List.of(10, 12, 14, 16), day.stream().map(w -> w.start().getHour()).toList());
    }

    @Test
    void weekdayOnDemandOffersSixEvenAlignedWindows() {
        List<WindowGrid.Window> day = grid.windowsFor(store, MONDAY, V2ServiceType.ON_DEMAND);
        assertEquals(List.of(8, 10, 12, 14, 16, 18), day.stream().map(w -> w.start().getHour()).toList());
    }

    // --- 2026-12-24 holiday override (08:00–16:00) ---

    @Test
    void christmasEveLastStartsPerType() {
        assertEquals(LocalTime.of(15, 0),
                grid.windowsFor(store, CHRISTMAS_EVE, V2ServiceType.RX_DELIVERY).getLast().start());
        assertEquals(LocalTime.of(14, 0),
                grid.windowsFor(store, CHRISTMAS_EVE, V2ServiceType.ON_DEMAND).getLast().start());
        assertEquals(LocalTime.of(13, 0),
                grid.windowsFor(store, CHRISTMAS_EVE, V2ServiceType.AUTO_CARE, 3).getLast().start());
    }

    // --- AUTO_CARE span existence vs hours (AC-11.2 / AC-11.3) ---

    @Test
    void fullDetailSeventeenExistsAndEighteenDoesNot() {
        WindowId seventeen = new WindowId("0460", MONDAY, V2ServiceType.AUTO_CARE, LocalTime.of(17, 0));
        WindowId eighteen = new WindowId("0460", MONDAY, V2ServiceType.AUTO_CARE, LocalTime.of(18, 0));
        assertTrue(grid.exists(seventeen, 3));
        assertFalse(grid.exists(eighteen, 3)); // span past 20:00 → 404 side
    }

    @Test
    void sundayFullDetailSixteenBooksSeventeenIsStoreClosed() {
        WindowId sixteen = new WindowId("0460", SUNDAY, V2ServiceType.AUTO_CARE, LocalTime.of(16, 0));
        WindowId seventeen = new WindowId("0460", SUNDAY, V2ServiceType.AUTO_CARE, LocalTime.of(17, 0));
        assertEquals(WindowGrid.Verdict.EXISTS, grid.verdict(store, sixteen, 3));
        assertEquals(WindowGrid.Verdict.STORE_CLOSED, grid.verdict(store, seventeen, 3)); // grid-valid, past close
    }

    // --- Drone daylight/curfew envelope (AC-8.3) ---

    @Test
    void januaryDroneDayIsEightToSeventeen() {
        List<WindowGrid.Window> day = grid.windowsFor(store, JANUARY_DAY, V2ServiceType.DRONE_DELIVERY);
        assertEquals(LocalTime.of(8, 0), day.getFirst().start());
        assertEquals(LocalTime.of(16, 0), day.getLast().start()); // dusk 17:00 binds
        assertFalse(grid.exists(
                new WindowId("0460", JANUARY_DAY, V2ServiceType.DRONE_DELIVERY, LocalTime.of(17, 0)), 1));
    }

    @Test
    void juneDroneCurfewBindsAtNineteen() {
        List<WindowGrid.Window> day = grid.windowsFor(store, JUNE_DAY, V2ServiceType.DRONE_DELIVERY);
        assertEquals(LocalTime.of(18, 0), day.getLast().start()); // curfew 19:00, not dusk 21:00
    }

    // --- Cutoffs (per-type leads, ON_DEMAND end-based) ---

    @Test
    void onDemandCutoffIsThirtyMinutesBeforeWindowEnd() {
        WindowGrid.Window noon = grid.windowsFor(store, MONDAY, V2ServiceType.ON_DEMAND).get(2);
        assertEquals(LocalTime.of(12, 0), noon.start());
        assertEquals(LocalTime.of(13, 30),
                grid.cutoffAt(noon, ZoneId.of("America/Chicago")).toLocalTime());
    }

    @Test
    void autoCareHasNoWindowCap() {
        assertThrows(IllegalArgumentException.class,
                () -> grid.bookingCapFor(V2ServiceType.AUTO_CARE, 10));
    }

    // --- WindowId shape (R-6h) ---

    @Test
    void windowIdRoundTripsAndMapsToV1SlotId() {
        WindowId id = WindowId.parse("w2-0460-20260715-ON_DEMAND-1000").orElseThrow();
        assertEquals("w2-0460-20260715-ON_DEMAND-1000", id.value());
        assertEquals("store-0460", id.storeId());

        WindowId delivery = WindowId.parse("w2-0460-20260715-DELIVERY-0800").orElseThrow();
        assertEquals("slot-2026-07-15-60601-DELIVERY-08", delivery.toV1SlotId(store));
    }

    @Test
    void windowIdParseRejectsMalformedAndForeignShapes() {
        assertTrue(WindowId.parse(null).isEmpty());
        assertTrue(WindowId.parse("slot-2026-07-15-60601-DELIVERY-08").isEmpty()); // 7-piece v1 shape
        assertTrue(WindowId.parse("w2-0460-20260715-DRONE-1000").isEmpty());       // the DRONE trap
        assertTrue(WindowId.parse("w2-0460-2026-07-15-DELIVERY-0800").isEmpty());
        assertTrue(WindowId.parse("w2-0460-20260715-DELIVERY-2500").isEmpty());
    }

    @Test
    void closedDayListsNothing() {
        LocalDate laborDay = LocalDate.of(2026, 9, 7);
        Store phoenix = new Store("store-0850", 850, "Phoenix Central", "85001",
                new BigDecimal("33.4484"), new BigDecimal("-112.0740"),
                Set.of(V2ServiceType.RX_DELIVERY), List.of("85001"), Map.of(),
                Map.of(laborDay, new HolidayOverride(laborDay, true, null, null)));
        assertTrue(grid.windowsFor(phoenix, laborDay, V2ServiceType.RX_DELIVERY).isEmpty());
        assertEquals(WindowGrid.Verdict.STORE_CLOSED, grid.verdict(phoenix,
                new WindowId("0850", laborDay, V2ServiceType.RX_DELIVERY, LocalTime.of(10, 0)), 1));
    }
}
