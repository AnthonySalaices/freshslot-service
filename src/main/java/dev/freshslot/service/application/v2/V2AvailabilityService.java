package dev.freshslot.service.application.v2;

import dev.freshslot.service.cache.CacheStatus;
import dev.freshslot.service.cache.V2Caches;
import dev.freshslot.service.domain.BlackoutCalendar;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.ZipZones;
import dev.freshslot.service.domain.flight.WeatherCondition;
import dev.freshslot.service.domain.pool.PoolPolicy;
import dev.freshslot.service.domain.pool.PoolType;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.store.WindowId;
import dev.freshslot.service.domain.v2.FeeQuote;
import dev.freshslot.service.domain.v2.SurgeSchedule;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.SlotCapacityRepository;
import dev.freshslot.service.persistence.v2.HoldEntity;
import dev.freshslot.service.persistence.v2.HoldRepository;
import dev.freshslot.service.persistence.v2.PoolHourRepository;
import dev.freshslot.service.persistence.v2.ResourcePoolEntity;
import dev.freshslot.service.persistence.v2.ResourcePoolRepository;
import dev.freshslot.service.persistence.v2.V2WindowCapacityRepository;
import dev.freshslot.service.weather.RequestWeather;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * The v2 read surface: availability listings (TECH-SPEC §2.4), the per-window
 * capacity mirror (§2.4), and the pool observability read (§2.5).
 *
 * <p>Listing pipeline per §2.4: validation, capability, blackout/closure
 * flags, per-type grid and envelope, store-hours containment, cutoff at the
 * request clock, then the R-7d arithmetic —
 * {@code remaining = max(0, min(C − booked, P − U))} with {@code booked} from
 * the window ledger, {@code U} the per-hour maximum over the window's own
 * covered hours (DR-9), and the v1 pair reading the real {@code slot_capacity}
 * ledger (DR-2). Windows with {@code remaining = 0} are omitted. Same-day
 * drone listings carry the effective weather and empty out when grounded
 * (R-8e/DR-10). Every listed window quotes the requesting tier's fees
 * (R-14c; DR-4 exempts only the unfiltered AUTO_CARE capacity view). Every
 * read sweeps expired holds first (§8.1).
 *
 * <p>Listings sit behind the PRD 16 L2 cache: keyed
 * (store, date, type, tier, serviceCodeOr-), TTL on the system clock,
 * BYPASSed entirely by test-header requests (R-16f). A HIT never serves a
 * time verdict from the cache (R-16c): the cutoff filter re-applies against
 * the request clock, and the grounded/horizon emptiness verdicts are
 * recomputed — if either flipped since population, the entry is recomputed
 * as a MISS. Counter freshness inside the TTL is the R-16d eviction map's
 * job, wired through {@code MutationTracker}. {@code capacityFor} and
 * {@code poolsFor} bypass the cache by design (R-16a).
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
    private final PoolHourRepository poolHours;
    private final V2WindowCapacityRepository windowCaps;
    private final RequestWeather weather;
    private final HoldSweeper sweeper;
    private final HoldRepository holds;
    private final WaitlistService waitlist;
    private final V2Caches caches;

    public V2AvailabilityService(StoreCatalogV2 catalog, WindowGrid grid, V2Policy v2Policy,
                                 BookingPolicy bookingPolicy, BlackoutCalendar blackouts,
                                 SlotCapacityRepository slotLedger, ResourcePoolRepository pools,
                                 PoolHourRepository poolHours, V2WindowCapacityRepository windowCaps,
                                 RequestWeather weather, HoldSweeper sweeper,
                                 HoldRepository holds, WaitlistService waitlist, V2Caches caches) {
        this.catalog = catalog;
        this.grid = grid;
        this.v2Policy = v2Policy;
        this.bookingPolicy = bookingPolicy;
        this.blackouts = blackouts;
        this.slotLedger = slotLedger;
        this.pools = pools;
        this.poolHours = poolHours;
        this.windowCaps = windowCaps;
        this.weather = weather;
        this.sweeper = sweeper;
        this.holds = holds;
        this.waitlist = waitlist;
        this.caches = caches;
    }

    public record AvailabilityResult(DayWindows day, CacheStatus cacheStatus) {
    }

    /** Weather fields are non-null on DRONE_DELIVERY responses only (DR-10). */
    public record DayWindows(Store store, LocalDate date, V2ServiceType serviceType, CustomerTier tier,
                             boolean blackout, boolean storeClosed,
                             WeatherCondition weather, Boolean grounded,
                             List<OfferedWindow> windows) {
    }

    /** {@code fees} is null only on unfiltered AUTO_CARE rows (DR-4). */
    public record OfferedWindow(WindowGrid.Window window, int capacity, int remaining,
                                OffsetDateTime cutoffAt, String serviceCode, FeeQuote fees) {
    }

    /**
     * One cached availability entry (the §10.1 {@code DayState}): the full
     * computed day plus the population-time emptiness verdicts a HIT must
     * re-check. Counts and quotes inside it stay fresh via the R-16d eviction
     * map; time verdicts are re-derived on every serve (R-16c).
     */
    private record DayState(DayWindows day, boolean dateOutOfRange) {
    }

    /** The §2.4 capacity mirror: counters for one window, never cutoff-filtered. */
    public record WindowCapacityView(WindowId windowId, Store store, int capacity, int booked,
                                     int activeHolds, int remaining, String limitingFactor,
                                     int waitlistDepth) {
    }

    /** One §2.5 pool row: per-hour commitments over the pool-hour domain. */
    public record PoolView(PoolType poolType, int size, int committed,
                           Map<String, Integer> committedByHour, Map<String, Integer> availableByHour) {
    }

    public record PoolsView(Store store, LocalDate date, List<PoolView> pools) {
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
        // §8.1 + §10.2: sweep BEFORE the cache is consulted — if the sweep
        // released anything, its post-commit eviction has already removed the
        // entry and this read proceeds as a MISS on fresh counters.
        sweeper.sweep(store.storeId(), query.date());

        if (caches.bypassRequested()) {
            // R-16f: pinned-clock/pinned-sky requests see the source of truth
            // and never populate an entry an unpinned request could be served.
            return new AvailabilityResult(compute(store, query, now).day(), CacheStatus.BYPASS);
        }
        String key = V2Caches.availabilityKey(store.storeId(), query.date(), query.serviceType(),
                query.tier(), query.serviceCode());
        if (caches.availability().getIfPresent(key) instanceof DayState state) {
            DayWindows refiltered = refilter(state, store, query, now);
            if (refiltered != null) {
                return new AvailabilityResult(refiltered, CacheStatus.HIT);
            }
            // A time verdict flipped since population; fall through and recompute.
        }
        long epoch = caches.availabilityEpochNow(); // BEFORE the compute (see V2Caches)
        DayState fresh = compute(store, query, now);
        caches.putAvailabilityIfCurrent(key, fresh, epoch);
        return new AvailabilityResult(fresh.day(), CacheStatus.MISS);
    }

    /** The full §2.4 pipeline against the source of truth (the MISS/BYPASS path). */
    private DayState compute(Store store, Query query, Instant now) {
        boolean blackout = blackouts.isBlackout(query.date());
        // The full-day-closure flag; reduced holiday hours are not "closed".
        boolean storeClosed = StoreCatalogV2.effectiveHours(store, query.date()).isEmpty();

        // DR-10: every DRONE_DELIVERY response carries the effective condition;
        // grounded only when the queried date is the store-local today.
        WeatherCondition condition = null;
        Boolean grounded = null;
        if (query.serviceType() == V2ServiceType.DRONE_DELIVERY) {
            condition = weather.forStore(store.storeId());
            LocalDate today = now.atZone(store.zone()).toLocalDate();
            grounded = query.date().equals(today) && condition.grounds();
        }

        boolean outOfRange = dateOutOfRange(store, query, now);
        List<OfferedWindow> windows = List.of();
        if (!blackout && !storeClosed && !Boolean.TRUE.equals(grounded) && !outOfRange) {
            windows = collectOpenWindows(store, query, now);
        }
        return new DayState(
                new DayWindows(store, query.date(), query.serviceType(), query.tier(),
                        blackout, storeClosed, condition, grounded, windows),
                outOfRange);
    }

    /**
     * Serve a HIT (§10.2): re-derive every time verdict against THIS request's
     * clock — the per-window cutoff filter (a window whose cutoff passed
     * between two HITs vanishes, AC-16.8), same-day drone grounding, and the
     * horizon/today emptiness. Returns null when an emptiness verdict flipped
     * since population — the entry cannot answer and the caller recomputes.
     * Counts and quotes are served as cached; R-16d keeps those fresh.
     */
    private DayWindows refilter(DayState state, Store store, Query query, Instant now) {
        DayWindows day = state.day();
        if (query.serviceType() == V2ServiceType.DRONE_DELIVERY) {
            LocalDate today = now.atZone(store.zone()).toLocalDate();
            boolean grounded = day.date().equals(today) && day.weather().grounds();
            if (grounded != Boolean.TRUE.equals(day.grounded())) {
                return null;
            }
        }
        if (dateOutOfRange(store, query, now) != state.dateOutOfRange()) {
            return null;
        }
        List<OfferedWindow> open = day.windows().stream()
                .filter(window -> !now.isAfter(window.cutoffAt().toInstant()))
                .toList();
        if (open.size() == day.windows().size()) {
            return day; // nothing aged out: byte-identical to the populating MISS
        }
        return new DayWindows(day.store(), day.date(), day.serviceType(), day.tier(),
                day.blackout(), day.storeClosed(), day.weather(), day.grounded(), open);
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
        Counters counters = countersFor(store, query.date(), query.serviceType(), day);

        List<OfferedWindow> offered = new ArrayList<>();
        for (WindowGrid.Window window : day) {
            OffsetDateTime cutoffAt = grid.cutoffAt(window, store.zone()).toOffsetDateTime();
            if (now.isAfter(cutoffAt.toInstant())) {
                continue; // cutoff is inclusive; also filters every window of a past date
            }
            int remaining;
            if (query.serviceType().isV1Pair()) {
                int capacity = grid.bookingCapFor(query.serviceType(), window.start().getHour());
                remaining = capacity - reservedBySlot.getOrDefault(window.id().toV1SlotId(store), 0);
            } else {
                remaining = counters.remainingFor(window);
            }
            if (remaining <= 0) {
                continue; // R-7d: full windows are omitted, whatever the limiting factor
            }
            int booked = query.serviceType().isV1Pair()
                    ? reservedBySlot.getOrDefault(window.id().toV1SlotId(store), 0)
                    : counters.bookedFor(window);
            // The effective bound at compute time: what this window could
            // still hold plus what it already holds.
            offered.add(new OfferedWindow(window, booked + remaining, remaining, cutoffAt,
                    query.serviceCode(), quoteFor(query, window, counters)));
        }
        return offered;
    }

    /**
     * The R-14c per-window quote for the requesting tier. ON_DEMAND surge
     * reads the courier pool's utilization tier at compute time — a listed
     * window has remaining &gt; 0, so U &lt; P and the tier is well-defined.
     * The unfiltered AUTO_CARE capacity view prices nothing (DR-4).
     */
    private FeeQuote quoteFor(Query query, WindowGrid.Window window, Counters counters) {
        if (query.serviceType() == V2ServiceType.AUTO_CARE && query.serviceCode() == null) {
            return null;
        }
        int surgeTier = query.serviceType() == V2ServiceType.ON_DEMAND
                ? SurgeSchedule.tierIndex(counters.peakCommitted(window), counters.poolSize())
                : 0;
        Integer menuPriceCents = query.serviceType() == V2ServiceType.AUTO_CARE
                ? v2Policy.autoCareMenu().priceCents(query.serviceCode()).orElseThrow()
                : null;
        return v2Policy.feeSchedule().quote(query.serviceType(), query.tier(), surgeTier,
                menuPriceCents);
    }

    /** The day's pool + window counters for one pool-gated type, read in two queries. */
    private Counters countersFor(Store store, LocalDate date, V2ServiceType type,
                                 List<WindowGrid.Window> day) {
        PoolType poolType = PoolPolicy.gatingPoolFor(type).orElse(null);
        if (poolType == null) {
            return new Counters(type, 0, Map.of(), Map.of());
        }
        Map<Integer, Integer> committedByHour = new HashMap<>();
        poolHours.findByStoreIdAndDateAndPoolType(store.storeId(), date, poolType.name())
                .forEach(row -> committedByHour.put(row.hour(), row.committed()));
        Map<String, Integer> bookedByWindow = new HashMap<>();
        if (type != V2ServiceType.AUTO_CARE) {
            windowCaps.findAllById(day.stream().map(w -> w.id().value()).toList())
                    .forEach(row -> bookedByWindow.put(row.windowId(), row.booked()));
        }
        return new Counters(type, poolSizeAt(store, poolType.name()), committedByHour, bookedByWindow);
    }

    /**
     * The R-7d formula holder. {@code U(w)} is the per-hour maximum over the
     * window's own covered hours (DR-9) — recharge/return-leg commitments from
     * neighboring windows already live in those hour rows.
     */
    private record Counters(V2ServiceType type, int poolSize,
                            Map<Integer, Integer> committedByHour,
                            Map<String, Integer> bookedByWindow) {

        int bookedFor(WindowGrid.Window window) {
            // AUTO_CARE per-hour view: booked(hour) ≡ committed(hour) (§3).
            if (type == V2ServiceType.AUTO_CARE) {
                return peakCommitted(window);
            }
            return bookedByWindow.getOrDefault(window.id().value(), 0);
        }

        /** DR-9: U(w) as the per-hour maximum over the window's own covered hours. */
        int peakCommitted(WindowGrid.Window window) {
            return coveredHours(window).stream()
                    .mapToInt(h -> committedByHour.getOrDefault(h, 0)).max().orElse(0);
        }

        int remainingFor(WindowGrid.Window window) {
            int peakU = peakCommitted(window);
            if (type == V2ServiceType.AUTO_CARE) {
                // C = P: the bay arithmetic is the only constraint (R-11c);
                // a span start is sellable only if EVERY covered hour fits.
                return Math.max(0, poolSize - peakU);
            }
            int cap = switch (type) {
                case DRONE_DELIVERY -> 2;
                case RX_DELIVERY -> 3;
                case ON_DEMAND -> 4;
                default -> throw new IllegalStateException("Not pool-gated: " + type);
            };
            int booked = bookedByWindow.getOrDefault(window.id().value(), 0);
            return Math.max(0, Math.min(cap - booked, poolSize - peakU));
        }

        private static List<Integer> coveredHours(WindowGrid.Window window) {
            List<Integer> hours = new ArrayList<>();
            for (int h = window.start().getHour(); h < window.end().getHour(); h++) {
                hours.add(h);
            }
            return hours;
        }
    }

    /**
     * GET /v2/capacity/{windowId} — the v1 capacity mirror (§2.4): counters
     * for one window, never cutoff-filtered, blackout dates answering 404
     * (AC-3.7 discipline). Reads bypass any cache by construction.
     */
    @Transactional(readOnly = true)
    public WindowCapacityView capacityFor(String rawWindowId, Instant now) {
        WindowId id = WindowId.parse(rawWindowId)
                .orElseThrow(() -> DomainException.slotNotFound(rawWindowId));
        // AUTO_CARE capacity reads are the per-hour view (§2.9 snapshot
        // semantics): duration 1, capacity = bay pool size.
        int duration = id.serviceType() == V2ServiceType.ON_DEMAND ? 2 : 1;
        if (!grid.exists(id, duration)) {
            throw DomainException.slotNotFound(rawWindowId);
        }
        Store store = catalog.byId(id.storeId())
                .orElseThrow(() -> DomainException.storeNotFound(id.storeId()));
        if (!store.offers(id.serviceType())) {
            throw DomainException.serviceNotOffered(store.storeId(), id.serviceType().name());
        }
        if (blackouts.isBlackout(id.date())) {
            throw DomainException.slotNotFound(rawWindowId); // AC-3.7: blackout slots do not exist
        }
        if (grid.verdict(store, id, duration) == WindowGrid.Verdict.STORE_CLOSED) {
            throw DomainException.storeClosed(store.storeId(), id.date().toString());
        }
        sweeper.sweep(store.storeId(), id.date());

        WindowGrid.Window window = new WindowGrid.Window(id, id.start(), id.start().plusHours(duration));
        // booked already counts unexpired holds as one number (§5.5, post-
        // sweep); activeHolds reports the hold share of it separately (R-12d).
        int activeHolds = (int) holds.countByWindowIdAndStatus(
                rawWindowId, HoldEntity.Status.ACTIVE);
        if (id.serviceType().isV1Pair()) {
            int cap = grid.bookingCapFor(id.serviceType(), id.start().getHour());
            int booked = slotLedger.findById(id.toV1SlotId(store))
                    .map(row -> row.reserved()).orElse(0);
            int remaining = Math.max(0, cap - booked);
            return new WindowCapacityView(id, store, cap, booked, activeHolds, remaining,
                    remaining > 0 ? "NONE" : "CAPACITY", 0); // never waitlisted (R-13a)
        }
        Counters counters = countersFor(store, id.date(), id.serviceType(), List.of(window));
        int booked = counters.bookedFor(window);
        int remaining = counters.remainingFor(window);
        // R-7e: POOL when the pool arithmetic closed the window, CAPACITY when
        // only the booking cap did, NONE while anything remains.
        String limitingFactor;
        if (remaining > 0) {
            limitingFactor = "NONE";
        } else {
            limitingFactor = counters.poolSize() - counters.peakCommitted(window) <= 0
                    ? "POOL" : "CAPACITY";
        }
        return new WindowCapacityView(id, store, booked + remaining, booked, activeHolds,
                remaining, limitingFactor, waitlist.depthFor(rawWindowId, now));
    }

    /**
     * GET /v2/stores/{id}/pools?date= (§2.5): per pool, the per-hour
     * commitments over the pool-hour domain and the day's peak. Listed for
     * every pool the store's capabilities imply, plus DRIVER always (R-7b).
     * Never cached; sweeps first.
     */
    @Transactional(readOnly = true)
    public PoolsView poolsFor(String storeId, String dateRaw, Instant now) {
        Store store = catalog.byId(storeId)
                .orElseThrow(() -> DomainException.storeNotFound(storeId));
        LocalDate date = parseDate(dateRaw);
        sweeper.sweep(storeId, date);

        Map<String, Map<Integer, Integer>> byPool = new HashMap<>();
        poolHours.findByStoreIdAndDate(storeId, date).forEach(row ->
                byPool.computeIfAbsent(row.poolType(), k -> new HashMap<>())
                        .put(row.hour(), row.committed()));

        List<PoolView> views = new ArrayList<>();
        for (Map.Entry<String, Integer> pool : v2Policy.poolsFor(store.capabilities()).entrySet()) {
            PoolType poolType = PoolType.parse(pool.getKey()).orElseThrow();
            int size = poolSizeAt(store, poolType.name());
            Map<Integer, Integer> committed = byPool.getOrDefault(poolType.name(), Map.of());
            Map<String, Integer> committedByHour = new LinkedHashMap<>();
            Map<String, Integer> availableByHour = new LinkedHashMap<>();
            int peak = 0;
            for (int hour = bookingPolicy.firstSlotHour(); hour < bookingPolicy.lastSlotHour(); hour++) {
                int used = committed.getOrDefault(hour, 0);
                peak = Math.max(peak, used);
                String key = String.format("%02d", hour);
                committedByHour.put(key, used);
                availableByHour.put(key, Math.max(0, size - used)); // never negative (R-7j)
            }
            views.add(new PoolView(poolType, size, peak, committedByHour, availableByHour));
        }
        return new PoolsView(store, date, views);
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
