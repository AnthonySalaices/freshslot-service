package dev.freshslot.service.application.v2;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.freshslot.service.domain.BlackoutCalendar;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.pool.PoolPolicy;
import dev.freshslot.service.domain.pool.PoolType;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.SlotCapacityRepository;
import dev.freshslot.service.persistence.v2.CapacitySnapshotEntity;
import dev.freshslot.service.persistence.v2.CapacitySnapshotRepository;
import dev.freshslot.service.persistence.v2.HoldEntity;
import dev.freshslot.service.persistence.v2.HoldRepository;
import dev.freshslot.service.persistence.v2.PoolHourRepository;
import dev.freshslot.service.persistence.v2.ResourcePoolEntity;
import dev.freshslot.service.persistence.v2.ResourcePoolRepository;
import dev.freshslot.service.persistence.v2.StoreDateMetaRepository;
import dev.freshslot.service.persistence.v2.V2WindowCapacityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Capacity snapshots (PRD 15): the point-in-time (store, date) audit document
 * — every window's counters, every pool's per-hour commitments — serialized
 * EXACTLY ONCE at creation and served byte-identical forever (AC-15.5 is by
 * construction: reads return the stored CLOB, and never consult the L2 cache,
 * R-15e).
 *
 * <p>Two producers share one builder: the manual POST claims a seq
 * unconditionally (resetting the mutation counter, AC-15.3) in its own
 * transaction; the G15 threshold winner ({@code DatabaseMutationTracker})
 * builds INSIDE the 25th mutation's transaction — same connection, so the
 * document is consistent with the mutation that crossed the threshold, and
 * exactly one snapshot exists per crossing under any concurrency. Retention
 * (newest 20, R-15d) applies in the same transaction as the insert; seq never
 * renumbers, so evicted history leaves visible gaps.
 *
 * <p>RX privacy (AC-15.8) holds by schema: the window-row record below has no
 * field that could carry a reservation id, customerId, or rxRef.
 */
@Service
public class SnapshotService {

    public static final String TRIGGER_MANUAL = "ON_DEMAND_REQUEST";
    public static final String TRIGGER_THRESHOLD = "MUTATION_THRESHOLD";

    /**
     * Deliberately NOT the Spring-configured mapper: the document bytes are a
     * stored contract, so serialization must never drift with an application
     * mapper setting. Records serialize in component order; every time value
     * is pre-rendered to a string.
     */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final StoreCatalogV2 catalog;
    private final WindowGrid grid;
    private final V2Policy v2Policy;
    private final BookingPolicy bookingPolicy;
    private final BlackoutCalendar blackouts;
    private final SlotCapacityRepository slotLedger;
    private final PoolHourRepository poolHours;
    private final V2WindowCapacityRepository windowCaps;
    private final ResourcePoolRepository poolSizes;
    private final HoldRepository holds;
    private final WaitlistService waitlist;
    private final StoreDateMetaRepository meta;
    private final CapacitySnapshotRepository snapshots;
    private final HoldSweeper sweeper;
    private final MetaRowCreator metaRowCreator;
    private final TransactionTemplate snapshotTx;

    public SnapshotService(StoreCatalogV2 catalog, WindowGrid grid, V2Policy v2Policy,
                           BookingPolicy bookingPolicy, BlackoutCalendar blackouts,
                           SlotCapacityRepository slotLedger, PoolHourRepository poolHours,
                           V2WindowCapacityRepository windowCaps, ResourcePoolRepository poolSizes,
                           HoldRepository holds, WaitlistService waitlist,
                           StoreDateMetaRepository meta, CapacitySnapshotRepository snapshots,
                           HoldSweeper sweeper, MetaRowCreator metaRowCreator,
                           PlatformTransactionManager transactionManager) {
        this.catalog = catalog;
        this.grid = grid;
        this.v2Policy = v2Policy;
        this.bookingPolicy = bookingPolicy;
        this.blackouts = blackouts;
        this.slotLedger = slotLedger;
        this.poolHours = poolHours;
        this.windowCaps = windowCaps;
        this.poolSizes = poolSizes;
        this.holds = holds;
        this.waitlist = waitlist;
        this.meta = meta;
        this.snapshots = snapshots;
        this.sweeper = sweeper;
        this.metaRowCreator = metaRowCreator;
        this.snapshotTx = new TransactionTemplate(transactionManager);
    }

