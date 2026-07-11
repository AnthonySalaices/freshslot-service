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

    /**
     * The R-11a service menu's durations (whole hours; the grid is the
     * contract). Prices land with the PRD 14 fee schedule in a later work
     * package, where the menu moves to {@code freshslot.v2.auto-care-menu}
     * configuration (AutoCareMenu); WP1 needs only code validity + duration
     * for the availability grid.
     */
    private static final Map<String, Integer> AUTO_CARE_DURATION_HOURS = autoCareMenu();

    private static Map<String, Integer> autoCareMenu() {
        Map<String, Integer> menu = new LinkedHashMap<>();
        menu.put("OIL_CHANGE", 1);
        menu.put("TIRE_ROTATION", 1);
        menu.put("BRAKE_SERVICE", 2);
        menu.put("FULL_DETAIL", 3);
        return menu;
    }

    private final V2PolicyProperties props;

    public V2Policy(V2PolicyProperties props) {
        this.props = props;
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

    public Set<String> autoCareServiceCodes() {
        return AUTO_CARE_DURATION_HOURS.keySet();
    }

    public OptionalInt autoCareDurationHours(String serviceCode) {
        Integer duration = AUTO_CARE_DURATION_HOURS.get(serviceCode);
        return duration == null ? OptionalInt.empty() : OptionalInt.of(duration);
    }
}
