package dev.freshslot.service.domain.store;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * The 2.0 store catalog: lookup by id, and the R-6c serving resolution that
 * maps a (customer ZIP, service type) to the one store that fulfils it.
 * Backed by the seeded {@code stores} tables.
 */
public interface StoreCatalogV2 {

    /** Every store, ordered by numeric store id. */
    List<Store> all();

    Optional<Store> byId(String storeId);

    /**
     * R-6c: the store that lists the ZIP in {@code servedZips} AND has the
     * capability; when several qualify, the lowest numeric store id wins.
     * Empty means 404 OUT_OF_AREA at the API surface.
     */
    Optional<Store> resolve(String zip, V2ServiceType serviceType);

    /**
     * The effective hours for one store-local date, most-specific-wins:
     * holiday override ▸ day-of-week hours ▸ R-6d default. Empty means the
     * store is closed for the whole day (a {@code closed} holiday override).
     */
    static Optional<StoreHours> effectiveHours(Store store, LocalDate date) {
        HolidayOverride override = store.holidayOverrides().get(date);
        if (override != null) {
            return override.closed()
                    ? Optional.empty()
                    : Optional.of(new StoreHours(override.open(), override.close()));
        }
        StoreHours dayOfWeek = store.hours().get(date.getDayOfWeek());
        return Optional.of(dayOfWeek != null ? dayOfWeek : StoreHours.defaultFor(date.getDayOfWeek()));
    }
}
