package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.store.V2ServiceType;

import java.time.LocalDate;

/**
 * The capacity-mutation counting seam (TECH-SPEC §8.3): every counted
 * mutation — v2 reservation create/cancel, reschedule (once per affected
 * (store, date)), hold create/confirm/delete/first-observed expiry, waitlist
 * join/leave/promotion, and v1 mutations bridged by the §10.5 aspect — calls
 * {@link #count} inside its booking transaction. The real implementation
 * ({@link DatabaseMutationTracker}) runs PRD 15's G15 every-25 snapshot
 * trigger in that transaction and registers the R-16d cache eviction for the
 * scope to fire post-commit, pre-response.
 */
public interface MutationTracker {

    /**
     * Count one capacity mutation for the (store, date) scope, in the
     * caller's transaction. {@code serviceType} names the availability keys
     * the mutation invalidates (R-16d: all tiers/serviceCodes of that
     * (store, date, type)).
     */
    void count(String storeId, LocalDate date, V2ServiceType serviceType);
}
