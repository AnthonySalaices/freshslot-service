package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.pool.CommitmentPlan;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.domain.store.WindowGrid;
import dev.freshslot.service.domain.store.WindowId;

import java.math.BigDecimal;

/**
 * One fully validated booking-shaped operation, as produced by
 * {@link BookingGate#validate}: the resolved store and window, the recognized
 * tier, the per-type fields with their defaults applied, and the pool
 * {@link CommitmentPlan} (null for the ungated v1 pair). Consumers hand it to
 * {@link BookingGate#consume} inside their booking transaction and copy its
 * fields onto the entity they persist.
 */
public record BookingCommand(
        Store store,
        WindowGrid.Window window,
        V2ServiceType serviceType,
        String customerId,
        CustomerTier tier,
        BigDecimal payloadLbs,
        BigDecimal dropoffLat,
        BigDecimal dropoffLon,
        String rxRef,
        Boolean controlled,
        Boolean idVerificationRequired,
        Boolean signatureRequired,
        String serviceCode,
        Integer itemCount,
        int durationHours,
        CommitmentPlan plan) {

    /**
     * The unvalidated union request (TECH-SPEC §2.6) — what the wire (or, on
     * a reschedule, the stored reservation) hands the gate. Per-type field
     * legality is the gate's validation stage; nothing here is trusted.
     * {@code itemCount} stays untyped on purpose (R-17a): coercion must not
     * launder a fractional or string value into an integer before the gate's
     * shape check sees it.
     */
    public record Draft(
            String windowId,
            String customerId,
            String customerTier,
            BigDecimal payloadLbs,
            BigDecimal dropoffLat,
            BigDecimal dropoffLon,
            String rxRef,
            Boolean controlled,
            Boolean idVerificationRequired,
            Boolean signatureRequired,
            String serviceCode,
            Object itemCount) {
    }

    public WindowId windowId() {
        return window.id();
    }

    public String windowIdValue() {
        return window.id().value();
    }

    public boolean controlledRx() {
        return serviceType == V2ServiceType.RX_DELIVERY && Boolean.TRUE.equals(controlled);
    }

    /** The DR-2 v1 ledger slot this window consumes; v1-pair types only. */
    public String v1SlotId() {
        return window.id().toV1SlotId(store);
    }
}
