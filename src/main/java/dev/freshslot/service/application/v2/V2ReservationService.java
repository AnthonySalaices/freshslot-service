package dev.freshslot.service.application.v2;

import dev.freshslot.service.application.CapacityLedger;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.domain.pool.CommitmentPlan;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.store.WindowId;
import dev.freshslot.service.domain.v2.FeeQuote;
import dev.freshslot.service.domain.v2.SurgeSchedule;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.v2.HoldEntity;
import dev.freshslot.service.persistence.v2.PoolHourEntity;
import dev.freshslot.service.persistence.v2.PoolHourRepository;
import dev.freshslot.service.persistence.v2.ResourcePoolEntity;
import dev.freshslot.service.persistence.v2.ResourcePoolRepository;
import dev.freshslot.service.persistence.v2.V2ReservationEntity;
import dev.freshslot.service.persistence.v2.V2ReservationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * v2 reservation lifecycle: create, read, reschedule, cancel — every
 * booking-shaped operation running the {@link BookingGate} chain and the §5.4
 * two-phase discipline: sweep, then row preparation in short transactions,
 * then ONE booking transaction holding one pooled connection for the guarded
 * counter updates (canonical §5.3 order) and the entity write. Any throw
 * rolls the whole transaction back — preserve-on-failure is the transaction,
 * not compensation logic.
 *
 * <p>A reschedule merges its source-release and target-consume pool plans
 * into one sorted delta map (§5.2): overlapping hours net to zero and touch
 * nothing, and opposing reschedules cannot deadlock because every writer
 * walks pool rows in the same ascending-PK pass.
 */
@Service
public class V2ReservationService {

    private final BookingGate gate;
    private final PoolLedger poolLedger;
    private final WindowLedger windowLedger;
    private final CapacityLedger capacityLedger;
    private final V2ReservationRepository reservations;
    private final StoreCatalogV2 catalog;
    private final WindowGrid grid;
    private final BookingPolicy bookingPolicy;
    private final V2Policy v2Policy;
    private final HoldSweeper sweeper;
    private final WaitlistService waitlist;
    private final MutationTracker mutations;
    private final PoolHourRepository poolHours;
    private final ResourcePoolRepository poolSizes;
    private final TransactionTemplate bookingTx;

    public V2ReservationService(BookingGate gate, PoolLedger poolLedger, WindowLedger windowLedger,
                                CapacityLedger capacityLedger,
                                V2ReservationRepository reservations, StoreCatalogV2 catalog,
                                WindowGrid grid, BookingPolicy bookingPolicy, V2Policy v2Policy,
                                HoldSweeper sweeper, WaitlistService waitlist, MutationTracker mutations,
                                PoolHourRepository poolHours, ResourcePoolRepository poolSizes,
                                PlatformTransactionManager transactionManager) {
        this.gate = gate;
        this.poolLedger = poolLedger;
        this.windowLedger = windowLedger;
        this.capacityLedger = capacityLedger;
        this.reservations = reservations;
        this.catalog = catalog;
        this.grid = grid;
        this.bookingPolicy = bookingPolicy;
        this.v2Policy = v2Policy;
        this.sweeper = sweeper;
        this.waitlist = waitlist;
        this.mutations = mutations;
        this.poolHours = poolHours;
        this.poolSizes = poolSizes;
        this.bookingTx = new TransactionTemplate(transactionManager);
    }

    public V2ReservationEntity book(BookingCommand.Draft draft, Instant now) {
        // Stages 1–9, no side effects; also resolves the commitment plan the
        // prepare phase below needs.
        BookingCommand command = gate.validate(draft, BookingGate.Mode.BOOK, null, now);

        // §5.4 phase 1+2: sweep, then row creation — each in its own short
        // transaction, all strictly BEFORE the booking transaction opens.
        sweeper.sweep(command.store().storeId(), command.windowId().date());
        prepareRows(command);

        String reservationId = "res2-" + UUID.randomUUID();
        return bookingTx.execute(status -> {
            // R-14d: the fee freezes at booking, quoted from the same
            // pre-consume counters an availability read at this instant sees.
            FeeQuote fees = quoteFor(command);
            gate.consume(command, RxLimitLedger.RESERVATION, reservationId);
            V2ReservationEntity saved = reservations.save(newEntity(reservationId, command, fees, now));
            mutations.count(command.store().storeId(), command.windowId().date(),
                    command.serviceType());
            return saved;
        });
    }

