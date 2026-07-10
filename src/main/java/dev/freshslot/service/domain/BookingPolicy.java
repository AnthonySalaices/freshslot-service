package dev.freshslot.service.domain;

import org.springframework.stereotype.Component;

import java.time.Duration;

/** Domain-facing view of the booking policy numbers. */
@Component
public class BookingPolicy {

    private final BookingPolicyProperties props;

    public BookingPolicy(BookingPolicyProperties props) {
        this.props = props;
    }

    public int firstSlotHour() {
        return props.firstSlotHour();
    }

    public int lastSlotHour() {
        return props.lastSlotHour();
    }

    /** The 08:00 slot each day is a low-capacity "flash" slot. */
    public int capacityFor(int startHour) {
        return startHour == props.flashSlotHour() ? props.flashSlotCapacity() : props.defaultCapacity();
    }

    /** Orders must be placed at least this long before slot start (inclusive boundary). */
    public Duration cutoffFor(ServiceType serviceType) {
        return Duration.ofHours(serviceType == ServiceType.DELIVERY
                ? props.deliveryCutoffHours()
                : props.pickupCutoffHours());
    }

    /** How far out (in days, in the slot's local timezone) each tier may book, inclusive. */
    public int horizonDaysFor(CustomerTier tier) {
        return tier == CustomerTier.PREMIUM ? props.premiumHorizonDays() : props.standardHorizonDays();
    }
}
