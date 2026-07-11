package dev.freshslot.service.application.v2;

import dev.freshslot.service.domain.v2.V2PolicyProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * v2 wiring. Registers the {@code freshslot.v2.*} configuration properties —
 * on a new configuration class so the frozen application class never changes.
 * The Caffeine cache beans of PRD 16 are added here in a later work package.
 */
@Configuration
@EnableConfigurationProperties(V2PolicyProperties.class)
public class V2Config {
}
