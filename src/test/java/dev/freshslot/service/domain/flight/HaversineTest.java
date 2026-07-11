package dev.freshslot.service.domain.flight;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * SEED-DATA §6's verified haversine fixtures as executable facts — every
 * worked example, the per-store in/out reference dropoffs, and the
 * rounding-is-contractual boundary trio (R-8c): raw 10.0048 rounds to 10.00
 * and books.
 */
class HaversineTest {

    private static final BigDecimal BOSTON_LAT = new BigDecimal("42.3577");
    private static final BigDecimal BOSTON_LON = new BigDecimal("-71.0637");
    private static final BigDecimal CHICAGO_LAT = new BigDecimal("41.8858");
    private static final BigDecimal CHICAGO_LON = new BigDecimal("-87.6229");
    private static final BigDecimal PHOENIX_LAT = new BigDecimal("33.4484");
    private static final BigDecimal PHOENIX_LON = new BigDecimal("-112.0740");

    private static BigDecimal distance(BigDecimal lat1, BigDecimal lon1, String lat2, String lon2) {
        return Haversine.distanceMiles(lat1, lon1, new BigDecimal(lat2), new BigDecimal(lon2));
    }

    // --- EX1: store-0460 → Lincoln Park (in range) ---

    @Test
    void chicagoToLincolnParkRoundsToFourSixtyThree() {
        assertEquals(new BigDecimal("4.63"),
                distance(CHICAGO_LAT, CHICAGO_LON, "41.9484", "-87.6553"));
    }

    // --- EX2: the rounding-is-contractual boundary trio (same meridian) ---

    @Test
    void boundaryTrioPinsTheContractualRounding() {
        // raw 9.997915 → 10.00: books
        assertEquals(new BigDecimal("10.00"),
                distance(BOSTON_LAT, BOSTON_LON, "42.5024", "-71.0637"));
        // raw 10.004825 > 10, yet rounds to 10.00: the rounding saves it
        assertEquals(new BigDecimal("10.00"),
                distance(BOSTON_LAT, BOSTON_LON, "42.5025", "-71.0637"));
        // raw 10.011734 → 10.01: OUT_OF_RANGE
        assertEquals(new BigDecimal("10.01"),
                distance(BOSTON_LAT, BOSTON_LON, "42.5026", "-71.0637"));
    }

    // --- EX3: store-0850 → Mesa (out of range) ---

    @Test
    void phoenixToMesaRoundsToFourteenSeventeen() {
        assertEquals(new BigDecimal("14.17"),
                distance(PHOENIX_LAT, PHOENIX_LON, "33.4152", "-111.8315"));
    }

    // --- The per-drone-store reference dropoffs (SEED-DATA §6 table) ---

    @Test
    void perStoreReferenceDropoffsMatchTheFixtureTable() {
        assertEquals(new BigDecimal("0.81"),
                distance(BOSTON_LAT, BOSTON_LON, "42.3505", "-71.0763"));   // Back Bay in
        assertEquals(new BigDecimal("38.31"),
                distance(BOSTON_LAT, BOSTON_LON, "42.2626", "-71.8023"));   // Worcester out
        assertEquals(new BigDecimal("11.50"),
                distance(CHICAGO_LAT, CHICAGO_LON, "42.0451", "-87.6877")); // Evanston out
        assertEquals(new BigDecimal("0.33"),
                distance(PHOENIX_LAT, PHOENIX_LON, "33.4519", "-112.0700")); // downtown in
    }

    @Test
    void dropoffAtTheStoreItselfIsZeroMiles() {
        assertEquals(new BigDecimal("0.00"),
                Haversine.distanceMiles(BOSTON_LAT, BOSTON_LON, BOSTON_LAT, BOSTON_LON)); // AC-8.2
    }
}
