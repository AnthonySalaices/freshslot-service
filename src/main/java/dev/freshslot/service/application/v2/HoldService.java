package dev.freshslot.service.application.v2;

import dev.freshslot.service.application.CapacityLedger;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.v2.FeeQuote;
import dev.freshslot.service.domain.v2.SurgeSchedule;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.v2.HoldEntity;
import dev.freshslot.service.persistence.v2.HoldRepository;
import dev.freshslot.service.persistence.v2.PoolHourEntity;
import dev.freshslot.service.persistence.v2.PoolHourRepository;
import dev.freshslot.service.persistence.v2.ResourcePoolEntity;
import dev.freshslot.service.persistence.v2.ResourcePoolRepository;
import dev.freshslot.service.persistence.v2.V2ReservationEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;

/**
 * Cart holds (PRD 12): a hold IS a booking that parks in the {@code holds}
 * table — creation runs the full BookingGate chain and consumes capacity
 * immediately (counters count "reservations + unexpired holds" as ONE
 * number, §5.5). Confirm therefore moves no counters and re-runs NO gates
 * (R-12b — the hold is the promise, even past the cutoff): it is the G12
 * transition, the {@code createFromHold} insert, and the controlled-RX
 * holder transfer, in one transaction. Release binds to the single
 * ACTIVE-exit transition — G11 expiry (the sweeper's) or the G13 delete
 * here — so double-DELETE, DELETE-after-expiry and cancel/confirm races
 * all settle by rowcount, never by timing.
 */
@Service
public class HoldService {

    private final BookingGate gate;
    private final V2ReservationService reservations;
    private final HoldRepository holds;
    private final DatabaseHoldSweeper sweeper;
    private final WaitlistService waitlist;
    private final RxLimitLedger rxLimit;
    private final PoolLedger poolLedger;
    private final WindowLedger windowLedger;
    private final CapacityLedger capacityLedger;
    private final BookingPolicy bookingPolicy;
    private final WindowGrid grid;
    private final V2Policy v2Policy;
    private final MutationTracker mutations;
    private final PoolHourRepository poolHours;
    private final ResourcePoolRepository poolSizes;
    private final TransactionTemplate bookingTx;

    public HoldService(BookingGate gate, V2ReservationService reservations, HoldRepository holds,
                       DatabaseHoldSweeper sweeper, WaitlistService waitlist, RxLimitLedger rxLimit,
                       PoolLedger poolLedger, WindowLedger windowLedger,
                       CapacityLedger capacityLedger, BookingPolicy bookingPolicy,
                       WindowGrid grid, V2Policy v2Policy,
                       MutationTracker mutations, PoolHourRepository poolHours,
                       ResourcePoolRepository poolSizes,
                       PlatformTransactionManager transactionManager) {
        this.gate = gate;
        this.reservations = reservations;
        this.holds = holds;
        this.sweeper = sweeper;
        this.waitlist = waitlist;
        this.rxLimit = rxLimit;
        this.poolLedger = poolLedger;
        this.windowLedger = windowLedger;
        this.capacityLedger = capacityLedger;
        this.bookingPolicy = bookingPolicy;
        this.grid = grid;
        this.v2Policy = v2Policy;
        this.mutations = mutations;
        this.poolHours = poolHours;
        this.poolSizes = poolSizes;
        this.bookingTx = new TransactionTemplate(transactionManager);
    }

    /**
     * POST /v2/holds: the full chain (BOOK mode — AC-12.5 pins that a hold
     * fails exactly like a booking would), then the §5.4 two-phase dance, then
     * consumption + the hold row in one transaction. TTL is exactly 600 s on
     * the request clock (R-12a).
     */
    public HoldEntity create(BookingCommand.Draft draft, Instant now) {
        BookingCommand command = gate.validate(draft, BookingGate.Mode.BOOK, null, now);
        sweeper.sweep(command.store().storeId(), command.windowId().date());
        prepareRows(command);

        String holdId = "hold-" + UUID.randomUUID();
        return bookingTx.execute(status -> {
            // R-14d: the earlier-of-hold-or-booking freeze point is HERE for
            // the hold path — quoted pre-consume, confirm only copies (R-12b).
            FeeQuote fees = quoteFor(command);
            gate.consume(command, RxLimitLedger.HOLD, holdId);
            HoldEntity saved = holds.save(newEntity(holdId, command, fees, now));
            mutations.count(command.store().storeId(), command.windowId().date(),
                    command.serviceType());
            return saved;
        });
    }

    /**
     * GET /v2/holds/{id}: the status is computed against the request clock —
     * an ACTIVE row past its {@code expiresAt} is transitioned to (not just
     * displayed as) EXPIRED, releasing on the spot (§8.1 lazy-on-read).
     */
    public HoldEntity get(String holdId, Instant now) {
        HoldEntity hold = holds.findById(holdId)
                .orElseThrow(() -> DomainException.holdNotFound(holdId));
        if (hold.lapsed(now)) {
            sweeper.expireIfLapsed(hold);
            return holds.findById(holdId).orElseThrow();
        }
        return hold;
    }

