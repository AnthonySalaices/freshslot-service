package dev.freshslot.service.domain.store;

import java.util.Optional;

/**
 * The full 2.0 service-type catalog (PRD 6 R-6b): the frozen v1 pair plus the
 * four new channels. Names never contain hyphens (v1 slot ids split on '-'),
 * and the literal {@code DRONE} is not a member — parsing rejects it by
 * construction, which is what keeps the v1 suite's AVAIL-009 row true forever.
 * The v1 {@link dev.freshslot.service.domain.ServiceType} enum is untouched.
 */
public enum V2ServiceType {
    DELIVERY,
    PICKUP,
    DRONE_DELIVERY,
    RX_DELIVERY,
    ON_DEMAND,
    AUTO_CARE;

    public static Optional<V2ServiceType> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The frozen pair whose capacity lives in the v1 {@code slot_capacity} ledger (R-7i). */
    public boolean isV1Pair() {
        return this == DELIVERY || this == PICKUP;
    }
}
