package dev.freshslot.service.domain.v2;

import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.store.V2ServiceType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The R-14a schedule as executable facts: every (type, tier) cell, the
 * DRONE_DELIVERY HALF_UP 50% figure, the surge × waiver interaction (surge
 * never waived, R-14b), and the DR-12 rendering that pins the wire bytes.
 */
class FeeScheduleTest {

    private final FeeSchedule schedule = FeeSchedule.shipped();

    private FeeQuote quote(V2ServiceType type, CustomerTier tier) {
        return schedule.quote(type, tier, 0, null);
    }

    // --- AC-14.1: the schedule table, both tiers ---

    @Test
    void deliveryIsWaivedForPremium() {
        assertEquals(FeeQuote.of(499, 0), quote(V2ServiceType.DELIVERY, CustomerTier.STANDARD));
        assertEquals(FeeQuote.of(0, 0), quote(V2ServiceType.DELIVERY, CustomerTier.PREMIUM));
    }

    @Test
    void pickupIsFreeForEveryoneButStillANumber() {
        assertEquals(FeeQuote.of(0, 0), quote(V2ServiceType.PICKUP, CustomerTier.STANDARD));
        assertEquals(FeeQuote.of(0, 0), quote(V2ServiceType.PICKUP, CustomerTier.PREMIUM));
    }

    @Test
    void dronePremiumIsExactlyFiveDollarsHalfUp() {
        assertEquals(FeeQuote.of(999, 0), quote(V2ServiceType.DRONE_DELIVERY, CustomerTier.STANDARD));
        // 999 / 2 = 499.5 → HALF_UP → 500, never 499 (AC-14.1's sharp edge).
        assertEquals(FeeQuote.of(500, 0), quote(V2ServiceType.DRONE_DELIVERY, CustomerTier.PREMIUM));
    }

    @Test
    void rxIsWaivedForPremium() {
        assertEquals(FeeQuote.of(299, 0), quote(V2ServiceType.RX_DELIVERY, CustomerTier.STANDARD));
        assertEquals(FeeQuote.of(0, 0), quote(V2ServiceType.RX_DELIVERY, CustomerTier.PREMIUM));
    }

    @Test
    void autoCareChargesTheMenuPriceToBothTiers() {
        assertEquals(FeeQuote.of(19999, 0),
                schedule.quote(V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, 0, 19999));
        assertEquals(FeeQuote.of(19999, 0),
                schedule.quote(V2ServiceType.AUTO_CARE, CustomerTier.PREMIUM, 0, 19999));
    }

    @Test
    void autoCareWithoutAMenuPriceIsAProgrammingError() {
        assertThrows(IllegalArgumentException.class,
                () -> schedule.quote(V2ServiceType.AUTO_CARE, CustomerTier.STANDARD, 0, null));
    }

    // --- AC-14.2 / R-14b: surge composes with base and is NEVER waived ---

    @Test
    void onDemandSurgeComposesAdditivelyPerTierIndex() {
        assertEquals(FeeQuote.of(799, 0),
                schedule.quote(V2ServiceType.ON_DEMAND, CustomerTier.STANDARD, 0, null));
        // Tier 1: STANDARD 9.99 total, PREMIUM pays exactly the 2.00 surge.
        assertEquals(new FeeQuote(799, 200, 999),
                schedule.quote(V2ServiceType.ON_DEMAND, CustomerTier.STANDARD, 1, null));
        assertEquals(new FeeQuote(0, 200, 200),
                schedule.quote(V2ServiceType.ON_DEMAND, CustomerTier.PREMIUM, 1, null));
        // Tier 2: 12.99 / 5.00 (AC-14.2 with AC-10.4/10.5).
        assertEquals(new FeeQuote(799, 500, 1299),
                schedule.quote(V2ServiceType.ON_DEMAND, CustomerTier.STANDARD, 2, null));
        assertEquals(new FeeQuote(0, 500, 500),
                schedule.quote(V2ServiceType.ON_DEMAND, CustomerTier.PREMIUM, 2, null));
    }

    @Test
    void surgeNeverAppliesOutsideOnDemand() {
        // A surge tier handed to any other type prices as if it were 0 (R-14b).
        assertEquals(FeeQuote.of(999, 0),
                schedule.quote(V2ServiceType.DRONE_DELIVERY, CustomerTier.STANDARD, 2, null));
        assertEquals(FeeQuote.of(0, 0),
                schedule.quote(V2ServiceType.DELIVERY, CustomerTier.PREMIUM, 2, null));
    }

    @Test
    void surgeTierIndexClampsToTheTopStep() {
        assertEquals(new FeeQuote(799, 500, 1299),
                schedule.quote(V2ServiceType.ON_DEMAND, CustomerTier.STANDARD, 7, null));
    }

    // --- HALF_UP arithmetic on its own ---

    @Test
    void halfUpFiftyPercentRoundsHalvesUpAndEvensExactly() {
        assertEquals(500, FeeSchedule.halfUpFiftyPercent(999));
        assertEquals(499, FeeSchedule.halfUpFiftyPercent(998));
        assertEquals(1, FeeSchedule.halfUpFiftyPercent(1));
        assertEquals(0, FeeSchedule.halfUpFiftyPercent(0));
        assertEquals(50, FeeSchedule.halfUpFiftyPercent(99));
    }

    // --- Config binding: amounts move, semantics never do ---

    @Test
    void configOverridesAmountsAndFallsBackToShipped() {
        FeeSchedule custom = FeeSchedule.fromConfig(
                Map.of("DRONE_DELIVERY", 1001), List.of());
        // Overridden amount, same 50% HALF_UP semantics: 500.5 → 501.
        assertEquals(FeeQuote.of(501, 0),
                custom.quote(V2ServiceType.DRONE_DELIVERY, CustomerTier.PREMIUM, 0, null));
        // Untouched types keep the shipped numbers.
        assertEquals(FeeQuote.of(499, 0),
                custom.quote(V2ServiceType.DELIVERY, CustomerTier.STANDARD, 0, null));
        assertEquals(new FeeQuote(799, 200, 999),
                custom.quote(V2ServiceType.ON_DEMAND, CustomerTier.STANDARD, 1, null));
    }

    // --- DR-12 rendering ---

    @Test
    void rendersIntegerCentsAsExactTwoDecimalStrings() {
        assertEquals("0.00", FeeQuote.render(0));
        assertEquals("2.00", FeeQuote.render(200));
        assertEquals("4.99", FeeQuote.render(499));
        assertEquals("5.00", FeeQuote.render(500));
        assertEquals("12.99", FeeQuote.render(1299));
        assertEquals("199.99", FeeQuote.render(19999));
        assertEquals("0.05", FeeQuote.render(5));
    }
}
