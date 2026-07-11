package dev.freshslot.service.application.v2;

import dev.freshslot.service.cache.V2Caches;
import dev.freshslot.service.domain.v2.V2PolicyProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * v2 wiring. Registers the {@code freshslot.v2.*} configuration properties —
 * on a new configuration class so the frozen application class never changes
 * — and the PRD 16 Caffeine cache instances. The mutation-counting seam is
 * now the real {@link DatabaseMutationTracker} component (PRD 15), and the
 * hold-sweeper seam the real {@link DatabaseHoldSweeper} (PRD 12): every
 * call site was wired against the interfaces from day one, so the WP4 swap
 * was one bean, not twenty call sites (§8.3).
 */
@Configuration
@EnableConfigurationProperties(V2PolicyProperties.class)
public class V2Config {

    /**
     * The §10.1 cache trio. The test-clock profile flag rides along so the
     * caches themselves own the R-16f BYPASS decision — outside the profile
     * the test headers are ignored entirely, exactly like the clock.
     */
    @Bean
    public V2Caches v2Caches(V2PolicyProperties props, Environment environment) {
        V2PolicyProperties.CacheSeed cache = props.cache();
        return new V2Caches(cache.availabilityTtlSeconds(), cache.catalogTtlSeconds(),
                cache.maxEntries(), environment.matchesProfiles("test-clock"));
    }
}
