package dev.freshslot.service.domain;

import java.util.Optional;

/** The two fulfillment channels FreshSlot schedules. */
public enum ServiceType {
    DELIVERY,
    PICKUP;

    public static Optional<ServiceType> parse(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
