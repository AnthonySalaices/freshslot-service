package dev.freshslot.service.time;

import dev.freshslot.service.domain.DomainException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * "Now" for the current request.
 *
 * <p>Normally this is the base {@link Clock}. When the application runs with the
 * {@code test-clock} profile, a request may pin its own "now" via the
 * {@code X-Test-Clock} header (ISO-8601 instant) — the affordance the black-box
 * suite uses to make cutoff/horizon/blackout rules deterministic.
 *
 * <p><b>Production deployments must run WITHOUT the {@code test-clock} profile</b>,
 * in which case the header is ignored entirely.
 */
@Component
public class RequestClock {

    public static final String TEST_CLOCK_HEADER = "X-Test-Clock";

    private final Clock baseClock;
    private final boolean testClockEnabled;

    public RequestClock(Clock baseClock, Environment environment) {
        this.baseClock = baseClock;
        this.testClockEnabled = environment.matchesProfiles("test-clock");
    }

    public Instant now() {
        if (testClockEnabled) {
            String header = currentRequestHeader();
            if (header != null && !header.isBlank()) {
                try {
                    return Instant.parse(header);
                } catch (DateTimeParseException e) {
                    throw DomainException.validation(
                            TEST_CLOCK_HEADER + " must be an ISO-8601 instant, got: " + header);
                }
            }
        }
        return baseClock.instant();
    }

    private static String currentRequestHeader() {
        if (RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            return request.getHeader(TEST_CLOCK_HEADER);
        }
        return null;
    }
}