    @Transactional(readOnly = true)
    public V2ReservationEntity get(String reservationId) {
        // v1 res- ids answer 404 here too (DR-7): they are simply not in this table.
        return reservations.findById(reservationId)
                .orElseThrow(() -> DomainException.reservationNotFound(reservationId));
    }

    /**
     * The confirm insert (§5.5, R-12b): copy the hold's stored fields and its
     * FROZEN fees onto a new reservation row — no gates re-run, no counter
     * moves ({@code booked}/{@code committed} already count the hold). Called
     * inside the confirm transaction that just won the G12 transition.
     */
    public V2ReservationEntity createFromHold(HoldEntity hold, String reservationId, Instant now) {
        V2ReservationEntity entity = new V2ReservationEntity(reservationId, hold.windowId(),
                hold.storeId(), hold.date(), hold.serviceType(), hold.customerId(),
                hold.customerTier(), now);
        switch (hold.serviceType()) {
            case DRONE_DELIVERY -> entity.attachDroneFields(
                    hold.payloadLbs(), hold.dropoffLat(), hold.dropoffLon());
            case RX_DELIVERY -> entity.attachRxFields(hold.rxRef(),
                    Boolean.TRUE.equals(hold.controlled()),
                    !Boolean.FALSE.equals(hold.idVerificationRequired()),
                    !Boolean.FALSE.equals(hold.signatureRequired()));
            case AUTO_CARE -> entity.attachServiceCode(hold.serviceCode());
            case ON_DEMAND -> entity.attachItemCount(hold.itemCount());
            default -> {
            }
        }
        entity.attachHoldProvenance(hold.holdId());
        entity.freezeFees(hold.baseFeeCents(), hold.surgeFeeCents(), hold.totalFeeCents());
        return reservations.save(entity);
    }

    public V2ReservationEntity reschedule(String reservationId, String rawNewWindowId, Instant now) {
        // Row preparation for the move, outside the transaction (the v1
        // reschedule pattern): creating rows the chain later rejects is
        // harmless and unobservable; all rule checks happen transactionally
        // below. The pre-pass is lenient — any rejection replays in-tx with
        // the proper error and precedence.
        reservations.findById(reservationId).ifPresent(existing -> {
            sweeper.sweep(existing.storeId(), existing.date());
            if (!existing.serviceType().isV1Pair()) {
                // The move away may promote a waitlisted window at the source
                // scope — its ledger rows must exist before the transaction.
                waitlist.prepareCandidates(existing.storeId(), existing.date());
            }
            try {
                BookingCommand target = gate.validate(draftFor(existing, rawNewWindowId),
                        BookingGate.Mode.RESCHEDULE, existing.serviceType(), now);
                sweeper.sweep(target.store().storeId(), target.windowId().date());
                prepareRows(target);
                // Release-side rows exist since booking consumed them; only
                // the merged map's fresh target hours can be missing, and
                // prepareRows above already covered those.
            } catch (DomainException invalidTarget) {
                // Rejected in the transaction below, at its chain position.
            }
        });

        return bookingTx.execute(status -> {
            V2ReservationEntity reservation = reservations.findById(reservationId)
                    .orElseThrow(() -> DomainException.reservationNotFound(reservationId));
            if (!reservation.isConfirmed()) {
                throw DomainException.reservationCancelled(reservationId);
            }
            if (rawNewWindowId == null || rawNewWindowId.isBlank()) {
                throw DomainException.validation("Body field 'newWindowId' is required");
            }
            if (rawNewWindowId.equals(reservation.windowId())) {
                return reservation; // idempotent no-op, before target validation (R-4d)
            }

            // The full chain on the target, with the RESERVATION's stored tier
            // and type fields (R-8h) — type lock and the controlled
            // no-reschedule rule included. Any throw rolls everything back:
            // the original stays untouched in every committed hour (AC-11.8).
            BookingCommand target = gate.validate(draftFor(reservation, rawNewWindowId),
                    BookingGate.Mode.RESCHEDULE, reservation.serviceType(), now);

            // R-14d: a SUCCESSFUL reschedule re-quotes at the reschedule
            // instant with the stored tier (R-14f) — quoted here against the
            // pre-move counters, applied after the move below; any later
            // throw rolls back the fee along with everything else, so a
            // failed move preserves the original frozen block (AC-14.5).
            FeeQuote requote = quoteFor(target);

            if (reservation.serviceType().isV1Pair()) {
                // No pools, no waitlists: the two slot-ledger rows, id-ordered.
                moveWindowUnits(reservation, target);
            } else {
                // §5.2 + §9 in one pass: the source release, the target
                // consume AND any promotion the freed source hours trigger
                // are one merged delta map — a reschedule-away is a
                // capacity-freeing path like any other (R-13c).
                waitlist.releaseThroughQueue(
                        new WaitlistService.Freed(reservation.storeId(), reservation.date(),
                                reservation.serviceType(), reservation.windowId(),
                                planOf(reservation),
                                reservation.serviceType() != V2ServiceType.AUTO_CARE,
                                null, null),
                        new WaitlistService.Alongside(target.plan(),
                                reservation.serviceType() != V2ServiceType.AUTO_CARE
                                        ? target.windowIdValue() : null),
                        now);
            }

            String sourceStoreId = reservation.storeId();
            LocalDate sourceDate = reservation.date();
            reservation.moveTo(target.windowIdValue(), target.store().storeId(),
                    target.windowId().date(), now);
            reservation.freezeFees(requote.baseFeeCents(), requote.surgeFeeCents(),
                    requote.totalFeeCents());
            // Once per affected (store, date) — two counts only when the
            // scopes differ (§8.3).
            mutations.count(reservation.storeId(), reservation.date(), reservation.serviceType());
            if (!sourceStoreId.equals(reservation.storeId()) || !sourceDate.equals(reservation.date())) {
                mutations.count(sourceStoreId, sourceDate, reservation.serviceType());
            }
            return reservation;
        });
    }

