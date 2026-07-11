package dev.freshslot.service.domain.store;

import dev.freshslot.service.domain.ZipZones;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One store record (PRD 6 R-6a): identity, geography, what it can do, and whom
 * it serves. The timezone is not a field — it is derived from the store's own
 * ZIP via the frozen {@link ZipZones} mapping, one source of truth, and every
 * v2 time rule (window times, cutoffs, horizons) is evaluated in that zone.
 */
public record Store(
        String storeId,
        int numericId,
        String name,
        String zip,
        BigDecimal lat,
        BigDecimal lon,
        Set<V2ServiceType> capabilities,
        List<String> servedZips,
        Map<DayOfWeek, StoreHours> hours,
        Map<LocalDate, HolidayOverride> holidayOverrides) {

    public Store {
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
        servedZips = servedZips == null ? List.of() : List.copyOf(servedZips);
        hours = hours == null ? Map.of() : Map.copyOf(hours);
        holidayOverrides = holidayOverrides == null ? Map.of() : Map.copyOf(holidayOverrides);
    }

    public ZoneId zone() {
        return ZipZones.zoneFor(zip);
    }

    public boolean offers(V2ServiceType serviceType) {
        return capabilities.contains(serviceType);
    }

    public boolean serves(String customerZip) {
        return servedZips.contains(customerZip);
    }

    /** The 4-digit tail of {@code store-NNNN}, used in v2 window ids (R-6h). */
    public String storeId4() {
        return storeId.substring(storeId.length() - 4);
    }
}