    /**
     * POST /v2/stores/{id}/snapshots?date= — the on-demand snapshot: sweep
     * (generation never records a lapsed hold as live, §8.1), prepare the
     * counter row outside the transaction (§5.4), then claim a seq — which
     * also resets the mutation counter to 0 (AC-15.3) — build, insert, retain.
     * Returns the stored document string, the same bytes every later GET
     * serves.
     */
    public String take(String storeId, String dateRaw, Instant now) {
        Store store = catalog.byId(storeId)
                .orElseThrow(() -> DomainException.storeNotFound(storeId));
        LocalDate date = parseDate(dateRaw);
        sweeper.sweep(storeId, date);
        metaRowCreator.createIfMissing(storeId, date);
        return snapshotTx.execute(status -> {
            meta.claimManual(storeId, date);
            int seq = meta.lastSeq(storeId, date);
            return insertDocument(store, date, seq, now, TRIGGER_MANUAL);
        });
    }

    /**
     * The G15 winner's snapshot (§8.3) — called by the tracker INSIDE the
     * 25th counted mutation's transaction, after the claim allocated the seq.
     * The entry point already swept the scope (§5.4 step 1); opening any
     * other transaction here is forbidden (two-connection deadlock).
     */
    public void takeThresholdSnapshot(String storeId, LocalDate date, Instant now) {
        Store store = catalog.byId(storeId)
                .orElseThrow(() -> DomainException.storeNotFound(storeId));
        insertDocument(store, date, meta.lastSeq(storeId, date), now, TRIGGER_THRESHOLD);
    }

    /** GET /v2/stores/{id}/snapshots?date= — the surviving snapshots, seq ascending (R-15c). */
    @Transactional(readOnly = true)
    public List<CapacitySnapshotEntity> list(String storeId, String dateRaw) {
        catalog.byId(storeId).orElseThrow(() -> DomainException.storeNotFound(storeId));
        return snapshots.findByStoreIdAndDateOrderBySeqAsc(storeId, parseDate(dateRaw));
    }

    /** GET /v2/stores/{id}/snapshots/{snapshotId} — the stored document, verbatim (R-15e). */
    @Transactional(readOnly = true)
    public String document(String storeId, String snapshotId) {
        catalog.byId(storeId).orElseThrow(() -> DomainException.storeNotFound(storeId));
        return snapshots.findById(snapshotId)
                .filter(snapshot -> snapshot.storeId().equals(storeId))
                .map(CapacitySnapshotEntity::document)
                .orElseThrow(() -> DomainException.snapshotNotFound(snapshotId));
    }

    /** Build once, store, retain — shared by both triggers, inside the caller's transaction. */
    private String insertDocument(Store store, LocalDate date, int seq, Instant now, String trigger) {
        String snapshotId = snapshotId(store.storeId4(), date, seq);
        String document = buildDocument(store, date, snapshotId, seq, now, trigger);
        snapshots.save(new CapacitySnapshotEntity(snapshotId, store.storeId(), date, seq,
                now, trigger, document));
        snapshots.applyRetention(store.storeId(), date, newestEvictedSeq(seq, v2Policy.snapshotRetention()));
        return document;
    }

    /** R-15a identity: {@code snap-<storeId4>-<yyyyMMdd>-<seq>}. */
    static String snapshotId(String storeId4, LocalDate date, int seq) {
        return "snap-%s-%s-%d".formatted(storeId4, date.format(DateTimeFormatter.BASIC_ISO_DATE), seq);
    }

