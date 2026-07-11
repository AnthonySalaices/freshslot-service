package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.ErrorCode;
import dev.freshslot.service.domain.pool.CommitmentPlan;
import dev.freshslot.service.domain.pool.CommitmentPlan.PoolHour;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.store.WindowId;
import dev.freshslot.service.domain.v2.FeeQuote;
import dev.freshslot.service.domain.v2.SurgeSchedule;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.v2.HoldEntity;
import dev.freshslot.service.persistence.v2.HoldRepository;
import dev.freshslot.service.persistence.v2.PoolHourEntity;
import dev.freshslot.service.persistence.v2.PoolHourRepository;
import dev.freshslot.service.persistence.v2.ResourcePoolEntity;
import dev.freshslot.service.persistence.v2.ResourcePoolRepository;
import dev.freshslot.service.persistence.v2.V2WindowCapacityRepository;
import dev.freshslot.service.persistence.v2.WaitlistEntryEntity;
import dev.freshslot.service.persistence.v2.WaitlistEntryRepository;
import dev.freshslot.service.persistence.v2.WaitlistWindowRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Waitlists (PRD 13): FIFO join/read/leave plus the §9 promotion engine that
 * every capacity-freeing path routes through, so a freed unit reaches the
 * queue head and NEVER the open market while anyone is queued (R-13c).
 *
 * <p>The engine's core rule: the freeing release and the promotee's
 * re-consume are ONE merged, PK-ascending delta pass inside the freeing
 * transaction ({@link #releaseThroughQueue}) — hours the release frees and
 * the promotion re-takes net to zero and touch nothing, so {@code remaining}
 * never observably rises and a racing direct booking serializes behind the
 * row locks and loses with its ordinary 409. Two passes (release, then
 * consume) would both leak the unit and reintroduce the §5.3 deadlock.
 *
 * <p>Candidate ledger rows are created by {@link #prepareCandidates} in the
 * caller's prepare phase — outside the freeing transaction, like every other
 * row creation (§5.4).
 */
@Service
public class WaitlistService {

    private final BookingGate gate;
    private final WaitlistWindowRepository windows;
    private final WaitlistEntryRepository entries;
    private final HoldRepository holds;
    private final PoolLedger poolLedger;
    private final WindowLedger windowLedger;
    private final RxLimitLedger rxLimit;
    private final PoolHourRepository poolHours;
    private final V2WindowCapacityRepository windowCaps;
    private final ResourcePoolRepository poolSizes;
    private final StoreCatalogV2 catalog;
    private final WindowGrid grid;
    private final BookingPolicy bookingPolicy;
    private final V2Policy v2Policy;
    private final HoldSweeper sweeper;
    private final MutationTracker mutations;
    private final WaitlistWindowRowCreator rowCreator;
    private final TransactionTemplate bookingTx;

    public WaitlistService(BookingGate gate, WaitlistWindowRepository windows,
                           WaitlistEntryRepository entries, HoldRepository holds,
                           PoolLedger poolLedger, WindowLedger windowLedger, RxLimitLedger rxLimit,
                           PoolHourRepository poolHours, V2WindowCapacityRepository windowCaps,
                           ResourcePoolRepository poolSizes, StoreCatalogV2 catalog, WindowGrid grid,
                           BookingPolicy bookingPolicy, V2Policy v2Policy, HoldSweeper sweeper,
                           MutationTracker mutations, WaitlistWindowRowCreator rowCreator,
                           PlatformTransactionManager transactionManager) {
        this.gate = gate;
        this.windows = windows;
        this.entries = entries;
        this.holds = holds;
        this.poolLedger = poolLedger;
        this.windowLedger = windowLedger;
        this.rxLimit = rxLimit;
        this.poolHours = poolHours;
        this.windowCaps = windowCaps;
        this.poolSizes = poolSizes;
        this.catalog = catalog;
        this.grid = grid;
        this.bookingPolicy = bookingPolicy;
        this.v2Policy = v2Policy;
        this.sweeper = sweeper;
        this.mutations = mutations;
        this.rowCreator = rowCreator;
        this.bookingTx = new TransactionTemplate(transactionManager);
    }

    /** One capacity-freeing event, as the promotion engine needs to see it (§9). */
    public record Freed(String storeId, LocalDate date, V2ServiceType serviceType, String windowId,
                        CommitmentPlan plan, boolean windowUnit,
                        String rxCustomerId, String rxHolderId) {
    }

    /**
     * A consume the freeing transaction applies alongside the release — the
     * reschedule target. Merged into the same single pass so opposing
     * reschedules keep the one-sorted-pass deadlock guarantee (§5.2).
     */
    public record Alongside(CommitmentPlan plan, String windowUnitId) {
    }

    /** A joined/read entry plus its derived 1-based position (ACTIVE only, R-13e). */
    public record EntryView(WaitlistEntryEntity entry, Integer position) {
    }

    // ------------------------------------------------------------------
    // Join / read / leave (§2.8)
    // ------------------------------------------------------------------

    /**
     * POST /v2/waitlist: chain stages 1–8 (WAITLIST_JOIN mode), then fullness
     * (409 WINDOW_NOT_FULL), then the atomic G9 depth seat and G10 duplicate
     * guard — an ALREADY_WAITLISTED rollback gives the G9 seat back.
     */
    public EntryView join(BookingCommand.Draft draft, Instant now) {
        BookingCommand command = gate.validate(draft, BookingGate.Mode.WAITLIST_JOIN, null, now);
        String windowId = command.windowIdValue();

        // §5.4 phases 1–2: sweep (fullness must not count lapsed holds), then
        // the queue counter row, both before the join transaction opens.
        sweeper.sweep(command.store().storeId(), command.windowId().date());
        rowCreator.createIfMissing(windowId);

        String waitlistId = "wl-" + UUID.randomUUID();
        WaitlistEntryEntity saved = bookingTx.execute(status -> {
            if (remainingFor(command) > 0) {
                throw DomainException.windowNotFull(windowId);
            }
            if (windows.tryJoin(windowId, v2Policy.waitlistDepth()) == 0) {
                throw DomainException.waitlistFull(windowId); // G9
            }
            // The row is locked by the G9 update, so total_joined IS this join's seq.
            long seq = windows.findById(windowId).orElseThrow().totalJoined();
            if (entries.tryInsertActive(waitlistId, windowId, command.store().storeId(),
                    command.windowId().date(), command.serviceType().name(), seq,
                    command.customerId(), command.tier().name(),
                    command.payloadLbs(), command.dropoffLat(), command.dropoffLon(),
                    command.rxRef(), command.controlled(), command.idVerificationRequired(),
                    command.signatureRequired(), command.serviceCode(), command.itemCount(),
                    now) == 0) {
                // G10: the rollback also returns the G9 seat taken above.
                throw DomainException.alreadyWaitlisted(command.customerId(), windowId);
            }
            mutations.count(command.store().storeId(), command.windowId().date(),
                    command.serviceType());
            return entries.findById(waitlistId).orElseThrow();
        });
        return new EntryView(saved, positionOf(saved));
    }

    /**
     * GET /v2/waitlist/{id}: the entry with its derived status — an ACTIVE
     * entry whose window cutoff has passed reads (and is opportunistically
     * transitioned to) EXPIRED, R-13d/§8.2 — and its position while ACTIVE.
     * The entry's status and position are hold-derived numbers (§8.1): the
     * scope sweep first settles any lapsed promotion hold, so a read at
     * TTL+1s already shows this entry EXPIRED and the cascade's next hop
     * PROMOTED (AC-13.3's "any read").
     */
    public EntryView get(String waitlistId, Instant now) {
        WaitlistEntryEntity entry = entries.findById(waitlistId)
                .orElseThrow(() -> DomainException.waitlistNotFound(waitlistId));
        sweeper.sweep(entry.storeId(), entry.date());
        entry = entries.findById(waitlistId).orElseThrow();
        if (entry.isActive() && cutoffPassed(entry, now)) {
            String windowId = entry.windowId();
            bookingTx.executeWithoutResult(status -> {
                if (entries.markExpiredFromActive(waitlistId) == 1) {
                    windows.releaseSeat(windowId);
                }
            });
            entry = entries.findById(waitlistId).orElseThrow();
        }
        return new EntryView(entry, entry.isActive() ? positionOf(entry) : null);
    }

    /**
     * DELETE /v2/waitlist/{id}: idempotent 204; the row is retained as
     * CANCELLED (DR-6) and the seq gap compacts positions by derivation.
     * A departed entry never promotes — the guards see nothing ACTIVE.
     */
    public void leave(String waitlistId, Instant now) {
        WaitlistEntryEntity entry = entries.findById(waitlistId)
                .orElseThrow(() -> DomainException.waitlistNotFound(waitlistId));
        bookingTx.executeWithoutResult(status -> {
            if (entries.markCancelledFromActive(waitlistId) == 1) {
                windows.releaseSeat(entry.windowId());
                mutations.count(entry.storeId(), entry.date(), entry.serviceType());
            }
        });
    }

    /** The PROMOTED-entry side of a promotion hold's unclaimed ACTIVE-exit (R-13c). */
    public void entryHoldLapsed(String waitlistId) {
        entries.markExpiredFromPromoted(waitlistId);
    }

    /** Live queue depth for one window — §2.4's {@code waitlistDepth} (0 once past cutoff, R-13d). */
    public int depthFor(String windowId, Instant now) {
        WindowId id = WindowId.parse(windowId).orElse(null);
        if (id == null || id.serviceType().isV1Pair()) {
            return 0; // the v1 pair is never waitlisted (R-13a)
        }
        Store store = catalog.byId(id.storeId()).orElse(null);
        if (store == null) {
            return 0;
        }
        // Every entry on a window shares the window's cutoff, so the R-13d
        // derived expiry empties the whole queue at once. The span length
        // never moves a cutoff (only ON_DEMAND is end-based, and its span is
        // fixed), so the per-hour duration is enough here.
        int duration = id.serviceType() == V2ServiceType.ON_DEMAND ? 2 : 1;
        WindowGrid.Window window = new WindowGrid.Window(id, id.start(), id.start().plusHours(duration));
        if (now.isAfter(grid.cutoffAt(window, store.zone()).toInstant())) {
            return 0;
        }
        return (int) entries.countByWindowIdAndStatus(windowId, WaitlistEntryEntity.Status.ACTIVE);
    }

    // ------------------------------------------------------------------
    // The §9 promotion engine
    // ------------------------------------------------------------------

    /**
     * §5.4 prepare-phase companion for every capacity-freeing path: MERGE the
     * ledger rows every ACTIVE entry's promotion would touch, so the in-tx
     * engine never needs to create a row (a candidate window that was only
     * ever pool-full may have no {@code v2_window_capacity} row, and its
     * turnaround hours may have no {@code pool_hours} rows).
     */
    public void prepareCandidates(String storeId, LocalDate date) {
        for (WaitlistEntryEntity entry : entries.findByStoreIdAndDateAndStatusOrderByJoinedAtAscSeqAsc(
                storeId, date, WaitlistEntryEntity.Status.ACTIVE)) {
            CommitmentPlan plan = planOf(entry);
            if (plan != null) {
                poolLedger.prepare(plan);
            }
            if (entry.serviceType() != V2ServiceType.AUTO_CARE) {
                WindowId id = WindowId.parse(entry.windowId()).orElseThrow();
                windowLedger.prepare(id, grid.bookingCapFor(entry.serviceType(), id.start().getHour()));
            }
        }
    }

    /**
     * Release freed capacity INSIDE the caller's freeing transaction, routing
     * it through the queue first (§9): pick the oldest ACTIVE entry the freed
     * arithmetic can promote, then apply release + (reschedule target) +
     * promotion re-consume as one merged pass per ledger, in the §5.3 order —
     * pool hours ascending PK, window rows ascending id, then the rx
     * allowance, then entity writes. With no (fitting) candidate the release
     * simply stands and the window returns to open sale (queue empty ⇒ open
     * market).
     */
    public void releaseThroughQueue(Freed freed, Alongside alongside, Instant now) {
        // Environment deltas: what this transaction changes regardless of any
        // promotion — the fit pre-check reads counters and adds these.
        SortedMap<PoolHour, Integer> environment = new TreeMap<>();
        if (freed.plan() != null) {
            mergeInto(environment, freed.plan().releaseDeltas());
        }
        if (alongside != null && alongside.plan() != null) {
            mergeInto(environment, alongside.plan().consumeDeltas());
        }

        Promotee promotee = selectPromotee(freed, alongside, environment, now);

        // --- §5.3 order 1: ONE merged, PK-ascending pool pass -------------
        SortedMap<PoolHour, Integer> deltas = new TreeMap<>(environment);
        if (promotee != null && promotee.command().plan() != null) {
            mergeInto(deltas, promotee.command().plan().consumeDeltas());
        }
        deltas.values().removeIf(delta -> delta == 0);
        poolLedger.applyDelta(deltas);

        // --- order 2: window-cap rows, net per id, ascending --------------
        SortedMap<String, Integer> windowDeltas = new TreeMap<>();
        if (freed.windowUnit()) {
            windowDeltas.merge(freed.windowId(), -1, Integer::sum);
        }
        if (alongside != null && alongside.windowUnitId() != null) {
            windowDeltas.merge(alongside.windowUnitId(), +1, Integer::sum);
        }
        if (promotee != null && promotee.command().serviceType() != V2ServiceType.AUTO_CARE) {
            windowDeltas.merge(promotee.command().windowIdValue(), +1, Integer::sum);
        }
        for (var entry : windowDeltas.entrySet()) {
            for (int unit = 0; unit < Math.abs(entry.getValue()); unit++) {
                if (entry.getValue() > 0) {
                    windowLedger.consume(entry.getKey()); // G5
                } else {
                    windowLedger.release(entry.getKey()); // G6
                }
            }
        }

        // --- order 4: the controlled-RX allowance --------------------------
        if (freed.rxCustomerId() != null) {
            rxLimit.release(freed.rxCustomerId(), freed.rxHolderId()); // G8
        }
        if (promotee != null && promotee.command().controlledRx()) {
            rxLimit.claim(promotee.command().customerId(), RxLimitLedger.HOLD, promotee.holdId()); // G7
        }

        // --- entity writes + the promotion mutation ------------------------
        if (promotee != null) {
            HoldEntity hold = promotionHold(promotee, now);
            holds.save(hold);
            windows.releaseSeat(promotee.entry().windowId()); // the entry left ACTIVE
            mutations.count(freed.storeId(), freed.date(),    // §8.3: promotion counts
                    promotee.command().serviceType());
        }
    }

    private record Promotee(WaitlistEntryEntity entry, BookingCommand command, String holdId) {
    }

    /**
     * The scan of §9 steps 2–3: candidates are ACTIVE entries in the freed
     * (store, date) scope whose window's arithmetic the freed capacity
     * touches and whose cutoff is still ahead, in FIFO order (join instant).
     * Per entry: PROMOTE-mode re-validation (RX_LIMIT expires the entry and
     * cascades, PRD 13 edge; any other failure leaves it ACTIVE — the
     * AUTO_CARE whole-span rule, R-13c), then a counter fit pre-check, then
     * the guarded PROMOTED transition, which elects exactly one freeing
     * transaction even when two race for the same head.
     */
    private Promotee selectPromotee(Freed freed, Alongside alongside,
                                    SortedMap<PoolHour, Integer> environment, Instant now) {
        List<WaitlistEntryEntity> candidates = entries
                .findByStoreIdAndDateAndStatusOrderByJoinedAtAscSeqAsc(
                        freed.storeId(), freed.date(), WaitlistEntryEntity.Status.ACTIVE);
        for (WaitlistEntryEntity entry : candidates) {
            if (!touches(freed, entry) || cutoffPassed(entry, now)) {
                continue;
            }
            BookingCommand command;
            try {
                command = gate.validate(draftFor(entry), BookingGate.Mode.PROMOTE, null, now);
            } catch (DomainException rejected) {
                if (rejected.code() == ErrorCode.RX_LIMIT) {
                    // Skip-to-next: the entry expires with no hold (§9 step 3).
                    if (entries.markExpiredFromActive(entry.waitlistId()) == 1) {
                        windows.releaseSeat(entry.windowId());
                    }
                }
                continue; // anything else: the entry stays ACTIVE
            }
            if (!fits(command, freed, alongside, environment)) {
                continue; // AUTO_CARE span (or a coupled hour) does not fit yet
            }
            String holdId = "hold-" + UUID.randomUUID();
            if (entries.markPromoted(entry.waitlistId(), holdId) == 1) {
                return new Promotee(entry, command, holdId);
            }
            // A racing freeing transaction claimed this entry first; scan on.
        }
        return null;
    }

    /** R-13c's trigger test: does the freed capacity touch this entry's arithmetic? */
    private boolean touches(Freed freed, WaitlistEntryEntity entry) {
        if (entry.windowId().equals(freed.windowId())) {
            return true;
        }
        if (freed.plan() == null) {
            return false;
        }
        CommitmentPlan entryPlan = planOf(entry);
        return entryPlan != null
                && entryPlan.poolType() == freed.plan().poolType()
                && entryPlan.hours().stream().anyMatch(freed.plan().hours()::contains);
    }

    /**
     * The read-side fit pre-check: with the environment deltas applied, does
     * every pool hour of the promotion plan — and the window cap, for the
     * capped types — still have headroom? The G3/G5 guards in the apply pass
     * remain the authority; this read only picks the entry.
     */
    private boolean fits(BookingCommand command, Freed freed, Alongside alongside,
                         SortedMap<PoolHour, Integer> environment) {
        CommitmentPlan plan = command.plan();
        if (plan != null) {
            for (PoolHour poolHour : plan.consumeDeltas().keySet()) {
                PoolHourEntity row = poolHours.findById(new PoolHourEntity.Key(
                                poolHour.storeId(), poolHour.date(), poolHour.poolType().name(), poolHour.hour()))
                        .orElse(null);
                if (row == null
                        || row.committed() + environment.getOrDefault(poolHour, 0) + 1 > row.size()) {
                    return false;
                }
            }
        }
        if (command.serviceType() == V2ServiceType.AUTO_CARE) {
            return true; // no window row by design (C = P)
        }
        String windowId = command.windowIdValue();
        int environmentDelta = (freed.windowUnit() && freed.windowId().equals(windowId) ? -1 : 0)
                + (alongside != null && windowId.equals(alongside.windowUnitId()) ? 1 : 0);
        return windowCaps.findById(windowId)
                .map(row -> row.booked() + environmentDelta + 1 <= row.capacity())
                .orElse(false);
    }

    private HoldEntity promotionHold(Promotee promotee, Instant now) {
        BookingCommand command = promotee.command();
        HoldEntity hold = new HoldEntity(promotee.holdId(), HoldEntity.Kind.PROMOTION,
                command.windowIdValue(), command.store().storeId(), command.windowId().date(),
                command.serviceType(), command.customerId(), command.tier(),
                now, now.plusSeconds(v2Policy.promotionTtlSeconds()));
        switch (command.serviceType()) {
            case DRONE_DELIVERY -> hold.attachDroneFields(
                    command.payloadLbs(), command.dropoffLat(), command.dropoffLon());
            case RX_DELIVERY -> hold.attachRxFields(command.rxRef(), command.controlled(),
                    command.idVerificationRequired(), command.signatureRequired());
            case AUTO_CARE -> hold.attachServiceCode(command.serviceCode());
            case ON_DEMAND -> hold.attachItemCount(command.itemCount()); // R-17d: the promotion inherits the basket
            default -> {
            }
        }
        // R-13f: the fee freezes at promotion-hold creation, quoted at the
        // promotion instant — post-delta counters, i.e. exactly what an
        // availability read after this commit shows. The promotee can capture
        // a better price than join-time (surge fell) or worse (rose); that is
        // the deliberate, explainable rule (PRD 14 §5).
        FeeQuote fees = quoteFor(command);
        hold.freezeFees(fees.baseFeeCents(), fees.surgeFeeCents(), fees.totalFeeCents());
        hold.attachWaitlistId(promotee.entry().waitlistId());
        return hold;
    }

    /**
     * The R-14a/R-14b quote for a promotion at its instant. ON_DEMAND reads
     * the courier pool's peak over the window's own covered hours (DR-9); a
     * full hour clamps to the top tier so pricing can never throw (R-14e).
     */
    private FeeQuote quoteFor(BookingCommand command) {
        int surgeTier = 0;
        if (command.serviceType() == V2ServiceType.ON_DEMAND) {
            String poolType = command.plan().poolType().name();
            int size = poolSizes.findById(new ResourcePoolEntity.Key(
                            command.store().storeId(), poolType))
                    .map(ResourcePoolEntity::size).orElse(0);
            int peak = 0;
            int start = command.window().start().getHour();
            for (int hour = start; hour < start + command.durationHours(); hour++) {
                peak = Math.max(peak, poolHours.findById(new PoolHourEntity.Key(
                                command.store().storeId(), command.windowId().date(), poolType, hour))
                        .map(PoolHourEntity::committed).orElse(0));
            }
            surgeTier = peak >= size ? 2 : SurgeSchedule.tierIndex(peak, size);
        }
        Integer menuPriceCents = command.serviceType() == V2ServiceType.AUTO_CARE
                ? v2Policy.autoCareMenu().priceCents(command.serviceCode()).orElseThrow()
                : null;
        return v2Policy.feeSchedule().quote(command.serviceType(), command.tier(), surgeTier,
                menuPriceCents);
    }

    // ------------------------------------------------------------------
    // Shared arithmetic
    // ------------------------------------------------------------------

    /** Merge one plan's deltas into an accumulating map (hours may net past ±1). */
    static void mergeInto(SortedMap<PoolHour, Integer> accumulator, Map<PoolHour, Integer> deltas) {
        deltas.forEach((hour, delta) -> accumulator.merge(hour, delta, Integer::sum));
    }

    /** The R-7d remaining for a join's fullness verdict, span-aware for AUTO_CARE (R-11c). */
    private int remainingFor(BookingCommand command) {
        V2ServiceType type = command.serviceType();
        Store store = command.store();
        String poolType = command.plan().poolType().name();
        int size = poolSizes.findById(new ResourcePoolEntity.Key(store.storeId(), poolType))
                .map(ResourcePoolEntity::size).orElse(0);
        int peakU = 0;
        for (int hour = command.window().start().getHour();
                hour < command.window().start().getHour() + command.durationHours(); hour++) {
            peakU = Math.max(peakU, poolHours.findById(new PoolHourEntity.Key(
                            store.storeId(), command.windowId().date(), poolType, hour))
                    .map(PoolHourEntity::committed).orElse(0));
        }
        if (type == V2ServiceType.AUTO_CARE) {
            return Math.max(0, size - peakU);
        }
        int cap = grid.bookingCapFor(type, command.window().start().getHour());
        int booked = windowCaps.findById(command.windowIdValue())
                .map(row -> row.booked()).orElse(0);
        return Math.max(0, Math.min(cap - booked, size - peakU));
    }

    /** Derived 1-based FIFO position among ACTIVE entries (R-13e). */
    private Integer positionOf(WaitlistEntryEntity entry) {
        return 1 + (int) entries.countByWindowIdAndStatusAndSeqLessThan(
                entry.windowId(), WaitlistEntryEntity.Status.ACTIVE, entry.seq());
    }

    /** R-13d: entries live while the window cutoff is at/after now; strictly past → EXPIRED. */
    private boolean cutoffPassed(WaitlistEntryEntity entry, Instant now) {
        WindowId id = WindowId.parse(entry.windowId()).orElseThrow();
        Store store = catalog.byId(entry.storeId())
                .orElseThrow(() -> DomainException.storeNotFound(entry.storeId()));
        int duration = durationOf(entry);
        WindowGrid.Window window = new WindowGrid.Window(id, id.start(), id.start().plusHours(duration));
        return now.isAfter(grid.cutoffAt(window, store.zone()).toInstant());
    }

    /** The entry's stored fields as a PROMOTE-mode gate draft (a promotion IS a booking). */
    private static BookingCommand.Draft draftFor(WaitlistEntryEntity entry) {
        return new BookingCommand.Draft(entry.windowId(), entry.customerId(),
                entry.customerTier().name(), entry.payloadLbs(), entry.dropoffLat(),
                entry.dropoffLon(), entry.rxRef(), entry.controlled(),
                entry.idVerificationRequired(), entry.signatureRequired(), entry.serviceCode(),
                entry.itemCount());
    }

    /** The entry's would-be commitment plan, rebuilt from stored fields. */
    private CommitmentPlan planOf(WaitlistEntryEntity entry) {
        WindowId id = WindowId.parse(entry.windowId()).orElseThrow();
        return CommitmentPlan.forBooking(id, durationOf(entry), bookingPolicy.lastSlotHour())
                .orElse(null);
    }

    private int durationOf(WaitlistEntryEntity entry) {
        return switch (entry.serviceType()) {
            case ON_DEMAND -> 2;
            case AUTO_CARE -> v2Policy.autoCareDurationHours(entry.serviceCode()).orElse(1);
            default -> 1;
        };
    }

    /** The waitlist-window counter row creator — the CapacityLedger.RowCreator shape. */
    @Service
    public static class WaitlistWindowRowCreator {

        private final WaitlistWindowRepository repository;

        public WaitlistWindowRowCreator(WaitlistWindowRepository repository) {
            this.repository = repository;
        }

        /** Own transaction: MERGE-if-missing, callable only outside the join transaction. */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void createIfMissing(String windowId) {
            repository.ensureRow(windowId);
        }
    }
}
