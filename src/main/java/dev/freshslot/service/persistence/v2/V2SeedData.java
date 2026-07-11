package dev.freshslot.service.persistence.v2;

import dev.freshslot.service.domain.store.StoreHours;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.domain.v2.V2PolicyProperties.HolidayOverrideSeed;
import dev.freshslot.service.domain.v2.V2PolicyProperties.StoreSeed;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Deterministic startup seed for the 2.0 catalog: stores (with capabilities
 * and served ZIPs), all 7 day-of-week hours rows per store, holiday overrides,
 * and resource-pool sizes — the SEED-DATA.md dataset, taken from
 * {@code freshslot.v2.*} configuration. Idempotent across restarts: existing
 * rows are left untouched unless a config override changed a seeded value, in
 * which case that row (and only that row) is updated.
 *
 * <p>Nothing else is seeded: per-date pool hours, window capacity rows and
 * friends are created lazily on first use, the CapacityLedger prepare pattern.
 * The v1 blackout seeder ({@code SeedData}) is untouched and runs alongside.
 */
@Component
public class V2SeedData implements ApplicationRunner {

    /** The literal that fans a holiday-override seed out to every seeded store. */
    private static final String ALL_STORES = "ALL";

    private final V2Policy policy;
    private final StoreRepository stores;
    private final StoreHoursRepository hours;
    private final StoreHolidayOverrideRepository overrides;
    private final ResourcePoolRepository pools;

    public V2SeedData(V2Policy policy, StoreRepository stores, StoreHoursRepository hours,
                      StoreHolidayOverrideRepository overrides, ResourcePoolRepository pools) {
        this.policy = policy;
        this.stores = stores;
        this.hours = hours;
        this.overrides = overrides;
        this.pools = pools;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        for (StoreSeed seed : policy.storeSeeds()) {
            seedStore(seed);
            seedHours(seed.id());
            seedPools(seed);
        }
        for (HolidayOverrideSeed seed : policy.holidayOverrideSeeds()) {
            for (String storeId : targetStores(seed)) {
                seedOverride(storeId, seed);
            }
        }
    }

    private void seedStore(StoreSeed seed) {
        int numericId = Integer.parseInt(seed.id().substring("store-".length()));
        StoreEntity wanted = new StoreEntity(seed.id(), numericId, seed.name(), seed.zip(),
                seed.lat(), seed.lon(),
                new LinkedHashSet<>(seed.capabilities()), new LinkedHashSet<>(seed.servedZips()));
        Optional<StoreEntity> existing = stores.findById(seed.id());
        if (existing.isEmpty()) {
            stores.save(wanted);
        } else if (!existing.get().matches(wanted)) {
            existing.get().updateTo(wanted); // managed entity; flushed at commit
        }
    }

    /** All 7 day-of-week rows, R-6d defaults. Insert-if-missing only. */
    private void seedHours(String storeId) {
        for (DayOfWeek day : DayOfWeek.values()) {
            if (!hours.existsById(new StoreHoursEntity.Key(storeId, day.name()))) {
                StoreHours defaults = StoreHours.defaultFor(day);
                hours.save(new StoreHoursEntity(storeId, day.name(), defaults.open(), defaults.close()));
            }
        }
    }

    private void seedPools(StoreSeed seed) {
        Set<V2ServiceType> capabilities = seed.capabilities().stream()
                .flatMap(name -> V2ServiceType.parse(name).stream())
                .collect(Collectors.toSet());
        for (Map.Entry<String, Integer> pool : policy.poolsFor(capabilities).entrySet()) {
            Optional<ResourcePoolEntity> existing =
                    pools.findById(new ResourcePoolEntity.Key(seed.id(), pool.getKey()));
            if (existing.isEmpty()) {
                pools.save(new ResourcePoolEntity(seed.id(), pool.getKey(), pool.getValue()));
            } else if (existing.get().size() != pool.getValue()) {
                existing.get().resizeTo(pool.getValue());
            }
        }
    }

    private void seedOverride(String storeId, HolidayOverrideSeed seed) {
        Optional<StoreHolidayOverrideEntity> existing =
                overrides.findById(new StoreHolidayOverrideEntity.Key(storeId, seed.date()));
        if (existing.isEmpty()) {
            overrides.save(new StoreHolidayOverrideEntity(
                    storeId, seed.date(), seed.closed(), seed.open(), seed.close()));
        } else if (!existing.get().matches(seed.closed(), seed.open(), seed.close())) {
            existing.get().updateTo(seed.closed(), seed.open(), seed.close());
        }
    }

    private List<String> targetStores(HolidayOverrideSeed seed) {
        if (ALL_STORES.equals(seed.storeId())) {
            return policy.storeSeeds().stream().map(StoreSeed::id).toList();
        }
        return List.of(seed.storeId());
    }
}
