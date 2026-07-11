package dev.freshslot.service.application.v2;

import dev.freshslot.service.application.CapacityLedger;
import dev.freshslot.service.domain.BookingPolicy;
import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.pool.CommitmentPlan;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowId;
import dev.freshslot.service.domain.v2.V2Policy;
import dev.freshslot.service.persistence.v2.HoldEntity;
import dev.freshslot.service.persistence.v2.HoldRepository;
import dev.freshslot.service.persistence.v2.RxActiveControlledRepository;
import dev.freshslot.service.time.RequestClock;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;

/**
 * The real {@link HoldSweeper} (TECH-SPEC §8.1): lazy-on-read plus
 * sweep-on-write hold expiry, with no background thread. Each lapsed hold is
 * settled by the G11 conditional transition — rowcount 1 elects exactly one
 * sweeper — and the winner performs, in the SAME transaction: the counter
 * releases routed through the §9 waitlist engine (a freed unit reaches the
 * queue head, never the open market), the controlled-RX release, the
 * PROMOTED-entry expiry for an unclaimed promotion hold (the cascade), and
 * the R-15b first-observed-expiry mutation count.
 *
 * <p>Every per-hold transaction is {@code REQUIRES_NEW}: call sites include
 * {@code @Transactional(readOnly = true)} read paths, and the release writes
 * must commit regardless of the surrounding read. Candidate ledger rows are
 * prepared BEFORE the transaction opens (§5.4), so nothing inside it creates
 * rows.
 */
@Component
public class DatabaseHoldSweeper implements HoldSweeper {

    private final HoldRepository holds;
    private final RxActiveControlledRepository rxHolders;
    private final CapacityLedger capacityLedger;
    private final WaitlistService waitlist;
    private final StoreCatalogV2 catalog;
    private final BookingPolicy bookingPolicy;
    private final V2Policy v2Policy;
    private final MutationTracker mutations;
    private final RequestClock clock;
    private final TransactionTemplate expiryTx;

    public DatabaseHoldSweeper(HoldRepository holds, RxActiveControlledRepository rxHolders,
                               CapacityLedger capacityLedger, @Lazy WaitlistService waitlist,
                               StoreCatalogV2 catalog, BookingPolicy bookingPolicy, V2Policy v2Policy,
                               MutationTracker mutations, RequestClock clock,
                               PlatformTransactionManager transactionManager) {
        this.holds = holds;
        this.rxHolders = rxHolders;
        this.capacityLedger = capacityLedger;
        // @Lazy breaks the wiring cycle sweeper → waitlist → gate → sweeper;
        // the proxy resolves on first promotion, long after startup.
        this.waitlist = waitlist;
        this.catalog = catalog;
        this.bookingPolicy = bookingPolicy;
        this.v2Policy = v2Policy;
        this.mutations = mutations;
        this.clock = clock;
        this.expiryTx = new TransactionTemplate(transactionManager);
        this.expiryTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void sweep(String storeId, LocalDate date) {
        Instant now = clock.now();
        var lapsed = holds.findExpirable(storeId, date, now);
        if (lapsed.isEmpty()) {
            return;
        }
        waitlist.prepareCandidates(storeId, date); // §5.4: rows before the transaction
        for (HoldEntity hold : lapsed) {
            expireOne(hold, now);
        }
    }

    @Override
    public void sweepExpiredControlledHolder(String customerId) {
        Instant now = clock.now();
        rxHolders.findById(customerId)
                .filter(holder -> RxLimitLedger.HOLD.equals(holder.holderKind()))
                .flatMap(holder -> holds.findById(holder.holderId()))
                .filter(hold -> hold.lapsed(now))
                .ifPresent(hold -> expireIfLapsed(hold));
    }

    /** The lazy-on-read entry point for one specific hold (GET/confirm/delete). */
    public void expireIfLapsed(HoldEntity hold) {
        Instant now = clock.now();
        if (!hold.lapsed(now)) {
            return;
        }
        waitlist.prepareCandidates(hold.storeId(), hold.date());
        expireOne(hold, now);
    }

    /** G11 election + release + promotion + count, one REQUIRES_NEW transaction per hold. */
    private void expireOne(HoldEntity hold, Instant now) {
        expiryTx.executeWithoutResult(status -> {
            if (holds.markExpired(hold.holdId(), now) == 0) {
                return; // another sweep won the transition; it released
            }
            releaseCommitments(hold, now);
            // First-observed expiry (R-15b); the type names the availability
            // keys the post-commit eviction clears (R-16d).
            mutations.count(hold.storeId(), hold.date(), hold.serviceType());
        });
    }

    /**
     * Release everything one hold committed — shared by expiry (here) and
     * DELETE (HoldService), always inside the transaction that just WON the
     * ACTIVE-exit transition, which is what makes release-exactly-once a
     * rowcount fact rather than a timing hope (G11/G13, §5.1 note).
     */
    public void releaseCommitments(HoldEntity hold, Instant now) {
        if (hold.kind() == HoldEntity.Kind.PROMOTION && hold.waitlistId() != null) {
            // The unclaimed promotion expires its entry; the release below
            // then cascades to the next ACTIVE entry (R-13c, AC-13.3).
            waitlist.entryHoldLapsed(hold.waitlistId());
        }
        if (hold.serviceType().isV1Pair()) {
            // No v1-pair waitlists (R-13a): the slot goes straight back on sale.
            capacityLedger.release(v1SlotIdOf(hold));
            return;
        }
        waitlist.releaseThroughQueue(new WaitlistService.Freed(
                hold.storeId(), hold.date(), hold.serviceType(), hold.windowId(),
                planOf(hold), hold.serviceType() != V2ServiceType.AUTO_CARE,
                hold.isControlledRx() ? hold.customerId() : null,
                hold.isControlledRx() ? hold.holdId() : null), null, now);
    }

    /** The hold's live commitment plan, rebuilt from its stored fields; null for the v1 pair. */
    private CommitmentPlan planOf(HoldEntity hold) {
        WindowId id = WindowId.parse(hold.windowId()).orElseThrow();
        int duration = switch (hold.serviceType()) {
            case ON_DEMAND -> 2;
            case AUTO_CARE -> v2Policy.autoCareDurationHours(hold.serviceCode()).orElse(1);
            default -> 1;
        };
        return CommitmentPlan.forBooking(id, duration, bookingPolicy.lastSlotHour()).orElse(null);
    }

    /** DR-2: the store-own-ZIP v1 slot this hold's window consumes. */
    private String v1SlotIdOf(HoldEntity hold) {
        Store store = catalog.byId(hold.storeId())
                .orElseThrow(() -> DomainException.storeNotFound(hold.storeId()));
        return WindowId.parse(hold.windowId()).orElseThrow().toV1SlotId(store);
    }
}
