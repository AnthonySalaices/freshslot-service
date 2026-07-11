package dev.freshslot.service.domain.flight;

import dev.freshslot.service.domain.DomainException;

import java.math.BigDecimal;

/**
 * The physics gates of PRD 8, evaluated at the payload/range stage of the
 * R-7a chain (after weather, before rx-compliance). Both boundaries are
 * inclusive: exactly 5.00 lbs flies, a distance that ROUNDS to 10.00 miles
 * flies (the {@link Haversine} rounding is contractual, R-8c). The
 * daylight/curfew envelope is not here — it is window existence, owned by
 * {@code WindowGrid} (R-8d).
 */
public final class DroneRules {

    /** Maximum payload, inclusive (R-8b). */
    public static final BigDecimal MAX_PAYLOAD_LBS = new BigDecimal("5.00");

    /** Maximum rounded dropoff distance from the store, inclusive (R-8c). */
    public static final BigDecimal MAX_RANGE_MILES = new BigDecimal("10.00");

    private DroneRules() {
    }

    /** @throws DomainException PAYLOAD_EXCEEDED when the payload tops 5.00 lbs */
    public static void checkPayload(BigDecimal payloadLbs) {
        if (payloadLbs.compareTo(MAX_PAYLOAD_LBS) > 0) {
            throw DomainException.payloadExceeded(payloadLbs);
        }
    }

    /**
     * Range gates the dropoff coordinates, not the customer ZIP: distance is
     * store catalog lat/lon → request dropoff.
     *
     * @throws DomainException OUT_OF_RANGE when the rounded distance tops 10.00 mi
     */
    public static void checkRange(BigDecimal storeLat, BigDecimal storeLon,
                                  BigDecimal dropoffLat, BigDecimal dropoffLon) {
        BigDecimal distance = Haversine.distanceMiles(storeLat, storeLon, dropoffLat, dropoffLon);
        if (distance.compareTo(MAX_RANGE_MILES) > 0) {
            throw DomainException.outOfRange(distance);
        }
    }
}
