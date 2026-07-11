package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.v2.V2PolicyProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * v2 wiring. Registers the {@code freshslot.v2.*} configuration properties —
 * on a new configuration class so the frozen application class never changes.
 * The Caffeine cache beans of PRD 16 are added here in a later work package.
 *
 * <p>The hold-sweeper seam is now the real {@link DatabaseHoldSweeper}
 * component (PRD 12); the mutation-counting seam below stays a no-op until
 * PRD 15 replaces this ONE bean — every call site is already wired (§8.3).
 */
@Configuration
@EnableConfigurationProperties(V2PolicyProperties.class)
public class V2Config {

    /** Snapshot counting arrives with PRD 15; until then mutations count nowhere. */
    @Bean
    public MutationTracker mutationTracker() {
        return (storeId, date) -> {
        };
    }
}
