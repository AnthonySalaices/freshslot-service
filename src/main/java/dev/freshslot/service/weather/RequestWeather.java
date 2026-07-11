package dev.freshslot.service.weather;

import dev.freshslot.service.domain.DomainException;
import dev.freshslot.service.domain.flight.WeatherCondition;
import dev.freshslot.service.domain.flight.WeatherSource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The sky for the current request — the {@code RequestClock} twin (TECH-SPEC
 * §7).
 *
 * <p>Normally this delegates to the durable {@link WeatherSource}. When the
 * application runs with the {@code test-clock} profile, a request may pin its
 * own conditions via the {@code X-Test-Weather} header (one of the closed
 * six-value set) — the affordance the black-box suite uses to make the PRD 8
 * weather gate deterministic. The override is per-request only: it never
 * touches the durable state, and {@link #overridden()} lets the read cache
 * (a later work package) answer BYPASS.
 *
 * <p><b>Production deployments must run WITHOUT the {@code test-clock}
 * profile</b>, in which case the header is ignored entirely.
 */
@Component
public class RequestWeather {

    public static final String TEST_WEATHER_HEADER = "X-Test-Weather";

    private final WeatherSource source;
    private final boolean testProfileEnabled;

    public RequestWeather(WeatherSource source, Environment environment) {
        this.source = source;
        this.testProfileEnabled = environment.matchesProfiles("test-clock");
    }

    public WeatherCondition forStore(String storeId) {
        if (testProfileEnabled) {
            String header = currentRequestHeader();
            if (header != null && !header.isBlank()) {
                return WeatherCondition.parse(header)
                        .orElseThrow(() -> DomainException.validation(
                                TEST_WEATHER_HEADER + " must be one of the known weather conditions, got: "
                                        + header));
            }
        }
        return source.forStore(storeId);
    }

    /** Whether this request pinned its own sky — the cache-BYPASS signal. */
    public boolean overridden() {
        if (!testProfileEnabled) {
            return false;
        }
        String header = currentRequestHeader();
        return header != null && !header.isBlank();
    }

    private static String currentRequestHeader() {
        if (RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            return request.getHeader(TEST_WEATHER_HEADER);
        }
        return null;
    }
}
