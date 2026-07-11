package dev.freshslot.service.application.v2;

import java.time.LocalDate;

/**
 * The capacity-mutation counting seam (TECH-SPEC §8.3): every counted
 * mutation — v2 reservation create/cancel, reschedule (once per affected
 * (store, date)), and later holds/waitlist events — calls {@link #count}
 * inside its booking transaction. The real implementation (PRD 15's every-25
 * snapshot trigger) lands in a later work package as one bean swap; until
 * then the no-op bean in {@code V2Config} keeps every call site wired.
 */
public interface MutationTracker {

    /** Count one capacity mutation for the (store, date) scope, in the caller's transaction. */
    void count(String storeId, LocalDate date);
}
