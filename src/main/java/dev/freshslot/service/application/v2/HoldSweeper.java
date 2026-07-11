package dev.freshslot.service.application.v2;

import java.time.LocalDate;

/**
 * The hold-expiry sweep seam (TECH-SPEC §8.1). Every booking-shaped mutation
 * and every availability/pools/capacity computation for a (store, date) scope
 * calls {@link #sweep} FIRST — §5.4 step 1 — so no counter a client can
 * observe ever includes a lapsed hold. Holds land in a later work package;
 * until then the no-op bean in {@code V2Config} satisfies every call site, so
 * that package fills one bean, not twenty call sites.
 *
 * <p>Implementations must run in their own short transaction(s) — call sites
 * sit before the booking transaction opens and inside read-only paths alike.
 */
public interface HoldSweeper {

    /** Expire every lapsed hold in the (store, date) scope, releasing exactly once. */
    void sweep(String storeId, LocalDate date);
}
