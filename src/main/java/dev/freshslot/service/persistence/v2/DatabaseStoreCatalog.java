package dev.freshslot.service.persistence.v2;

import dev.freshslot.service.cache.V2Caches;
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
 * small and static per run (seed + config only, no runtime writes); PRD 16
 * puts it behind the L2 {@code v2-store-catalog} / {@code v2-store-resolve}
 * caches (R-16a/R-16b, TTL 300 s): the whole ordered list is one entry, and
 * every (zip, serviceType) resolution — hit or OUT_OF_AREA — is one entry.
 * Since store records depend on neither the clock nor the sky, a cached
 * entry is identical for every request; the eviction hook for config changes
 * lives on {@code V2CacheInvalidator} (seed reload happens only at startup,
 * before any entry exists).
 */
@Component
public class DatabaseStoreCatalog implements StoreCatalogV2 {

    /** The resolve cache's OUT_OF_AREA marker — Caffeine cannot store nulls. */
    private static final String NO_STORE = "";

    private final StoreRepository stores;
    private final StoreHoursRepository hours;
    private final StoreHolidayOverrideRepository overrides;
    private final V2Caches caches;

    public DatabaseStoreCatalog(StoreRepository stores, StoreHoursRepository hours,
                                StoreHolidayOverrideRepository overrides, V2Caches caches) {
        this.stores = stores;
        this.hours = hours;
        this.overrides = overrides;
        this.caches = caches;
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
        String key = V2Caches.resolveKey(zip, serviceType);
        String cached = caches.resolve().getIfPresent(key);
        if (cached != null) {
            return NO_STORE.equals(cached) ? Optional.empty() : byId(cached);
        }
        // loaded() is ordered by numeric id, so findFirst IS the R-6c tiebreak.
        Optional<Store> resolved = loaded().stream()
                .filter(store -> store.serves(zip) && store.offers(serviceType))
                .findFirst();
        if (!loaded().isEmpty()) { // never pin a verdict from a not-yet-seeded catalog
            caches.resolve().put(key, resolved.map(Store::storeId).orElse(NO_STORE));
        }
        return resolved;
    }

    @SuppressWarnings("unchecked")
    private List<Store> loaded() {
        List<Store> catalog = (List<Store>) caches.catalog().getIfPresent(V2Caches.CATALOG_ALL);
        if (catalog == null) {
            catalog = load();
            // The web server answers before the startup runners finish, so a
            // very early request can observe a not-yet-seeded catalog. Serve
            // it the empty view but never cache it — the next request
            // reloads; only a non-empty catalog is stable enough to pin.
            if (!catalog.isEmpty()) {
                caches.catalog().put(V2Caches.CATALOG_ALL, catalog);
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