    /**
     * R-15d retention arithmetic: after inserting seq S with retention N, the
     * newest N (seqs S−N+1..S) survive — everything at or below S−N goes.
     * With N=20, the 21st snapshot evicts exactly seq 1 (AC-15.4).
     */
    static int newestEvictedSeq(int insertedSeq, int retention) {
        return insertedSeq - retention;
    }

    // ------------------------------------------------------------------
    // The R-15a document
    // ------------------------------------------------------------------

    /** One window's counters. No field can carry an id-bearing value — RX privacy by schema (R-9e). */
    record WindowRow(String windowId, String serviceType, String startTime, String endTime,
                     int capacity, int booked, int activeHolds, int remaining,
                     String limitingFactor, int waitlistDepth) {
    }

    /** One pool's per-hour numbers, verbatim §2.5 semantics, DRIVER included (R-7b). */
    record PoolRow(String poolType, int size, Map<String, Integer> committedByHour,
                   Map<String, Integer> availableByHour) {
    }

    record Document(String snapshotId, String storeId, String date, int seq, String takenAt,
                    String trigger, List<WindowRow> windows, List<PoolRow> pools) {
    }

    private String buildDocument(Store store, LocalDate date, String snapshotId, int seq,
                                 Instant takenAt, String trigger) {
        // Blackout or full-closure days snapshot fine: zero windows, pools at
        // full availability — the document proves the emptiness (PRD 15 §5).
        List<WindowRow> windows = new ArrayList<>();
        if (!blackouts.isBlackout(date)) {
            for (V2ServiceType type : store.capabilities().stream().sorted().toList()) {
                windows.addAll(windowRows(store, date, type, takenAt));
            }
        }
        Document document = new Document(snapshotId, store.storeId(), date.toString(), seq,
                takenAt.toString(), trigger, windows, poolRows(store, date));
        try {
            return MAPPER.writeValueAsString(document);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("Snapshot document failed to serialize", impossible);
        }
    }

    /**
     * Every grid window of one type with its counters — NO cutoff filtering
     * (snapshots record state, not sellability) and no remaining&gt;0 filter:
     * a sold-out window appears with its real numbers, which is the entire
     * point (R-15f's "which constraint said no").
     */
    private List<WindowRow> windowRows(Store store, LocalDate date, V2ServiceType type,
                                       Instant takenAt) {
        List<WindowGrid.Window> day = grid.windowsFor(store, date, type);
        List<WindowRow> rows = new ArrayList<>();
        if (type.isV1Pair()) {
            // DR-2: the store-own-ZIP slot ledger, PRD 3 capacity semantics.
            Map<String, Integer> reserved = new HashMap<>();
            slotLedger.findAllById(day.stream().map(w -> w.id().toV1SlotId(store)).toList())
                    .forEach(row -> reserved.put(row.slotId(), row.reserved()));
            for (WindowGrid.Window window : day) {
                int capacity = grid.bookingCapFor(type, window.start().getHour());
                int booked = reserved.getOrDefault(window.id().toV1SlotId(store), 0);
                int remaining = Math.max(0, capacity - booked);
                rows.add(new WindowRow(window.id().value(), type.name(),
                        window.start().format(HH_MM), window.end().format(HH_MM),
                        capacity, booked, activeHolds(window), remaining,
                        remaining > 0 ? "NONE" : "CAPACITY", 0)); // never waitlisted (R-13a)
            }
            return rows;
        }

        PoolType poolType = PoolPolicy.gatingPoolFor(type).orElseThrow();
        int poolSize = poolSizeAt(store, poolType.name());
        Map<Integer, Integer> committedByHour = new HashMap<>();
        poolHours.findByStoreIdAndDateAndPoolType(store.storeId(), date, poolType.name())
                .forEach(row -> committedByHour.put(row.hour(), row.committed()));
        Map<String, Integer> bookedByWindow = new HashMap<>();
        if (type != V2ServiceType.AUTO_CARE) {
            windowCaps.findAllById(day.stream().map(w -> w.id().value()).toList())
                    .forEach(row -> bookedByWindow.put(row.windowId(), row.booked()));
        }
        for (WindowGrid.Window window : day) {
            int peakU = 0; // DR-9: per-hour max over the window's own covered hours
            for (int hour = window.start().getHour(); hour < window.end().getHour(); hour++) {
                peakU = Math.max(peakU, committedByHour.getOrDefault(hour, 0));
            }
            int booked;
            int remaining;
            String limitingFactor;
            if (type == V2ServiceType.AUTO_CARE) {
                // Per grid hour: capacity = bay pool size, booked ≡ committed(h) (§3).
                booked = peakU;
                remaining = Math.max(0, poolSize - peakU);
                rows.add(new WindowRow(window.id().value(), type.name(),
                        window.start().format(HH_MM), window.end().format(HH_MM),
                        poolSize, booked, activeHolds(window), remaining,
                        remaining > 0 ? "NONE" : "POOL",
                        waitlist.depthFor(window.id().value(), takenAt)));
                continue;
            }
            int cap = grid.bookingCapFor(type, window.start().getHour());
            booked = bookedByWindow.getOrDefault(window.id().value(), 0);
            remaining = Math.max(0, Math.min(cap - booked, poolSize - peakU));
            // R-7e: which constraint closed the window, POOL winning ties the
            // same way the write-side guard order does.
            if (remaining > 0) {
                limitingFactor = "NONE";
            } else {
                limitingFactor = poolSize - peakU <= 0 ? "POOL" : "CAPACITY";
            }
            rows.add(new WindowRow(window.id().value(), type.name(),
                    window.start().format(HH_MM), window.end().format(HH_MM),
                    booked + remaining, booked, activeHolds(window), remaining,
                    limitingFactor, waitlist.depthFor(window.id().value(), takenAt)));
        }
        return rows;
    }

