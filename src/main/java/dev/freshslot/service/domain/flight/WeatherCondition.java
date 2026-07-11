package dev.freshslot.service.domain.flight;

import java.util.Optional;

/**
 * The closed six-value weather vocabulary of PRD 8 R-8e. The grounding set is
 * {SNOW, HIGH_WINDS, THUNDERSTORM, FOG}; CLEAR and RAIN fly. The default
 * source answers CLEAR per store, and the set never grows silently — QA pins
 * the sky the way it pins the clock.
 */
public enum WeatherCondition {
    CLEAR(false),
    RAIN(false),
    SNOW(true),
    HIGH_WINDS(true),
    THUNDERSTORM(true),
    FOG(true);

    private final boolean grounds;

    WeatherCondition(boolean grounds) {
        this.grounds = grounds;
    }

    /** Whether this condition grounds same-day drone flights (R-8e grounding set). */
    public boolean grounds() {
        return grounds;
    }

    public static Optional<WeatherCondition> parse(String raw) {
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
