package dev.freshslot.service.time;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

/**
 * The application's base clock. Injectable everywhere time matters, so time is
 * a dependency, not an ambient global.
 *
 * <p>Set the {@code FIXED_CLOCK} env var (ISO-8601 instant) to freeze the whole
 * process at one instant — useful for local exploration and demos.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock baseClock() {
        String fixed = System.getenv("FIXED_CLOCK");
        if (fixed != null && !fixed.isBlank()) {
            return Clock.fixed(Instant.parse(fixed), ZoneOffset.UTC);
        }
        return Clock.systemUTC();
    }
}
