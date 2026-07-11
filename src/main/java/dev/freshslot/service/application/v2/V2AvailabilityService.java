package dev.freshslot.service.application.v2;

import dev.freshslot.service.cache.CacheStatus;
import dev.freshslot.service.domain.BlackoutCalendar;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.ZipZones;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.SlotCapacityRepository;
import dev.freshslot.service.persistence.v2.ResourcePoolEntity;
import dev.freshslot.service.persistence.v2.ResourcePoolRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * GET /v2/…/availability: one store-local day's bookable windows for one
 * (store, date, serviceType), per the TECH-SPEC §2.4 listing pipeline —
 * validation, capability, blackout/closure flags, per-type grid and envelope,
 * store-hours containment, cutoff at the request clock, remaining &gt; 0.
 *
 * <p>Work-package staging: pool consumption does not exist yet, so pool-gated
 * types list {@code remaining = capacity = C} (AUTO_CARE: the BAY pool size);
 * the v1 pair reads the real {@code slot_capacity} ledger read-only (DR-2),
 * so v1 bookings already dent v2 DELIVERY/PICKUP listings. The weather gate
 * and fee quotes are later work packages (their fields are additive). The
 * result carries a hardcoded {@link CacheStatus#MISS} so the signature never
 * changes when the L2 cache decorates this service.
 */
@Service
public class V2AvailabilityService {

    private final StoreCatalogV2 catalog;
    private final WindowGrid grid;
    private final V2Policy v2Policy;
    private final BookingPolicy bookingPolicy;
    private final BlackoutCalendar blackouts;
    private final SlotCapacityRepository slotLedger;
    private final ResourcePoolRepository pools;

    public V2AvailabilityService(StoreCatalogV2 catalog, WindowGrid grid, V2Policy v2Policy,
                                 BookingPolicy bookingPolicy, BlackoutCalendar blackouts,
                                 SlotCapacityRepository slotLedger, ResourcePoolRepository pools) {
        this.catalog = catalog;
        this.grid = grid;
        this.v2Policy = v2Policy;
        this.bookingPolicy = bookingPolicy;
        this.blackouts = blackouts;
        this.slotLedger = slotLedger;
        this.pools = pools;
    }

    public record AvailabilityResult(DayWindows day, CacheStatus cacheStatus) {
    }

    public record DayWindows(Store store, LocalDate date, V2ServiceType serviceType, CustomerTier tier,
                             boolean blackout, boolean storeClosed, List<OfferedWindow> windows) {
    }

    public record OfferedWindow(WindowGrid.Window window, int capacity, int remaining,
                                OffsetDateTime cutoffAt, String serviceCode) {
    }

    @Transactional(readOnly = true)
    public AvailabilityResult listForStore(String storeId, String dateRaw, String serviceTypeRaw,
                                           String tierRaw, String serviceCode, Instant now) {
        Query query = parseQuery(dateRaw, serviceTypeRaw, tierRaw, serviceCode);
        Store store = catalog.byId(storeId)
                .orElseThrow(() -> DomainException.storeNotFound(storeId));
        return list(store, query, now);
    }

    /** The zip-resolved convenience form: R-6c resolution, then identical behavior. */
    @Transactional(readOnly = true)
    public AvailabilityResult listForZip(String zip, String dateRaw, String serviceTypeRaw,
                                         String tierRaw, String serviceCode, Instant now) {
        if (!ZipZones.isValidZip(zip)) {
            throw DomainException.validation("Query parameter 'zip' must be a 5-digit ZIP code");
        }
        Query query = parseQuery(dateRaw, serviceTypeRaw, tierRaw, serviceCode);
        Store store = catalog.resolve(zip, query.serviceType())
                .orElseThrow(() -> DomainException.outOfArea(zip, query.serviceType().name()));
        return list(store, query, now);
    }

    private record Query(LocalDate date, V2ServiceType serviceType, CustomerTier tier,
                         String serviceCode, Integer autoCareDurationHours) {
    }

    private Query parseQuery(String dateRaw, String serviceTypeRaw, String tierRaw, String serviceCode) {
        LocalDate date = parseDate(dateRaw);
        V2ServiceType serviceType = V2ServiceType.parse(serviceTypeRaw)
                .orElseThrow(() -> DomainException.validation(
                        "Query parameter 'serviceType' must be one of DELIVERY, PICKUP, DRONE_DELIVERY, "
                                + "RX_DELIVERY, ON_DEMAND, AUTO_CARE"));
        CustomerTier tier = (tierRaw == null || tierRaw.isBlank())
                ? CustomerTier.STANDARD
                : CustomerTier.parse(tierRaw).orElseThrow(() -> DomainException.validation(
                        "Query parameter 'tier' must be STANDARD or PREMIUM"));
        Integer duration = null;
        if (serviceCode != null && !serviceCode.isBlank()) {
            if (serviceType != V2ServiceType.AUTO_CARE) {
                throw DomainException.validation("Query parameter 'serviceCode' applies only to AUTO_CARE");
            }
            OptionalInt menuDuration = v2Policy.autoCareDurationHours(serviceCode);
            if (menuDuration.isEmpty()) {
                throw DomainException.validation("Query parameter 'serviceCode' must be one of "
                        + String.join(", ", v2Policy.autoCareServiceCodes()));
            }
            duration = menuDuration.getAsInt();
        }
        return new Query(date, serviceType, tier, duration == null ? null : serviceCode, duration);
    }

    private AvailabilityResult list(Store store, Query query, Instant now) {
        if (!store.offers(query.serviceType())) {
            throw DomainException.serviceNotOffered(store.storeId(), query.serviceType().name());
        }
        boolean blackout = blackouts.isBlackout(query.date());
        // The full-day-closure flag; reduced holiday hours are not "closed".
        boolean storeClosed = StoreCatalogV2.effectiveHours(store, query.date()).isEmpty();

        List<OfferedWindow> windows = List.of();
        if (!blackout && !storeClosed && !dateOutOfRange(store, query, now)) {
            windows = collectOpenWindows(store, query, now);
        }
        return new AvailabilityResult(
                new DayWindows(store, query.date(), query.serviceType(), query.tier(),
                        blackout, storeClosed, windows),
                CacheStatus.MISS);
    }

    /**
     * Empty-not-error date rules (AC-1.3 carried over): beyond the maximum
     * (premium) horizon in the store's zone → zero windows; ON_DEMAND is
     * bookable only for the store-local today (R-10b), any other date → zero
     * windows. Past dates fall out of the cutoff filter naturally.
     */
    private boolean dateOutOfRange(Store store, Query query, Instant now) {
        LocalDate today = now.atZone(store.zone()).toLocalDate();
        if (query.serviceType() == V2ServiceType.ON_DEMAND) {
            return !query.date().equals(today);
        }
        return query.date().isAfter(today.plusDays(bookingPolicy.horizonDaysFor(CustomerTier.PREMIUM)));
    }

    private List<OfferedWindow> collectOpenWindows(Store store, Query query, Instant now) {
        List<WindowGrid.Window> day = query.autoCareDurationHours() != null
                ? grid.windowsFor(store, query.date(), query.serviceType(), query.autoCareDurationHours())
                : grid.windowsFor(store, query.date(), query.serviceType());

        Map<String, Integer> reservedBySlot = query.serviceType().isV1Pair()
                ? v1LedgerReads(store, day)
                : Map.of();
        int bayPool = query.serviceType() == V2ServiceType.AUTO_CARE
                ? poolSizeAt(store, "BAY")
                : 0;

        List<OfferedWindow> offered = new ArrayList<>();
        for (WindowGrid.Window window : day) {
            OffsetDateTime cutoffAt = grid.cutoffAt(window, store.zone()).toOffsetDateTime();
            if (now.isAfter(cutoffAt.toInstant())) {
                continue; // cutoff is inclusive; also filters every window of a past date
            }
            int capacity;
            int remaining;
            if (query.serviceType().isV1Pair()) {
                capacity = grid.bookingCapFor(query.serviceType(), window.start().getHour());
                remaining = capacity - reservedBySlot.getOrDefault(window.id().toV1SlotId(store), 0);
            } else if (query.serviceType() == V2ServiceType.AUTO_CARE) {
                capacity = bayPool;   // C = P (R-11c); per-hour committed lands with the pool ledger
                remaining = bayPool;
            } else {
                capacity = grid.bookingCapFor(query.serviceType(), window.start().getHour());
                remaining = capacity; // no v2 consumption exists yet (WP1 skeleton)
            }
            if (remaining <= 0) {
                continue;
            }
            offered.add(new OfferedWindow(window, capacity, remaining, cutoffAt, query.serviceCode()));
        }
        return offered;
    }

    /** One query for the day's v1 ledger rows (DR-2 mapping); never-booked slots have no row. */
    private Map<String, Integer> v1LedgerReads(Store store, List<WindowGrid.Window> day) {
        List<String> slotIds = day.stream().map(window -> window.id().toV1SlotId(store)).toList();
        Map<String, Integer> reserved = new HashMap<>();
        slotLedger.findAllById(slotIds).forEach(row -> reserved.put(row.slotId(), row.reserved()));
        return reserved;
    }

    private int poolSizeAt(Store store, String poolType) {
        return pools.findById(new ResourcePoolEntity.Key(store.storeId(), poolType))
                .map(ResourcePoolEntity::size)
                .orElse(0); // no staffed pool: every window closed off (PRD 7 edge case)
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            throw DomainException.validation("Query parameter 'date' is required (YYYY-MM-DD)");
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw DomainException.validation("Query parameter 'date' must be YYYY-MM-DD, got: " + raw);
        }
    }
}
