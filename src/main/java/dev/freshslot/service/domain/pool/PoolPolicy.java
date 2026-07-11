package dev.freshslot.service.domain.pool;

import dev.freshslot.service.domain.store.V2ServiceType;

import java.util.Optional;

/**
 * The per-type pool wiring of PRD 7: which pool gates each service type
 * (R-7b) and how many turnaround hours a commitment appends after its window
 * (R-7c) — DRONE_DELIVERY +1 recharge hour, ON_DEMAND +1 return-leg hour,
 * RX_DELIVERY and AUTO_CARE none. The v1 pair is ungated: DRIVER pools report
 * but never gate.
 */
public final class PoolPolicy {

    private PoolPolicy() {
    }

    /** The pool gating a service type (R-7b); empty for the ungated v1 pair. */
    public static Optional<PoolType> gatingPoolFor(V2ServiceType serviceType) {
        return switch (serviceType) {
            case DELIVERY, PICKUP -> Optional.empty();
            case DRONE_DELIVERY -> Optional.of(PoolType.DRONE);
            case RX_DELIVERY -> Optional.of(PoolType.PHARMACIST);
            case ON_DEMAND -> Optional.of(PoolType.COURIER);
            case AUTO_CARE -> Optional.of(PoolType.BAY);
        };
    }

    /** Turnaround hours committed immediately after the window (R-7c). */
    public static int turnaroundHours(V2ServiceType serviceType) {
        return switch (serviceType) {
            case DRONE_DELIVERY, ON_DEMAND -> 1;
            case DELIVERY, PICKUP, RX_DELIVERY, AUTO_CARE -> 0;
        };
    }
}
