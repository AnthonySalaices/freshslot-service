package dev.freshslot.service.domain.v2;

import dev.freshslot.service.domain.store.V2ServiceType;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * Domain-facing view of the 2.0 policy/seed numbers: the store catalog seeds,
 * the R-7f pool sizes, and the capability → pool-type wiring (R-7b). DRIVER
 * pools exist at every store for reporting/snapshots only — they never gate a
 * booking, because v1 DELIVERY/PICKUP capacity semantics are frozen.
 */
@Component
public class V2Policy {

    /** The pool that reports on every store regardless of capabilities (R-7b). */
    public static final String DRIVER_POOL = "DRIVER";

    private final V2PolicyProperties props;
    private final AutoCareMenu autoCareMenu;
    private final FeeSchedule feeSchedule;

    public V2Policy(V2PolicyProperties props) {
        this.props = props;
        // The R-11a menu binds from freshslot.v2.auto-care-menu; an environment
        // that configures none gets the shipped normative menu.
        this.autoCareMenu = props.autoCareMenu().isEmpty()
                ? AutoCareMenu.shipped()
                : AutoCareMenu.fromSeeds(props.autoCareMenu());
        // The R-14a schedule binds from freshslot.v2.fees + surge-steps-cents;
        // omitted entries fall back to the shipped normative numbers.
        this.feeSchedule = FeeSchedule.fromConfig(props.fees(), props.surgeStepsCents());
    }

    public List<V2PolicyProperties.StoreSeed> storeSeeds() {
        return props.stores();
    }

    public List<V2PolicyProperties.HolidayOverrideSeed> holidayOverrideSeeds() {
        return props.holidayOverrides();
    }

    /** Configured size for a pool type; a capability with no configured pool is size 0. */
    public int poolSize(String poolType) {
        return props.pools().getOrDefault(poolType, 0);
    }

    /** The pool type gating a service type (R-7b); empty for the ungated v1 pair. */
    public static Optional<String> poolTypeFor(V2ServiceType serviceType) {
        return switch (serviceType) {
            case DELIVERY, PICKUP -> Optional.empty();
            case DRONE_DELIVERY -> Optional.of("DRONE");
            case RX_DELIVERY -> Optional.of("PHARMACIST");
            case ON_DEMAND -> Optional.of("COURIER");
            case AUTO_CARE -> Optional.of("BAY");
        };
    }

    /**
     * The pools a store's capabilities imply, plus DRIVER always, each with
     * its configured size — exactly what the seeder writes to
     * {@code resource_pools}.
     */
    public Map<String, Integer> poolsFor(Set<V2ServiceType> capabilities) {
        Map<String, Integer> pools = new LinkedHashMap<>();
        for (V2ServiceType capability : capabilities.stream().sorted().toList()) {
            poolTypeFor(capability).ifPresent(poolType -> pools.put(poolType, poolSize(poolType)));
        }
        pools.put(DRIVER_POOL, poolSize(DRIVER_POOL));
        return pools;
    }

    /** CART hold TTL in seconds (R-12a: 600), measured on the request clock. */
    public long holdTtlSeconds() {
        return props.holdTtlSeconds();
    }

    /** PROMOTION hold TTL in seconds (R-13c: 900), fresh per cascade hop. */
    public long promotionTtlSeconds() {
        return props.promotionTtlSeconds();
    }

    /** How long a completed idempotency outcome replays (R-12e: 86 400). */
    public long idempotencyTtlSeconds() {
        return props.idempotencyTtlSeconds();
    }

    /** The G9 per-window waitlist depth bound (R-13b: 10). */
    public int waitlistDepth() {
        return props.waitlistDepth();
    }

    /** The G15 every-N mutation counter threshold (R-15b: 25). */
    public int snapshotMutationThreshold() {
        return props.snapshotMutationThreshold();
    }

    /** How many snapshots per (store, date) survive (R-15d: 20; seq never renumbers). */
    public int snapshotRetention() {
        return props.snapshotRetention();
    }

    /** The R-14a fee schedule with the R-10e surge dollars bound in. */
    public FeeSchedule feeSchedule() {
        return feeSchedule;
    }

    public AutoCareMenu autoCareMenu() {
        return autoCareMenu;
    }

    public Set<String> autoCareServiceCodes() {
        return autoCareMenu.codes();
    }

    public OptionalInt autoCareDurationHours(String serviceCode) {
        return autoCareMenu.durationHours(serviceCode);
    }
}
