package dev.freshslot.service.persistence.v2;

import dev.freshslot.service.domain.store.HolidayOverride;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.StoreHours;
import dev.freshslot.service.domain.store.V2ServiceType;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Store catalog backed by the seeded {@code stores} tables. The catalog is
 * small and static per run (seed + config only, no runtime writes), so it is
 * memoized on first use, after the startup seeder has run — the same pattern
 * as {@link dev.freshslot.service.persistence.DatabaseBlackoutCalendar};
 * concurrent first loads race harmlessly. (The L2 read cache of PRD 16
 * replaces this memoization with TTL'd instances in a later work package.)
 */
@Component
public class DatabaseStoreCatalog implements StoreCatalogV2 {

    private final StoreRepository stores;
    private final StoreHoursRepository hours;
    private final StoreHolidayOverrideRepository overrides;
    private volatile List<Store> cache;

    public DatabaseStoreCatalog(StoreRepository stores, StoreHoursRepository hours,
                                StoreHolidayOverrideRepository overrides) {
        this.stores = stores;
        this.hours = hours;
        this.overrides = overrides;
    }

    @Override
    public List<Store> all() {
        return loaded();
    }

    @Override
    public Optional<Store> byId(String storeId) {
        return loaded().stream()
                .filter(store -> store.storeId().equals(storeId))
                .findFirst();
    }

    @Override
    public Optional<Store> resolve(String zip, V2ServiceType serviceType) {
        // loaded() is ordered by numeric id, so findFirst IS the R-6c tiebreak.
        return loaded().stream()
                .filter(store -> store.serves(zip) && store.offers(serviceType))
                .findFirst();
    }

    private List<Store> loaded() {
        List<Store> catalog = cache;
        if (catalog == null) {
            catalog = load();
            // The web server answers before the startup runners finish, so a
            // very early request can observe a not-yet-seeded catalog. Serve
            // it the empty view but never memoize it — the next request
            // reloads; only a non-empty catalog is stable enough to pin.
            if (!catalog.isEmpty()) {
                cache = catalog;
            }
        }
        return catalog;
    }

    private List<Store> load() {
        Map<String, Map<DayOfWeek, StoreHours>> hoursByStore = new HashMap<>();
        for (StoreHoursEntity row : hours.findAll()) {
            hoursByStore.computeIfAbsent(row.storeId(), id -> new EnumMap<>(DayOfWeek.class))
                    .put(DayOfWeek.valueOf(row.dayOfWeek()), new StoreHours(row.openTime(), row.closeTime()));
        }
        Map<String, Map<LocalDate, HolidayOverride>> overridesByStore = new HashMap<>();
        for (StoreHolidayOverrideEntity row : overrides.findAll()) {
            overridesByStore.computeIfAbsent(row.storeId(), id -> new HashMap<>())
                    .put(row.date(), new HolidayOverride(row.date(), row.closed(), row.openTime(), row.closeTime()));
        }
        List<Store> catalog = new ArrayList<>();
        for (StoreEntity row : stores.findAll()) {
            catalog.add(new Store(
                    row.storeId(), row.numericId(), row.name(), row.zip(), row.lat(), row.lon(),
                    row.capabilities().stream()
                            .flatMap(name -> V2ServiceType.parse(name).stream())
                            .collect(Collectors.toSet()),
                    row.servedZips().stream().sorted().toList(),
                    hoursByStore.getOrDefault(row.storeId(), Map.of()),
                    overridesByStore.getOrDefault(row.storeId(), Map.of())));
        }
        catalog.sort(Comparator.comparingInt(Store::numericId));
        return List.copyOf(catalog);
    }
}