    /** Idempotent: cancelling twice releases every committed unit exactly once (G14). */
    public void cancel(String reservationId, Instant now) {
        V2ReservationEntity reservation = reservations.findById(reservationId)
                .orElseThrow(() -> DomainException.reservationNotFound(reservationId));
        sweeper.sweep(reservation.storeId(), reservation.date());
        if (!reservation.serviceType().isV1Pair()) {
            // §5.4: any rows a promotion might touch are created out here.
            waitlist.prepareCandidates(reservation.storeId(), reservation.date());
        }

        bookingTx.execute(status -> {
            // G14: rowcount 1 elects THIS caller to release; 0 means another
            // cancel already did — idempotent 204, nothing freed twice.
            if (reservations.markCancelled(reservationId, now) == 0) {
                return null;
            }
            if (reservation.serviceType().isV1Pair()) {
                // No v1-pair waitlists (R-13a): the slot is publicly bookable
                // again immediately, exactly as v1 promises.
                capacityLedger.release(v1SlotIdOf(reservation)); // G2
            } else {
                // §9: the freed pool hours, window unit and rx allowance all
                // route through the queue before anything reaches open sale.
                waitlist.releaseThroughQueue(new WaitlistService.Freed(
                        reservation.storeId(), reservation.date(), reservation.serviceType(),
                        reservation.windowId(), planOf(reservation),
                        reservation.serviceType() != V2ServiceType.AUTO_CARE,
                        reservation.isControlledRx() ? reservation.customerId() : null,
                        reservation.isControlledRx() ? reservationId : null), null, now);
            }
            mutations.count(reservation.storeId(), reservation.date(), reservation.serviceType());
            return null;
        });
    }

    /** §5.4 phase 2: every ledger row the booking touches, created outside the transaction. */
    private void prepareRows(BookingCommand command) {
        if (command.plan() != null) {
            poolLedger.prepare(command.plan());
        }
        if (command.serviceType().isV1Pair()) {
            SlotId slot = SlotId.parse(command.v1SlotId()).orElseThrow();
            capacityLedger.prepare(slot, bookingPolicy.capacityFor(slot.startHour()));
        } else if (command.serviceType() != V2ServiceType.AUTO_CARE) {
            windowLedger.prepare(command.windowId(), grid.bookingCapFor(
                    command.serviceType(), command.windowId().start().getHour()));
        }
    }

