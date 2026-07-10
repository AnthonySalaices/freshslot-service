package dev.freshslot.service.domain;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.LocalDate;
import java.util.List;

/**
 * The tunable business-policy numbers, bound from {@code freshslot.policy.*}
 * (see application.yaml for the shipped values, which are the published contract).
 * Ops may override per environment without a code change.
 */
@ConfigurationProperties(prefix = "freshslot.policy")
public record BookingPolicyProperties(
        int firstSlotHour,
        int lastSlotHour,
        int defaultCapacity,
        int flashSlotHour,
        int flashSlotCapacity,
        int deliveryCutoffHours,
        int pickupCutoffHours,
        int standardHorizonDays,
        int premiumHorizonDays,
        List<LocalDate> blackoutDates) {

    public BookingPolicyProperties {
        blackoutDates = blackoutDates == null ? List.of() : List.copyOf(blackoutDates);
    }
}
