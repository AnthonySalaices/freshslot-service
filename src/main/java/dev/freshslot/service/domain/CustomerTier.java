package dev.freshslot.service.domain;

import java.util.Optional;

/** Customer tiers. Tier affects only the booking horizon — never cutoffs or capacity. */
public enum CustomerTier {
    STANDARD,
    PREMIUM;

    public static Optional<CustomerTier> parse(String raw) {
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