    /** The §2.5 per-pool numbers, computed here so generation never opens a sweep of its own. */
    private List<PoolRow> poolRows(Store store, LocalDate date) {
        Map<String, Map<Integer, Integer>> byPool = new HashMap<>();
        poolHours.findByStoreIdAndDate(store.storeId(), date).forEach(row ->
                byPool.computeIfAbsent(row.poolType(), k -> new HashMap<>())
                        .put(row.hour(), row.committed()));
        List<PoolRow> rows = new ArrayList<>();
        for (String poolType : v2Policy.poolsFor(store.capabilities()).keySet()) {
            int size = poolSizeAt(store, poolType);
            Map<Integer, Integer> committed = byPool.getOrDefault(poolType, Map.of());
            Map<String, Integer> committedByHour = new LinkedHashMap<>();
            Map<String, Integer> availableByHour = new LinkedHashMap<>();
            for (int hour = bookingPolicy.firstSlotHour(); hour < bookingPolicy.lastSlotHour(); hour++) {
                int used = committed.getOrDefault(hour, 0);
                String key = String.format("%02d", hour);
                committedByHour.put(key, used);
                availableByHour.put(key, Math.max(0, size - used));
            }
            rows.add(new PoolRow(poolType, size, committedByHour, availableByHour));
        }
        return rows;
    }

    private int activeHolds(WindowGrid.Window window) {
        return (int) holds.countByWindowIdAndStatus(window.id().value(), HoldEntity.Status.ACTIVE);
    }

    private int poolSizeAt(Store store, String poolType) {
        return poolSizes.findById(new ResourcePoolEntity.Key(store.storeId(), poolType))
                .map(ResourcePoolEntity::size)
                .orElse(0);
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

    /** The store_date_meta row creator — the CapacityLedger.RowCreator shape (§5.4). */
    @Service
    public static class MetaRowCreator {

        private final StoreDateMetaRepository repository;

        public MetaRowCreator(StoreDateMetaRepository repository) {
            this.repository = repository;
        }

        /** Own transaction: MERGE-if-missing, callable only outside the snapshot transaction. */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void createIfMissing(String storeId, LocalDate date) {
            repository.ensureRow(storeId, date);
        }
    }
}
