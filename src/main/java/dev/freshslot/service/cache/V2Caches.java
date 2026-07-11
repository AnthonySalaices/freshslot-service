package dev.freshslot.service.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.time.RequestClock;
import dev.freshslot.service.weather.RequestWeather;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Duration;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The three L2 cache instances of TECH-SPEC §10.1 (PRD 16), all Caffeine,
 * all in-process, all bounded — availability day-states (TTL 30 s), the store
 * catalog (TTL 300 s) and (zip, serviceType) resolutions (TTL 300 s).
 * TTLs run on the SYSTEM clock (R-16b): a pinned {@code X-Test-Clock} never
 * moves an expiry, which is why test-header requests BYPASS instead.
 *
 * <p>{@link #bypassRequested()} is the one R-16f decision point: in the
 * {@code test-clock} profile, a request carrying {@code X-Test-Clock} or
 * {@code X-Test-Weather} neither reads nor writes the availability cache —
 * pinned-clock/pinned-sky computations must see the source of truth and must
 * never poison real entries.
 *
 * <p>The availability {@code epoch} closes the classic cache-aside race: a
 * read that computed BEFORE a mutation committed must not re-populate the key
 * AFTER the mutation's post-commit eviction (that stale entry would hide the
 * write from later reads, breaking R-16e bound 1). Evictions bump the epoch
 * first, then remove; {@link #putAvailabilityIfCurrent} refuses — or
 * withdraws — a put whose compute started before the bump. Extra MISSes under
 * write pressure, never staleness.
 */
public class V2Caches {

    /** Bounds per §10.1: 8 000 + 100 + 1 900 = the 10 000-entry contract total. */
    private static final int CATALOG_MAX = 100;
    private static final int RESOLVE_MAX = 1900;

    /** The whole-catalog key: store seeds are one small list, loaded together. */
    public static final String CATALOG_ALL = "ALL";

    private final Cache<String, Object> availability;
    private final Cache<String, Object> catalog;
    private final Cache<String, String> resolve;
    private final AtomicLong availabilityEpoch = new AtomicLong();
    private final boolean testProfileEnabled;

    public V2Caches(long availabilityTtlSeconds, long catalogTtlSeconds, long maxEntries,
                    boolean testProfileEnabled) {
        this.availability = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(availabilityTtlSeconds))
                .maximumSize(Math.max(1, maxEntries - CATALOG_MAX - RESOLVE_MAX))
                .build();
        this.catalog = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(catalogTtlSeconds))
                .maximumSize(CATALOG_MAX)
                .build();
        this.resolve = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(catalogTtlSeconds))
                .maximumSize(RESOLVE_MAX)
                .build();
        this.testProfileEnabled = testProfileEnabled;
    }

    public Cache<String, Object> availability() {
        return availability;
    }

    public Cache<String, Object> catalog() {
        return catalog;
    }

    public Cache<String, String> resolve() {
        return resolve;
    }

    /** The R-16b availability key: tier is keyed because fees differ by tier (AC-16.5). */
    public static String availabilityKey(String storeId, LocalDate date, V2ServiceType serviceType,
                                         CustomerTier tier, String serviceCode) {
        return storeId + "|" + date + "|" + serviceType + "|" + tier + "|"
                + (serviceCode == null ? "-" : serviceCode);
    }

    public static String resolveKey(String zip, V2ServiceType serviceType) {
        return zip + "|" + serviceType;
    }

    /** R-16f: either test header present (test-clock profile) ⇒ BYPASS; no other request bypasses. */
    public boolean bypassRequested() {
        if (!testProfileEnabled) {
            return false;
        }
        if (RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            return present(request.getHeader(RequestClock.TEST_CLOCK_HEADER))
                    || present(request.getHeader(RequestWeather.TEST_WEATHER_HEADER));
        }
        return false;
    }

    /** The current availability-eviction epoch; capture BEFORE computing a value to cache. */
    public long availabilityEpochNow() {
        return availabilityEpoch.get();
    }

    /** Called by the invalidator BEFORE it removes keys, so in-flight computes see the bump. */
    long bumpAvailabilityEpoch() {
        return availabilityEpoch.incrementAndGet();
    }

    /**
     * Populate one availability key only if no eviction ran since the compute
     * began; withdraw the entry if one raced the put. The final invalidate
     * pairs with the invalidator's bump-then-remove ordering: whichever side
     * loses the race, the stale value cannot survive.
     */
    public void putAvailabilityIfCurrent(String key, Object value, long epochAtComputeStart) {
        if (availabilityEpoch.get() != epochAtComputeStart) {
            return; // an eviction ran mid-compute; serve without populating
        }
        availability.put(key, value);
        if (availabilityEpoch.get() != epochAtComputeStart) {
            availability.invalidate(key); // an eviction raced the put itself
        }
    }

    private static boolean present(String header) {
        return header != null && !header.isBlank();
    }
}
