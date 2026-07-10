package dev.freshslot.service.domain;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;

/**
 * The booking rule chain shared by reservation and reschedule, evaluated in the
 * contract's precedence order: existence → blackout → horizon → cutoff → capacity.
 * (Existence is checked by {@link SlotCatalog#resolve}; capacity is consumed
 * atomically by the application layer, which is what makes it last.)
 *
 * <p>Every time-based rule is evaluated in the slot's own timezone — never the
 * server's, never UTC.
 */
@Component
public class BookingRules {

    private final BookingPolicy policy;
    private final SlotCatalog catalog;
    private final BlackoutCalendar blackouts;

    public BookingRules(BookingPolicy policy, SlotCatalog catalog, BlackoutCalendar blackouts) {
        this.policy = policy;
        this.catalog = catalog;
        this.blackouts = blackouts;
    }

    /**
     * Blackout, horizon, and cutoff checks for one candidate booking.
     *
     * @throws DomainException BLACKOUT_DATE, HORIZON_EXCEEDED or CUTOFF_PASSED
     */
    public void checkBookable(SlotId slot, CustomerTier tier, Instant now) {
        if (blackouts.isBlackout(slot.date())) {
            throw DomainException.blackout(slot.value());
        }
        LocalDate todayInSlotZone = now.atZone(slot.zone()).toLocalDate();
        int horizonDays = policy.horizonDaysFor(tier);
        if (slot.date().isAfter(todayInSlotZone.plusDays(horizonDays))) {
            throw DomainException.horizonExceeded(tier, horizonDays);
        }
        if (isPastCutoff(slot, now)) {
            throw DomainException.cutoffPassed(slot.value());
        }
    }

    /** The cutoff boundary is inclusive: booking exactly at (start − cutoff) succeeds. */
    public boolean isPastCutoff(SlotId slot, Instant now) {
        return now.isAfter(catalog.cutoffAt(slot).toInstant());
    }

    /** Listings extend to the maximum (premium) horizon regardless of the caller's tier. */
    public boolean isBeyondMaxHorizon(LocalDate date, String zip, Instant now) {
        LocalDate today = now.atZone(ZipZones.zoneFor(zip)).toLocalDate();
        return date.isAfter(today.plusDays(policy.horizonDaysFor(CustomerTier.PREMIUM)));
    }
}
