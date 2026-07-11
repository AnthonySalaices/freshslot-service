package dev.freshslot.service.application.v2;

import java.time.LocalDate;

/**
 * The hold-expiry sweep seam (TECH-SPEC §8.1). Every booking-shaped mutation
 * and every availability/pools/capacity computation for a (store, date) scope
 * calls {@link #sweep} FIRST — §5.4 step 1 — so no counter a client can
 * observe ever includes a lapsed hold. The real implementation is
 * {@link DatabaseHoldSweeper}.
 *
 * <p>Implementations must run in their own short transaction(s) — call sites
 * sit before the booking transaction opens and inside read-only paths alike.
 */
public interface HoldSweeper {

    /** Expire every lapsed hold in the (store, date) scope, releasing exactly once. */
    void sweep(String storeId, LocalDate date);

    /**
     * The §4.8 stage-9 assist: when the customer's controlled-RX allowance is
     * held by an expired-but-unswept hold (possibly at another store, outside
     * any scoped sweep), expire that one hold so the caller can retry its
     * claim once. Callable only OUTSIDE an open booking transaction.
     */
    void sweepExpiredControlledHolder(String customerId);
}
