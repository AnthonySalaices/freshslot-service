package dev.freshslot.service.domain;

import org.springframework.stereotype.Component;

import java.time.ZonedDateTime;

/**
 * Resolves raw slot ids against the (virtual) slot catalog: structural validity
 * plus the service-day hour range. Also derives per-slot facts that depend on
 * policy (capacity, cutoff instant).
 */
@Component
public class SlotCatalog {

    private final BookingPolicy policy;

    public SlotCatalog(BookingPolicy policy) {
        this.policy = policy;
    }

    /** @throws DomainException SLOT_NOT_FOUND when the id denotes no slot */
    public SlotId resolve(String rawSlotId) {
        return SlotId.parse(rawSlotId)
                .filter(slot -> slot.startHour() >= policy.firstSlotHour()
                        && slot.startHour() <= policy.lastSlotHour())
                .orElseThrow(() -> DomainException.slotNotFound(rawSlotId));
    }

    public int capacityOf(SlotId slot) {
        return policy.capacityFor(slot.startHour());
    }

    /** The last instant at which the slot may still be booked (inclusive). */
    public ZonedDateTime cutoffAt(SlotId slot) {
        return slot.startAt().minus(policy.cutoffFor(slot.serviceType()));
    }
}
