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
 * <p>The two seams below are deliberate no-ops: holds (PRD 12) and snapshot
 * mutation counting (PRD 15) land in later work packages by replacing ONE
 * bean each — every call site is already wired (TECH-SPEC §8.1/§8.3).
 */
@Configuration
@EnableConfigurationProperties(V2PolicyProperties.class)
public class V2Config {

    /** No holds exist yet, so there is never anything to sweep. */
    @Bean
    public HoldSweeper holdSweeper() {
        return (storeId, date) -> {
        };
    }

    /** Snapshot counting arrives with PRD 15; until then mutations count nowhere. */
    @Bean
    public MutationTracker mutationTracker() {
        return (storeId, date) -> {
        };
    }
}