    /**
     * POST /v2/holds/{id}/confirm → 201 reservation. Succeeds iff
     * {@code now ≤ expiresAt} — INCLUSIVE at the boundary (AC-12.1). One
     * second later the lazy expiry owns the release and this answers 410.
     * Already-confirmed → 409 (DR-11); deleted → 410 (released is released).
     */
    public V2ReservationEntity confirm(String holdId, Instant now) {
        HoldEntity hold = holds.findById(holdId)
                .orElseThrow(() -> DomainException.holdNotFound(holdId));
        // §8.1 sweep-on-write: settle every lapsed hold in the scope first —
        // including THIS one, whose expiry then releases exactly once.
        sweeper.sweep(hold.storeId(), hold.date());
        hold = holds.findById(holdId).orElseThrow();
        if (hold.lapsed(now)) {
            sweeper.expireIfLapsed(hold); // defense in depth; the sweep above normally settled it
            throw DomainException.holdExpired(holdId);
        }
        switch (hold.status()) {
            case CONFIRMED -> throw DomainException.holdAlreadyConfirmed(holdId);
            case EXPIRED, CANCELLED -> throw DomainException.holdExpired(holdId);
            default -> {
            }
        }

        HoldEntity active = hold;
        String reservationId = "res2-" + UUID.randomUUID();
        return bookingTx.execute(status -> {
            // G12: exactly one confirm wins; racing confirms re-read and
            // answer 409/410 per the row's now-current status. No counter
            // moves anywhere in this transaction (§5.5).
            if (holds.markConfirmed(holdId, reservationId) == 0) {
                HoldEntity current = holds.findById(holdId).orElseThrow();
                throw current.status() == HoldEntity.Status.CONFIRMED
                        ? DomainException.holdAlreadyConfirmed(holdId)
                        : DomainException.holdExpired(holdId);
            }
            V2ReservationEntity reservation =
                    reservations.createFromHold(active, reservationId, now);
            if (active.isControlledRx()) {
                // The allowance transfers hold → reservation, same one unit (R-9d).
                rxLimit.transfer(active.customerId(), holdId,
                        RxLimitLedger.RESERVATION, reservationId);
            }
            mutations.count(active.storeId(), active.date(), active.serviceType());
            return reservation;
        });
    }

    /**
     * DELETE /v2/holds/{id} → 204, idempotent, valid on ACTIVE and EXPIRED
     * alike; the release runs exactly once, on whichever ACTIVE-exit happens
     * first (G13). A lapsed-but-unswept hold is settled by the scope sweep
     * below, so the delete then finds EXPIRED and releases nothing further
     * (AC-12.3). 404 only for ids that never existed.
     */
    public void delete(String holdId, Instant now) {
        HoldEntity hold = holds.findById(holdId)
                .orElseThrow(() -> DomainException.holdNotFound(holdId));
        sweeper.sweep(hold.storeId(), hold.date());
        if (!hold.serviceType().isV1Pair()) {
            waitlist.prepareCandidates(hold.storeId(), hold.date());
        }
        bookingTx.executeWithoutResult(status -> {
            if (holds.markCancelledFromActive(holdId) == 1) {
                // This DELETE won the ACTIVE exit: release through the queue
                // (or straight back on sale for the v1 pair), count once.
                sweeper.releaseCommitments(hold, now);
                mutations.count(hold.storeId(), hold.date(), hold.serviceType());
            } else {
                // Already EXPIRED (released by its sweep) → record the
                // customer's delete; CONFIRMED/CANCELLED → plain no-op 204.
                holds.markCancelledFromExpired(holdId);
            }
        });
    }

    /** §5.4 phase 2, identical to a booking's: every ledger row this hold touches. */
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

    private HoldEntity newEntity(String holdId, BookingCommand command, FeeQuote fees, Instant now) {
        HoldEntity hold = new HoldEntity(holdId, HoldEntity.Kind.CART, command.windowIdValue(),
                command.store().storeId(), command.windowId().date(), command.serviceType(),
                command.customerId(), command.tier(),
                now, now.plusSeconds(v2Policy.holdTtlSeconds()));
        switch (command.serviceType()) {
            case DRONE_DELIVERY -> hold.attachDroneFields(
                    command.payloadLbs(), command.dropoffLat(), command.dropoffLon());
            case RX_DELIVERY -> hold.attachRxFields(command.rxRef(), command.controlled(),
                    command.idVerificationRequired(), command.signatureRequired());
            case AUTO_CARE -> hold.attachServiceCode(command.serviceCode());
            case ON_DEMAND -> hold.attachItemCount(command.itemCount());
            default -> {
            }
        }
        // R-14d: the quote freezes at hold creation; a hold created at surge
        // $0.00 confirms at surge $0.00 whatever the pool does later (AC-14.4).
        hold.freezeFees(fees.baseFeeCents(), fees.surgeFeeCents(), fees.totalFeeCents());
        return hold;
    }

    /**
     * The R-14a/R-14b quote at the hold's commitment instant — pre-consume
     * counters, matching what availability quoted the customer. ON_DEMAND
     * reads the courier pool's peak over the window's own covered hours
     * (DR-9); a pool at its bound clamps to the top tier, unreachable on a
     * success (G3 rejects first) — pricing never throws (R-14e).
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