    /**
     * The v1-pair reschedule move: the two slot-ledger rows, ascending by
     * slot id — release and consume interleave by PK, never by role,
     * mirroring the pool pass. The pool-gated types route through
     * {@code WaitlistService.releaseThroughQueue} instead, where the same
     * ordering rule covers the promotion re-consume too.
     */
    private void moveWindowUnits(V2ReservationEntity reservation, BookingCommand target) {
        String releaseId = v1SlotIdOf(reservation);
        String consumeId = target.v1SlotId();
        if (consumeId.compareTo(releaseId) < 0) {
            capacityLedger.consume(SlotId.parse(consumeId).orElseThrow()); // G1
            capacityLedger.release(releaseId);                             // G2
        } else {
            capacityLedger.release(releaseId);
            capacityLedger.consume(SlotId.parse(consumeId).orElseThrow());
        }
    }

    /**
     * The reservation's stored fields as a gate draft (R-8h) targeting a new
     * window — itemCount included, so the target's stage-6 personal deadline
     * is computed with the stored basket (R-17f).
     */
    private static BookingCommand.Draft draftFor(V2ReservationEntity reservation, String newWindowId) {
        return new BookingCommand.Draft(newWindowId, reservation.customerId(),
                reservation.customerTier().name(), reservation.payloadLbs(),
                reservation.dropoffLat(), reservation.dropoffLon(), reservation.rxRef(),
                reservation.controlled(), reservation.idVerificationRequired(),
                reservation.signatureRequired(), reservation.serviceCode(),
                reservation.itemCount());
    }

    /** The reservation's live commitment plan, rebuilt from its stored fields; null for the v1 pair. */
    private CommitmentPlan planOf(V2ReservationEntity reservation) {
        WindowId id = WindowId.parse(reservation.windowId()).orElseThrow();
        int duration = reservation.serviceType() == V2ServiceType.AUTO_CARE
                ? v2Policy.autoCareDurationHours(reservation.serviceCode()).orElse(1)
                : 1;
        return CommitmentPlan.forBooking(id, duration, bookingPolicy.lastSlotHour()).orElse(null);
    }

    /** DR-2: the store-own-ZIP v1 slot this reservation's window consumes. */
    private String v1SlotIdOf(V2ReservationEntity reservation) {
        Store store = catalog.byId(reservation.storeId())
                .orElseThrow(() -> DomainException.storeNotFound(reservation.storeId()));
        return WindowId.parse(reservation.windowId()).orElseThrow().toV1SlotId(store);
    }

    private static V2ReservationEntity newEntity(String reservationId, BookingCommand command,
                                                 FeeQuote fees, Instant now) {
        V2ReservationEntity entity = new V2ReservationEntity(reservationId,
                command.windowIdValue(), command.store().storeId(), command.windowId().date(),
                command.serviceType(), command.customerId(), command.tier(), now);
        switch (command.serviceType()) {
            case DRONE_DELIVERY -> entity.attachDroneFields(
                    command.payloadLbs(), command.dropoffLat(), command.dropoffLon());
            case RX_DELIVERY -> entity.attachRxFields(command.rxRef(), command.controlled(),
                    command.idVerificationRequired(), command.signatureRequired());
            case AUTO_CARE -> entity.attachServiceCode(command.serviceCode());
            case ON_DEMAND -> entity.attachItemCount(command.itemCount());
            default -> {
            }
        }
        entity.freezeFees(fees.baseFeeCents(), fees.surgeFeeCents(), fees.totalFeeCents());
        return entity;
    }

    /**
     * The R-14a/R-14b quote for one validated command at this instant.
     * ON_DEMAND reads the courier pool's peak utilization over the window's
     * own covered hours (DR-9) BEFORE this operation consumes — the same
     * numbers the customer's availability read quoted. A pool already at its
     * bound clamps to the top tier; that quote is unreachable on a success
     * (G3 answers POOL_EXHAUSTED first) and exists only so pricing can never
     * be the thing that throws (R-14e).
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
}
