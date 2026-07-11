package dev.freshslot.service.domain.flight;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * The contractual great-circle distance of PRD 8 R-8c: haversine with Earth
 * radius 3958.8 miles, computed with double trig, then rounded HALF_UP to
 * 2 decimals via {@link BigDecimal#setScale} on the string-converted double.
 * The rounding is part of the contract — a raw 10.0048 mi rounds to 10.00 and
 * books (SEED-DATA §6 is the conformance fixture) — so callers must compare
 * the ROUNDED value, never the raw one.
 */
public final class Haversine {

    public static final double EARTH_RADIUS_MILES = 3958.8;

    private Haversine() {
    }

    /** Distance in miles, rounded HALF_UP to exactly 2 decimals. */
    public static BigDecimal distanceMiles(BigDecimal lat1, BigDecimal lon1,
                                           BigDecimal lat2, BigDecimal lon2) {
        double phi1 = Math.toRadians(lat1.doubleValue());
        double phi2 = Math.toRadians(lat2.doubleValue());
        double deltaPhi = Math.toRadians(lat2.doubleValue() - lat1.doubleValue());
        double deltaLambda = Math.toRadians(lon2.doubleValue() - lon1.doubleValue());

        double sinHalfPhi = Math.sin(deltaPhi / 2);
        double sinHalfLambda = Math.sin(deltaLambda / 2);
        double a = sinHalfPhi * sinHalfPhi
                + Math.cos(phi1) * Math.cos(phi2) * sinHalfLambda * sinHalfLambda;
        double raw = 2 * EARTH_RADIUS_MILES * Math.asin(Math.sqrt(a));

        // Decimal(str(d)) semantics: round the decimal rendering of the double,
        // not the binary double itself (SEED-DATA §6 implementation note).
        return new BigDecimal(Double.toString(raw)).setScale(2, RoundingMode.HALF_UP);
    }
}
